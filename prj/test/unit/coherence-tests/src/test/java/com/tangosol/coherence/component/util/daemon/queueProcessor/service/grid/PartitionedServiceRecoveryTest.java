/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.persistence.FatalAccessException;
import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;
import com.oracle.coherence.persistence.PersistentStoreInfo;

import com.tangosol.coherence.Component;
import com.tangosol.coherence.component.net.Member;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.JournalEntry;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.net.internal.PartitionRecoverInfo;
import com.tangosol.net.partition.PartitionSet;

import com.tangosol.persistence.SafePersistenceWrappers.SafePersistenceManager;
import com.tangosol.persistence.journal.JournalPersistenceManager;

import com.tangosol.persistence.PersistenceManagerMBean;
import com.tangosol.persistence.bdb.BerkeleyDBEnvironment;

import com.tangosol.util.Binary;
import com.tangosol.io.journal2.JournalRecoveryGuard;
import com.tangosol.persistence.GUIDHelper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.ArgumentCaptor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PartitionedServiceRecoveryTest
    {
    @Rule
    public final TemporaryFolder m_folder = new TemporaryFolder();

    @Before
    public void setup() throws IOException
        {
        m_dirTrash = m_folder.newFolder("trash");
        m_active = new JournalPersistenceManager(m_folder.newFolder("active"), m_dirTrash, "active");
        m_backup = new JournalPersistenceManager(m_folder.newFolder("backup"), m_dirTrash, "backup");

        m_control = spy(new PartitionedService.PersistenceControl()
            {
            @Override
            public void onInit()
                {
                // The recovery handlers do not need a running service.
                }
            });
        m_control.setActiveManager(m_active);
        m_control.setBackupManager(m_backup);

        m_service = mock(PartitionedService.class);
        when(m_service.getPersistenceManager()).thenReturn(m_active);
        when(m_service.getPersistenceControl()).thenReturn(m_control);
        when(m_service.getPartitionCount()).thenReturn(PARTITION_COUNT);
        when(m_service.collectOwnedPartitions(true)).thenReturn(new PartitionSet(PARTITION_COUNT));
        when(m_service.instantiatePartitionSet(false)).thenAnswer(invocation -> new PartitionSet(PARTITION_COUNT));
        when(m_service.isSnapshotManager(m_active)).thenCallRealMethod();
        when(m_service.isSnapshotManager(m_backup)).thenCallRealMethod();
        Member member = mock(Member.class);
        when(member.getId()).thenReturn(1);
        when(m_service.getThisMember()).thenReturn(member);
        }

    @After
    public void teardown()
        {
        if (m_active != null)
            {
            m_active.release();
            }
        if (m_backup != null)
            {
            m_backup.release();
            }
        }

    @Test
    public void shouldRejectMalformedJournalBeforeMutableRecoveryOpen() throws Exception
        {
        PersistentStore<ReadBuffer> store = m_active.open(FAILED_STORE, null);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        CachePersistenceHelper.seal(store, m_service, null);
        m_active.close(FAILED_STORE);
        var extent = new File(m_active.getDataDirectory(), FAILED_STORE + "/extents/0000000000000001");
        var file = new File(extent, "journal-000001.coh").toPath();
        byte[] bytes = Files.readAllBytes(file);
        bytes[JournalEntry.computeValueOffset(KEY.length())] ^= 1;
        Files.write(file, bytes);
        when(m_service.isBackupPersistence()).thenReturn(true);
        doReturn(m_service).when(m_control).get_Parent();
        JournalPersistenceManager manager = spy(m_active);

        assertThrows(FatalAccessException.class,
                () -> m_control.openStoreForRead(manager, FAILED_STORE));
        verify(manager, never()).open(FAILED_STORE, null);
        assertArrayEquals(bytes, Files.readAllBytes(file));
        }

    @Test
    public void shouldRejectUnsealedJournalBeforeMutableRecoveryOpen() throws Exception
        {
        PersistentStore<ReadBuffer> store = m_active.open(FAILED_STORE, null);
        store.ensureExtent(0);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        m_active.close(FAILED_STORE);
        when(m_service.isBackupPersistence()).thenReturn(true);
        doReturn(m_service).when(m_control).get_Parent();
        JournalPersistenceManager manager = spy(m_active);

        assertThrows(FatalAccessException.class,
                () -> m_control.openStoreForRead(manager, FAILED_STORE));
        verify(manager, never()).open(FAILED_STORE, null);
        }

    @Test
    public void shouldReportFailedDiagnosticCopyAndExcludeStore() throws IOException
        {
        createStore(m_active, FAILED_STORE);
        m_active.open(FAILED_STORE, null);
        Files.delete(m_dirTrash.toPath());
        Files.createFile(m_dirTrash.toPath());
        SafePersistenceManager manager = new SafePersistenceManager(m_active);
        PersistenceException failure = new PersistenceException("store could not be recovered");
        doCallRealMethod().when(m_service).onStoreOpenFailed(manager, PARTITION, FAILED_STORE, failure);

        try (var trace = mockStatic(Component.class))
            {
            m_service.onStoreOpenFailed(manager, PARTITION, FAILED_STORE, failure);
            trace.verify(() -> Component._trace(contains("failed to copy persistent store to trash"), eq(3)));
            }

        verify(m_control).onTransientException(FAILED_STORE);
        assertFalse(m_control.isAllowed(FAILED_STORE));
        assertStoreRetained(m_active);
        }

    @Test
    public void shouldCompleteRecoveryWhenStatusCannotBeWritten() throws IOException
        {
        File snapshots = m_folder.newFolder("snapshots");
        assertTrue(new File(snapshots, "snap").createNewFile());
        BerkeleyDBEnvironment env = mock(BerkeleyDBEnvironment.class);
        when(env.getPersistenceSnapshotDirectory()).thenReturn(snapshots);
        PartitionedService.PersistenceControl.SnapshotController controller =
                mock(PartitionedService.PersistenceControl.SnapshotController.class);
        when(controller.getService()).thenReturn(m_service);
        when(controller.getState()).thenReturn(PartitionedService.PersistenceControl.SnapshotController.STATE_RECOVER_RECOVERING);
        doReturn(env).when(m_control).getPersistenceEnvironment();
        doCallRealMethod().when(controller).onRecoveryCompleted("snap", null, null);

        controller.onRecoveryCompleted("snap", null, null);

        verify(controller).checkResume();
        verify(controller).addNotification(PersistenceManagerMBean.RECOVER_END, "Recovery Completed", "");
        verify(controller).addNotification(PersistenceManagerMBean.RECOVER_SNAPSHOT_END,
                "Successfully recovered snapshot \"snap\"", "");
        verify(controller).reset();
        verify(controller).sendMemberRecovered();
        }

    @Test
    public void shouldOfferBackupWhenFatalOpenCannotMoveActiveStore() throws IOException
        {
        createStore(m_active, FAILED_STORE);
        createStore(m_backup, ALTERNATE_STORE);
        occupyTrash();

        FatalAccessException failure = new FatalAccessException("failed to validate active store");
        doCallRealMethod().when(m_service).onStoreOpenFailed(m_active, PARTITION, FAILED_STORE, failure);
        m_service.onStoreOpenFailed(m_active, PARTITION, FAILED_STORE, failure);

        assertStoreRetained(m_active);
        assertEquals(ALTERNATE_STORE, advertisedStore());
        }

    @Test
    public void shouldOfferAnotherBackupWhenFailedRecoveryCannotMoveBackupStore() throws IOException
        {
        createStore(m_backup, FAILED_STORE);
        createStore(m_backup, ALTERNATE_STORE);
        occupyTrash();

        doCallRealMethod().when(m_service).onRecoverFailed(m_backup, FAILED_STORE, true);
        m_service.onRecoverFailed(m_backup, FAILED_STORE, true);

        assertStoreRetained(m_backup);
        assertEquals(ALTERNATE_STORE, advertisedStore());
        }

    @Test
    public void shouldOpenViableBackupWithSameGuidAsRetainedActiveStore() throws IOException
        {
        createStore(m_active, FAILED_STORE);
        createStore(m_backup, FAILED_STORE);
        occupyTrash();

        doCallRealMethod().when(m_service).onRecoverFailed(m_active, FAILED_STORE, true);
        m_service.onRecoverFailed(m_active, FAILED_STORE, true);

        assertStoreRetained(m_active);
        assertEquals(FAILED_STORE, advertisedStore());

        PartitionedService.PartitionRecoverRequest request = mock(PartitionedService.PartitionRecoverRequest.class);
        PartitionRecoverInfo info = mock(PartitionRecoverInfo.class);
        when(info.getManager()).thenReturn(m_active);
        when(info.getRequest()).thenReturn(request);

        PartitionedService.PartitionRecoverRequest.RecoverJob job =
                mock(PartitionedService.PartitionRecoverRequest.RecoverJob.class);
        when(job.getListGUID()).thenReturn(List.of(FAILED_STORE));
        when(job.getRecoverInfo()).thenReturn(info);

        PersistentStore<ReadBuffer> backup = m_backup.open(FAILED_STORE, null);
        doReturn(backup).when(m_control).openStoreForRead(m_backup, FAILED_STORE);
        doReturn(mock(PersistentStore.class)).when(m_control).openStoreForRead(m_active, FAILED_STORE);
        doCallRealMethod().when(m_service).onPartitionRecoverJob(job);
        m_service.onPartitionRecoverJob(job);

        verify(m_control).openStoreForRead(m_backup, FAILED_STORE);
        verify(m_control, never()).openStoreForRead(m_active, FAILED_STORE);
        }

    @Test
    public void shouldOpenMatchingEventHistoryWhenOpeningRecoveryDataStore()
        {
        verifyRecoveryEventStore(true);
        }

    @Test
    public void shouldReportMissingEventHistoryWithoutFailingDataRecovery()
        {
        verifyRecoveryEventStore(false);
        }

    private void verifyRecoveryEventStore(boolean present)
        {
        var partition = mock(PartitionedService.PartitionControl.class);
        PersistentStore<ReadBuffer> from = mock(PersistentStore.class);
        PersistentStore<ReadBuffer> to = mock(PersistentStore.class);
        PersistentStore<ReadBuffer> events = present ? mock(PersistentStore.class) : null;
        when(from.getId()).thenReturn(FAILED_STORE);
        when(from.isOpen()).thenReturn(true);
        when(to.getId()).thenReturn(ALTERNATE_STORE);
        when(partition.ensureOpenPersistentStore(from, false)).thenReturn(to);
        when(m_service.getPartitionControl(PARTITION)).thenReturn(partition);
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_service.isPersistEvents()).thenReturn(true);
        doReturn(events).when(m_control).openEventsStore(ALTERNATE_STORE, FAILED_STORE);
        var failed = new PartitionSet(PARTITION_COUNT);
        var failedEvents = new PartitionSet(PARTITION_COUNT);
        var sources = java.util.Map.of(PARTITION, new Object[] {from, false});
        doCallRealMethod().when(m_service).openStores(m_active, sources, failed, failedEvents, false);

        try (var helper = mockStatic(com.tangosol.persistence.CachePersistenceHelper.class))
            {
            var result = m_service.openStores(m_active, sources, failed, failedEvents, false);
            assertEquals(to, result.get(PARTITION));
            assertTrue(failed.isEmpty());
            assertEquals(!present, failedEvents.contains(PARTITION));
            verify(partition).setPersistentEventsStore(events);
            if (present)
                {
                helper.verify(() -> com.tangosol.persistence.CachePersistenceHelper.validateForActiveRecovery(events, m_service));
                }
            }
        }

    @Test
    public void shouldOpenEventHistorySourceBeforeCopyingIt()
        {
        var control = mock(PartitionedService.PersistenceControl.class);
        com.oracle.coherence.persistence.PersistenceManager manager = mock(com.oracle.coherence.persistence.PersistenceManager.class);
        PersistentStore source = mock(PersistentStore.class);
        PersistentStore target = mock(PersistentStore.class);
        when(control.isPersistEvents()).thenReturn(true);
        when(control.getEventsManager()).thenReturn(manager);
        when(manager.contains(FAILED_STORE)).thenReturn(true);
        when(control.openStoreForRead(manager, FAILED_STORE, true)).thenReturn(source);
        when(manager.open(ALTERNATE_STORE, source)).thenReturn(target);
        doCallRealMethod().when(control).openEventsStore(ALTERNATE_STORE, FAILED_STORE);

        control.openEventsStore(ALTERNATE_STORE, FAILED_STORE);

        verify(control).openStoreForRead(manager, FAILED_STORE, true);
        verify(manager).open(ALTERNATE_STORE, source);
        }

    @Test
    public void shouldOfferNewerPopulatedBackupDespiteOlderLocalPrimary()
        {
        createStore(m_active, "3-2-1-1");
        createStore(m_backup, "3-3-1-2");
        assertEquals("3-3-1-2", advertisedStore(2));
        }

    @Test
    public void shouldKeepNewerPopulatedPrimaryOverBackup()
        {
        createStore(m_active, "3-4-1-1");
        createStore(m_backup, "3-3-1-2");
        assertEquals("3-4-1-1", advertisedStore(2));
        }

    @Test
    public void shouldKeepPopulatedPrimaryAtEqualBackupVersion()
        {
        createStore(m_active, FAILED_STORE);
        createStore(m_backup, ALTERNATE_STORE);
        assertEquals(FAILED_STORE, advertisedStore(2));
        }

    @Test
    public void shouldRefuseAmbiguityEvenWhenRecoveryIsForced()
        {
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_control.isForceRecovery()).thenReturn(true);
        var members = mock(com.tangosol.coherence.component.net.MemberSet.class);
        when(members.toIdArray()).thenReturn(new int[]{1, 2});
        when(m_service.getOwnershipMemberSet()).thenReturn(members);
        var resolver = new GUIDHelper.GUIDResolver(PARTITION_COUNT, true);
        resolver.registerJournalEvidence(1, List.of(new JournalRecoveryGuard.Candidate(FAILED_STORE, KEY)));
        resolver.registerJournalEvidence(2, List.of(new JournalRecoveryGuard.Candidate(ALTERNATE_STORE, VALUE)));
        var parts = new PartitionSet(PARTITION_COUNT);
        parts.add(PARTITION);
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, null);
        assertFalse(m_service.isRecoverPartitionsAllowed(parts, resolver, null));
        verify(m_service, never()).getActionPolicy();
        }

    @Test
    public void shouldRequireAllOwnersToAdvertiseStoredEvidence()
        {
        var members = mock(com.tangosol.coherence.component.net.MemberSet.class);
        when(members.toIdArray()).thenReturn(new int[]{1, 2});
        var config = mock(com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet.class);
        when(m_service.getServiceMemberSet()).thenReturn(config);
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_service.canCompareStoredEvidence(members)).thenCallRealMethod();
        var capability = new com.tangosol.util.ObservableHashMap();
        capability.put(PartitionedService.STORED_EVIDENCE, Boolean.TRUE);
        when(config.getMemberConfigMap(1)).thenReturn(capability);
        assertFalse(m_service.canCompareStoredEvidence(members));
        when(config.getMemberConfigMap(2)).thenReturn(capability);
        assertTrue(m_service.canCompareStoredEvidence(members));
        }

    @Test
    public void shouldRequireFreshLogicalRoundOnStoredDisagreementEvenWhenForced()
        {
        var owners = mock(com.tangosol.coherence.component.net.MemberSet.class);
        when(owners.toIdArray()).thenReturn(new int[]{1, 2});
        when(m_service.getOwnershipMemberSet()).thenReturn(owners);
        when(m_service.getServiceState()).thenReturn(PartitionedService.SERVICE_STARTED);
        Member senior = m_service.getThisMember();
        when(m_service.getOwnershipSenior()).thenReturn(senior);
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_control.isForceRecovery()).thenReturn(true);
        var resolver = new GUIDHelper.GUIDResolver(PARTITION_COUNT, true);
        resolver.registerJournalEvidence(1, List.of(new JournalRecoveryGuard.Candidate(FAILED_STORE, KEY)));
        resolver.registerJournalEvidence(2, List.of(new JournalRecoveryGuard.Candidate(ALTERNATE_STORE, VALUE)));
        var parts = new PartitionSet(PARTITION_COUNT);
        parts.add(PARTITION);
        var message = new PartitionedService.OwnershipRequest();
        message.setRecoveryPartitions(parts);
        message.setPersistentIdResolver(resolver);
        message.setLogicalComparisons(new PartitionSet(PARTITION_COUNT));
        doCallRealMethod().when(m_service).onOwnershipRequestCompleted(message, 0);
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, null);
        m_service.onOwnershipRequestCompleted(message, 0);
        verify(m_service).startOwnershipQuery(owners, null, parts);
        verify(m_service, never()).getDistributionStrategy();

        message.setLogicalComparisons(parts);
        m_service.onOwnershipRequestCompleted(message, 0);
        verify(m_service).startOwnershipQuery(owners, null, parts);
        verify(m_service).reportJournalRecoveryRefusal(contains("conflicting"));
        verify(m_service, never()).getDistributionStrategy();
        }

    @Test
    public void shouldRetainQuorumAndSealBackupBeforeDeletingDemotedPrimary()
        {
        PartitionedService.PartitionControl control = prepareRoleChange();
        PersistentStore<ReadBuffer> primary = control.getPersistentStore();
        PersistentStore<ReadBuffer> backup = control.getPersistentBackupStore();
        CachePersistenceHelper.writeQuorumRaw(primary, VALUE);
        doAnswer(invocation ->
            {
            assertEquals(VALUE, CachePersistenceHelper.readQuorumRaw(backup));
            assertTrue(CachePersistenceHelper.isSealed(backup));
            return null;
            }).when(control).deletePersistentStore();

        m_service.movePartition(0, 1);

        verify(control).deletePersistentStore();
        }

    @Test
    public void shouldRetainPrimaryIfDemotedBackupCannotBeSealed()
        {
        PartitionedService.PartitionControl control = prepareRoleChange();
        PersistentStore<ReadBuffer> backup = control.getPersistentBackupStore();
        CachePersistenceHelper.writeQuorumRaw(control.getPersistentStore(), VALUE);
        try (var helper = mockStatic(CachePersistenceHelper.class, CALLS_REAL_METHODS))
            {
            helper.when(() -> CachePersistenceHelper.seal(backup, m_service, null))
                    .thenThrow(new PersistenceException("interrupted backup seal"));
            assertThrows(PersistenceException.class, () -> m_service.movePartition(0, 1));
            }

        assertEquals(VALUE, CachePersistenceHelper.readQuorumRaw(backup));
        verify(control, never()).deletePersistentStore();
        }

    @Test
    public void shouldRetainPrimaryIfDemotedBackupCannotRetainQuorum()
        {
        PartitionedService.PartitionControl control = prepareRoleChange();
        PersistentStore<ReadBuffer> backup = control.getPersistentBackupStore();
        CachePersistenceHelper.writeQuorumRaw(control.getPersistentStore(), VALUE);
        try (var helper = mockStatic(CachePersistenceHelper.class, CALLS_REAL_METHODS))
            {
            helper.when(() -> CachePersistenceHelper.writeQuorumRaw(backup, VALUE))
                    .thenThrow(new PersistenceException("interrupted ownership write"));
            assertThrows(PersistenceException.class, () -> m_service.movePartition(0, 1));
            }

        verify(control, never()).deletePersistentStore();
        }

    @Test
    public void shouldRetainBackupQuorumOnPromotionBeforeDeletingBackup()
        {
        PartitionedService.PartitionControl control = prepareRoleChange();
        PersistentStore<ReadBuffer> primary = control.getPersistentStore();
        CachePersistenceHelper.writeQuorumRaw(control.getPersistentBackupStore(), VALUE);
        doAnswer(invocation ->
            {
            assertEquals(VALUE, CachePersistenceHelper.readQuorumRaw(primary));
            assertTrue(CachePersistenceHelper.isSealed(primary));
            return null;
            }).when(control).deleteBackupPersistentStore();

        m_service.movePartition(0, 0);

        verify(control).deleteBackupPersistentStore();
        }

    private PartitionedService.PartitionControl prepareRoleChange()
        {
        var control = mock(PartitionedService.PartitionControl.class);
        PersistentStore<ReadBuffer> primary = m_active.open("0-2-a-1", null);
        PersistentStore<ReadBuffer> backup = m_backup.open("0-2-a-1", null);
        when(control.getPersistentStore()).thenReturn(primary);
        when(control.getPersistentBackupStore()).thenReturn(backup);
        when(control.ensureOpenPersistentStore()).thenReturn(primary);
        when(control.ensureOpenPersistentStore(null, false, false)).thenReturn(primary);
        when(control.ensureOpenPersistentStore(null, false, true)).thenReturn(backup);
        when(control.ensurePersistentStore(null, false, true)).thenReturn(backup);
        when(m_service.getPartitionControl(0)).thenReturn(control);
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_service.isBackupPersistence()).thenReturn(true);
        doCallRealMethod().when(m_service).saveQuorum(0);
        doCallRealMethod().when(m_service).saveQuorum(0, false);
        doCallRealMethod().when(m_service).saveQuorum(0, true);
        doCallRealMethod().when(m_service).movePartition(0, 0);
        doCallRealMethod().when(m_service).movePartition(0, 1);
        doCallRealMethod().when(m_service).sealOwnershipStore(control, false);
        doCallRealMethod().when(m_service).sealOwnershipStore(control, true);
        return control;
        }

    @Test
    public void shouldReadQuorumOnlyFromNewestBackupGeneration()
        {
        createQuorumStore("0-1-a-1", KEY);
        createQuorumStore("0-2-a-1", VALUE);
        doCallRealMethod().when(m_service).readBackupQuorum(eq(m_backup), org.mockito.ArgumentMatchers.any());
        assertEquals(VALUE, m_service.readBackupQuorum(m_backup, m_backup.listStoreInfo()));
        }

    @Test
    public void shouldRefuseConflictingBackupQuorumRecords()
        {
        createQuorumStore("0-2-a-1", KEY);
        createQuorumStore("0-2-b-2", VALUE);
        doCallRealMethod().when(m_service).readBackupQuorum(eq(m_backup), org.mockito.ArgumentMatchers.any());
        assertEquals(null, m_service.readBackupQuorum(m_backup, m_backup.listStoreInfo()));
        }

    @Test
    public void shouldNotUseOlderQuorumWhenNewestBackupHasNoRecord() throws IOException
        {
        createQuorumStore("0-1-a-1", KEY);
        createQuorumStore("0-2-a-1", null);
        doCallRealMethod().when(m_service).readBackupQuorum(eq(m_backup), org.mockito.ArgumentMatchers.any());
        assertEquals(null, m_service.readBackupQuorum(m_backup, m_backup.listStoreInfo()));
        var metadata = m_backup.getDataDirectory().toPath().resolve("0-2-a-1/extents/0000000000000000");
        assertTrue(Files.isDirectory(metadata));
        com.tangosol.io.FileHelper.deleteDir(metadata.toFile());
        assertEquals(null, m_service.readBackupQuorum(m_backup, m_backup.listStoreInfo()));
        }

    private void createQuorumStore(String guid, Binary quorum)
        {
        PersistentStore<ReadBuffer> store = m_backup.open(guid, null);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        CachePersistenceHelper.seal(store, m_service, null);
        if (quorum != null)
            CachePersistenceHelper.writeQuorumRaw(store, quorum);
        m_backup.close(guid);
        }

    @Test
    public void shouldWaitForOwnershipEvidenceBeforeColdJournalRecovery()
        {
        when(m_service.isActivePersistence()).thenReturn(true);
        var members = mock(com.tangosol.coherence.component.net.MemberSet.class);
        when(members.toIdArray()).thenReturn(new int[]{1});
        when(m_service.getOwnershipMemberSet()).thenReturn(members);
        var resolver = new GUIDHelper.GUIDResolver(PARTITION_COUNT, true);
        var stores = new PersistentStoreInfo[PARTITION_COUNT];
        var evidence = new java.util.ArrayList<JournalRecoveryGuard.Candidate>();
        for (int part = 0; part < PARTITION_COUNT; part++)
            {
            String guid = part + "-2-a-1";
            stores[part] = new PersistentStoreInfo(guid, false);
            evidence.add(new JournalRecoveryGuard.Candidate(guid, true, KEY, VALUE));
            }
        resolver.registerStoreInfo(m_service.getThisMember(), stores);
        resolver.registerJournalEvidence(1, evidence);
        var parts = new PartitionSet(PARTITION_COUNT);
        parts.fill();
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, null);

        // complete backup coverage does not establish the missing primary generations
        assertFalse(m_service.isRecoverPartitionsAllowed(parts, resolver, null));
        when(m_control.isForceRecovery()).thenReturn(true);
        assertFalse(m_service.isRecoverPartitionsAllowed(parts, resolver, null));
        verify(m_service, never()).getActionPolicy();
        }

    @Test
    public void shouldKeepFreshJournalDeploymentAndPartialRecoveryBehavior()
        {
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_control.isForceRecovery()).thenReturn(true);
        var members = mock(com.tangosol.coherence.component.net.MemberSet.class);
        when(members.toIdArray()).thenReturn(new int[]{1});
        when(m_service.getOwnershipMemberSet()).thenReturn(members);
        var resolver = new GUIDHelper.GUIDResolver(PARTITION_COUNT, true);
        resolver.registerStoreInfo(m_service.getThisMember(), new PersistentStoreInfo[0]);
        resolver.registerJournalEvidence(1, List.of());
        var parts = new PartitionSet(PARTITION_COUNT);
        parts.fill();
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, null);
        assertTrue(m_service.isRecoverPartitionsAllowed(parts, resolver, null));

        resolver.registerStoreInfo(m_service.getThisMember(),
                new PersistentStoreInfo[]{new PersistentStoreInfo(FAILED_STORE, false)});
        resolver.registerJournalEvidence(1,
                List.of(new JournalRecoveryGuard.Candidate(FAILED_STORE, KEY)));
        parts.clear();
        parts.add(PARTITION);
        assertTrue(m_service.isRecoverPartitionsAllowed(parts, resolver, null));

        parts.fill();
        var quorum = mock(com.tangosol.net.internal.QuorumInfo.class);
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, quorum);
        var membership = mock(com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet.class);
        when(m_service.getServiceMemberSet()).thenReturn(membership);
        doCallRealMethod().when(m_service).supportsRecoveryQuorum(members);
        assertFalse(m_service.isRecoverPartitionsAllowed(parts, resolver, quorum));

        var config = new com.tangosol.util.ObservableHashMap();
        config.put(PartitionedService.RECOVERY_QUORUM, Boolean.TRUE);
        when(membership.getMemberConfigMap(1)).thenReturn(config);
        assertTrue(m_service.isRecoverPartitionsAllowed(parts, resolver, quorum));
        }

    @Test
    public void shouldKeepBdbForceRecoveryBehavior()
        {
        when(m_service.isActivePersistence()).thenReturn(true);
        when(m_control.isForceRecovery()).thenReturn(true);
        var resolver = new GUIDHelper.GUIDResolver(PARTITION_COUNT, false);
        var parts = new PartitionSet(PARTITION_COUNT);
        parts.add(PARTITION);
        doCallRealMethod().when(m_service).isRecoverPartitionsAllowed(parts, resolver, null);
        assertTrue(m_service.isRecoverPartitionsAllowed(parts, resolver, null));
        }

    @Test
    public void shouldGateReleasedGuardVersions()
        {
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(26, 1, 0, 0, 1)));
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(26, 10, 1)));
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(15, 0, 0, 26, 33)));
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(27, 1, 0, 0, 0)));
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(27, 1, 0)));
        assertTrue(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(15, 0, 0, 27, 0)));
        assertFalse(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(26, 10, 0)));
        assertFalse(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(15, 0, 0, 26, 32)));
        assertFalse(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(26, 4, 1)));
        assertFalse(PartitionedService.isJournalRecoveryGuardCompatible(
                com.tangosol.internal.util.VersionHelper.encodeVersion(26, 1, 0, 0, 0)));
        }

    private static void createStore(JournalPersistenceManager manager, String sGUID)
        {
        PersistentStore<ReadBuffer> store = manager.open(sGUID, null);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        manager.close(sGUID);
        }

    private void occupyTrash() throws IOException
        {
        File dirOccupied = new File(m_dirTrash, FAILED_STORE);
        assertTrue(dirOccupied.mkdir());
        Files.createFile(new File(dirOccupied, "occupied").toPath());
        }

    private void assertStoreRetained(JournalPersistenceManager manager)
        {
        File dirStore = new File(manager.getDataDirectory(), FAILED_STORE);
        assertTrue(dirStore.isDirectory());
        PersistentStore<ReadBuffer> store = manager.open(FAILED_STORE, null);
        try
            {
            assertEquals(VALUE, store.load(1, KEY));
            }
        finally
            {
            manager.close(FAILED_STORE);
            }
        }

    private String advertisedStore()
        {
        return advertisedStore(1);
        }

    private String advertisedStore(int expectedCopies)
        {
        PartitionedService.OwnershipRequest request = mock(PartitionedService.OwnershipRequest.class);
        PartitionedService.OwnershipResponse response = mock(PartitionedService.OwnershipResponse.class);
        PartitionSet parts = new PartitionSet(PARTITION_COUNT);
        parts.add(PARTITION);
        when(request.getRecoveryPartitions()).thenReturn(parts);
        when(m_service.instantiateMessage("OwnershipResponse")).thenReturn(response);
        doCallRealMethod().when(m_service).onFinalizeRestorePrimary(request, null);

        m_service.onFinalizeRestorePrimary(request, null);

        ArgumentCaptor<PersistentStoreInfo[]> stores = ArgumentCaptor.forClass(PersistentStoreInfo[].class);
        verify(response).setStoreInfos(stores.capture());
        assertEquals(1, stores.getValue().length);
        ArgumentCaptor<List<JournalRecoveryGuard.Candidate>> evidence = ArgumentCaptor.forClass(List.class);
        verify(response).setJournalRecoveryEvidence(evidence.capture());
        assertEquals("every eligible physical copy must precede local pruning",
                expectedCopies, evidence.getValue().size());
        return stores.getValue()[0].getId();
        }

    private static final int PARTITION_COUNT = 17;
    private static final int PARTITION = 3;

    // These stores share a partition and version but have distinct GUIDs.
    private static final String FAILED_STORE = "3-2-1-1";
    private static final String ALTERNATE_STORE = "3-2-1-2";

    private static final Binary KEY = new Binary(new byte[] {1});
    private static final Binary VALUE = new Binary(new byte[] {2});

    private File m_dirTrash;
    private JournalPersistenceManager m_active;
    private JournalPersistenceManager m_backup;
    private PartitionedService.PersistenceControl m_control;
    private PartitionedService m_service;
    }
