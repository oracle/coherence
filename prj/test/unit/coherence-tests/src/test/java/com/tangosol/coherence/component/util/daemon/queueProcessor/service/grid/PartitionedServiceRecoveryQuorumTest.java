/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Ownership evidence is scoped to an accepted recovery attempt and forced before completion.
 *
 * @author Aleksandar Seovic  2026.12.30
 * @since 27.01
 */
public class PartitionedServiceRecoveryQuorumTest
    {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Before
    public void setup() throws Exception
        {
        manager = new TestManager();
        source = manager.open("0-1-a-1", null);
        target = manager.open("0-2-b-2", null);
        source.ensureExtent(0);
        target.ensureExtent(0);
        source.ensureExtent(1);
        source.store(1, new Binary(new byte[]{4}), new Binary(new byte[]{5}), null);

        service = mock(PartitionedService.class);
        com.tangosol.net.ServiceInfo info = mock(com.tangosol.net.ServiceInfo.class);
        when(info.getServiceName()).thenReturn("JournalRecoveryQuorumTest");
        when(service.getInfo()).thenReturn(info);
        control = mock(PartitionedService.PersistenceControl.class);
        Member member = new Member();
        member.configure(new com.tangosol.internal.net.cluster.DefaultMemberIdentity(),
                java.net.InetAddress.getLoopbackAddress());
        member.setId(1);
        MemberSet owners = new MemberSet();
        owners.add(member);
        ServiceMemberSet members = mock(ServiceMemberSet.class);
        var config = new com.tangosol.util.ObservableHashMap();
        config.put(PartitionedService.RECOVERY_QUORUM, true);
        when(members.getMemberConfigMap(1)).thenReturn(config);
        when(members.getServiceJoinTime(1)).thenReturn(11L);
        when(service.getServiceMemberSet()).thenReturn(members);
        when(service.getOwnershipMemberSet()).thenReturn(owners);
        when(service.getOwnershipEnabledMembers()).thenReturn(Set.of(member));
        when(service.getOwnershipSenior(true)).thenReturn(member);
        when(service.getPartitionCount()).thenReturn(31);
        when(service.getPartitionOwner(anyInt())).thenReturn(member);
        when(service.getOwnershipVersion(anyInt())).thenReturn(1);
        when(service.getServiceState()).thenReturn(PartitionedService.SERVICE_STARTED);
        when(service.getPersistenceControl()).thenReturn(control);
        when(control.getActiveManager()).thenReturn(manager);
        when(service.getPersistenceManager()).thenReturn(manager);
        when(service.instantiatePartitionSet(false)).thenAnswer(ignored ->
                new com.tangosol.net.partition.PartitionSet(31));
        when(service.isVersionCompatible(any(MemberSet.class), any(java.util.function.IntPredicate.class))).thenReturn(true);
        when(service.isVersionCompatible(any(Member.class), any(java.util.function.IntPredicate.class))).thenReturn(true);
        when(service.isRecoveryQuorumCurrent(any())).thenCallRealMethod();
        when(service.supportsRecoveryQuorum(any())).thenCallRealMethod();
        doCallRealMethod().when(service).checkRecoveryQuorum(any());
        doCallRealMethod().when(service).forceRecoveryQuorum(any(), anyInt(), any(), nullable(String.class));
        doCallRealMethod().when(service).forceRecoveryStore(any());

        // The record came from a different store in the accepted ownership poll.
        PersistentStore<ReadBuffer> remote = manager.open("0-1-c-3", null);
        remote.ensureExtent(0);
        raw = CachePersistenceHelper.writeQuorum(remote, service);
        assertNull(CachePersistenceHelper.readQuorumRaw(source));
        UUID attempt = UUID.randomUUID();
        ownership = new PartitionedService.OwnershipRequest();
        set(ownership, "m_idRecoveryAttempt", attempt);
        set(service, "m_requestRecoveryOwnership", ownership);

        request = new PartitionedService.PartitionRecoverRequest();
        request.setService(service);
        request.setFromMember(member);
        request.addToMember(member);
        request.setGUIDs(new String[]{source.getId()});
        request.setRecoveryVersions(new int[]{1});
        request.setPartsAssign(new com.tangosol.net.partition.PartitionSet(31));
        set(request, "m_requestOwnership", ownership);
        set(request, "m_recoveryQuorum", new PartitionedService.RecoveryQuorum(raw, attempt,
                new int[]{1}, new long[]{11}, request.getGUIDs(), request.getRecoveryVersions()));
        }

    @After
    public void cleanup()
        {
        Thread.interrupted();
        if (manager != null)
            {
            manager.fail = false;
            manager.interruptDeleteId = null;
            manager.release();
            }
        }

    @Test
    public void shouldForceAcceptedRemoteEvidenceIntoEmptySelectedGlobalStore()
        {
        service.forceRecoveryQuorum(request, 0, target, source.getId());
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        assertEquals(1, manager.forces);
        assertTrue(manager.contains(source.getId()));
        verify(control, never()).setQuorumRaw(any());
        }

    @Test
    public void shouldPreserveEvidenceWhenInterruptedBeforeForce()
        {
        Thread.currentThread().interrupt();
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        // verify and clear the interrupt before reading through an interruptible channel
        assertTrue(Thread.interrupted());
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        assertTrue(manager.contains(source.getId()));
        assertEquals(0, manager.forces);
        }

    @Test
    public void shouldNotPublishWhenDiskForceFails()
        {
        manager.fail = true;
        assertThrows(RuntimeException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertEquals(1, manager.forces);
        assertTrue(manager.contains(source.getId()));
        verify(control, never()).setQuorumRaw(any());
        }

    @Test
    public void shouldRejectCompletionInterruptedAfterForce()
        {
        manager.interrupt = true;
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        // verify and clear the interrupt before reading through an interruptible channel
        assertTrue(Thread.interrupted());
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        assertTrue(manager.contains(source.getId()));
        verify(control, never()).setQuorumRaw(any());
        }

    @Test
    public void shouldRejectPriorAttemptEvenWithTheSameCohort() throws Exception
        {
        set(service, "m_requestRecoveryOwnership", new PartitionedService.OwnershipRequest());
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldRejectChangedMemberIncarnation()
        {
        when(service.getServiceMemberSet().getServiceJoinTime(1)).thenReturn(12L);
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldRejectChangedSelectedInventory()
        {
        request.getGUIDs()[0] = "0-3-c-1";
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldRejectChangedVersionFloor()
        {
        request.getRecoveryVersions()[0] = 2;
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldKeepSnapshotEvidenceSeparate()
        {
        request.setSnapshotToRecover("snapshot");
        assertThrows(PersistenceException.class,
                () -> service.forceRecoveryQuorum(request, 0, target, source.getId()));
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldNotUseCachedEvidenceWithoutAnAcceptedAttempt() throws Exception
        {
        set(request, "m_recoveryQuorum", null);
        when(control.getQuorumRaw()).thenReturn(raw);
        service.forceRecoveryQuorum(request, 0, target, source.getId());
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        assertEquals(0, manager.forces);
        }

    @Test
    public void shouldRefuseUnsupportedWireRecipient()
        {
        when(service.getServiceMemberSet().getMemberConfigMap(1)).thenReturn(new com.tangosol.util.ObservableHashMap());
        assertThrows(IOException.class, () -> request.write(new ByteArrayWriteBuffer(256).getBufferOutput()));
        }

    @Test
    public void shouldRoundTripExactEvidenceAndFloor() throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(256);
        request.write(buffer.getBufferOutput());
        var copy = new PartitionedService.PartitionRecoverRequest();
        copy.setService(service);
        copy.setFromMember(request.getFromMember());
        copy.read(buffer.getReadBuffer().getBufferInput());
        set(copy, "m_requestOwnership", ownership);
        assertArrayEquals(request.getGUIDs(), copy.getGUIDs());
        assertArrayEquals(request.getRecoveryVersions(), copy.getRecoveryVersions());
        service.forceRecoveryQuorum(copy, 0, target, source.getId());
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldBoundPayloadBeforeAllocating() throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(256);
        request.write(buffer.getBufferOutput());
        byte[] bytes = buffer.toByteArray();
        java.nio.ByteBuffer.wrap(bytes).putInt(bytes.length - raw.length() - 4, Integer.MAX_VALUE);
        var copy = new PartitionedService.PartitionRecoverRequest();
        copy.setService(service);
        copy.setFromMember(request.getFromMember());
        assertThrows(IOException.class, () -> copy.read(new com.tangosol.io.ByteArrayReadBuffer(bytes).getBufferInput()));
        }

    @Test
    public void shouldReadLegacyRequestWithoutInventingEvidence() throws Exception
        {
        set(request, "m_recoveryQuorum", null);
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(256);
        request.write(buffer.getBufferOutput());
        var copy = new PartitionedService.PartitionRecoverRequest();
        copy.setService(service);
        copy.setFromMember(request.getFromMember());
        copy.read(buffer.getReadBuffer().getBufferInput());
        service.forceRecoveryQuorum(copy, 0, target, source.getId());
        assertNull(CachePersistenceHelper.readQuorumRaw(target));
        }

    @Test
    public void shouldRetainOriginalWhenFinalSealForceFails() throws Exception
        {
        manager.failOnForce = 2;
        var info = recover();
        assertTrue(info.getFailedPartitions().contains(0));
        assertFalse(info.getRecoveredPartitions().contains(0));
        assertTrue(manager.contains(source.getId()));
        verify(service, never()).onRecoverFailed(eq(manager), eq(source.getId()), eq(true));
        }

    @Test
    public void shouldRetainOriginalAfterForceUntilCompletion() throws Exception
        {
        var info = recover();
        assertTrue(info.getRecoveredPartitions().contains(0));
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        assertEquals(2, manager.forces);
        assertTrue(manager.contains(source.getId()));
        verify(control, never()).setQuorumRaw(any());
        }

    @Test
    public void shouldRejectStaleCompletionWithoutRetiringSource() throws Exception
        {
        var info = recover();
        set(service, "m_requestRecoveryOwnership", new PartitionedService.OwnershipRequest());
        when(service.instantiateMessage("Response")).thenReturn(mock(PartitionedService.Response.class));
        doCallRealMethod().when(service).onFinalizeRecoverPrimary(any());
        request.setMapAssigned(new java.util.HashMap<>());
        service.onFinalizeRecoverPrimary(info);
        assertTrue(info.getFailedPartitions().contains(0));
        assertTrue(manager.contains(source.getId()));
        verify(service, never()).putPartitionConfig(anyMap());
        verify(control, never()).setQuorumRaw(any());
        }

    @Test
    public void shouldCompleteRecoveryWithoutAnEmptyAssignmentMap() throws Exception
        {
        var info = recover();
        when(service.instantiateMessage("Response")).thenReturn(mock(PartitionedService.Response.class));
        when(service.getThisMember()).thenReturn(request.getFromMember());
        doCallRealMethod().when(service).onFinalizeRecoverPrimary(any());
        assertNull(request.getMapAssigned());
        service.onFinalizeRecoverPrimary(info);
        assertTrue(info.getFailedPartitions().isEmpty());
        assertFalse(manager.contains(source.getId()));
        verify(control).setQuorumRaw(raw);
        verify(service).putPartitionConfig(anyMap());
        }

    @Test
    public void shouldPreserveForcedReplacementAndInterruptWhenSourceCleanupIsInterrupted() throws Exception
        {
        var info = recover();
        manager.interruptDeleteId = source.getId();
        when(service.instantiateMessage("Response")).thenReturn(mock(PartitionedService.Response.class));
        when(service.getThisMember()).thenReturn(request.getFromMember());
        doCallRealMethod().when(service).onFinalizeRecoverPrimary(any());
        service.onFinalizeRecoverPrimary(info);
        // verify and clear the interrupt before reading through an interruptible channel
        assertTrue(Thread.interrupted());
        assertTrue(manager.contains(source.getId()));
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        assertEquals(2, manager.forces);
        assertTrue(info.getFailedPartitions().isEmpty());
        verify(control).setQuorumRaw(raw);
        verify(service).putPartitionConfig(anyMap());
        }

    @Test
    public void shouldKeepAsynchronousAndScheduledBackupSemantics()
        {
        manager.setJournalConfig(new com.tangosol.io.journal2.PartitionJournalConfig().setWriteSynchronous(true).validate());
        when(control.getBackupManager()).thenReturn(manager);
        when(service.isSynchronousBackupJournal()).thenCallRealMethod();
        assertTrue(service.isSynchronousBackupJournal());
        when(service.isAsyncBackup()).thenReturn(true);
        assertFalse(service.isSynchronousBackupJournal());
        when(service.isAsyncBackup()).thenReturn(false);
        when(service.isScheduledBackups()).thenReturn(true);
        assertFalse(service.isSynchronousBackupJournal());
        }

    @Test
    public void shouldRoundTripOwnershipAttemptWithLogicalComparison() throws Exception
        {
        ownership.setService(service);
        ownership.setFromMember(request.getFromMember());
        ownership.setSenderMemberSet(service.getOwnershipMemberSet());
        ownership.setToMemberSet(service.getOwnershipMemberSet());
        ownership.setQuery(false);
        ownership.setRecoveryPartitions(new com.tangosol.net.partition.PartitionSet(31));
        ownership.setLogicalComparisons(new com.tangosol.net.partition.PartitionSet(31));
        ownership.setRequestAssignments(new int[31][2]);
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(256);
        ownership.write(buffer.getBufferOutput());
        var copy = new PartitionedService.OwnershipRequest();
        copy.setService(service);
        copy.setFromMember(request.getFromMember());
        copy.read(buffer.getReadBuffer().getBufferInput());
        set(service, "m_requestRecoveryOwnership", copy);
        set(request, "m_requestOwnership", copy);
        assertTrue(service.isRecoveryQuorumCurrent(request));
        assertEquals(ownership.getLogicalComparisons(), copy.getLogicalComparisons());
        }

    @Test
    public void shouldForceLazyGlobalBackupBeforeReleasingUnrelatedWrites() throws Exception
        {
        var work = prepareBackupQuorum();
        java.util.concurrent.atomic.AtomicInteger replies = new java.util.concurrent.atomic.AtomicInteger();
        assertTrue(service.deferJournalQuorumBackup(replies::incrementAndGet));
        assertEquals(0, replies.get());
        work.operation.write().run();
        assertEquals(raw, CachePersistenceHelper.readQuorumRaw(target));
        assertEquals(1, manager.forces);
        assertEquals(0, replies.get());
        work.completed.run();
        assertEquals(1, replies.get());
        assertFalse(service.deferJournalQuorumBackup(replies::incrementAndGet));
        }

    @Test
    public void shouldKeepBackupReplyHeldAfterOwnershipForceFailure() throws Exception
        {
        var work = prepareBackupQuorum();
        java.util.concurrent.atomic.AtomicInteger replies = new java.util.concurrent.atomic.AtomicInteger();
        assertTrue(service.deferJournalQuorumBackup(replies::incrementAndGet));
        manager.fail = true;
        assertThrows(RuntimeException.class, () -> work.operation.write().run());
        assertEquals(0, replies.get());
        assertTrue(service.deferJournalQuorumBackup(replies::incrementAndGet));
        assertTrue(manager.contains(source.getId()));
        }

    @Test
    public void shouldNotFenceOtherPartitionsBehindOrdinaryGlobalDataWrites() throws Exception
        {
        set(service, "m_listQuorumBackups", new java.util.ArrayList<>());
        when(service.isSynchronousBackupJournal()).thenReturn(true);
        when(control.getQuorumRaw()).thenReturn(raw);
        when(service.deferJournalQuorumBackup(any())).thenCallRealMethod();
        assertFalse(service.deferJournalQuorumBackup(() -> {}));
        verify(service, never()).deferBackupAction(any(com.tangosol.net.partition.PartitionSet.class), any());
        }

    private BackupWork prepareBackupQuorum() throws Exception
        {
        set(service, "m_listQuorumBackups", new java.util.ArrayList<>());
        when(control.getBackupManager()).thenReturn(manager);
        when(control.getQuorumRaw()).thenReturn(raw);
        when(service.isSynchronousBackupJournal()).thenReturn(true);
        when(service.isBackupOwner(0)).thenReturn(true);
        var partition = mock(PartitionedService.PartitionControl.class);
        when(service.ensurePartitionControl(0)).thenReturn(partition);
        when(partition.ensureOpenPersistentStore(null, false, true)).thenReturn(target);
        when(service.deferJournalQuorumBackup(any())).thenCallRealMethod();
        doCallRealMethod().when(service).persistBackupQuorum(any());
        BackupWork work = new BackupWork();
        doAnswer(invocation ->
            {
            work.operation = invocation.getArgument(0);
            work.completed = invocation.getArgument(3);
            return null;
            }).when(service).submitBackupOperation(any(), any(), isNull(), any());
        service.persistBackupQuorum(raw);
        assertNotNull(work.operation);
        verify(partition, never()).ensureOpenPersistentStore(null, false, true);
        return work;
        }

    private static class BackupWork
        {
        PartitionedService.BackupOperation operation;
        Runnable completed;
        }

    @Test
    public void shouldSealAnEmptyLivePrimaryBeforeRetiringOldBackups()
        {
        var partition = prepareEmptyTransfer();
        service.receivePartition(0, 0, java.util.List.of());
        assertTrue(CachePersistenceHelper.isSealed(target));
        assertEquals(1, manager.forces);
        verify(service).retireSupersededJournalBackups(0, target, false);
        verify(partition).ensureOpenPersistentStore(null, false, false);
        }

    @Test
    public void shouldRetainOldImagesWhenEmptyTransferForceFails()
        {
        prepareEmptyTransfer();
        manager.fail = true;
        assertThrows(RuntimeException.class, () -> service.receivePartition(0, 0, java.util.List.of()));
        verify(service, never()).retireSupersededJournalBackups(anyInt(), any(), anyBoolean());
        assertTrue(manager.contains(source.getId()));
        }

    @Test
    public void shouldPreserveInterruptWhenEmptyOwnershipCannotBeForced()
        {
        prepareEmptyTransfer();
        Thread.currentThread().interrupt();
        assertThrows(PersistenceException.class, () -> service.receivePartition(0, 0, java.util.List.of()));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(0, manager.forces);
        verify(service, never()).retireSupersededJournalBackups(anyInt(), any(), anyBoolean());
        assertTrue(manager.contains(source.getId()));
        }

    @Test
    public void shouldRetainOldImagesWhenInterruptedDuringOwnershipForce()
        {
        prepareEmptyTransfer();
        manager.interrupt = true;
        assertThrows(PersistenceException.class, () -> service.receivePartition(0, 0, java.util.List.of()));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(1, manager.forces);
        verify(service, never()).retireSupersededJournalBackups(anyInt(), any(), anyBoolean());
        assertTrue(manager.contains(source.getId()));
        }

    private PartitionedService.PartitionControl prepareEmptyTransfer()
        {
        var partition = mock(PartitionedService.PartitionControl.class);
        PersistentStore lazy = mock(PersistentStore.class);
        when(partition.ensurePersistentStore()).thenReturn(lazy);
        when(partition.ensureOpenPersistentStore(null, false, false)).thenReturn(target);
        when(service.getPartitionControl(0)).thenReturn(partition);
        when(service.isActivePersistence()).thenReturn(true);
        when(service.sealOwnershipStore(any(), anyBoolean())).thenCallRealMethod();
        doCallRealMethod().when(service).receivePartition(anyInt(), anyInt(), anyList());
        return partition;
        }

    private com.tangosol.net.internal.PartitionRecoverInfo recover() throws Exception
        {
        set(service, "m_tloRecoveryRequest", new ThreadLocal<>());
        var partition = mock(PartitionedService.PartitionControl.class);
        when(partition.isLocked()).thenReturn(true);
        when(service.getPartitionControl(0)).thenReturn(partition);
        when(service.isActivePersistence()).thenReturn(true);
        when(service.recoverPartition(eq(0), any(), any(), anyList(), eq(false))).thenReturn(true);
        doCallRealMethod().when(service).recoverPartitions(any(), anyMap(), anyMap(), any(), any());
        var info = new com.tangosol.net.internal.PartitionRecoverInfo(request,
                new java.util.HashMap<>(Map.of(0, new com.tangosol.net.partition.Ownership(1))),
                new java.util.ArrayList<>(), manager,
                new com.tangosol.net.partition.PartitionSet(31),
                new com.tangosol.net.partition.PartitionSet(31),
                new com.tangosol.net.partition.PartitionSet(31));
        var job = new PartitionedService.PartitionRecoverRequest.RecoverJob();
        job.setRecoverInfo(info);
        job.setListGUID(java.util.List.of(source.getId()));
        // Leave one other worker pending to inspect the pre-completion boundary.
        request.setRecoverJobs(new java.util.concurrent.atomic.AtomicInteger(2));
        service.recoverPartitions(job, Map.of(0, new Object[]{source, false}), Map.of(0, target),
                new com.tangosol.net.partition.PartitionSet(31), new com.tangosol.net.partition.PartitionSet(31));
        return info;
        }

    private static void set(Object object, String name, Object value) throws Exception
        {
        Class<?> type = object.getClass();
        while (type != null)
            {
            try
                {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(object, value);
                return;
                }
            catch (NoSuchFieldException ignored)
                {
                type = type.getSuperclass();
                }
            }
        throw new NoSuchFieldException(name);
        }

    private class TestManager extends JournalPersistenceManager
        {
        TestManager() throws IOException
            {
            super(folder.newFolder("active"), folder.newFolder("trash"), "quorum");
            }

        @Override
        public void sync(PersistentStore<ReadBuffer> store)
            {
            forces++;
            forcing = true;
            try
                {
                super.sync(store);
                if (interrupt)
                    {
                    Thread.currentThread().interrupt();
                    }
                }
            finally
                {
                forcing = false;
                }
            }

        @Override
        protected void syncJournal(PartitionJournal journal) throws IOException
            {
            if (forcing && (fail || forces == failOnForce))
                {
                throw new IOException("injected disk-force failure");
                }
            super.syncJournal(journal);
            }

        @Override
        public boolean delete(String id, boolean safe)
            {
            if (id.equals(interruptDeleteId))
                {
                Thread.currentThread().interrupt();
                throw new PersistenceException("injected interrupted source cleanup", new InterruptedException());
                }
            return super.delete(id, safe);
            }

        String interruptDeleteId;
        int forces;
        boolean forcing;
        boolean fail;
        boolean interrupt;
        int failOnForce;
        }

    private TestManager manager;
    private PartitionedService service;
    private PartitionedService.PersistenceControl control;
    private PartitionedService.OwnershipRequest ownership;
    private PartitionedService.PartitionRecoverRequest request;
    private PersistentStore<ReadBuffer> source;
    private PersistentStore<ReadBuffer> target;
    private Binary raw;
    }
