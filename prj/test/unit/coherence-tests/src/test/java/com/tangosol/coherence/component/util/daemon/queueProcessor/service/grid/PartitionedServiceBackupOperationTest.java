/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.common.base.Continuation;
import com.oracle.coherence.persistence.PersistenceException;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.BackupRequest;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.VersionedOwnership;
import com.tangosol.util.PrimitiveSparseArray;
import com.tangosol.util.ThreadGateLite;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Backup protocol ordering and lifecycle boundaries around worker I/O.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
public class PartitionedServiceBackupOperationTest
    {
    @Test
    public void shouldRetainQueuedMutationAndPublishOnlyAfterServiceCompletion() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        assertTrue(service.pending(0));
        assertEquals(0, service.version(0));
        assertFalse(service.control(0).lock(0, PartitionedService.PartitionControl.LOCK_BACKUP_XFER_OUT));
        assertTrue(service.writes.isEmpty());
        service.runWorker();
        assertEquals(List.of("0:1"), service.writes);
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        service.complete();
        assertEquals(1, service.version(0));
        assertEquals(List.of("0:1"), service.published);
        assertFalse(service.pending(0));
        assertTrue(service.control(0).lock(0, PartitionedService.PartitionControl.LOCK_BACKUP_XFER_OUT));
        }

    @Test
    public void shouldOrderGapsAndDuplicateRetries() throws Exception
        {
        Service service = new Service();
        service.single(0, 3).onReceived();
        service.single(0, 1).onReceived();
        service.single(0, 2).onReceived();
        service.single(0, 1).onReceived();
        assertEquals(1, service.workers.size());
        service.drain();
        assertEquals(List.of("0:1", "0:2", "0:3"), service.writes);
        assertEquals(service.writes, service.published);
        assertEquals(3, service.version(0));
        }

    @Test
    public void shouldApplyCrossedMultiPartitionVersionsWithoutDeadlock() throws Exception
        {
        Service service = new Service();
        var first = service.multi(0, 1, 1, 2);
        var second = service.multi(0, 2, 1, 1);
        first.onReceived();
        second.onReceived();
        service.drain();
        assertEquals(List.of("0:1", "0:2", "1:1", "1:2"), service.writes);
        assertEquals(service.writes, service.published);
        assertEquals(2, service.version(0));
        assertEquals(2, service.version(1));
        assertTrue(first.getPartitionSet().isEmpty());
        assertTrue(second.getPartitionSet().isEmpty());
        }

    @Test
    public void shouldLetAnotherPartitionCompleteWhileIoIsBlocked() throws Exception
        {
        Service service = new Service();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        service.block = () ->
            {
            entered.countDown();
            try {assertTrue(release.await(10, TimeUnit.SECONDS));}
            catch (InterruptedException e) {throw new AssertionError(e);}
            };
        service.single(0, 1).onReceived();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
            {
            Future<?> running = executor.submit(service.workers.remove());
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            service.single(0, 2).onReceived();
            service.single(1, 1).onReceived();
            service.runWorker();
            service.complete();
            assertEquals(1, service.version(1));
            assertEquals(0, service.version(0));
            release.countDown();
            running.get(10, TimeUnit.SECONDS);
            service.complete();
            service.drain();
            assertEquals(2, service.version(0));
            }
        finally {release.countDown(); executor.shutdownNow();}
        }

    @Test
    public void shouldDeferBackupReleaseUntilQueuedMutationIsApplied() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        var release = mock(PartitionedService.BackupAssignment.class);
        when(release.getPartition()).thenReturn(0);
        when(release.getStore()).thenReturn(1);
        when(release.isRelease()).thenReturn(true);
        when(release.getFromMember()).thenReturn(service.member);
        when(release.getNewBackupOwner()).thenReturn(3);
        service.onBackupAssignment(release);
        assertEquals(0, service.released);
        assertNotNull(service.getPartitionControl(0));
        service.runWorker();
        assertEquals(0, service.released);
        service.complete();
        assertEquals(1, service.released);
        assertNull(service.getPartitionControl(0));
        assertEquals(List.of("0:1"), service.published);
        }

    @Test
    public void shouldDeferOwnershipVersionSyncUntilWriteCompletes() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        var sync = spy(new PartitionedService.PartitionVersionSyncRequest(null, null, false));
        sync.setService(service);
        sync.setPartition(0);
        sync.setPartitionVersion(2);
        doNothing().when(sync).forwardOrReply(any());
        sync.onReceived();
        service.single(0, 3).onReceived();
        assertEquals(0, service.version(0));
        verify(sync, never()).forwardOrReply(any());
        service.drain();
        assertEquals(3, service.version(0));
        assertEquals(List.of("0:1", "0:3"), service.writes);
        verify(sync).forwardOrReply(sync);
        }

    @Test
    public void shouldNotDiscardAnInFlightVersionAsMissing() throws Exception
        {
        Service service = new Service();
        Control control = service.control(0);
        var guard = new PartitionedService.PartitionControl.GuardContinuation(null, control, false)
            {
            @Override public PartitionedService getService() {return service;}
            };
        guard.setMissingVersion(1);
        service.single(0, 1).onReceived();
        guard.proceed(true);
        assertSame(control, service.control(0));
        assertTrue(service.pending(0));
        service.drain();
        assertSame(control, service.control(0));
        assertEquals(1, service.version(0));
        assertEquals(0, service.released);
        }

    @Test
    public void shouldApplyOwnershipConfigAfterPendingBackup() throws Exception
        {
        Service service = new Service();
        Member primary = mock(Member.class);
        when(service.members.getMember(2)).thenReturn(primary);
        VersionedOwnership previous = new VersionedOwnership(1, 0);
        previous.setOwner(0, 2);
        previous.setOwner(1, 1);
        VersionedOwnership updated = new VersionedOwnership(1, 1);
        updated.setOwners(previous);
        var event = mock(com.tangosol.util.MapEvent.class);
        when(event.getKey()).thenReturn(0);
        when(event.getOldValue()).thenReturn(previous);
        when(event.getNewValue()).thenReturn(updated);
        service.single(0, 1).onReceived();
        service.onPartitionConfigUpdate(event);
        assertEquals(0, service.getOwnershipVersion(0));
        service.drain();
        assertEquals(1, service.version(0));
        assertEquals(1, service.getOwnershipVersion(0));
        assertEquals(List.of("0:1"), service.published);
        }

    @Test
    public void shouldFenceLaterBackupsBehindServiceWideLifecycleAction() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.single(1, 1).onReceived();
        List<String> order = new ArrayList<>();
        assertTrue(service.deferBackupAction((PartitionSet) null, () -> order.add("lifecycle")));
        service.single(2, 1).onReceived();
        service.single(0, 2).onReceived();
        assertEquals(2, service.workers.size());
        service.runWorker();
        service.complete();
        assertTrue(order.isEmpty());
        service.runWorker();
        service.complete();
        assertEquals(List.of("lifecycle"), order);
        assertEquals(1, service.workers.size());
        service.drain();
        assertEquals(List.of("0:1", "1:1", "2:1", "0:2"), service.writes);
        }

    @Test
    public void shouldCompletePreviouslyDeferredBackupsBeforeLifecycleFence() throws Exception
        {
        Service service = new Service();
        service.single(0, 3).onReceived();
        service.single(0, 1).onReceived();
        service.single(0, 2).onReceived();
        List<Long> observed = new ArrayList<>();
        assertTrue(service.deferBackupAction((PartitionSet) null, () -> observed.add(service.version(0))));
        service.single(0, 4).onReceived();
        service.drain();
        assertEquals(List.of(3L), observed);
        assertEquals(List.of("0:1", "0:2", "0:3", "0:4"), service.writes);
        }

    @Test
    public void shouldIgnoreCompletionForReplacedPartitionControl() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        service.controls.put(0, new Control(service, 0));
        service.complete();
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        }

    @Test
    public void shouldIgnoreCompletionAfterVersionChanges() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        service.control(0).getVersionCounter().set(50);
        service.complete();
        assertEquals(50, service.version(0));
        assertTrue(service.published.isEmpty());
        }

    @Test
    public void shouldIgnoreCompletionForChangedOwnershipGeneration() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        service.ownershipVersion++;
        service.complete();
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        }

    @Test
    public void shouldNotPublishFailedWriteOrReplayLaterVersion() throws Exception
        {
        Service service = new Service();
        service.failure = new PersistenceException("injected sync failure");
        service.single(0, 1).onReceived();
        service.single(0, 2).onReceived();
        service.runWorker();
        assertNull(service.handled);
        service.complete();
        assertSame(service.failure, service.handled);
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        assertTrue(service.workers.isEmpty());
        }

    @Test
    public void shouldNotPublishAfterServiceStops() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        service.stopping = true;
        service.complete();
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        }

    private static class Service extends PartitionedCache
        {
        Service()
            {
            super(null, null, false);
            for (int p = 0; p < 3; p++) controls.put(p, new Control(this, p));
            when(continuations.wrapAsMessage(any())).thenAnswer(call ->
                {
                Continuation continuation = call.getArgument(0);
                return (Continuation) result -> completions.add(() -> continuation.proceed(result));
                });
            when(member.getId()).thenReturn(1);
            when(members.contains(3)).thenReturn(true);
            }

        BackupSingleRequest single(int part, long version)
            {
            var request = mock(BackupSingleRequest.class);
            when(request.getPartition()).thenReturn(part);
            when(request.getPartitionVersion()).thenReturn(version);
            doAnswer(call -> {processBackup(request); return null;}).when(request).onReceived();
            return request;
            }

        BackupMultiRequest multi(int p1, long v1, int p2, long v2)
            {
            var request = spy(new BackupMultiRequest(null, null, false) {});
            request.setService(this);
            PrimitiveSparseArray versions = new PrimitiveSparseArray();
            versions.setPrimitive(p1, v1); versions.setPrimitive(p2, v2);
            request.setPartitionVersions(versions);
            doNothing().when(request).forwardOrReply(any());
            doAnswer(call -> {processBackupMulti(request); return null;}).when(request).onReceived();
            return request;
            }

        @Override protected BackupOperation createBackupOperation(BackupRequest request, PartitionSet skip)
            {
            List<String> batch = new ArrayList<>();
            if (request instanceof BackupSingleRequest single)
                batch.add(single.getPartition()+":"+single.getPartitionVersion());
            else
                {
                var multi = (BackupMultiRequest) request;
                PartitionSet parts = multi.getPartitionSet();
                if (skip != null) parts.remove(skip);
                for (int p = parts.next(0); p >= 0; p = parts.next(p + 1))
                    batch.add(p+":"+multi.getPartitionVersions().getPrimitive(p));
                }
            Runnable gate = batch.contains("0:1") ? block : null;
            return new BackupOperation(() ->
                {
                if (gate != null) gate.run();
                if (failure != null) throw failure;
                writes.addAll(batch);
                }, () -> published.addAll(batch));
            }

        @Override protected void dispatchBackupOperation(Runnable operation) {workers.add(operation);}
        @Override protected void onBackupOperationFailure(Throwable error) {handled = error;}
        @Override public Continuations getContinuations() {return continuations;}
        @Override public int getPartitionCount() {return 17;}
        @Override public int getOwnershipVersion(int part) {return ownershipVersion;}
        @Override public void setOwnershipVersion(int part, int version) {ownershipVersion = version;}
        @Override public void onPrimaryOwnershipChanged(int part) {}
        @Override public boolean isBackupOwner(int part) {return controls.containsKey(part);}
        @Override public Control getPartitionControl(int part) {return controls.get(part);}
        @Override protected void setPartitionControl(int part, PartitionedService.PartitionControl control)
            {if (control == null) controls.remove(part); else controls.put(part, (Control) control);}
        @Override public int getServiceState() {return stopping ? SERVICE_STOPPING : SERVICE_STARTED;}
        @Override public Member getThisMember() {return member;}
        @Override public ServiceMemberSet getServiceMemberSet() {return members;}
        @Override public int[][] getPartitionAssignments() {return new int[][] {{2, 1}, {2, 1}, {2, 1}};}
        @Override public VersionedOwnership getPartitionConfig(int part) {return new VersionedOwnership(1, 1);}
        @Override protected void releasePartition(int part, int backup) {released++;}
        @Override protected int[][] assignPartitionOwner(int part, int backup, int owner) {return getPartitionAssignments();}

        Control control(int part) {return controls.get(part);}
        boolean pending(int part) {return isBackupApplicationPending(part);}
        long version(int part) {return control(part).getVersionCounter().get();}
        void runWorker() throws Exception
            {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {executor.submit(workers.remove()).get(10, TimeUnit.SECONDS);}
            finally {executor.shutdownNow();}
            }
        void complete() {completions.remove().run();}
        void drain() throws Exception
            {
            for (int i = 0; !workers.isEmpty(); i++)
                {
                assertTrue("backup queue did not drain", i < 20);
                runWorker(); complete();
                }
            }

        final Map<Integer, Control> controls = new HashMap<>();
        final java.util.Queue<Runnable> workers = new ArrayDeque<>();
        final java.util.Queue<Runnable> completions = new ConcurrentLinkedQueue<>();
        final List<String> writes = new CopyOnWriteArrayList<>();
        final List<String> published = new ArrayList<>();
        final Continuations continuations = mock(Continuations.class);
        final Member member = mock(Member.class);
        final ServiceMemberSet members = mock(ServiceMemberSet.class);
        Runnable block;
        PersistenceException failure;
        Throwable handled;
        boolean stopping;
        int released;
        int ownershipVersion;
        }

    private static class Control extends PartitionedCache.PartitionControl
        {
        Control(Service service, int partition)
            {
            super(null, null, false);
            this.service = service;
            setPartitionId(partition);
            setVersionCounter(new AtomicLong());
            setDeferredBackups(new ArrayList<>());
            set_Feed(new ThreadGateLite());
            }
        @Override public Service getService() {return service;}
        final Service service;
        }
    }
