/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.util.Binary;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Completion and lock-order contracts for the LocalMap notification barrier.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapNotificationTest
    {
    @Test
    public void storageAttachmentDrainsAndPreservesIdentity() throws Exception
        {
        var map = new LocalMap();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicLong();
        var listener = listener(event ->
            {
            calls.incrementAndGet();
            entered.countDown();
            await(release);
            });
        map.attachStorageListener(listener);
        map.attachStorageListener(listener);
        var writer = start(() -> map.put(KEY, KEY));
        await(entered);
        var detacher = new AtomicReference<Thread>();
        var detach = start(() ->
            {
            detacher.set(Thread.currentThread());
            map.detachStorageListener(listener);
            return null;
            });
        try
            {
            blocked(detacher, detach);
            }
        finally
            {
            release.countDown();
            }
        writer.get(10, TimeUnit.SECONDS);
        detach.get(10, TimeUnit.SECONDS);
        assertThrows(IllegalStateException.class, () -> map.attachStorageListener(listener));
        map.clear();
        var replacement = listener(event -> calls.addAndGet(10));
        map.attachStorageListener(replacement);
        map.detachStorageListener(listener);
        map.put(KEY, OTHER);
        assertEquals(11, calls.get());
        }

    @Test
    public void rejectsDecoratedExpiryBeforeLocalBatchMutation()
        {
        var calls = new AtomicLong();
        var map = new LocalMap(listener(event -> calls.incrementAndGet()), 256);
        Binary timed = com.tangosol.util.ExternalizableHelper.encodeExpiry(KEY, 12345L).toBinary();
        var batch = new java.util.LinkedHashMap<Binary, Binary>();
        batch.put(KEY, KEY);
        batch.put(OTHER, timed);
        assertThrows(IllegalArgumentException.class, () -> map.putAll(batch));
        assertTrue(map.isEmpty());
        assertEquals(0, calls.get());
        assertEquals(0, map.getUnits());
        assertThrows(IllegalArgumentException.class, () -> map.put(KEY, timed));
        map.put(KEY, com.tangosol.util.ExternalizableHelper.encodeExpiry(KEY, -1L).toBinary());
        assertEquals(1, calls.get());
        }

    @Test
    public void waitsForEveryActiveStripe() throws Exception
        {
        Binary firstKey = stripe(KEY) < stripe(OTHER) ? KEY : OTHER;
        var entered = new CountDownLatch(2);
        var first   = new CountDownLatch(1);
        var second  = new CountDownLatch(1);
        var version = new AtomicLong();
        var map = new LocalMap(listener(e ->
            {
            entered.countDown();
            await(e.getKey().equals(firstKey) ? first : second);
            version.incrementAndGet();
            }), 256);
        var a = start(() -> map.put(firstKey, KEY));
        var b = start(() -> map.put(firstKey.equals(KEY) ? OTHER : KEY, OTHER));
        try
            {
            await(entered); // independent stripes really make concurrent progress
            var thread = new AtomicReference<Thread>();
            var reader = start(() ->
                {
                thread.set(Thread.currentThread());
                return map.getNotificationVersion(version::get);
                });
            blocked(thread, reader);
            first.countDown();
            a.get(10, TimeUnit.SECONDS);
            assertFalse(reader.isDone());
            awaitQueued(map, stripe(firstKey.equals(KEY) ? OTHER : KEY), thread);
            // an already drained stripe must remain available while another is paused
            start(() -> map.put(firstKey, OTHER)).get(10, TimeUnit.SECONDS);
            assertFalse(reader.isDone());
            second.countDown();
            b.get(10, TimeUnit.SECONDS);
            assertEquals(Long.valueOf(3), reader.get(10, TimeUnit.SECONDS));
            }
        finally
            {
            first.countDown();
            second.countDown();
            }
        }

    @Test
    public void permitsLaterWritesButExcludesListenerRegistration() throws Exception
        {
        var map = new LocalMap();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reader = start(() -> map.getNotificationVersion(() ->
            {
            entered.countDown();
            await(release);
            return 7L;
            }));
        await(entered);
        var registerThread = new AtomicReference<Thread>();
        var writer = start(() ->
            {
            return map.put(KEY, KEY);
            });
        var register = start(() ->
            {
            registerThread.set(Thread.currentThread());
            map.addMapListener(listener(e -> {}));
            return null;
            });
        try
            {
            writer.get(10, TimeUnit.SECONDS);
            blocked(registerThread, register);
            assertEquals(KEY, map.get(KEY));
            }
        finally
            {
            release.countDown();
            }
        assertEquals(Long.valueOf(7), reader.get(10, TimeUnit.SECONDS));
        writer.get(10, TimeUnit.SECONDS);
        register.get(10, TimeUnit.SECONDS);
        assertEquals(KEY, map.get(KEY));
        assertEquals(9, map.getNotificationVersion(() -> 9));
        }

    @Test
    public void rejectsCallbackReentryWithoutWaitingForLifecycleMonitor() throws Exception
        {
        for (boolean serial : new boolean[]{false, true})
            {
            var observed = new AtomicLong();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var callback = listener(e ->
                {
                entered.countDown();
                await(release);
                var map = (LocalMap) e.getMap();
                assertThrows(IllegalStateException.class, () -> map.getNotificationVersion(() -> 0));
                observed.incrementAndGet();
                });
            var map = new LocalMap(serial ? null : callback, 256);
            if (serial)
                {
                map.addMapListener(callback);
                }
            var writer = start(() -> map.put(KEY, KEY));
            await(entered);
            var owner = new AtomicReference<Thread>();
            var reader = start(() ->
                {
                owner.set(Thread.currentThread());
                return map.getNotificationVersion(observed::get);
                });
            try
                {
                blocked(owner, reader);
                }
            finally
                {
                release.countDown();
                }
            writer.get(10, TimeUnit.SECONDS);
            assertEquals(Long.valueOf(1), reader.get(10, TimeUnit.SECONDS));
            assertEquals(1, observed.get());
            assertEquals(1, map.getNotificationVersion(observed::get));
            }
        }

    @Test
    public void exceptionsReleaseEveryBarrierLock() throws Exception
        {
        var map = new LocalMap(listener(e -> { throw new IllegalStateException("expected sink failure"); }), 256);
        assertThrows(IllegalStateException.class, () -> map.put(KEY, KEY));
        assertThrows(IllegalArgumentException.class, () -> map.getNotificationVersion(() ->
            { throw new IllegalArgumentException("expected supplier failure"); }));
        assertEquals(Long.valueOf(1), start(() -> map.getNotificationVersion(map::size)).get(10, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class, () -> map.put(OTHER, OTHER));
        assertEquals(2, map.size());
        }

    @Test
    public void lifecycleAndWritersMakeProgressWithRepeatedBarriers() throws Exception
        {
        var version = new AtomicLong();
        var map = new LocalMap(listener(e -> version.incrementAndGet()), 256);
        var writer = start(() ->
            {
            for (int n = 0; n < 5_000; n++)
                {
                map.put((n & 1) == 0 ? KEY : OTHER, KEY);
                }
            return null;
            });
        var lifecycle = start(() ->
            {
            for (int n = 0; n < 250; n++)
                {
                var state = new Materializations();
                assertTrue(map.observeMaterializations(state));
                map.stopObservingMaterializations(state);
                map.truncate();
                }
            return null;
            });
        long before = 0;
        for (int n = 0; n < 1_000; n++)
            {
            long after = map.getNotificationVersion(version::get);
            assertTrue(after >= before);
            before = after;
            }
        writer.get(30, TimeUnit.SECONDS);
        lifecycle.get(30, TimeUnit.SECONDS);
        assertEquals(5_000, map.getNotificationVersion(version::get));
        }



    @Test
    public void nestedSameKeyRemovalDoesNotCompleteOuterNotification() throws Exception
        {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var version = new AtomicLong();
        var map = new LocalMap(listener(e ->
            {
            if (e.getId() == MapEvent.ENTRY_INSERTED)
                {
                e.getMap().remove(e.getKey());
                assertNull(((LocalMap) e.getMap()).readMaterializationValue((Binary) e.getKey()));
                entered.countDown();
                await(release);
                }
            version.incrementAndGet();
            }), 256);
        var writer = start(() -> map.put(KEY, KEY));
        await(entered);
        var thread = new AtomicReference<Thread>();
        var reader = start(() ->
            {
            thread.set(Thread.currentThread());
            return map.getNotificationVersion(version::get);
            });
        try
            {
            blocked(thread, reader);
            assertTrue(map.isEmpty());
            assertEquals(1, version.get());
            }
        finally
            {
            release.countDown();
            }
        writer.get(10, TimeUnit.SECONDS);
        assertEquals(Long.valueOf(2), reader.get(10, TimeUnit.SECONDS));
        }

    @Test
    public void versionCoversAllPreviouslyObservedValues() throws Exception
        {
        var version = new AtomicLong();
        var map = new LocalMap(listener(e -> version.incrementAndGet()), 256);
        Binary[] keys = new Binary[8];
        FutureTask<?>[] writers = new FutureTask<?>[keys.length];
        var ready = new CountDownLatch(keys.length);
        var release = new CountDownLatch(1);
        for (int i = 0; i < keys.length; i++)
            {
            Binary key = keys[i] = integer(i);
            writers[i] = start(() ->
                {
                ready.countDown();
                await(release);
                for (int n = 1; n <= 10_000; n++)
                    {
                    map.put(key, integer(n));
                    }
                return null;
                });
            }
        await(ready);
        release.countDown();
        for (int n = 0; n < 5_000; n++)
            {
            long observed = 0;
            for (Binary key : keys)
                {
                Binary value = map.get(key);
                if (value != null)
                    {
                    observed += value.getBufferInput().readInt();
                    }
                }
            // every observed value requires that many completed notifications on its key
            assertTrue(map.getNotificationVersion(version::get) >= observed);
            }
        for (FutureTask<?> writer : writers)
            {
            writer.get(30, TimeUnit.SECONDS);
            }
        assertEquals(80_000, map.getNotificationVersion(version::get));
        }

    private static Binary integer(int n)
        {
        return new Binary(java.nio.ByteBuffer.allocate(4).putInt(n).array());
        }

    private static void awaitQueued(LocalMap map, int stripe, AtomicReference<Thread> thread)
            throws Exception
        {
        var field = LocalMap.class.getDeclaredField("f_locks");
        field.setAccessible(true);
        var lock = ((java.util.concurrent.locks.ReentrantLock[]) field.get(map))[stripe];
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end)
            {
            if (thread.get() != null && lock.hasQueuedThread(thread.get()))
                {
                return;
                }
            Thread.yield();
            }
        fail("Barrier did not wait for the later stripe");
        }

    private static int stripe(Binary key)
        {
        int hash = key.hashCode();
        return (hash ^ (hash >>> 16)) & 255;
        }

    private static MultiplexingMapListener<Binary, Binary> listener(Consumer<MapEvent<Binary, Binary>> action)
        {
        return new MultiplexingMapListener<>()
            {
            protected void onMapEvent(MapEvent<Binary, Binary> event) { action.accept(event); }
            };
        }

    private static void blocked(AtomicReference<Thread> thread, FutureTask<?> task)
        {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end)
            {
            assertFalse(task.isDone());
            Thread t = thread.get();
            if (t != null && (t.getState() == Thread.State.BLOCKED || t.getState() == Thread.State.WAITING))
                {
                return;
                }
            Thread.yield();
            }
        fail("Did not reach notification barrier");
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

    private static <T> FutureTask<T> start(java.util.concurrent.Callable<T> action)
        {
        var task = new FutureTask<>(action);
        Thread.ofPlatform().daemon().start(task);
        return task;
        }

    // these Binary keys occupy distinct stripes
    private static final Binary KEY = new Binary(new byte[]{1});
    private static final Binary OTHER = new Binary(new byte[]{2});
    }
