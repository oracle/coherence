/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.persistence.OfflinePersistenceInfo;
import com.oracle.coherence.persistence.PersistenceEnvironment;
import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistenceManager;
import com.oracle.coherence.persistence.PersistentStore;
import com.oracle.coherence.persistence.PersistenceTools;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.ExternalizableLite;
import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.WriteBuffer.BufferOutput;

import com.tangosol.net.Cluster;
import com.tangosol.net.LocalMember;
import com.tangosol.net.Member;
import com.tangosol.net.MemberIdentity;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.ServiceInfo;

import com.tangosol.net.internal.QuorumInfo;

import com.tangosol.persistence.bdb.BerkeleyDBEnvironment;
import com.tangosol.persistence.bdb.BerkeleyDBManager;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.LongArray;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.SimpleMapEntry;
import com.tangosol.util.SparseArray;

import com.tangosol.util.comparator.SafeComparator;

import com.tangosol.util.extractor.ReflectionExtractor;

import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.FilterTrigger;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.io.Serializable;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Unit test for CachePersistenceHelper.
 *
 * @author jh  2013.03.01
 */
public class CachePersistenceHelperTest
    {

    // ----- test lifecycle -------------------------------------------------

    @Before
    public void setupTest()
            throws IOException
        {
        m_file    = FileHelper.createTempDir();
        m_manager = new BerkeleyDBManager(m_file, null, null);
        m_store   = m_manager.open(AbstractPersistentStoreTest.TEST_STORE_ID, null);

        // populate the store with some dummy data
        m_store.ensureExtent(1L);
        m_store.store(1L, TEST_KEY_1, TEST_VALUE_1, null);
        m_store.store(1L, TEST_KEY_2, TEST_VALUE_2, null);
        m_store.store(1L, TEST_KEY_3, TEST_VALUE_3, null);
        }

    @After
    public void teardownTest()
        {
        m_manager.delete(AbstractPersistentStoreTest.TEST_STORE_ID, false);
        m_manager.release();
        try
            {
            FileHelper.deleteDir(m_file);
            }
        catch (IOException e)
            {
            // ignore
            }
        }

    // ----- test methods ---------------------------------------------------

    @Test
    public void testEnsurePersistenceException()
        {
        final PersistenceException e = new PersistenceException("error");

        PersistenceException ee = CachePersistenceHelper.ensurePersistenceException(e);
        assertEquals(e, ee);

        ee = CachePersistenceHelper.ensurePersistenceException(null);
        assertNull(ee.getMessage());
        assertNull(ee.getCause());

        final RuntimeException eCause = new RuntimeException("cause");
        ee = CachePersistenceHelper.ensurePersistenceException(eCause);
        assertEquals(eCause.toString(), ee.getMessage());
        assertEquals(eCause, ee.getCause());
        }

    @Test
    public void testEnsurePersistenceExceptionWithMessage()
        {
        final PersistenceException e = new PersistenceException("error");

        PersistenceException ee = CachePersistenceHelper.ensurePersistenceException(e, null);
        assertEquals(e, ee);

        ee = CachePersistenceHelper.ensurePersistenceException(null, null);
        assertNull(ee.getMessage());
        assertNull(ee.getCause());

        ee = CachePersistenceHelper.ensurePersistenceException(null, "test");
        assertEquals("test", ee.getMessage());
        assertNull(ee.getCause());

        final RuntimeException eCause = new RuntimeException("cause");
        ee = CachePersistenceHelper.ensurePersistenceException(eCause, null);
        assertEquals(eCause.toString(), ee.getMessage());
        assertEquals(eCause, ee.getCause());

        ee = CachePersistenceHelper.ensurePersistenceException(eCause, "test");
        assertEquals("test", ee.getMessage());
        assertEquals(eCause, ee.getCause());
        }

    @Test
    public void testSealAndValidate()
        {
        PartitionedService service = mock(PartitionedService.class);
        ServiceInfo        info    = mock(ServiceInfo.class);
        Cluster            cluster = mock(Cluster.class);
        LocalMember        member  = mock(LocalMember.class);

        when(service.getPartitionCount()).thenReturn(257);
        when(service.getInfo()).thenReturn(info);
        when(info.getServiceVersion(member)).thenReturn("12.1.3");
        when(service.getCluster()).thenReturn(cluster);
        when(cluster.getLocalMember()).thenReturn(member);

        try
            {
            CachePersistenceHelper.validateForActiveRecovery(m_store, service);
            fail("Expected validation error did not occur");
            }
        catch (PersistenceException e)
            {
            }

        CachePersistenceHelper.seal(m_store, service, /*oToken*/ null);
        CachePersistenceHelper.validateForActiveRecovery(m_store, service);
        // this method returning without throwing an exception is itself an assertion
        }

    @Test
    public void testPartitionCountMetadataAcceptsSafeScalarEncoding()
        {
        storeMeta(BINARY_PARTITION_COUNT, ExternalizableHelper.toBinary(Integer.valueOf(257)));

        assertEquals(257, CachePersistenceHelper.getPartitionCount(m_store));
        }

    @Test
    public void testPartitionCountMetadataRejectsObjectPayloadBeforeMaterialization()
        {
        MaterializationSentinel.reset();
        storeMeta(BINARY_PARTITION_COUNT, ExternalizableHelper.toBinary(new MaterializationSentinel()));

        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.getPartitionCount(m_store));
        assertFalse(MaterializationSentinel.wasMaterialized());
        }

    @Test
    public void testPersistenceVersionMetadataAcceptsSafeLegacyEncodings()
        {
        storeMeta(BINARY_PERSISTENCE_VERSION,
                ExternalizableHelper.toBinary(String.valueOf(CachePersistenceHelper.PERSISTENCE_VERSION)));
        assertEquals(CachePersistenceHelper.PERSISTENCE_VERSION, CachePersistenceHelper.getPersistenceVersion(m_store));

        storeMeta(BINARY_PERSISTENCE_VERSION,
                ExternalizableHelper.toBinary(Integer.valueOf(CachePersistenceHelper.PERSISTENCE_VERSION)));
        assertEquals(CachePersistenceHelper.PERSISTENCE_VERSION, CachePersistenceHelper.getPersistenceVersion(m_store));
        }

    @Test
    public void testPersistenceVersionMetadataRejectsObjectPayloadBeforeMaterialization()
        {
        MaterializationSentinel.reset();
        storeMeta(BINARY_PERSISTENCE_VERSION, ExternalizableHelper.toBinary(new MaterializationSentinel()));

        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.getPersistenceVersion(m_store));
        assertFalse(MaterializationSentinel.wasMaterialized());
        }

    @Test
    public void testPersistenceVersionMetadataRejectsMalformedScalar()
        {
        storeMeta(BINARY_PERSISTENCE_VERSION, ExternalizableHelper.toBinary("not-a-version"));

        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.getPersistenceVersion(m_store));
        }

    @Test
    public void testQuorumMetadataAcceptsProductMemberShape()
            throws IOException
        {
        PartitionedService service = mockPartitionedService();
        Member             member  = createProductMember(1);

        when(service.getPartitionCount()).thenReturn(2);
        when(service.getOwnershipEnabledMembers()).thenReturn(Set.of(member));
        when(service.getPartitionOwner(0)).thenReturn(member);
        when(service.getPartitionOwner(1)).thenReturn(null);
        when(service.getOwnershipVersion(0)).thenReturn(7);
        when(service.getOwnershipVersion(1)).thenReturn(11);

        CachePersistenceHelper.writeQuorum(m_store, service);
        QuorumInfo info = CachePersistenceHelper.readQuorum(m_store);

        assertEquals(1, info.getMembers().size());
        assertArrayEquals(new int[] {1, 0}, info.getOwners());
        assertArrayEquals(new int[] {7, 11}, info.getVersions());
        }

    @Test
    public void testQuorumMetadataRejectsTopLevelObjectPayloadBeforeMaterialization()
        {
        ExternalizableLiteSentinel.reset();
        storeMeta(BINARY_QUORUM, ExternalizableHelper.toBinary(new ExternalizableLiteSentinel()));

        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.readQuorum(m_store));
        assertFalse(ExternalizableLiteSentinel.wasMaterialized());
        }

    @Test
    public void testQuorumMetadataRejectsNestedObjectPayloadBeforeMaterialization()
            throws IOException
        {
        ExternalizableLiteSentinel.reset();
        storeMeta(BINARY_QUORUM, createQuorumWithSentinelMember());

        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.readQuorum(m_store));
        assertFalse(ExternalizableLiteSentinel.wasMaterialized());
        }

    @Test
    public void testGetPersistenceToolsUsesSafeMetadataReaders()
        {
        PartitionedService service = mockPartitionedService();
        CachePersistenceHelper.seal(m_store, service, null);

        OfflinePersistenceInfo info = ((AbstractPersistenceTools) m_manager.getPersistenceTools()).getPersistenceInfo();

        assertEquals(257, info.getPartitionCount());
        assertEquals(CachePersistenceHelper.PERSISTENCE_VERSION, info.getPersistenceVersion());
        }

    @Test
    public void testSnapshotNameAndStoreIdValidationRejectUnsafeNames()
        {
        assertEquals("safe-snapshot", CachePersistenceHelper.validateSnapshotName("safe-snapshot"));
        assertThrows(IllegalArgumentException.class, () -> CachePersistenceHelper.validateSnapshotName("../snapshot"));
        assertThrows(IllegalArgumentException.class,
                () -> ((AbstractPersistenceManager) m_manager).validatePersistentStoreId("../store"));
        }

    @Test
    public void testSnapshotStatusHelpersRejectUnsafeNamesBeforeEscapingRoot()
            throws IOException
        {
        File fileSnapshot = FileHelper.ensureDir(new File(m_file, "snapshots"));
        File fileEscaped  = FileHelper.ensureDir(new File(fileSnapshot, "../escaped"));
        File fileRecovery = new File(fileEscaped, CachePersistenceHelper.RECOVERY_META_FILENAME);

        Properties props = new Properties();
        props.setProperty(CachePersistenceHelper.RECOVERY_META_STATUS_PROPERTY, "escaped");
        try (FileWriter writer = new FileWriter(fileRecovery))
            {
            props.store(writer, null);
            }

        BerkeleyDBEnvironment env = new BerkeleyDBEnvironment(
                new File(m_file, "active"), fileSnapshot, new File(m_file, "trash"));

        assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getSnapshotStatus(env, "../escaped"));
        assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getSnapshotRecoveryStatus(env, "../escaped"));
        assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getSnapshotStatus(env, "bad/name"));
        assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getSnapshotRecoveryStatus(env, ""));
        assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getSnapshotRecoveryStatus(env, null));
        }

    @Test
    public void testRecordRecoveryStatusReportsFailedWrite()
            throws IOException
        {
        File fileActive   = FileHelper.createTempDir();
        File fileTrash    = FileHelper.createTempDir();
        File fileSnapshot = FileHelper.ensureDir(new File(m_file, "snapshots"));
        assertTrue(new File(fileSnapshot, "snap").createNewFile());
        try
            {
            BerkeleyDBEnvironment env = new BerkeleyDBEnvironment(fileActive, fileSnapshot, fileTrash);
            try
                {
                CachePersistenceHelper.recordRecoveryStatus(env, "snap", true, null);
                fail("expected the failed recovery status write to be reported");
                }
            catch (PersistenceException e)
                {
                assertTrue(e.getCause() instanceof IOException);
                }
            }
        finally
            {
            deleteDir(fileActive);
            deleteDir(fileTrash);

            }
        }

    @Test
    public void testRecordRecoveryStatusKeepsPreviousStatusWhenStoreFails()
            throws Exception
        {
        File fileActive   = FileHelper.createTempDir();
        File fileTrash    = FileHelper.createTempDir();
        File fileSnapshot = FileHelper.ensureDir(new File(m_file, "snapshots"));
        File dirSnap      = FileHelper.ensureDir(new File(fileSnapshot, "snap"));
        try
            {
            BerkeleyDBEnvironment env = new BerkeleyDBEnvironment(fileActive, fileSnapshot, fileTrash);
            CachePersistenceHelper.recordRecoveryStatus(env, "snap", true, null);
            assertEquals(CachePersistenceHelper.RECOVERY_STATUS_SUCCESS,
                    CachePersistenceHelper.getSnapshotRecoveryStatus(env, "snap"));

            Properties propFail = new Properties()
                {
                @Override
                public void store(OutputStream out, String sComments)
                        throws IOException
                    {
                    out.write(1);
                    throw new IOException("disk full");
                    }

                private static final long serialVersionUID = 1L;
                };

            try
                {
                CachePersistenceHelper.writeRecoveryProperties(dirSnap, propFail);
                fail("expected IOException");
                }
            catch (IOException e)
                {
                assertTrue(e.getMessage().contains("disk full"));
                }

            assertEquals(CachePersistenceHelper.RECOVERY_STATUS_SUCCESS,
                    CachePersistenceHelper.getSnapshotRecoveryStatus(env, "snap"));
            assertArrayEquals(new String[] {CachePersistenceHelper.RECOVERY_META_FILENAME}, dirSnap.list());

            CachePersistenceHelper.recordRecoveryStatus(env, "snap", false, "partition échouée");
            assertEquals(CachePersistenceHelper.RECOVERY_STATUS_FAILURE + ": partition échouée",
                    CachePersistenceHelper.getSnapshotRecoveryStatus(env, "snap"));
            }
        finally
            {
            deleteDir(fileActive);
            deleteDir(fileTrash);
            }
        }

    @Test
    public void testRecordRecoveryStatusIgnoresNonBerkeleyEnvironment()
        {
        CachePersistenceHelper.recordRecoveryStatus(mock(PersistenceEnvironment.class), "snap", true, null);
        }

    @Test
    public void testRecoveryStatusPreservesExistingFileWhenAtomicMoveIsUnsupported() throws Exception
        {
        File dir = FileHelper.ensureDir(new File(m_file, "snapshot"));
        Properties before = new Properties();
        before.setProperty("status", "previous");
        CachePersistenceHelper.writeRecoveryProperties(dir, before);
        File target = new File(dir, CachePersistenceHelper.RECOVERY_META_FILENAME);
        byte[] original = Files.readAllBytes(target.toPath());

        try (var files = mockStatic(Files.class, CALLS_REAL_METHODS))
            {
            files.when(() -> Files.move(any(Path.class), eq(target.toPath()),
                    eq(StandardCopyOption.ATOMIC_MOVE), eq(StandardCopyOption.REPLACE_EXISTING)))
                    .thenThrow(new AtomicMoveNotSupportedException("source", "target", "unsupported"));
            assertThrows(AtomicMoveNotSupportedException.class,
                    () -> CachePersistenceHelper.writeRecoveryProperties(dir, new Properties()));
            }
        assertArrayEquals(original, Files.readAllBytes(target.toPath()));
        assertArrayEquals(new String[] {CachePersistenceHelper.RECOVERY_META_FILENAME}, dir.list());
        }

    @Test
    public void testStoreAndGetCacheNames()
        {
        PartitionedService service = mock(PartitionedService.class);
        ServiceInfo        info    = mock(ServiceInfo.class);
        Cluster            cluster = mock(Cluster.class);
        LocalMember        member  = mock(LocalMember.class);

        when(service.getPartitionCount()).thenReturn(257);
        when(service.getInfo()).thenReturn(info);
        when(info.getServiceVersion(member)).thenReturn("12.1.3");
        when(service.getCluster()).thenReturn(cluster);
        when(cluster.getLocalMember()).thenReturn(member);

        CachePersistenceHelper.seal(m_store, service, /*oToken*/ null);
        assertTrue(CachePersistenceHelper.getCacheNamesForActiveRecovery(m_store).isEmpty());

        LongArray la = new SparseArray();
        la.set(1L, "Test");

        CachePersistenceHelper.storeCacheNames(m_store, la);
        assertEquals(la, CachePersistenceHelper.getCacheNamesForActiveRecovery(m_store));
        }

    @Test
    public void testActiveRecoveryValidateRejectsOpenEmptyStore()
        {
        PartitionedService service = mockPartitionedService();
        String sStoreId = "active-empty-validate-store";
        PersistentStore<ReadBuffer> store = m_manager.open(sStoreId, null);
        try
            {
            assertValidateRejectsMissingMetadata(store, service);
            }
        finally
            {
            closeAndDeleteStore(sStoreId);
            }
        }

    @Test
    public void testActiveRecoveryGetCacheNamesRejectsOpenEmptyStore()
        {
        String sStoreId = "active-empty-caches-store";
        PersistentStore<ReadBuffer> store = m_manager.open(sStoreId, null);
        try
            {
            assertGetCacheNamesRejectsMissingMetadata(store);
            }
        finally
            {
            closeAndDeleteStore(sStoreId);
            }
        }

    @Test
    public void testActiveRecoveryUnsealRejectsOpenEmptyStore()
        {
        String sStoreId = "active-empty-unseal-store";
        PersistentStore<ReadBuffer> store = m_manager.open(sStoreId, null);
        try
            {
            assertUnsealRejectsMissingMetadata(store);
            }
        finally
            {
            closeAndDeleteStore(sStoreId);
            }
        }

    @Test
    public void testSnapshotRecoveryAcceptsOpenEmptyStoreWithSparseMarker()
        {
        PartitionedService service = mockPartitionedService();
        String sStoreId = "snapshot-empty-sparse-store";
        PersistentStore<ReadBuffer> store = m_manager.open(sStoreId, null);
        try
            {
            assertArrayEquals(new long[0], store.extents());

            CachePersistenceHelper.validateForSnapshotRecovery(store, service, true);
            assertTrue(CachePersistenceHelper.getCacheNamesForSnapshotRecovery(store, true).isEmpty());
            CachePersistenceHelper.unsealForSnapshotRecovery(store, true);
            }
        finally
            {
            closeAndDeleteStore(sStoreId);
            }
        }

    @Test
    public void testSnapshotRecoveryRejectsOpenEmptyStoreWithoutSparseMarker()
        {
        PartitionedService service = mockPartitionedService();
        String sStoreId = "snapshot-empty-non-sparse-store";
        PersistentStore<ReadBuffer> store = m_manager.open(sStoreId, null);
        try
            {
            assertArrayEquals(new long[0], store.extents());
            assertValidateForSnapshotRecoveryRejectsMissingMetadata(store, service, false);
            assertGetCacheNamesForSnapshotRecoveryRejectsMissingMetadata(store, false);
            assertUnsealForSnapshotRecoveryRejectsMissingMetadata(store, false);
            }
        finally
            {
            closeAndDeleteStore(sStoreId);
            }
        }

    @Test
    public void testMoveExtentsSkipsMissingMetaExtents()
        {
        PersistentStore store = mock(PersistentStore.class);

        when(store.containsExtent(17L)).thenReturn(true);
        when(store.containsExtent(-17L)).thenReturn(true);

        CachePersistenceHelper.moveExtents(store, 17L, 23L);

        verify(store).moveExtents(new long[] {17L, -17L}, new long[] {23L, -23L});
        verify(store, times(CachePersistenceHelper.RESERVED_META_EXTENTS + 1)).containsExtent(anyLong());
        verifyNoMoreInteractions(store);
        }

    @Test
    public void testPersistenceVisitor()
        {
        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        }

    protected void testPersistenceVisitor(TestVisitor visitor)
        {
        m_store.iterate(CachePersistenceHelper.instantiatePersistenceVisitor(visitor));
        assertEquals(3, visitor.f_mapEntries.size());
        assertEquals(new SimpleMapEntry(TEST_KEY_1, TEST_VALUE_1),
                visitor.f_mapEntries.get(TEST_KEY_1));
        assertEquals(new SimpleMapEntry(TEST_KEY_2, TEST_VALUE_2),
                visitor.f_mapEntries.get(TEST_KEY_2));
        assertEquals(new SimpleMapEntry(TEST_KEY_3, TEST_VALUE_3),
                visitor.f_mapEntries.get(TEST_KEY_3));
        }

    protected PartitionedService mockPartitionedService()
        {
        PartitionedService service = mock(PartitionedService.class);
        ServiceInfo        info    = mock(ServiceInfo.class);
        Cluster            cluster = mock(Cluster.class);
        LocalMember        member  = mock(LocalMember.class);

        when(service.getPartitionCount()).thenReturn(257);
        when(service.getInfo()).thenReturn(info);
        when(info.getServiceVersion(member)).thenReturn("12.1.3");
        when(service.getCluster()).thenReturn(cluster);
        when(cluster.getLocalMember()).thenReturn(member);

        return service;
        }

    protected void assertValidateRejectsMissingMetadata(PersistentStore<ReadBuffer> store, PartitionedService service)
        {
        PersistenceException exception = assertThrows(PersistenceException.class,
                () -> CachePersistenceHelper.validateForActiveRecovery(store, service));

        assertTrue(exception.getMessage().contains("missing internal extent"));
        }

    protected void assertGetCacheNamesRejectsMissingMetadata(PersistentStore<ReadBuffer> store)
        {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getCacheNamesForActiveRecovery(store));

        assertTrue(exception.getMessage().contains("unknown extent identifier"));
        }

    protected void assertUnsealRejectsMissingMetadata(PersistentStore<ReadBuffer> store)
        {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.unsealForActiveRecovery(store));

        assertTrue(exception.getMessage().contains("unknown extent identifier"));
        }

    protected void assertValidateForSnapshotRecoveryRejectsMissingMetadata(PersistentStore<ReadBuffer> store,
            PartitionedService service, boolean fSparseSnapshot)
        {
        PersistenceException exception = assertThrows(PersistenceException.class,
                () -> CachePersistenceHelper.validateForSnapshotRecovery(store, service, fSparseSnapshot));

        assertTrue(exception.getMessage().contains("missing internal extent"));
        }

    protected void assertGetCacheNamesForSnapshotRecoveryRejectsMissingMetadata(PersistentStore<ReadBuffer> store,
            boolean fSparseSnapshot)
        {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.getCacheNamesForSnapshotRecovery(store, fSparseSnapshot));

        assertTrue(exception.getMessage().contains("unknown extent identifier"));
        }

    protected void assertUnsealForSnapshotRecoveryRejectsMissingMetadata(PersistentStore<ReadBuffer> store,
            boolean fSparseSnapshot)
        {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CachePersistenceHelper.unsealForSnapshotRecovery(store, fSparseSnapshot));

        assertTrue(exception.getMessage().contains("unknown extent identifier"));
        }

    protected void closeAndDeleteStore(String sStoreId)
        {
        m_manager.close(sStoreId);
        m_manager.delete(sStoreId, false);
        }

    protected void storeMeta(Binary binKey, Binary binValue)
        {
        m_store.ensureExtent(CachePersistenceHelper.META_EXTENT);
        m_store.store(CachePersistenceHelper.META_EXTENT, binKey, binValue, null);
        }

    protected Member createProductMember(int nId)
            throws IOException
        {
        MemberIdentity identity = mock(MemberIdentity.class);
        when(identity.getClusterName()).thenReturn("test-cluster");
        when(identity.getSiteName()).thenReturn("test-site");
        when(identity.getRackName()).thenReturn("test-rack");
        when(identity.getMachineName()).thenReturn("test-machine");
        when(identity.getProcessName()).thenReturn("test-process");
        when(identity.getMemberName()).thenReturn("test-member-" + nId);
        when(identity.getRoleName()).thenReturn("storage");
        when(identity.getPriority()).thenReturn(5);

        com.tangosol.coherence.component.net.Member member =
                new com.tangosol.coherence.component.net.Member();
        member.configure(identity, java.net.InetAddress.getLoopbackAddress(), 7574 + nId);
        member.setId(nId);
        return member;
        }

    protected Binary createQuorumWithSentinelMember()
            throws IOException
        {
        ByteArrayWriteBuffer buf = new ByteArrayWriteBuffer(256);
        BufferOutput         out = buf.getBufferOutput();

        out.writeByte(ExternalizableHelper.FMT_OBJ_EXT);
        ExternalizableHelper.writeUTF(out, QuorumInfo.class.getName());
        ExternalizableHelper.writeInt(out, 1);
        ExternalizableHelper.writeInt(out, 1);
        ExternalizableHelper.writeObject(out, new ExternalizableLiteSentinel());
        ExternalizableHelper.writeInt(out, 0);
        ExternalizableHelper.writeInt(out, 0);

        return buf.toBinary();
        }

    @Test
    public void testListenerLifecycle()
        {
        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapListeners.isEmpty());

        CachePersistenceHelper.registerListener(m_store, 1L, TEST_KEY_2, 2L, true, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(1, visitor.f_mapListeners.size());
        assertArrayEquals(new Object[] { Long.valueOf(2L), Boolean.TRUE },
                visitor.f_mapListeners.get(TEST_KEY_2));

        CachePersistenceHelper.unregisterListener(m_store, 1L, TEST_KEY_2, 2L, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapListeners.size());

        CachePersistenceHelper.registerListener(m_store, 1L, TEST_KEY_2, 2L, true, null);
        CachePersistenceHelper.unregisterListeners(m_store, 1L);
        Base.sleep(2000L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapListeners.size());

        CachePersistenceHelper.registerListener(m_store, 1L, TEST_KEY_2, 2L, false, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(1, visitor.f_mapListeners.size());
        assertArrayEquals(new Object[] { Long.valueOf(2L), Boolean.FALSE },
                visitor.f_mapListeners.get(TEST_KEY_2));

        CachePersistenceHelper.unregisterListener(m_store, 1L, TEST_KEY_2, 2L, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapListeners.size());

        CachePersistenceHelper.registerListener(m_store, 1L, TEST_KEY_2, 2L, false, null);
        CachePersistenceHelper.unregisterListeners(m_store, 1L);
        Base.sleep(2000L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapListeners.size());
        }

    @Test
    public void testLockLifecycle()
        {
        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapLocks.isEmpty());

        CachePersistenceHelper.registerLock(m_store, 1L, TEST_KEY_2, 2L, 3L, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(1, visitor.f_mapLocks.size());
        assertArrayEquals(new Object[] { Long.valueOf(2L), Long.valueOf(3L) },
                visitor.f_mapLocks.get(TEST_KEY_2));

        CachePersistenceHelper.unregisterLock(m_store, 1L, TEST_KEY_2, 2L, 3L, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapLocks.size());

        CachePersistenceHelper.registerLock(m_store, 1L, TEST_KEY_2, 2L, 3L, null);
        CachePersistenceHelper.unregisterLocks(m_store, 1L);
        Base.sleep(2000L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapLocks.size());
        }

    @Test
    public void testIndexLifecycle()
        {
        Binary binExtractor  = ExternalizableHelper.toBinary(new ReflectionExtractor("toString"));
        Binary binComparator = ExternalizableHelper.toBinary(SafeComparator.INSTANCE);

        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapIndices.isEmpty());

        CachePersistenceHelper.registerIndex(m_store, 1L, binExtractor, binComparator, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(1, visitor.f_mapIndices.size());
        assertEquals(binComparator, visitor.f_mapIndices.get(binExtractor));

        CachePersistenceHelper.unregisterIndex(m_store, 1L, binExtractor, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapIndices.size());

        CachePersistenceHelper.registerIndex(m_store, 1L, binExtractor, binComparator, null);
        CachePersistenceHelper.unregisterIndices(m_store, 1L);
        Base.sleep(2000L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapIndices.size());
        }

    @Test
    public void testTriggerLifecycle()
        {
        MapTrigger trigger = new FilterTrigger(AlwaysFilter.INSTANCE);
        Binary     binTrigger  = ExternalizableHelper.toBinary(trigger);

        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapTriggers.isEmpty());

        CachePersistenceHelper.registerTrigger(m_store, 1L, binTrigger, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(1, visitor.f_mapTriggers.size());
        assertEquals(binTrigger, visitor.f_mapTriggers.get(binTrigger));

        CachePersistenceHelper.unregisterTrigger(m_store, 1L, binTrigger, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapTriggers.size());

        CachePersistenceHelper.registerTrigger(m_store, 1L, binTrigger, null);
        CachePersistenceHelper.unregisterTriggers(m_store, 1L);
        Base.sleep(2000L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(0, visitor.f_mapTriggers.size());
        }

    @Test
    public void testContinuousAggregationLifecycle()
        {
        Binary binDefinition = new Binary(new byte[] {1, 2, 3});
        Binary binState      = new Binary(new byte[] {4, 5, 6});

        TestVisitor visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapContinuousAggregations.isEmpty());
        assertTrue(visitor.f_mapContinuousAggregationStates.isEmpty());

        CachePersistenceHelper.registerContinuousAggregation(
                m_store, 1L, 1, binDefinition, null);
        CachePersistenceHelper.registerContinuousAggregationState(
                m_store, 1L, 1, 7, 11L, 13L,
                binDefinition, binState, null);

        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertEquals(Integer.valueOf(1),
                visitor.f_mapContinuousAggregations.get(binDefinition));
        Object[] aoState = visitor.f_mapContinuousAggregationStates.get(binDefinition);
        assertArrayEquals(new Object[] {Integer.valueOf(1), Integer.valueOf(7),
                Long.valueOf(11L), Long.valueOf(13L), binState}, aoState);

        CachePersistenceHelper.unregisterContinuousAggregation(
                m_store, 1L, 1, binDefinition, null);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapContinuousAggregations.isEmpty());
        assertEquals(1, visitor.f_mapContinuousAggregationStates.size());

        CachePersistenceHelper.deleteContinuousAggregationStates(m_store, 1L);
        visitor = new TestVisitor();
        testPersistenceVisitor(visitor);
        assertTrue(visitor.f_mapContinuousAggregationStates.isEmpty());
        }

    @Test
    public void testMetadata()
        {
        File fileData  = null;
        File fileTrash = null;

        try
            {
            fileData  = FileHelper.createTempDir();
            fileTrash = FileHelper.createTempDir();

            AbstractPersistenceManager manager = new TestPersistenceManager(fileData, fileTrash, "name");
            Properties            propMetadata = manager.getMetadata();
            manager.writeMetadata(fileData);

            assertTrue(CachePersistenceHelper.isMetadataComplete(propMetadata));
            assertTrue(CachePersistenceHelper.isMetadataCompatible(propMetadata,  0, "MY-FORMAT", 0));
            assertFalse(CachePersistenceHelper.isMetadataCompatible(propMetadata, 0, "MY_FORMAT2", 0));
            assertFalse(CachePersistenceHelper.isMetadataCompatible(propMetadata, 0, "MY-FORMAT", 1));
            assertTrue(CachePersistenceHelper.isMetadataCompatible(propMetadata, 1, "MY-FORMAT", 0));

            propMetadata.setProperty(CachePersistenceHelper.META_STORAGE_FORMAT, "");
            assertFalse(CachePersistenceHelper.isMetadataComplete(propMetadata));
            }
        catch (Exception e)
            {
            fail(e.getMessage());
            }
        finally
            {
            deleteDir(fileData);
            deleteDir(fileTrash);
            }
        }

    @Test
    public void testWriteMetadataLeavesExistingFileWhenStoreFails()
            throws Exception
        {
        File fileDir = FileHelper.createTempDir();
        try
            {
            Properties propGood = new Properties();
            propGood.setProperty(CachePersistenceHelper.META_IMPL_VERSION, "1");
            propGood.setProperty(CachePersistenceHelper.META_STORAGE_FORMAT, "JOURNAL");
            propGood.setProperty(CachePersistenceHelper.META_STORAGE_VERSION, "1");
            CachePersistenceHelper.writeMetadata(fileDir, propGood);

            Properties propFail = new Properties(propGood)
                {
                @Override
                public void store(OutputStream out, String sComments)
                        throws IOException
                    {
                    out.write(1);
                    throw new IOException("disk full");
                    }

                private static final long serialVersionUID = 1L;
                };

            try
                {
                CachePersistenceHelper.writeMetadata(fileDir, propFail);
                fail("expected IOException");
                }
            catch (IOException e)
                {
                assertTrue(e.getMessage().contains("disk full"));
                }

            Properties propRead = CachePersistenceHelper.readMetadata(fileDir);
            assertEquals(propGood, propRead);
            assertArrayEquals(new String[] {CachePersistenceHelper.META_FILENAME}, fileDir.list());
            }
        finally
            {
            deleteDir(fileDir);
            }
        }

    protected void deleteDir(File fileDir)
        {
        try
            {
           FileHelper.deleteDir(fileDir);
            }
        catch (IOException ioe)
            {
            // ignore
            }
        }

    // ----- inner class: MaterializationSentinel --------------------------

    public static class MaterializationSentinel
            implements Serializable
        {
        private void readObject(ObjectInputStream in)
                throws IOException, ClassNotFoundException
            {
            f_materialized.set(true);
            in.defaultReadObject();
            }

        static void reset()
            {
            f_materialized.set(false);
            }

        static boolean wasMaterialized()
            {
            return f_materialized.get();
            }

        private static final AtomicBoolean f_materialized = new AtomicBoolean();
        }

    // ----- inner class: ExternalizableLiteSentinel ------------------------

    public static class ExternalizableLiteSentinel
            implements ExternalizableLite
        {
        @Override
        public void readExternal(DataInput in)
            {
            f_materialized.set(true);
            }

        @Override
        public void writeExternal(DataOutput out)
            {
            }

        static void reset()
            {
            f_materialized.set(false);
            }

        static boolean wasMaterialized()
            {
            return f_materialized.get();
            }

        private static final AtomicBoolean f_materialized = new AtomicBoolean();
        }

    // ----- inner class: TestPersistenceManager ----------------------------

    public static class TestPersistenceManager extends AbstractPersistenceManager
        {

        public TestPersistenceManager(File fileData, File fileTrash, String sName)
                 throws IOException
            {
            super(fileData, fileTrash, sName);
            }

        @Override
        protected int getImplVersion()
            {
            return 0;
            }

        @Override
        protected String getStorageFormat()
            {
            return "MY-FORMAT";
            }

        @Override
        protected int getStorageVersion()
            {
            return 0;
            }

        @Override
        protected AbstractPersistentStore instantiatePersistentStore(String sId)
            {
            return null;
            }

        @Override
        protected PersistenceTools instantiatePersistenceTools(OfflinePersistenceInfo offlinePersistenceInfo)
            {
            return null;
            }

        public PersistentStore open(String sId, PersistentStore storeFrom)
            {
            return null;
            }

        public PersistentStore open(String sId, PersistentStore storeFrom, Collector collector)
            {
            return null;
            }

        @Override
        public PersistenceTools getPersistenceTools()
            {
            return null;
            }
        }

    // ----- inner class: TestVisitor ---------------------------------------

    public static class TestVisitor
            implements CachePersistenceHelper.Visitor
        {
        @Override
        public boolean visitCacheEntry(long lOldCacheId, Binary binKey, Binary binValue)
            {
            assertEquals(1L, lOldCacheId);
            f_mapEntries.put(binKey, new SimpleMapEntry(binKey, binValue));
            return true;
            }

        @Override
        public boolean visitListener(long lOldCacheId, Binary binKey, long lListenerId, boolean fLite)
            {
            assertEquals(1L, lOldCacheId);
            f_mapListeners.put(binKey,
                    new Object[] { Long.valueOf(lListenerId), Boolean.valueOf(fLite) });
            return true;
            }

        @Override
        public boolean visitLock(long lOldCacheId, Binary binKey, long lHolderId, long lHolderThreadId)
            {
            assertEquals(1L, lOldCacheId);
            f_mapLocks.put(binKey,
                    new Object[] { Long.valueOf(lHolderId), Long.valueOf(lHolderThreadId) });
            return true;
            }

        @Override
        public boolean visitIndex(long lOldCacheId, Binary binExtractor, Binary binComparator)
            {
            assertEquals(1L, lOldCacheId);
            f_mapIndices.put(binExtractor, binComparator);
            return true;
            }

        @Override
        public boolean visitTrigger(long lOldCacheId, Binary binTrigger)
            {
            assertEquals(1L, lOldCacheId);
            f_mapTriggers.put(binTrigger, binTrigger);
            return true;
            }

        @Override
        public boolean visitContinuousAggregation(long lOldCacheId,
                int nFormat, Binary binDefinition)
            {
            assertEquals(1L, lOldCacheId);
            f_mapContinuousAggregations.put(binDefinition, Integer.valueOf(nFormat));
            return true;
            }

        @Override
        public boolean visitContinuousAggregationState(long lOldCacheId,
                int nFormat, int nPartition, long lOwnershipVersion,
                long lDataVersion, Binary binDefinition, Binary binState)
            {
            assertEquals(1L, lOldCacheId);
            f_mapContinuousAggregationStates.put(binDefinition,
                    new Object[] {Integer.valueOf(nFormat), Integer.valueOf(nPartition),
                            Long.valueOf(lOwnershipVersion), Long.valueOf(lDataVersion),
                            binState});
            return true;
            }

        protected final Map<Binary, Map.Entry<Binary, Binary>> f_mapEntries
                = new HashMap<Binary, Map.Entry<Binary, Binary>>();

        protected final Map<Binary, Object[]> f_mapListeners
                = new HashMap<Binary, Object[]>();

        protected final Map<Binary, Object[]> f_mapLocks
                = new HashMap<Binary, Object[]>();

        protected final Map<Binary, Binary> f_mapIndices
                = new HashMap<Binary, Binary>();

        protected final Map<Binary, Binary> f_mapTriggers
                = new HashMap<Binary, Binary>();

        protected final Map<Binary, Integer> f_mapContinuousAggregations
                = new HashMap<Binary, Integer>();

        protected final Map<Binary, Object[]> f_mapContinuousAggregationStates
                = new HashMap<Binary, Object[]>();
        }

    // ----- constants ------------------------------------------------------

    public static final Binary TEST_KEY_1 = ExternalizableHelper.toBinary("test key 1");
    public static final Binary TEST_KEY_2 = ExternalizableHelper.toBinary("test key 2");
    public static final Binary TEST_KEY_3 = ExternalizableHelper.toBinary("test key 3");

    public static final Binary TEST_VALUE_1 = ExternalizableHelper.toBinary("test value 1");
    public static final Binary TEST_VALUE_2 = ExternalizableHelper.toBinary("test value 2");
    public static final Binary TEST_VALUE_3 = ExternalizableHelper.toBinary("test value 3");

    protected static final Binary BINARY_QUORUM =
            new Binary(new byte[] { 0x51, 0x55, 0x4F, 0x52, 0x55, 0x4D }); // QUORUM

    protected static final Binary BINARY_PARTITION_COUNT =
            new Binary(new byte[] { 0x50, 0x41, 0x52, 0x54, 0x49, 0x54, 0x49,
                                    0x4F, 0x4E, 0x5F, 0x43, 0x4F, 0x55, 0x4E, 0x54 }); // PARTITION_COUNT

    protected static final Binary BINARY_PERSISTENCE_VERSION =
            new Binary(new byte[] { 0x53, 0x45, 0x52, 0x56, 0x49, 0x43, 0x45,
                                    0x5F, 0x56, 0x45, 0x52, 0x53, 0x49, 0x4F, 0x4E}); // SERVICE_VERSION

    // ----- data members ---------------------------------------------------

    protected File m_file;
    protected PersistenceManager<ReadBuffer> m_manager;
    protected PersistentStore<ReadBuffer> m_store;
    }
