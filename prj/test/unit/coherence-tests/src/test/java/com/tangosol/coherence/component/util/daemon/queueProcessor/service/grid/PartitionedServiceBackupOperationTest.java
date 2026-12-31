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
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.Poll;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.BackupRequest;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest;
import com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.net.cache.StoredValueTransfer.ExpiryDelta;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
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
    public void shouldDelaySuspensionUntilBackupQuorumIsDurable() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = new Service();
            service.requireCommit = requireCommit;
            var polls = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.PollArray.class);
            when(polls.getFirstIndex()).thenReturn(1L);
            service.polls(polls);
            service.setSuspendPollLimit(new AtomicLong(0));
            var store = mock(com.oracle.coherence.persistence.PersistentStore.class);
            when(service.persistence.getBackupManager()).thenReturn(
                    mock(com.tangosol.persistence.journal.JournalPersistenceManager.class));
            when(store.isOpen()).thenReturn(true);
            service.control(0).setPersistentBackupStore(store);
            assertTrue(service.isSuspendedFully());

            service.persistBackupQuorum(new com.tangosol.util.Binary(new byte[]{1}));
            assertFalse("quorum write is still queued", service.isSuspendedFully());
            service.runWorker();
            assertFalse("write completion is not yet applied", service.isSuspendedFully());
            service.complete();
            assertTrue(service.isSuspendedFully());
            }
        }

    @Test
    public void shouldDelaySuspensionWhenDeferredLifecycleStartsAnotherWrite() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = suspendedService();
            service.requireCommit = requireCommit;
            service.single(0, 1).onReceived();
            service.deferBackupAction((PartitionSet) null, () -> service.single(1, 1).onReceived());
            assertFalse(service.isSuspendedFully());
            service.runWorker();
            service.complete();
            assertFalse("deferred action dispatched another write", service.isSuspendedFully());
            service.runWorker();
            assertFalse("second completion is still queued", service.isSuspendedFully());
            service.complete();
            assertTrue(service.isSuspendedFully());
            assertEquals(List.of("0:1", "1:1"), service.published);
            }
        }

    @Test
    public void shouldStopAfterBackupQuorumWriteFailsDuringSuspension() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = suspendedService();
            service.requireCommit = requireCommit;
            service.stopOnFailure = true;
            var store = mock(com.oracle.coherence.persistence.PersistentStore.class);
            when(service.persistence.getBackupManager()).thenReturn(
                    mock(com.tangosol.persistence.journal.JournalPersistenceManager.class));
            when(store.isOpen()).thenReturn(true);
            var failure = new PersistenceException("quorum force failed");
            doThrow(failure).when(store).store(anyLong(), any(), any(), any());
            service.control(0).setPersistentBackupStore(store);
            service.persistBackupQuorum(new com.tangosol.util.Binary(new byte[]{1}));
            service.runWorker();
            assertFalse(service.isSuspendedFully());
            service.complete();
            assertSame(failure, service.handled);
            verify(service.persistence).onActivePersistenceFailure(failure);
            assertTrue("failed persistence must stop the service", service.stopped);
            assertFalse(service.pending(0));
            assertTrue(service.published.isEmpty());
            }
        }

    private static Service suspendedService()
        {
        Service service = new Service();
        var polls = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.PollArray.class);
        when(polls.getFirstIndex()).thenReturn(1L);
        service.polls(polls);
        service.setSuspendPollLimit(new AtomicLong(0));
        return service;
        }

    @Test
    public void shouldOrderBackupQuorumWithWritesAndLifecycleActions() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = new Service();
            service.requireCommit = requireCommit;
            var manager = mock(com.tangosol.persistence.journal.JournalPersistenceManager.class);
            var store = mock(com.oracle.coherence.persistence.PersistentStore.class);
            when(service.persistence.getBackupManager()).thenReturn(manager);
            when(store.isOpen()).thenReturn(true);
            service.control(0).setPersistentBackupStore(store);
            var first = new com.tangosol.util.Binary(new byte[]{1});
            var second = new com.tangosol.util.Binary(new byte[]{2});
            doAnswer(call ->
                {
                service.writes.add("quorum:" + call.getArgument(2));
                return null;
                }).when(store).store(anyLong(), any(), any(), any());

            service.single(0, 1).onReceived();
            service.persistBackupQuorum(first);
            service.persistBackupQuorum(second);
            new Runnable()
                {
                public void run()
                    {
                    if (!service.deferBackupAction(0, this))
                        service.writes.add("lifecycle");
                    }
                }.run();
            assertEquals(1, service.workers.size());
            service.drain();
            assertEquals(List.of("0:1", "quorum:" + first, "quorum:" + second, "lifecycle"), service.writes);
            assertEquals(1, service.version(0));
            assertFalse(service.pending(0));
            }
        }

    @Test
    public void shouldNotPersistQuorumToReleasedBackup() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = new Service();
            service.requireCommit = requireCommit;
            var store = mock(com.oracle.coherence.persistence.PersistentStore.class);
            when(service.persistence.getBackupManager()).thenReturn(
                    mock(com.tangosol.persistence.journal.JournalPersistenceManager.class));
            when(store.isOpen()).thenReturn(true);
            service.control(0).setPersistentBackupStore(store);
            service.single(0, 1).onReceived();
            service.deferBackupAction(0, () -> service.controls.remove(0));
            service.persistBackupQuorum(new com.tangosol.util.Binary(new byte[]{1}));
            service.drain();
            verifyNoInteractions(store);
            assertEquals(List.of("0:1"), service.writes);
            }
        }

    @Test
    public void shouldKeepEarlyReplyByDefault()
        {
        Service service = new Service();
        var single = service.single(0, 1);
        var multi = service.multi(1, 1, 2, 1);
        single.onReceived();
        multi.onReceived();
        verify(single).forwardOrReply(single);
        verify(multi).forwardOrReply(multi);
        assertTrue(service.writes.isEmpty());
        }

    @Test
    public void shouldConfirmOnlyAfterWorkerAndVersionPublication() throws Exception
        {
        Service service = new Service();
        service.requireCommit = true;
        var single = service.single(0, 1);
        doAnswer(call ->
            {
            assertEquals(1, service.version(0));
            assertEquals(List.of("0:1"), service.published);
            return null;
            }).when(single).forwardOrReply(single);
        single.onReceived();
        service.runWorker();
        verify(single, never()).forwardOrReply(any());
        service.complete();
        var order = inOrder(single);
        order.verify(single).recordJournalCommit(1);
        order.verify(single).forwardOrReply(single);
        }

    @Test
    public void shouldWaitForLastDeferredSliceBeforeReplying() throws Exception
        {
        Service service = new Service();
        service.requireCommit = true;
        var multi = service.multi(0, 1, 1, 2);
        multi.onReceived();
        service.drain();
        assertEquals(1, service.version(0));
        assertEquals(0, service.version(1));
        verify(multi, never()).forwardOrReply(any());
        assertNull(((PartitionedCache.Response) multi.instantiateResponse()).getValue());

        service.single(1, 1).onReceived();
        service.runWorker();
        service.complete();
        service.runWorker();
        verify(multi, never()).forwardOrReply(any());
        service.complete();
        verify(multi).forwardOrReply(multi);
        assertEquals(2, service.version(1));
        assertEquals(1, ((PartitionedCache.Response) multi.instantiateResponse()).getValue());
        multi.rejectJournalCommit();
        assertNull(((PartitionedCache.Response) multi.instantiateResponse()).getValue());
        }

    @Test
    public void shouldNotConfirmFailedOrStaleWrites() throws Exception
        {
        Service service = new Service();
        service.requireCommit = true;
        var stale = service.single(0, 1);
        stale.onReceived();
        service.runWorker();
        service.ownershipVersion++;
        service.complete();
        verify(stale, never()).recordJournalCommit(anyInt());
        verify(stale).forwardOrReply(stale);

        var failed = service.multi(1, 1, 2, 1);
        service.failure = new PersistenceException("injected sync failure");
        failed.onReceived();
        service.drain();
        verify(failed, never()).forwardOrReply(any());
        verify(failed, never()).recordJournalCommit(anyInt());
        }

    @Test
    public void shouldRequireExplicitConfirmationForEveryBackup()
        {
        var poll = new Poll();
        var request = new BackupRequest()
            {
            @Override public com.tangosol.coherence.component.net.Poll getRequestPoll() {return poll;}
            };
        assertFalse(request.isJournalCommitMissing());
        request.requireJournalCommits(2);
        assertTrue(request.isJournalCommitMissing());
        var response = new PartitionedCache.Response();
        poll.setResult(response);
        assertTrue(request.isJournalCommitMissing());
        response.setValue(1);
        assertTrue(request.isJournalCommitMissing());
        response.setValue(2);
        assertFalse(request.isJournalCommitMissing());
        response.setResult(PartitionedCache.Response.RESULT_FAILURE);
        assertTrue(request.isJournalCommitMissing());
        }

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
    public void shouldAdvanceAllDeferredQueuesBeforeReplayingMultiPartitionBackup() throws Exception
        {
        Service service = new Service();
        service.requireCommit = true;

        // Both requests are waiting for version 1. The multi is held only by
        // partition 0 and will need to defer again on partition 1 for version 3.
        var multi  = service.multi(0, 2, 1, 3);
        var single = service.single(1, 2);
        multi.onReceived();
        single.onReceived();

        // Completing both versions together must not allow the replay on
        // partition 0 to overwrite the queued version 2 on partition 1.
        service.multi(0, 1, 1, 1).onReceived();
        service.drain();

        assertEquals(List.of("0:1", "1:1", "0:2", "1:2", "1:3"), service.writes);
        assertEquals(service.writes, service.published);
        assertEquals(2L, service.version(0));
        assertEquals(3L, service.version(1));
        verify(single).forwardOrReply(single);
        verify(multi).forwardOrReply(multi);
        }

    @Test
    public void shouldAdvanceDeferredGapBeforeReplayingMultiPartitionBackup() throws Exception
        {
        Service service = new Service();

        // Partition 1 has a hole before version 3. Its queue must advance
        // even though completing version 1 cannot make a request ready yet.
        var multi = service.multi(0, 2, 1, 4);
        multi.onReceived();
        service.single(1, 3).onReceived();
        service.multi(0, 1, 1, 1).onReceived();
        service.drain();

        assertEquals(List.of("0:1", "1:1", "0:2"), service.writes);
        verify(multi, never()).forwardOrReply(any());

        service.single(1, 2).onReceived();
        service.drain();

        assertEquals(List.of("0:1", "1:1", "0:2", "1:2", "1:3", "1:4"), service.writes);
        assertEquals(service.writes, service.published);
        assertEquals(4L, service.version(1));
        verify(multi).forwardOrReply(multi);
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
    public void shouldRetainBackupCreationGuidAcrossPrimaryOnlyHandoff()
        {
        int[][] assignments = {{2, 1}, {2, 1}, {2, 1}};
        Service service = new Service()
            {
            @Override public int[][] getPartitionAssignments() {return assignments;}
            @Override protected int[][] assignPartitionOwner(int part, int backup, int owner)
                {
                assignments[part][backup] = owner;
                return assignments;
                }
            };
        service.setBackupCount(1);
        service.setOwnershipVersion(0, 2);
        when(service.members.getMember(1)).thenReturn(service.member);
        when(service.members.getMember(3)).thenReturn(mock(Member.class));
        var store = mock(com.oracle.coherence.persistence.PersistentStore.class);
        when(store.getId()).thenReturn("0-3-a-1");
        when(store.isOpen()).thenReturn(true);
        Control control = service.control(0);
        control.setPersistentBackupStore(store);
        assertSame(store, control.ensurePersistentStore(null, false, true));

        VersionedOwnership previous = new VersionedOwnership(1, 2);
        previous.setOwner(0, 2);
        previous.setOwner(1, 1);
        VersionedOwnership updated = new VersionedOwnership(1, 4);
        updated.setOwner(0, 3);
        updated.setOwner(1, 1);
        var event = mock(com.tangosol.util.MapEvent.class);
        when(event.getKey()).thenReturn(0);
        when(event.getOldValue()).thenReturn(previous);
        when(event.getNewValue()).thenReturn(updated);
        service.onPartitionConfigUpdate(event);

        assertEquals(3, assignments[0][0]);
        assertEquals(1, assignments[0][1]);
        assertEquals(4, service.getOwnershipVersion(0));
        assertSame(store, control.ensurePersistentStore(null, false, true));
        assertSame(store, control.ensureOpenPersistentStore(null, false, true));
        assertEquals("0-3-a-1", store.getId());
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
    public void shouldWaitForDeferredTransferBeforeRejectingSingleBackup() throws Exception
        {
        Service service = new Service();
        service.controls.remove(1);
        service.single(0, 1).onReceived();
        assertTrue(service.deferBackupAction((PartitionSet) null,
                () -> service.controls.put(1, new Control(service, 1))));
        BackupSingleRequest request = service.single(1, 1);
        when(request.getService()).thenReturn(service);
        when(request.isConfirmed()).thenReturn(true);
        doCallRealMethod().when(request).onReceived();
        request.onReceived();
        verify(request, never()).forwardOrReply(any());
        service.drain();
        assertEquals(1, service.version(1));
        verify(request).forwardOrReply(request);
        }

    @Test
    public void shouldWaitForDeferredTransferBeforeRejectingMultiBackup() throws Exception
        {
        Service service = new Service();
        service.controls.remove(1);
        service.controls.remove(2);
        service.single(0, 1).onReceived();
        assertTrue(service.deferBackupAction((PartitionSet) null, () ->
            {
            service.controls.put(1, new Control(service, 1));
            service.controls.put(2, new Control(service, 2));
            }));
        BackupMultiRequest request = service.multi(1, 1, 2, 1);
        request.setConfirmed(true);
        doCallRealMethod().when(request).onReceived();
        request.onReceived();
        verify(request, never()).forwardOrReply(any());
        service.drain();
        assertEquals(1, service.version(1));
        assertEquals(1, service.version(2));
        verify(request).forwardOrReply(request);
        }

    @Test
    public void shouldCompleteBackupWhileGracefullyRetiring() throws Exception
        {
        Service service = new Service();
        service.stopping = true;
        service.single(0, 1).onReceived();
        service.single(0, 2).onReceived();
        service.drain();
        assertEquals(2, service.version(0));
        assertEquals(List.of("0:1", "0:2"), service.published);
        }

    @Test
    public void shouldDrainLifecycleActionsWhileGracefullyRetiring() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        List<Long> observed = new ArrayList<>();
        assertTrue(service.deferBackupAction((PartitionSet) null, () -> observed.add(service.version(0))));
        service.stopping = true;
        service.drain();
        assertEquals(List.of(1L), observed);
        }

    @Test
    public void shouldReleaseExpectedAndGapRequestsExactlyOnce()
        {
        Service service = new Service();
        Control old = service.control(0);
        BackupSingleRequest expected = service.single(0, 1);
        BackupSingleRequest gap = service.single(0, 3);
        for (BackupSingleRequest request : List.of(expected, gap))
            {
            when(request.getService()).thenReturn(service);
            when(request.isConfirmed()).thenReturn(true);
            doCallRealMethod().when(request).onReceived();
            }
        old.setDeferredBackup(expected);
        old.getDeferredBackups().add(null);
        old.getDeferredBackups().add(gap);
        service.releasePartitionControl(0);
        service.releasePartitionControl(0);
        assertNull(old.getDeferredBackup());
        assertTrue(old.getDeferredBackups().isEmpty());
        verify(expected, never()).forwardOrReply(any());
        verify(gap, never()).forwardOrReply(any());
        assertEquals(1, service.completions.size());
        service.complete();
        verify(expected).forwardOrReply(expected);
        verify(gap).forwardOrReply(gap);
        assertTrue(service.workers.isEmpty());
        assertTrue(service.writes.isEmpty());
        }

    @Test
    public void shouldRetainOtherPartitionGapWhenOneBackupIsReleased() throws Exception
        {
        Service service = new Service();
        BackupMultiRequest request = service.multi(0, 2, 1, 2);
        request.setConfirmed(true);
        doCallRealMethod().when(request).onReceived();
        request.onReceived();
        Control old = service.control(0);
        assertTrue(old.getDeferredBackups().contains(request));

        service.releasePartitionControl(0);
        service.complete();
        assertTrue(old.getDeferredBackups().isEmpty());
        assertTrue(service.control(1).getDeferredBackups().contains(request));
        verify(request, never()).forwardOrReply(any());
        service.single(1, 1).onReceived();
        service.drain();
        assertEquals(List.of("1:1", "1:2"), service.writes);
        assertEquals(2, service.version(1));
        verify(request).forwardOrReply(request);
        }

    @Test
    public void shouldIgnoreRepeatedCompletionWhileRetiring() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        Runnable completion = service.completions.remove();
        service.stopping = true;
        completion.run();
        completion.run();
        assertEquals(1, service.version(0));
        assertEquals(List.of("0:1"), service.published);
        }

    @Test
    public void shouldRecheckGapRequestAfterBackupRelease() throws Exception
        {
        Service service = new Service();
        BackupMultiRequest request = service.multi(0, 2, 1, 1);
        request.onReceived();
        service.drain();
        assertEquals(0, service.version(0));
        assertEquals(1, service.version(1));
        verify(request, never()).forwardOrReply(any());

        // use the real ownership check when the deferred request is released
        doCallRealMethod().when(request).onReceived();
        request.setConfirmed(true);
        var release = mock(PartitionedService.BackupAssignment.class);
        when(release.getPartition()).thenReturn(0);
        when(release.getStore()).thenReturn(1);
        when(release.isRelease()).thenReturn(true);
        when(release.getFromMember()).thenReturn(service.member);
        when(release.getNewBackupOwner()).thenReturn(3);
        service.onBackupAssignment(release);

        assertNull(service.getPartitionControl(0));
        verify(request, never()).forwardOrReply(any());
        service.complete();
        verify(request).forwardOrReply(request);
        assertEquals(List.of("1:1"), service.writes);
        }

    @Test
    public void shouldNotPublishAfterServiceStops() throws Exception
        {
        Service service = new Service();
        service.single(0, 1).onReceived();
        service.runWorker();
        service.stopped = true;
        service.complete();
        assertEquals(0, service.version(0));
        assertTrue(service.published.isEmpty());
        }

    @Test
    public void shouldDiscardMissingExpiryBaseOnServiceCompletion() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = new Service();
            service.requireCommit = requireCommit;
            var manager = mock(com.tangosol.persistence.journal.JournalPersistenceManager.class);
            when(service.persistence.getBackupManager()).thenReturn(manager);
            doAnswer(call ->
                {
                call.<Runnable>getArgument(0).run();
                return null;
                }).when(manager).runWithSynchronousWrites(any());
            service.journal = mock(Storage.class);
            when(service.journal.isPersistentBackup()).thenReturn(true);
            when(service.journal.getCanonicalKey(Binary.TRUE)).thenReturn(Binary.TRUE);
            when(service.journal.getBackupMap()).thenReturn(Collections.emptyMap());
            var request = mock(PartitionedCache.BackupSingleRequest.class);
            when(request.getPartition()).thenReturn(0);
            when(request.getPartitionVersion()).thenReturn(1L);
            when(request.getKey()).thenReturn(Binary.TRUE);
            when(request.getValue()).thenReturn(new ExpiryDelta(60000));

            Control control = service.control(0);
            service.processBackup(request);
            service.runWorker();
            assertNull(control.invalidatedOn);
            assertSame(control, service.control(0));
            service.complete();

            assertNull(service.handled);
            assertSame(Thread.currentThread(), control.invalidatedOn);
            assertNull(service.control(0));
            assertEquals(0L, control.getVersionCounter().get());
            assertFalse(service.pending(0));
            verify(request, never()).recordJournalCommit(anyInt());
            verify(request).forwardOrReply(request);
            }
        }

    @Test
    public void shouldPublishOnlyValidPartitionsInWorkerBatch() throws Exception
        {
        for (boolean requireCommit : new boolean[] {false, true})
            {
            Service service = new Service();
            service.requireCommit = requireCommit;
            Control failed = service.control(0);
            var request = service.multi(0, 1, 1, 1);
            request.onReceived();
            service.runWorker();
            failed.invalidateBackup();
            service.complete();

            assertNull(service.handled);
            assertNull(service.control(0));
            assertEquals(0L, failed.getVersionCounter().get());
            assertEquals(1L, service.version(1));
            assertFalse(service.pending(0));
            assertFalse(service.pending(1));
            verify(request).forwardOrReply(request);
            assertNull(((PartitionedCache.Response) request.instantiateResponse()).getValue());
            if (requireCommit)
                {
                verify(request).rejectJournalCommit();
                verify(request).recordJournalCommit(1);
                }
            }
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
            if (journal != null)
                {
                return super.createBackupOperation(request, skip);
                }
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

        @Override protected boolean isJournalBackupRequired() {return requireCommit;}
        @Override public Message instantiateMessage(String name)
            {
            if ("Response".equals(name)) return new PartitionedCache.Response();
            return super.instantiateMessage(name);
            }
        @Override protected void dispatchBackupOperation(Runnable operation) {workers.add(operation);}
        @Override protected void onBackupOperationFailure(Throwable error)
            {
            handled = error;
            if (stopOnFailure) super.onBackupOperationFailure(error);
            }
        @Override public void stop() {stopped = true;}
        @Override public Continuations getContinuations() {return continuations;}
        @Override public PersistenceControl getPersistenceControl() {return persistence;}
        @Override public int getPartitionCount() {return 17;}
        @Override public boolean isOwnershipEnabled() {return journal != null;}
        @Override public Storage getKnownStorage(long cacheId) {return journal;}
        @Override public void discardBackupOwnership(int part) {releasePartitionControl(part);}
        Storage journal;
        @Override public PartitionSet getOwnedPartitions(com.tangosol.net.Member member) {return new PartitionSet(17);}
        @Override public PartitionedService.PartitionControl[] getPartitionControl() {return new PartitionedService.PartitionControl[17];}
        @Override public com.tangosol.util.LongArray getStorageArray() {return new com.tangosol.util.SparseArray();}

        @Override public int getOwnershipVersion(int part) {return ownershipVersion;}
        @Override public void setOwnershipVersion(int part, int version) {ownershipVersion = version;}
        @Override public void onPrimaryOwnershipChanged(int part) {}
        @Override public boolean isBackupOwner(int part) {return controls.containsKey(part);}
        @Override public Control getPartitionControl(int part) {return controls.get(part);}
        @Override protected void setPartitionControl(int part, PartitionedService.PartitionControl control)
            {if (control == null) controls.remove(part); else controls.put(part, (Control) control);}
        @Override public int getServiceState() {return stopped ? SERVICE_STOPPED : stopping ? SERVICE_STOPPING : SERVICE_STARTED;}
        @Override public Member getThisMember() {return member;}
        @Override public ServiceMemberSet getServiceMemberSet() {return members;}
        @Override public int[][] getPartitionAssignments() {return new int[][] {{2, 1}, {2, 1}, {2, 1}};}
        @Override public VersionedOwnership getPartitionConfig(int part) {return new VersionedOwnership(1, 1);}
        @Override protected void releasePartition(int part, int backup) {released++;}
        @Override protected int[][] assignPartitionOwner(int part, int backup, int owner) {return getPartitionAssignments();}

        void polls(com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.PollArray polls) {setPollArray(polls);}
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
        final PersistenceControl persistence = mock(PersistenceControl.class);
        final Member member = mock(Member.class);
        final ServiceMemberSet members = mock(ServiceMemberSet.class);
        Runnable block;
        PersistenceException failure;
        Throwable handled;
        boolean stopOnFailure;
        boolean requireCommit;
        boolean stopping;
        boolean stopped;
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
        @Override public void invalidateBackup()
            {
            invalidatedOn = Thread.currentThread();
            super.invalidateBackup();
            }
        Thread invalidatedOn;
        final Service service;
        }
    }
