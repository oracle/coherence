/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage.BinaryEntry;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage.EntryStatus;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.BMEventFabric;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.MultiplexingMapListener;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.util.ObservableMap;
import com.tangosol.util.filter.NeverFilter;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verify Storage's notification fence with striped and monitor-based writers.
 * This fixture does not certify distributed transfer or enable configuration.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class StorageLocalMapBoundaryTest
    {
    @Test
    public void explicitConfigurationFailuresNeverFallBack()
        {
        var storage = new Fixture();
        var manager = mock(com.tangosol.net.BackingMapManager.class);
        when(storage.service.getBackingMapManager()).thenReturn(manager);
        when(manager.instantiateBackingMap("bad")).thenThrow(new LocalMap.ConfigurationException("bad", "fix"));
        assertThrows(LocalMap.ConfigurationException.class, () -> storage.instantiateBackingMap("bad"));
        var map = new LocalMap();
        when(manager.instantiateBackingMap("persistent")).thenReturn(map);
        when(manager.isBackingMapPersistent("persistent")).thenReturn(true);
        when(storage.service.getPersistenceManager()).thenReturn(
                mock(com.oracle.coherence.persistence.PersistenceManager.class));
        assertThrows(com.tangosol.config.ConfigurationException.class,
                () -> storage.instantiateBackingMap("persistent"));
        verify(manager).releaseBackingMap("persistent", map);
        }

    @Test
    public void queryFenceWaitsForStripedAndMonitorNotifications() throws Exception
        {
        for (int mode = 0; mode < 3; mode++)
            {
            var storage = new Fixture();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            MapListener realListener = storage.instantiatePrimaryListener();
            var callback = new MultiplexingMapListener<Binary, Binary>()
                {
                protected void onMapEvent(MapEvent<Binary, Binary> event)
                    {
                    entered.countDown();
                    await(release);
                    event.dispatch(realListener);
                    }
                };
            ObservableMap<Binary, Binary> map = mode == 2 ? new ObservableHashMap<>()
                    : new LocalMap(mode == 0 ? callback : null, 256);
            if (mode != 0)
                {
                map.addMapListener(callback);
                }
            storage.bind(map);
            var key = new Binary(new byte[]{1});
            var writer = start(() -> map.put(key, key));
            await(entered);
            try
                {
                assertEquals(key, map.get(key));
                assertEquals(0, storage.getVersion().getSubmittedVersion());
                var thread = new AtomicReference<Thread>();
                var reader = start(() ->
                    {
                    thread.set(Thread.currentThread());
                    return storage.check();
                    });
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() < end &&
                        (thread.get() == null || (thread.get().getState() != Thread.State.BLOCKED
                                && thread.get().getState() != Thread.State.WAITING)))
                    {
                    assertFalse(reader.isDone());
                    Thread.yield();
                    }
                assertNotNull(thread.get());
                assertFalse(reader.isDone());
                assertTrue(thread.get().getState() == Thread.State.BLOCKED
                        || thread.get().getState() == Thread.State.WAITING);
                release.countDown();
                assertEquals(Integer.valueOf(0), reader.get(10, TimeUnit.SECONDS));
                }
            finally
                {
                release.countDown();
                }
            assertNull(writer.get(10, TimeUnit.SECONDS));
            assertEquals(1, storage.getVersion().getSubmittedVersion());
            assertEquals(0, storage.check());
            }
        }

    @Test
    public void normalOwnedCallbacksSupportConcurrentKeyLocalWrites() throws Exception
        {
        var storage = new Fixture();
        var committed = new AtomicLong();
        MapListener realListener = storage.instantiatePrimaryListener();
        var listener = new MultiplexingMapListener<Binary, Binary>()
            {
            protected void onMapEvent(MapEvent<Binary, Binary> event)
                {
                // observe the committed mapping before Storage publishes its version
                committed.incrementAndGet();
                event.dispatch(realListener);
                }
            };
        var map = new LocalMap(listener, 256);
        storage.bind(map);
        var gate = new java.util.concurrent.CyclicBarrier(8);
        var tasks = new java.util.ArrayList<FutureTask<Void>>();
        for (int n = 0; n < 8; n++)
            {
            tasks.add(start(() ->
                {
                gate.await(10, TimeUnit.SECONDS);
                for (int i = 0; i < 2_000; i++)
                    {
                    var key = new Binary(new byte[]{(byte) (i % 64)});
                    map.put(key, key);
                    }
                return null;
                }));
            }
        var fence = start(() ->
            {
            long previous = 0;
            for (int i = 0; i < 2_000; i++)
                {
                long version = storage.checkBackingMapVersion(map, storage.parts);
                assertTrue(version >= previous);
                previous = version;
                // the barrier covers preceding observations, not writes that start later
                long observed = committed.get();
                assertTrue(storage.checkBackingMapVersion(map, storage.parts) >= observed);
                }
            return null;
            });
        for (var task : tasks)
            {
            task.get(30, TimeUnit.SECONDS);
            }
        fence.get(30, TimeUnit.SECONDS);
        assertEquals(64, map.size());
        assertEquals(16_000, storage.getVersion().getSubmittedVersion());
        assertEquals(16_000, committed.get());
        }

    @Test
    public void unownedCallbackDeletesTheSameKeyReentrantly()
        {
        var storage = new Fixture();
        when(storage.service.getPartitionAssignments()).thenReturn(new int[][]{{2}});
        var map = new LocalMap(storage.instantiatePrimaryListener(), 256);
        storage.bind(map);
        var key = new Binary(new byte[]{1});
        map.put(key, key);
        assertTrue(map.isEmpty());
        assertEquals(0, storage.getVersion().getSubmittedVersion());
        }

    @Test
    public void transferContentionDefersWithoutWaitingForTheGate()
        {
        var storage = new Fixture();
        var control = (PartitionedCache.PartitionControl) storage.service.getPartitionControl(0);
        when(control.enter(0L)).thenReturn(false);
        when(control.getLockType()).thenReturn(PartitionedCache.PartitionControl.LOCK_PRIMARY_XFER_IN);
        var map = new LocalMap(storage.instantiatePrimaryListener(), 256);
        storage.bind(map);
        var key = new Binary(new byte[]{1});
        map.put(key, key);
        verify(control).enter(0L);
        verify(control).addUnlockAction(any());
        assertEquals(key, map.get(key));
        assertEquals(0, storage.getVersion().getSubmittedVersion());
        }

    @Test
    public void transferAndRecoveryCallbacksDoNotShareScratchEntries() throws Exception
        {
        for (int lockType : new int[]{PartitionedCache.PartitionControl.LOCK_PRIMARY_XFER_IN,
                PartitionedCache.PartitionControl.LOCK_PERSISTENCE})
            {
            var seen = java.util.concurrent.ConcurrentHashMap.<BinaryEntry>newKeySet();
            var gate = new java.util.concurrent.CyclicBarrier(2);
            var storage = new Fixture()
                {
                @Override public boolean isIndexed() { return true; }
                @Override public void updateKeyIndex(MapEvent event) {}
                @Override public java.util.List updateIndex(int type, BinaryEntry entry, Map indexes)
                    {
                    Binary key = entry.getBinaryKey();
                    seen.add(entry);
                    try
                        {
                        gate.await(10, TimeUnit.SECONDS);
                        }
                    catch (Exception e)
                        {
                        throw new AssertionError(e);
                        }
                    assertEquals(key, entry.getBinaryKey());
                    assertEquals(key, entry.getBinaryValue());
                    assertTrue(entry.isReadOnly());
                    return null;
                    }
                };
            var control = (PartitionedCache.PartitionControl) storage.service.getPartitionControl(0);
            when(control.isLocked()).thenReturn(true);
            when(control.getLockType()).thenReturn(lockType);
            when(storage.service.getDaemonPool()).thenReturn(
                    mock(com.tangosol.coherence.component.util.DaemonPool.class));
            var map = new LocalMap();
            map.attachStorageListener(storage.instantiatePrimaryListener());
            storage.bind(map);
            Binary one = new Binary(new byte[]{1});
            Binary two = new Binary(new byte[]{2});
            var first = start(() -> map.put(one, one));
            var second = start(() -> map.put(two, two));
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            assertEquals(2, seen.size());
            }
        }

    @Test
    public void expiryValidationPrecedesEveryKnownLocalBatch()
        {
        var storage = new Fixture();
        var map = new LocalMap();
        storage.bind(map);
        storage.setBackingInternalCache(map);
        Binary one = new Binary(new byte[]{1});
        Binary two = new Binary(new byte[]{2});
        for (long expiry : new long[]{0L, -1L})
            {
            storage.putPrimaryResource(one, one, expiry, false, false);
            assertEquals(one, map.remove(one));
            }
        assertThrows(IllegalArgumentException.class,
                () -> storage.putPrimaryResource(one, one, 1000L, false, false));
        var good = mock(BinaryEntry.class);
        var bad = mock(BinaryEntry.class);
        when(good.isValueChanged()).thenReturn(true);
        when(good.getBinaryKey()).thenReturn(one);
        when(good.getBinaryValue()).thenReturn(one);
        when(bad.isValueChanged()).thenReturn(true);
        when(bad.getBinaryKey()).thenReturn(two);
        when(bad.getBinaryValue()).thenReturn(two);
        when(bad.getExpiry()).thenReturn(1000L);
        var a = mock(EntryStatus.class);
        var b = mock(EntryStatus.class);
        when(a.getBinaryEntry()).thenReturn(good);
        when(b.getBinaryEntry()).thenReturn(bad);
        assertThrows(IllegalArgumentException.class, () -> storage.put(null, b, two, 1000L, false));
        verify(bad, never()).updateBinaryValue(any(Binary.class));
        assertThrows(IllegalArgumentException.class, () -> storage.postInvokeAll(java.util.List.of(good, bad)));
        assertThrows(IllegalArgumentException.class, () -> storage.postPutAll(new EntryStatus[]{a, b}));
        assertThrows(IllegalArgumentException.class, () -> storage.postRemoveAll(new EntryStatus[]{a, b}));
        assertThrows(IllegalArgumentException.class, () -> storage.postInvoke(bad));
        assertThrows(IllegalArgumentException.class, () -> storage.postPut(bad, b, false));
        assertThrows(IllegalArgumentException.class, () -> storage.postRemove(bad, b, false));
        assertTrue(map.isEmpty());
        verify(good, never()).ensureReadOnly();
        }

    private static class Fixture extends Storage
        {
        Fixture()
            {
            service = mock(PartitionedCache.class);
            var member = mock(Member.class);
            when(member.getId()).thenReturn(1);
            when(service.getThisMember()).thenReturn(member);
            when(service.getPartitionAssignments()).thenReturn(new int[][]{{1}});
            when(service.getKeyPartition(any(Binary.class))).thenReturn(0);
            var coordinator = mock(PartitionedCache.ResourceCoordinator.class);
            when(service.getResourceCoordinator()).thenReturn(coordinator);
            var fabric = new BMEventFabric();
            var statuses = new java.util.concurrent.ConcurrentHashMap<Binary, EntryStatus>();
            when(coordinator.ensureStatus(any(), any())).thenAnswer(call ->
                statuses.computeIfAbsent(call.getArgument(1), key ->
                    {
                    var status = mock(EntryStatus.class);
                    when(status.isActive()).thenReturn(true);
                    when(status.getEventQueue()).thenReturn(fabric.createKeyQueue());
                    return status;
                    }));
            var queues = ThreadLocal.withInitial(fabric::createThreadQueue);
            when(coordinator.getEventQueue()).thenAnswer(call -> queues.get());
            var control = mock(PartitionedCache.PartitionControl.class);
            when(control.enter(0L)).thenReturn(true);
            when(service.getPartitionControl(0)).thenReturn(control);
            setAdjustPartitionSize(false);
            when(coordinator.getEventFabric()).thenReturn(fabric);
            when(coordinator.getIdCounter()).thenReturn(new AtomicLong());
            parts.add(0);
            }

        @Override public void onInit() {}
        @Override public PartitionedCache get_Parent() { return service; }
        @Override public PartitionedCache getService() { return service; }

        void bind(ObservableMap map)
            {
            setBackingMapInternal(map);
            }

        int check()
            {
            var entry = mock(BinaryEntry.class);
            when(entry.getBinaryKey()).thenReturn(new Binary(new byte[]{1}));
            return checkIndexConsistency(NeverFilter.INSTANCE, new Object[]{entry}, 1,
                    QUERY_ENTRIES, parts, 0L);
            }

        @Override
        public void reevaluateQueryResults(com.tangosol.util.Filter filter, Map values,
                int type, PartitionSet partitions)
            {
            // deterministic residual filtering; no conversion or index-building fixture needed
            values.clear();
            }

        final PartitionedCache service;
        private final PartitionSet parts = new PartitionSet(1);
        }

    private static void await(CountDownLatch latch)
        {
        try
            {
            assertTrue(latch.await(15, TimeUnit.SECONDS));
            }
        catch (InterruptedException e)
            {
            throw new AssertionError(e);
            }
        }

    private static <T> FutureTask<T> start(java.util.concurrent.Callable<T> action)
        {
        var task = new FutureTask<>(action);
        Thread.ofPlatform().daemon().start(task);
        return task;
        }
    }
