/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Mutation, synchronous delivery and cold-fill ordering for LocalMap.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapTest
    {
    @Test
    public void viewsAndDefaultsCannotBypassEvents()
        {
        LocalMap map = new LocalMap();
        List<Change> log = new ArrayList<>();
        Thread writer = Thread.currentThread();
        map.addMapListener(listener(event ->
            {
            assertSame(writer, Thread.currentThread());
            assertSame(map, event.getMap());
            assertEquals(event.getNewValue(), map.get(event.getKey()));
            log.add(new Change(event.getId(), event.getOldValue(), event.getNewValue()));
            }));

        assertNull(map.putIfAbsent(KEY, ONE));
        assertEquals(ONE, map.putIfAbsent(KEY, TWO));
        assertFalse(map.replace(KEY, TWO, ONE));
        assertFalse(map.remove(KEY, TWO));
        assertFalse(map.entrySet().remove(Map.entry(KEY, TWO)));
        assertEquals(ONE, map.entrySet().iterator().next().setValue(TWO));
        assertTrue(map.keySet().remove(KEY));
        assertEquals(List.of(new Change(1, null, ONE), new Change(2, ONE, TWO),
                new Change(3, TWO, null)), log);
        log.clear();

        assertEquals(ONE, map.computeIfAbsent(KEY, k -> ONE));
        assertEquals(TWO, map.computeIfPresent(KEY, (k, v) -> TWO));
        assertEquals(ONE, map.merge(KEY, ONE, (a, b) -> b));
        assertTrue(map.replace(KEY, ONE, TWO));
        assertEquals(TWO, map.replace(KEY, ONE));
        map.replaceAll((k, v) -> TWO);
        assertNull(map.compute(KEY, (k, v) -> null));
        assertEquals(List.of(new Change(1, null, ONE), new Change(2, ONE, TWO),
                new Change(2, TWO, ONE), new Change(2, ONE, TWO), new Change(2, TWO, ONE),
                new Change(2, ONE, TWO), new Change(3, TWO, null)), log);

        log.clear();
        map.putAll(Map.of(KEY, ONE, OTHER, TWO));
        assertTrue(map.values().removeIf(TWO::equals));
        var iterator = map.entrySet().iterator();
        assertThrows(IllegalStateException.class, iterator::remove);
        iterator.next();
        iterator.remove();
        assertThrows(IllegalStateException.class, iterator::remove);
        assertEquals(4, log.size());
        assertTrue(map.isEmpty());
        map.putAll(Map.of(KEY, ONE, OTHER, TWO));
        assertTrue(map.entrySet().retainAll(Set.of(Map.entry(KEY, ONE))));
        assertTrue(map.entrySet().remove(Map.entry(KEY, ONE)));
        assertEquals(8, log.size());
        map.putAll(Map.of(KEY, ONE, OTHER, TWO));
        map.clear();
        assertEquals(12, log.size());
        map.put(KEY, ONE);
        map.truncate();
        assertEquals(13, log.size());
        assertTrue(map.isEmpty());
        }

    @Test
    public void keyFilterLiteAndRemoval()
        {
        var map = new LocalMap();
        List<Binary> keys = new ArrayList<>();
        var keyed = listener(e -> keys.add(e.getKey()));
        var filtered = listener(e -> keys.add(e.getNewValue()));
        Filter<MapEvent<Binary, Binary>> updates = MapEvent::isUpdate;
        map.addMapListener(keyed, KEY, true);
        map.addMapListener(filtered, updates, false);
        map.put(KEY, ONE);
        map.put(OTHER, TWO);
        map.put(OTHER, ONE);
        map.removeMapListener(keyed, KEY);
        map.removeMapListener(filtered, updates);
        map.put(KEY, TWO);
        assertEquals(List.of(KEY, ONE), keys);
        }

    @Test
    public void blindDeleteFromStorageCallbackIsReentrant()
        {
        for (boolean sink : new boolean[]{true, false})
            {
            List<Integer> events = new ArrayList<>();
            var listener = listener(event ->
                {
                events.add(event.getId());
                if (event.isInsert())
                    {
                    assertTrue(event.getMap().keySet().remove(event.getKey()));
                    }
                });
            var map = new LocalMap(sink ? listener : null, 16);
            if (!sink)
                {
                map.addMapListener(listener);
                }
            map.put(KEY, ONE);
            assertTrue(map.isEmpty());
            assertEquals(List.of(MapEvent.ENTRY_INSERTED, MapEvent.ENTRY_DELETED), events);
            }
        }

    @Test
    public void reinsertionDuringClearFollowsDeleteNotifications()
        {
        var map = new LocalMap();
        map.put(KEY, ONE);
        map.put(OTHER, TWO);
        var events = new ArrayList<Integer>();
        map.addMapListener(listener(e ->
            {
            events.add(e.getId());
            if (events.size() == 1)
                {
                map.put(KEY, TWO);
                }
            }));
        map.clear();
        assertEquals(List.of(3, 3, 1), events);
        assertEquals(Map.of(KEY, TWO), map);
        }

    @Test
    public void nestedWritesAreOrderedForAllListeners()
        {
        LocalMap map = new LocalMap();
        List<Binary> first  = new ArrayList<>();
        List<Binary> second = new ArrayList<>();
        map.addMapListener(listener(e -> first.add(e.getNewValue())));
        map.addMapListener(listener(e ->
            {
            second.add(e.getNewValue());
            if (e.isInsert())
                {
                map.put(e.getKey(), TWO);
                }
            }));
        map.put(KEY, ONE);
        assertEquals(List.of(ONE, TWO), first);
        assertEquals(first, second);
        }

    @Test
    public void opposingReentrantWritesMakeProgress() throws Exception
        {
        var map = new LocalMap();
        var gate = new CyclicBarrier(2);
        var events = new AtomicInteger();
        map.addMapListener(listener(e ->
            {
            events.incrementAndGet();
            if (e.getNewValue().equals(ONE))
                {
                map.put(e.getKey().equals(KEY) ? OTHER : KEY, TWO);
                }
            }));
        var a = start(() -> { gate.await(); return map.put(KEY, ONE); });
        var b = start(() -> { gate.await(); return map.put(OTHER, ONE); });
        finish(a);
        finish(b);
        assertEquals(4, events.get());
        assertEquals(2, map.size());
        }

    @Test
    public void invalidWritesAndThrowingRemappersLeaveReservationAlone()
        {
        LocalMap map = new LocalMap();
        Materializations state = new Materializations();
        map.put(KEY, ONE);
        assertTrue(map.observeMaterializations(state));
        var slot = state.acquire(KEY);
        assertThrows(NullPointerException.class, () -> map.put(KEY, null));
        assertThrows(NullPointerException.class, () -> map.put(null, ONE));
        assertThrows(IllegalArgumentException.class, () -> map.compute(KEY, (k, v) ->
            {
            throw new IllegalArgumentException();
            }));
        assertFalse(map.remove(KEY, TWO));
        assertTrue(state.current(KEY, slot));
        assertEquals(ONE, map.get(KEY));
        state.cancel(KEY, slot);
        assertFalse(state.current(KEY, slot));
        }

    @Test
    public void refillCannotPassARevocationInProgress() throws Exception
        {
        for (boolean serialized : new boolean[]{false, true})
            {
            LocalMap map = new LocalMap();
            if (serialized)
                {
                map.addMapListener(listener(e -> assertEquals(e.getNewValue(), map.get(e.getKey()))));
                }
            map.put(OTHER, ONE);
            Materializations state = new Materializations();
            var invalidated = new CountDownLatch(1);
            var resume      = new CountDownLatch(1);
            var captured    = new CountDownLatch(1);
            var observer    = new MaterializationObserver()
                {
                public void invalidate(Binary key)
                    {
                    state.invalidate(key);
                    if (key.equals(OTHER))
                        {
                        invalidated.countDown();
                        await(resume);
                        }
                    }

                public boolean retired() { return state.retired(); }
                public void retire()     { state.retire(); }
                };
            assertTrue(map.observeMaterializations(observer));
            assertTrue(state.publish(OTHER, state.acquire(OTHER), 1));
            var writer = start(() -> map.put(OTHER, TWO));
            await(invalidated);
            try
                {
                // negative control: a listener-only adapter can still publish V1
                assertEquals(ONE, map.get(OTHER));
                var unsafe = new Materializations();
                assertTrue(unsafe.publish(OTHER, unsafe.acquire(OTHER), (int) map.get(OTHER).byteAt(0)));
                assertEquals(1, unsafe.peek(OTHER).value);

                var owner = new AtomicReference<Thread>();
                var reader = start(() ->
                    {
                    var slot = state.acquire(OTHER);
                    assertNotNull(slot);
                    owner.set(Thread.currentThread());
                    captured.countDown();
                    Binary current = map.readMaterializationValue(OTHER);
                    assertTrue(state.publish(OTHER, slot, (int) current.byteAt(0)));
                    return current;
                    });
                await(captured);
                if (!serialized)
                    {
                    assertNull(finish(start(() -> map.put(KEY, TWO))));
                    }
                awaitBlocked(owner, reader);
                resume.countDown();
                assertEquals(TWO, finish(reader));
                assertEquals(ONE, finish(writer));
                assertEquals(2, state.peek(OTHER).value);
                assertEquals(1, unsafe.peek(OTHER).value);
                }
            finally
                {
                resume.countDown();
                }
            }
        }

    @Test
    public void committedDataVisibleBeforeNotificationReturns() throws Exception
        {
        var notified = new CountDownLatch(1);
        var resume   = new CountDownLatch(1);
        LocalMap map = new LocalMap(listener(e ->
            {
            if (e.isUpdate())
                {
                notified.countDown();
                await(resume);
                }
            }), 256);
        map.put(KEY, ONE);
        Materializations state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        var slot = state.acquire(KEY);
        assertEquals(ONE, map.readMaterializationValue(KEY));
        var writer = start(() -> map.put(KEY, TWO));
        try
            {
            await(notified);
            assertEquals(TWO, map.get(KEY));
            assertFalse(state.publish(KEY, slot, 1));
            assertNull(state.peek(KEY));
            }
        finally
            {
            resume.countDown();
            }
        assertEquals(ONE, finish(writer));
        }

    @Test
    public void revokeEveryFillPathIncludingEqualReinsert()
        {
        var map = new LocalMap();
        var state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        map.put(KEY, ONE);
        var old = state.acquireForScan(KEY);
        long stamp = state.stamp();
        assertEquals(ONE, map.readMaterializationValue(KEY));
        map.keySet().remove(KEY);
        map.put(KEY, binary(1));
        assertNull(state.reserveUnchanged(KEY, stamp, true));
        assertFalse(state.publish(KEY, old, 1));
        var warm = state.reserveForWarmup(KEY);
        assertNotNull(warm);
        map.entrySet().iterator().next().setValue(TWO);
        assertFalse(state.publish(KEY, warm, 1));
        var current = state.acquire(KEY);
        state.cancel(KEY, old);
        assertTrue(state.publish(KEY, current, 2));
        map.compute(KEY, (k, v) -> null);
        assertNull(state.ready(KEY));
        }

    @Test
    public void lifetimeBoundariesFencePendingAndResidentSlots() throws Exception
        {
        for (int mode = 0; mode < 4; mode++)
            {
            LocalMap map = new LocalMap();
            var budget = new Materializations.Budget(8, Materializations.FIXED);
            var state = new Materializations(budget, null);
            var replacement = new Materializations();
            assertTrue(map.observeMaterializations(state));
            assertTrue(map.observeMaterializations(state));
            assertFalse(map.observeMaterializations(replacement));
            map.put(KEY, ONE);
            map.put(OTHER, TWO);
            assertTrue(state.publish(OTHER, state.acquire(OTHER), 2));
            var captured = new CountDownLatch(1);
            var commit = new CountDownLatch(1);
            var fill = start(() ->
                {
                var slot = state.acquire(KEY);
                assertEquals(ONE, map.readMaterializationValue(KEY));
                captured.countDown();
                await(commit);
                return state.publish(KEY, slot, 1);
                });
            await(captured);
            try
                {
                switch (mode)
                    {
                    case 0 -> map.clear();
                    case 1 -> map.truncate();
                    case 2 -> map.stopObservingMaterializations(state);
                    case 3 -> state.retire();
                    }
                assertTrue(state.retired());
                assertEquals(0, budget.size());
                assertFalse(map.observeMaterializations(state));
                assertTrue(map.observeMaterializations(replacement));
                map.stopObservingMaterializations(state);
                assertFalse(replacement.retired());
                map.put(KEY, TWO);
                assertTrue(replacement.publish(KEY, replacement.acquire(KEY), 2));
                }
            finally
                {
                commit.countDown();
                }
            assertFalse(finish(fill));
            assertEquals(2, replacement.ready(KEY).value);
            map.remove(KEY);
            assertNull(replacement.ready(KEY));
            }
        }

    @Test
    public void contestedUpdatesAndRegistrationPreserveOrder() throws Exception
        {
        AtomicInteger next = new AtomicInteger();
        LocalMap map = new LocalMap(listener(e ->
            {
            int expected = next.getAndIncrement();
            if (expected > 0)
                {
                assertEquals(binary(expected - 1), e.getOldValue());
                }
            assertEquals(binary(expected), e.getNewValue());
            }), 256);
        map.put(KEY, binary(0));
        CyclicBarrier gate = new CyclicBarrier(5);
        List<FutureTask<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++)
            {
            tasks.add(start(() ->
                {
                gate.await();
                for (int j = 0; j < 50; j++)
                    {
                    map.compute(KEY, (k, old) -> binary((old.byteAt(0) & 255) + 1));
                    }
                return null;
                }));
            }
        gate.await(5, TimeUnit.SECONDS);
        var extra = listener(e -> assertEquals(e.getNewValue(), map.get(KEY)));
        map.addMapListener(extra);
        for (var task : tasks)
            {
            finish(task);
            }
        map.removeMapListener(extra);
        assertEquals(201, next.get());
        assertEquals(binary(200), map.get(KEY));
        }

    @Test
    public void lateAttachAndDetachCannotOvertakeAnActiveWriter() throws Exception
        {
        for (boolean attach : new boolean[]{true, false})
            {
            var committed = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var map = new LocalMap(listener(e ->
                {
                if (e.isInsert())
                    {
                    committed.countDown();
                    await(release);
                    }
                }), 16);
            var state = new Materializations();
            if (!attach)
                {
                assertTrue(map.observeMaterializations(state));
                }
            var writer = start(() -> map.put(KEY, ONE));
            await(committed);
            var owner = new AtomicReference<Thread>();
            var change = start(() ->
                {
                owner.set(Thread.currentThread());
                if (attach)
                    {
                    return map.observeMaterializations(state);
                    }
                map.stopObservingMaterializations(state);
                return state.retired();
                });
            try
                {
                awaitBlocked(owner, change);
                assertFalse(state.retired());
                }
            finally
                {
                release.countDown();
                }
            assertNull(finish(writer));
            assertTrue(finish(change));
            if (attach)
                {
                assertTrue(state.publish(KEY, state.acquire(KEY), 1));
                map.put(KEY, TWO);
                assertNull(state.ready(KEY));
                }
            }
        }

    @Test
    public void throwingListenerDoesNotLoseNestedNotifications()
        {
        var map = new LocalMap();
        List<Binary> delivered = new ArrayList<>();
        map.addMapListener(listener(e -> delivered.add(e.getNewValue())));
        var failing = listener(e ->
            {
            if (e.isInsert())
                {
                map.put(e.getKey(), TWO);
                throw new IllegalStateException("intentional listener failure");
                }
            });
        map.addMapListener(failing);
        map.put(KEY, ONE);
        map.removeMapListener(failing);
        map.put(KEY, ONE);
        assertEquals(List.of(ONE, TWO, ONE), delivered);
        }

    @Test
    public void concurrentSinkSeesOrderedCommitsOnCollidingStripes() throws Exception
        {
        var previous = new java.util.concurrent.ConcurrentHashMap<Binary, Binary>();
        var map = new LocalMap(listener(e ->
            {
            assertEquals(e.getOldValue(), previous.put(e.getKey(), e.getNewValue()));
            }), 2);
        var state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        var tasks = new ArrayList<FutureTask<Void>>();
        var gate = new CyclicBarrier(4);
        for (int n = 0; n < 4; n++)
            {
            int offset = n;
            tasks.add(start(() ->
                {
                gate.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < 5000; i++)
                    {
                    Binary key = binary(i % 7);
                    if ((i + offset) % 3 == 0)
                        {
                        map.put(key, binary(i + offset));
                        }
                    else
                        {
                        var slot = state.acquire(key);
                        if (slot != null && slot.value == null)
                            {
                            Binary bytes = map.readMaterializationValue(key);
                            if (bytes != null)
                                {
                                state.publish(key, slot, bytes.byteAt(0));
                                }
                            state.cancel(key, slot);
                            }
                        }
                    }
                return null;
                }));
            }
        for (var task : tasks)
            {
            finish(task);
            }
        assertEquals(previous, map);
        assertEquals(7, map.size());
        map.forEach((key, value) ->
            {
            var slot = state.peek(key);
            if (slot != null)
                {
                assertEquals(value.byteAt(0), slot.value);
                }
            });
        }

    private static void awaitBlocked(AtomicReference<Thread> owner, FutureTask<?> task)
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !task.isDone())
            {
            Thread thread = owner.get();
            if (thread != null)
                {
                var state = thread.getState();
                if (state == Thread.State.BLOCKED || state == Thread.State.WAITING)
                    {
                    return;
                    }
                }
            Thread.yield();
            }
        fail("Operation escaped the mutation boundary or did not reach it");
        }

    private static MultiplexingMapListener<Binary, Binary> listener(Consumer<MapEvent<Binary, Binary>> callback)
        {
        return new MultiplexingMapListener<>()
            {
            @Override
            protected void onMapEvent(MapEvent<Binary, Binary> event)
                {
                callback.accept(event);
                }
            };
        }

    private static <T> FutureTask<T> start(Callable<T> task)
        {
        var future = new FutureTask<>(task);
        Thread.ofPlatform().daemon().name("local-map-test").start(future);
        return future;
        }

    private static <T> T finish(FutureTask<T> task) throws Exception
        {
        try
            {
            return task.get(10, TimeUnit.SECONDS);
            }
        catch (TimeoutException e)
            {
            Thread.getAllStackTraces().forEach((thread, stack) ->
                {
                if (thread.getName().equals("local-map-test"))
                    {
                    e.addSuppressed(new AssertionError(java.util.Arrays.toString(stack)));
                    }
                });
            throw e;
            }
        }

    private static void await(CountDownLatch latch)
        {
        try
            {
            assertTrue(latch.await(15, TimeUnit.SECONDS));
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
            }
        }

    private static Binary binary(int value)
        {
        return new Binary(new byte[] {(byte) value});
        }

    private record Change(int id, Binary before, Binary after) {}

    private static final Binary KEY   = binary(7);
    private static final Binary OTHER = binary(9);
    private static final Binary ONE   = binary(1);
    private static final Binary TWO   = binary(2);
    }
