/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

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
 * Tests for {@link PartitionedCache$ResourceCoordinator}.
 *
 * @author Aleks Seovic  2026.04.10
 * @since 26.04
 */
public class PartitionedCacheResourceCoordinatorTest
    {
    @Test
    public void shouldInstantiateSegmentedConcurrentMap()
        {
        PartitionedCache$ResourceCoordinator coordinator = new PartitionedCache$ResourceCoordinator();
        ConcurrentMap                        map         = coordinator.instantiateControlMap();

        assertTrue(map instanceof SegmentedConcurrentMap);
        }

    @Test
    public void shouldSupportResourceControlLockingViaInstantiatedMap()
        {
        PartitionedCache$ResourceCoordinator coordinator = new PartitionedCache$ResourceCoordinator();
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
        EventQueue row1 = f.coordinator.instantiateEventQueue(true);
        EventQueue row2 = f.coordinator.instantiateEventQueue(true);
        EventHolder first = f.event(status, row1, true);
        EventHolder second = f.event(status, row2, true);
        PartitionedCache$Storage$EntryStatus other = f.status(2, 2);
        EventHolder unrelated = f.event(other, row1, true);

        discard(f, first);
        assertSame(second, status.getEventQueue().getFirstEvent());
        assertSame(unrelated, row1.getFirstEvent());
        assertEquals(1L, f.storage.getVersion().getCommittedVersion());
        assertTrue(status.isActive());
        assertFalse(hasEvent(status, first.getEvent()));
        assertTrue(hasEvent(status, second.getEvent()));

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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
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
        PartitionedCache$Storage$EntryStatus old = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(old, row, true);
        PartitionedCache$Storage$EntryStatus replacement = f.status(1, 1);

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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);
        Method commit = PartitionedCache$ResourceCoordinator.class.getDeclaredMethod(
                "commitEventVersion", EventHolder.class, PartitionedCache$Storage$EntryStatus.class, PartitionedCache$Storage.class);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
        PartitionedCache$Storage$EntryStatus other = f.status(2, 2);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
        PartitionedCache$Storage$EntryStatus other = f.status(2, 2);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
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
        PartitionedCache$Storage$EntryStatus status = f.status(1, 1);
        EventQueue row = f.coordinator.instantiateEventQueue(true);
        EventHolder holder = f.event(status, row, true);

        assertTrue(f.coordinator.processEvent(holder));
        assertSame(holder, row.getFirstEvent());
        assertTrue(hasEvent(status, holder.getEvent()));
        assertEquals(0L, f.storage.getVersion().getCommittedVersion());
        assertEquals(0, f.coordinator.processed);

        // rollback may restore primary ownership, so the observation must still be available
        when(f.service.isPrimaryOwner(1)).thenReturn(true);
        f.coordinator.processEvent(holder);
        assertEquals(1, f.coordinator.processed);
        }

    @Test
    public void shouldFinishGlobalIndexWithForwardMap() throws Exception
        {
        finishGlobalIndex(true);
        }

    @Test
    public void shouldFinishGlobalIndexWithoutForwardMap() throws Exception
        {
        finishGlobalIndex(false);
        }

    private void finishGlobalIndex(boolean forward) throws Exception
        {
        Fixture f = new Fixture();
        PartitionedCache$Storage storage = mock(PartitionedCache$Storage.class);
        PartitionedCache$Storage$EntryStatus status = mock(PartitionedCache$Storage$EntryStatus.class);
        PartitionedCache$Storage$BinaryEntry entry = mock(PartitionedCache$Storage$BinaryEntry.class);
        Binary key = new Binary(new byte[] {1});
        Binary blue = new Binary(new byte[] {2});
        Binary green = new Binary(new byte[] {3});
        java.util.concurrent.atomic.AtomicReference<Binary> old = new java.util.concurrent.atomic.AtomicReference<>(blue);
        java.util.concurrent.atomic.AtomicReference<Binary> value = new java.util.concurrent.atomic.AtomicReference<>(blue);
        com.tangosol.util.SimpleMapIndex index = new com.tangosol.util.SimpleMapIndex(
                com.tangosol.util.extractor.IdentityExtractor.INSTANCE, false, null, false, null)
            { { initialize(forward); } };
        when(storage.isIndexed()).thenReturn(true);
        when(status.getReadOnlyEntry()).thenReturn(entry);
        when(entry.getKey()).thenReturn(key);
        when(entry.getBinaryKey()).thenReturn(key);
        when(entry.getValue()).thenAnswer(call -> value.get());
        when(entry.getOriginalValue()).thenAnswer(call -> old.get());
        when(entry.isOriginalPresent()).thenAnswer(call -> old.get() != null);
        when(entry.getBinaryValue()).thenAnswer(call -> value.get());
        when(entry.isPresent()).thenAnswer(call -> value.get() != null);
        doAnswer(call -> { old.set(call.getArgument(0)); return null; }).when(entry).updateOriginalBinaryValue(any());
        doAnswer(call -> { value.set(call.getArgument(0)); return null; }).when(entry).updateBinaryValue(any(), anyBoolean());
        when(storage.updateIndex(anyInt(), same(entry), isNull())).thenAnswer(call ->
            {
            switch ((Integer) call.getArgument(0))
                {
                case MapEvent.ENTRY_UPDATED: index.update(entry); break;
                case MapEvent.ENTRY_DELETED: index.delete(entry); break;
                default: fail("Unexpected index event");
                }
            return null;
            });
        index.insert(entry);
        assertEquals(java.util.Collections.singleton(key), index.getIndexContents().get(blue));
        for (MapEvent event : new MapEvent[] {
                new MapEvent(new ObservableHashMap(), MapEvent.ENTRY_UPDATED, key, blue, green),
                new MapEvent(new ObservableHashMap(), MapEvent.ENTRY_DELETED, key, green, null)})
            {
            EventHolder holder = f.coordinator.getEventFabric().createEventHolder(status, event, 1L);
            holder.setVersionSubmitted(true);
            f.coordinator.processDiscardedEventIndex(holder, status, storage);
            }
        assertTrue(index.getIndexContents().isEmpty());
        verify(storage).updateIndex(eq(MapEvent.ENTRY_UPDATED), same(entry), isNull());
        verify(storage).updateIndex(eq(MapEvent.ENTRY_DELETED), same(entry), isNull());
        assertEquals(0, f.coordinator.processed);
        }

    @Test
    public void shouldNotRepeatCommittedOrExpiryOnlyIndexUpdates()
        {
        Fixture f = new Fixture();
        PartitionedCache$Storage storage = mock(PartitionedCache$Storage.class);
        PartitionedCache$Storage$EntryStatus status = mock(PartitionedCache$Storage$EntryStatus.class);
        when(storage.isIndexed()).thenReturn(true);
        EventHolder holder = f.coordinator.getEventFabric().createEventHolder(status,
                new MapEvent(new ObservableHashMap(), MapEvent.ENTRY_UPDATED, new Binary(), new Binary(), new Binary()), 1L);
        f.coordinator.processDiscardedEventIndex(holder, status, storage);
        holder.setVersionSubmitted(true);
        holder.setVersionCommitted(true);
        f.coordinator.processDiscardedEventIndex(holder, status, storage);
        EventHolder marker = f.coordinator.getEventFabric().createEventHolder(status, null, 2L);
        f.coordinator.processDiscardedEventIndex(marker, status, storage);
        verifyNoInteractions(status);
        verify(storage, never()).updateIndex(anyInt(), any(PartitionedCache$Storage$BinaryEntry.class), any());
        }

    private static boolean hasEvent(PartitionedCache$Storage$EntryStatus status, MapEvent event)
        {
        com.tangosol.util.LongArray raw = status.getMapEventsRaw();
        if (raw != null)
            {
            for (com.tangosol.util.LongArray.Iterator iterator = raw.iterator(); iterator.hasNext(); )
                {
                if (iterator.next() == event) { return true; }
                }
            }
        return false;
        }

    private static void discard(Fixture f, EventHolder holder)
        {
        f.coordinator.discardEvent(holder, (PartitionedCache$Storage$EntryStatus) holder.getStatus(), f.storage);
        }

    private static void retire(Fixture f, int partition) throws Exception
        {
        Method method = PartitionedCache$ResourceCoordinator.class.getDeclaredMethod(
                "discardPartitionEvents", PartitionedCache$Storage.class, int.class);
        method.setAccessible(true);
        method.invoke(f.coordinator, f.storage, partition);
        }

    private static class Fixture
        {
        Fixture()
            {
            when(service.isConcurrent()).thenReturn(true);
            }

        PartitionedCache$Storage$EntryStatus status(int key, int partition)
            {
            Binary binary = new Binary(new byte[] {(byte) key});
            PartitionedCache$Storage$EntryStatus status = PartitionedCache$Storage$EntryStatus.instantiateStatus(binary);
            storage._linkChild(status);
            status.setPartition(partition);
            status.setActive(true);
            storage.getEntryStatusMap().put(binary, status);
            return status;
            }

        EventHolder event(PartitionedCache$Storage$EntryStatus status, EventQueue row, boolean submitted)
            {
            MapEvent event = new MapEvent(new ObservableHashMap(), MapEvent.ENTRY_UPDATED,
                    status.getKey(), new Binary(), new Binary());
            if (submitted)
                {
                long version = storage.getVersion().submit(status.getPartition());
                status.addRawMapEvent(version, event);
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

    private static class TestStorage extends PartitionedCache$Storage
        {
        TestStorage(TestCoordinator coordinator)
            {
            super(null, null, false);
            this.coordinator = coordinator;
            setEntryStatusMap(new ConcurrentHashMap());
            setIndexMap(new ConcurrentHashMap());
            setVersion(new StorageVersion());
            }

        @Override
        public PartitionedCache$ResourceCoordinator getResourceCoordinator()
            {
            return coordinator;
            }

        private final TestCoordinator coordinator;
        }

    private static class TestCoordinator extends PartitionedCache$ResourceCoordinator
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
                PartitionedCache$Storage$EntryStatus status, PartitionedCache$Storage storage, Binary key, boolean outOfBand)
            {
            processed++;
            return true;
            }

        private final PartitionedCache service;
        int processed;
        }
    }
