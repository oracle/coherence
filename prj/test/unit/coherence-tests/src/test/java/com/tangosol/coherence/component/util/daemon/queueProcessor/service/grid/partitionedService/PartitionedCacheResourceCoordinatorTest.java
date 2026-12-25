/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.util.BMEventFabric.EventHolder;
import com.tangosol.internal.util.BMEventFabric.EventQueue;
import com.tangosol.net.internal.StorageVersion;
import com.tangosol.util.Binary;
import com.tangosol.util.MapEvent;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.util.SegmentedConcurrentMap;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.tangosol.util.ConcurrentMap;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Tests for {@link PartitionedCache.ResourceCoordinator}.
 *
 * @author Aleks Seovic  2026.04.10
 * @since 26.04
 */
public class PartitionedCacheResourceCoordinatorTest
    {
    @Test
    public void shouldInstantiateSegmentedConcurrentMap()
        {
        PartitionedCache.ResourceCoordinator coordinator = new PartitionedCache.ResourceCoordinator();
        ConcurrentMap                        map         = coordinator.instantiateControlMap();

        assertTrue(map instanceof SegmentedConcurrentMap);
        }

    @Test
    public void shouldSupportResourceControlLockingViaInstantiatedMap()
        {
        PartitionedCache.ResourceCoordinator coordinator = new PartitionedCache.ResourceCoordinator();
        ConcurrentMap                        map         = coordinator.instantiateControlMap();

        assertTrue(map.lock("key", -1L));
        assertTrue(map.unlock("key"));

        assertTrue(map.lock(ConcurrentMap.LOCK_ALL, -1L));
        assertTrue(map.lock("key", 0L));
        assertTrue(map.unlock("key"));
        assertTrue(map.unlock(ConcurrentMap.LOCK_ALL));
        }
    @Test
    public void shouldRetireObsoleteEventsWithoutPublishing()
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row1 = f.coordinator.instantiateEventQueue(true);
        EventQueue row2 = f.coordinator.instantiateEventQueue(true);
        EventHolder first = f.event(status, row1, true);
        EventHolder second = f.event(status, row2, true);
        Storage.EntryStatus other = f.status(2, 2);
        EventHolder unrelated = f.event(other, row1, true);

        discard(f, first);
        assertSame(second, status.getEventQueue().getFirstEvent());
        assertSame(unrelated, row1.getFirstEvent());
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        assertTrue(status.isActive());
        assertFalse(status.hasEvent(first.getEvent()));
        assertTrue(status.hasEvent(second.getEvent()));

        discard(f, second);
        assertTrue(row2.isEmpty());
        assertTrue(status.getEventQueue().isEmpty());
        assertFalse(status.isActive());
        assertNull(f.storage.getEntryStatusMap().get(status.getKey()));
        assertSame(other, f.storage.getEntryStatusMap().get(other.getKey()));
        assertEquals(2L, f.storage.getVersion().getCommittedVersion());
        assertEquals(0, f.coordinator.processed);
        }

    @Test
    public void shouldNotCommitExpiryOnlyOrRetryMarkers()
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder expiry = f.event(status, row, false);
        EventHolder marker = f.coordinator.getEventFabric().createEventHolder(status, null, 2);
        f.coordinator.getEventFabric().add(marker, row, status.getEventQueue());

        discard(f, expiry);
        discard(f, marker);
        assertTrue(row.isEmpty());
        assertNull(f.storage.getEntryStatusMap().get(status.getKey()));
        assertEquals(0L, f.storage.getVersion().getSubmittedVersion());
        assertEquals(0L, f.storage.getVersion().getCommittedVersion());
        }

    @Test
    public void shouldPreserveReplacementStatus()
        {
        Fixture f = new Fixture();
        Storage.EntryStatus old = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(old, row, true);
        Storage.EntryStatus replacement = f.status(1, 1);

        discard(f, holder);

        assertSame(replacement, f.storage.getEntryStatusMap().get(old.getKey()));
        assertTrue(replacement.isActive());
        assertFalse(old.isActive());
        assertTrue(row.isEmpty());
        }

    @Test
    public void shouldPreserveWorkAppendedToTheSameKey()
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder first = f.event(status, row, true);
        EventHolder later = f.event(status, row, true);

        discard(f, first);

        assertSame(later, row.getFirstEvent());
        assertSame(later, row.getLastEvent());
        assertSame(later, status.getEventQueue().getFirstEvent());
        assertNull(later.getPrevByKey());
        assertNull(later.getPrevByThread());
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        assertSame(status, f.storage.getEntryStatusMap().get(status.getKey()));
        }

    @Test
    public void shouldNotDiscardLockContentionWhileStillPrimary()
        {
        Fixture f = new Fixture();
        when(f.service.isPrimaryOwner(1)).thenReturn(true);
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);

        f.coordinator.processEvent(holder);

        assertEquals(1, f.coordinator.processed);
        assertSame(holder, row.getFirstEvent());
        assertEquals(0L, f.storage.getVersion().getCommittedVersion());
        }

    @Test
    public void shouldCompleteSubmissionOnlyOnceAfterPartialProcessing() throws Exception
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);
        Method commit = PartitionedCache.ResourceCoordinator.class.getDeclaredMethod(
                "commitEventVersion", EventHolder.class, Storage.EntryStatus.class, Storage.class);
        commit.setAccessible(true);
        commit.invoke(f.coordinator, holder, status, f.storage);

        discard(f, holder);

        assertTrue(row.isEmpty());
        assertEquals(1L, f.storage.getVersion().getSubmittedVersion());
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        assertEquals(1L, f.storage.getVersion().waitForPendingCommit(1));
        }

    @Test
    public void shouldCompleteSubmissionAfterRawEventsHaveBeenDetached()
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);
        status.setMapEventsRaw(null);

        discard(f, holder);

        assertTrue(row.isEmpty());
        assertEquals(1L, f.storage.getVersion().getSubmittedVersion());
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        }

    @Test(timeout = 10000)
    public void shouldWaitForRowDrainBeforeRetiringPartition() throws Exception
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        Storage.EntryStatus other = f.status(2, 2);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder obsolete = f.event(status, row, true);
        EventHolder unrelated = f.event(other, row, true);
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<Void> retired = new CompletableFuture<>();
        assertTrue(row.lock(-1));
        Thread thread = new Thread(() ->
            {
            started.countDown();
            try { retire(f, 1); retired.complete(null); }
            catch (Throwable e) { retired.completeExceptionally(e); }
            });
        thread.start();
        try
            {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.WAITING
                    && thread.getState() != Thread.State.TIMED_WAITING && !retired.isDone()
                    && System.nanoTime() < deadline)
                {
                Thread.yield();
                }
            assertFalse("partition retirement must wait for the row lock", retired.isDone());
            assertSame(obsolete, row.getFirstEvent());
            }
        finally { row.unlock(); }
        retired.get(5, TimeUnit.SECONDS);

        assertSame(unrelated, row.getFirstEvent());
        assertSame(unrelated, row.getLastEvent());
        assertNull(f.storage.getEntryStatusMap().get(status.getKey()));
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        }

    @Test
    public void shouldRetireAllRowsOfOnlyTheReleasedPartition() throws Exception
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        Storage.EntryStatus other = f.status(2, 2);
        EventQueue row1 = f.coordinator.instantiateEventQueue(true);
        EventQueue row2 = f.coordinator.instantiateEventQueue(true);
        f.event(status, row1, true);
        f.event(status, row2, true);
        EventHolder unrelated = f.event(other, row1, true);

        retire(f, 1);
        retire(f, 1);

        assertTrue(row2.isEmpty());
        assertSame(unrelated, row1.getFirstEvent());
        assertEquals(1, f.storage.getEntryStatusMap().size());
        assertEquals(2L, f.storage.getVersion().getCommittedVersion());
        assertEquals(2L, f.storage.getVersion().waitForPendingCommit(1));
        }

    @Test
    public void shouldLeaveManagedStatusToItsOwner() throws Exception
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        status.setManaged(true);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);

        retire(f, 1);

        assertSame(holder, row.getFirstEvent());
        assertSame(status, f.storage.getEntryStatusMap().get(status.getKey()));
        assertEquals(0L, f.storage.getVersion().getCommittedVersion());
        }

    @Test
    public void shouldKeepObservationsUntilTransferOutcomeIsKnown() throws Exception
        {
        Fixture f = new Fixture();
        Storage.EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);

        assertTrue(f.coordinator.processEvent(holder));
        assertSame(holder, row.getFirstEvent());
        assertTrue(status.hasEvent(holder.getEvent()));
        assertEquals(0L, f.storage.getVersion().getCommittedVersion());
        assertEquals(0, f.coordinator.processed);

        // rollback may restore primary ownership, so the observation must still be available
        when(f.service.isPrimaryOwner(1)).thenReturn(true);
        f.coordinator.processEvent(holder);
        assertEquals(1, f.coordinator.processed);
        }

    private static void discard(Fixture f, EventHolder holder)
        {
        f.coordinator.discardEvent(holder, (Storage.EntryStatus) holder.getStatus(), f.storage);
        }

    private static void retire(Fixture f, int partition) throws Exception
        {
        Method method = PartitionedCache.ResourceCoordinator.class.getDeclaredMethod(
                "discardPartitionEvents", Storage.class, int.class);
        method.setAccessible(true);
        method.invoke(f.coordinator, f.storage, partition);
        }

    private static class Fixture
        {
        Fixture()
            {
            when(service.isConcurrent()).thenReturn(true);
            }

        Storage.EntryStatus status(int key, int partition)
            {
            Binary binary = new Binary(new byte[] {(byte) key});
            Storage.EntryStatus status = Storage.EntryStatus.instantiateStatus(binary);
            storage._linkChild(status);
            status.setPartition(partition);
            status.setActive(true);
            storage.getEntryStatusMap().put(binary, status);
            return status;
            }

        EventHolder event(Storage.EntryStatus status, EventQueue row, boolean submitted)
            {
            MapEvent event = new MapEvent(new ObservableHashMap(), MapEvent.ENTRY_UPDATED,
                    status.getKey(), Binary.EMPTY, Binary.EMPTY);
            if (submitted)
                {
                event = event.with(status.getPartition(), storage.getVersion().submit(status.getPartition()));
                status.addRawMapEvent(event);
                }
            EventHolder holder = coordinator.getEventFabric().createEventHolder(status, event,
                    coordinator.getIdCounter().incrementAndGet());
            holder.setVersionSubmitted(submitted);
            coordinator.getEventFabric().add(holder, row, status.getEventQueue());
            return holder;
            }

        final PartitionedCache service = mock(PartitionedCache.class);
        final TestCoordinator coordinator = new TestCoordinator(service);
        final TestStorage storage = new TestStorage(coordinator);
        }

    private static class TestStorage extends Storage
        {
        TestStorage(TestCoordinator coordinator)
            {
            super(null, null, false);
            this.coordinator = coordinator;
            setEntryStatusMap(new ConcurrentHashMap());
            setVersion(new StorageVersion());
            }

        @Override
        public PartitionedCache.ResourceCoordinator getResourceCoordinator()
            {
            return coordinator;
            }

        private final TestCoordinator coordinator;
        }

    private static class TestCoordinator extends PartitionedCache.ResourceCoordinator
        {
        TestCoordinator(PartitionedCache service)
            {
            this.service = service;
            }

        @Override
        public PartitionedCache getService()
            {
            return service;
            }

        @Override
        protected boolean processEventLocked(EventHolder holder, PartitionedCache service,
                Storage.EntryStatus status, Storage storage, Binary key, boolean outOfBand)
            {
            processed++;
            return true;
            }

        private final PartitionedCache service;
        int processed;
        }
    }
