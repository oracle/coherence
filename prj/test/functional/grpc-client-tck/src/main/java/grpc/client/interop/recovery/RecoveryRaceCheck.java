/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.recovery;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.util.listener.SimpleMapListener;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static grpc.client.interop.recovery.InteropBarriers.Point;

/**
 * Exercise read, subscription, snapshot, repair and listener lifetime races against one distributed cache.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class RecoveryRaceCheck
    {
    private static final Duration DEADLINE = Duration.ofSeconds(10);
    private static final String CACHE_NAME = "pof-recovery-race";

    private RecoveryRaceCheck()
        {
        }

    public static void main(String[] args) throws Exception
        {
        String cluster = "grpc-interop-recovery-" + UUID.randomUUID();
        System.setProperty("coherence.cluster", cluster);
        System.setProperty("coherence.ttl", "0");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.cacheconfig", "grpc/client/interop/conversion/cache-config.xml");

        ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder().getConfigurableCacheFactory(
                "grpc/client/interop/conversion/cache-config.xml", RecoveryRaceCheck.class.getClassLoader());
        try
            {
            NamedCache<String, Integer> cache = factory.ensureCache(CACHE_NAME, RecoveryRaceCheck.class.getClassLoader());
            cache.clear();
            var barriers = new InteropBarriers();
            var reader = new InteropReferenceCache(cache, barriers);
            var writer = new InteropReferenceCache(cache, new InteropBarriers());
            verifyMissBeforeRead(barriers, reader, writer);
            verifyMissAfterReadRepair(barriers, reader, writer);
            verifySubscriptionBeforeAck(barriers, reader, writer);
            verifySnapshotAndRepair(barriers, reader, writer);
            verifyListenerLifetime(reader, writer);
            verifyDestroyRecreate(factory);
            System.out.println("INTEROP RECOVERY RESULT cluster=" + cluster
                    + " cache=" + CACHE_NAME + " gates=miss-before,miss-after,subscription,snapshot,repair"
                    + " listenerOpenClose=5/5 destroyRecreate=passed");
            }
        finally
            {
            factory.dispose();
            CacheFactory.shutdown();
            }
        }

    private static void verifyMissBeforeRead(InteropBarriers barriers, InteropReferenceCache reader,
            InteropReferenceCache writer) throws Exception
        {
        reader.clear();
        Integer value = race(barriers, Point.MISS_BEFORE_READ,
                () -> reader.get("miss", DEADLINE), () -> writer.put("miss", 12));
        require(value == 12, "miss-before-read must see concurrent write");
        }

    private static void verifyMissAfterReadRepair(InteropBarriers barriers, InteropReferenceCache reader,
            InteropReferenceCache writer) throws Exception
        {
        reader.clear();
        reader.put("stale", 12);
        var events = new Events();
        var pair = reader.listenAboveTen(events.removals(), events.upserts());
        try
            {
            Integer stale = race(barriers, Point.MISS_AFTER_READ,
                    () -> reader.get("stale", DEADLINE), () -> writer.remove("stale"));
            require(stale == 12, "miss-after-read race must expose stale result");
            require(reader.queryGreaterThan(10).isEmpty(), "uncached query must repair stale miss result");
            events.awaitSize(1);
            require(events.changes().stream().anyMatch(c -> c.action() == Action.REMOVE && c.key().equals("stale")),
                    "remove delta missing after stale miss");
            }
        finally
            {
            reader.removeListeners(pair);
            }
        }

    private static void verifySubscriptionBeforeAck(InteropBarriers barriers, InteropReferenceCache reader,
            InteropReferenceCache writer) throws Exception
        {
        reader.clear();
        var events = new Events();
        barriers.arm(Point.SUBSCRIPTION_BEFORE_ACK);
        var task = new FutureTask<>(() ->
            {
            var pair = reader.listenAboveTen(events.removals(), events.upserts());
            barriers.pause(Point.SUBSCRIPTION_BEFORE_ACK, "listeners installed before subscription acknowledgement", DEADLINE);
            return pair;
            });
        Thread worker = start(task, "interop-subscription-before-ack");
        try
            {
            barriers.awaitReached(Point.SUBSCRIPTION_BEFORE_ACK, DEADLINE);
            writer.put("subscribed", 14);
            events.awaitSize(1);
            }
        finally
            {
            barriers.release(Point.SUBSCRIPTION_BEFORE_ACK);
            finish(worker, task, barriers);
            }
        var pair = task.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        require(events.changes().stream().anyMatch(c -> c.action() == Action.UPSERT && c.key().equals("subscribed")),
                "event written before acknowledgement was lost");
        reader.removeListeners(pair);
        }

    private static void verifySnapshotAndRepair(InteropBarriers barriers, InteropReferenceCache reader,
            InteropReferenceCache writer) throws Exception
        {
        reader.clear();
        reader.put("snap-old", 20);
        reader.put("snap-change", 21);
        var events = new Events();
        var pair = reader.listenAboveTen(events.removals(), events.upserts());
        try
            {
            Map<String, Integer> stale = race(barriers, Point.SNAPSHOT_BEFORE_PUBLISH,
                    () -> reader.queryGreaterThan(10, DEADLINE), () ->
                        {
                        writer.remove("snap-old");
                        writer.put("snap-change", 8);
                        writer.put("snap-new", 22);
                        });
            require(stale.equals(Map.of("snap-old", 20, "snap-change", 21)), "snapshot must be detached before publish");
            events.awaitSize(3);
            var deltas = events.changes();
            Map<String, Integer> repairedBySnapshotAndDeltas = new HashMap<>(stale);
            apply(repairedBySnapshotAndDeltas, deltas);
            Map<String, Integer> uncached = reader.queryGreaterThan(10);
            require(uncached.equals(Map.of("snap-new", 22)), "uncached snapshot repair mismatch: " + uncached);
            require(repairedBySnapshotAndDeltas.equals(uncached),
                    "deltas did not repair the stale snapshot: " + repairedBySnapshotAndDeltas);

            barriers.arm(Point.REPAIR_BEFORE_APPLY);
            var repair = new FutureTask<>(() ->
                {
                Map<String, Integer> snapshot = reader.queryGreaterThan(10);
                barriers.pause(Point.REPAIR_BEFORE_APPLY, "repair snapshot read before apply", DEADLINE);
                return snapshot;
                });
            Thread worker = start(repair, "interop-repair-before-apply");
            try
                {
                barriers.awaitReached(Point.REPAIR_BEFORE_APPLY, DEADLINE);
                writer.put("repair-new", 30);
                events.awaitSize(4);
                }
            finally
                {
                barriers.release(Point.REPAIR_BEFORE_APPLY);
                finish(worker, repair, barriers);
                }
            Map<String, Integer> beforeApply = repair.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
            Map<String, Integer> repaired = new HashMap<>(beforeApply);
            apply(repaired, events.changes().subList(3, events.changes().size()));
            require(repaired.equals(reader.queryGreaterThan(10)), "repair plus delta lost update: " + repaired);
            }
        finally
            {
            reader.removeListeners(pair);
            }
        }

    private static void verifyListenerLifetime(InteropReferenceCache reader, InteropReferenceCache writer)
            throws InterruptedException
        {
        reader.clear();
        List<Events> closed = new ArrayList<>();
        // the sixth registration is a sentinel for the last close
        for (int i = 0; i <= 5; i++)
            {
            var events = new Events();
            var pair = reader.listenAboveTen(events.removals(), events.upserts());
            try
                {
                writer.put("lifetime", 15 + i);
                events.awaitSize(1);
                for (Events previous : closed)
                    {
                    require(previous.changes().size() == 1, "Detached listener received an event");
                    }
                }
            finally
                {
                reader.removeListeners(pair);
                }
            closed.add(events);
            }
        }

    private static void verifyDestroyRecreate(ConfigurableCacheFactory factory)
        {
        NamedCache<String, Integer> old = factory.ensureCache(CACHE_NAME, RecoveryRaceCheck.class.getClassLoader());
        old.put("before-destroy", 1);
        old.destroy();
        NamedCache<String, Integer> replacement = factory.ensureCache(CACHE_NAME, RecoveryRaceCheck.class.getClassLoader());
        require(replacement.isEmpty(), "same-name recreated cache retained old data");
        replacement.put("after-recreate", 2);
        require(replacement.get("after-recreate") == 2, "recreated cache is not writable");
        replacement.destroy();
        }

    private static <T> T race(InteropBarriers barriers, Point point, Callable<T> read, Runnable write)
            throws Exception
        {
        barriers.arm(point);
        var task = new FutureTask<>(read);
        Thread worker = start(task, "interop-" + point);
        try
            {
            barriers.awaitReached(point, DEADLINE);
            write.run();
            }
        finally
            {
            barriers.release(point);
            finish(worker, task, barriers);
            }
        return task.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        }

    private static Thread start(FutureTask<?> task, String name)
        {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
        }

    private static void finish(Thread worker, FutureTask<?> task, InteropBarriers barriers) throws Exception
        {
        worker.join(DEADLINE.toMillis());
        if (worker.isAlive())
            {
            task.cancel(true);
            throw new AssertionError("Worker stuck at " + barriers.lastObservedState());
            }
        task.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        }

    private static void apply(Map<String, Integer> view, List<Change> changes)
        {
        for (Change change : changes)
            {
            if (change.action() == Action.REMOVE)
                {
                view.remove(change.key());
                }
            else
                {
                view.put(change.key(), change.value());
                }
            }
        }

    private static void require(boolean condition, String message)
        {
        if (!condition)
            {
            throw new AssertionError(message);
            }
        }

    private enum Action { REMOVE, UPSERT }

    private record Change(Action action, String key, Integer value)
        {
        }

    private static final class Events
        {
        private final LinkedBlockingQueue<Change> pending = new LinkedBlockingQueue<>();
        private final List<Change> observed = new ArrayList<>();

        SimpleMapListener<String, Integer> removals()
            {
            return new SimpleMapListener<String, Integer>().addEventHandler(event ->
                    pending.add(new Change(Action.REMOVE, event.getKey(), null)));
            }

        SimpleMapListener<String, Integer> upserts()
            {
            return new SimpleMapListener<String, Integer>().addEventHandler(event ->
                    pending.add(new Change(Action.UPSERT, event.getKey(), event.getNewValue())));
            }

        List<Change> changes()
            {
            pending.drainTo(observed);
            return List.copyOf(observed);
            }

        void awaitSize(int size) throws InterruptedException
            {
            long deadline = System.nanoTime() + DEADLINE.toNanos();
            while (observed.size() < size)
                {
                Change change = pending.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (change == null)
                    {
                    throw new AssertionError("Timed out waiting for " + size + " events; observed " + observed);
                    }
                observed.add(change);
                }
            }
        }
    }
