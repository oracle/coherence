/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.recovery;

import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.WrapperNamedCache;
import com.tangosol.util.MapEvent;
import com.tangosol.util.listener.SimpleMapListener;
import com.tangosol.util.ObservableHashMap;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static grpc.client.interop.recovery.InteropBarriers.Point;

/**
 * Offline smoke test against Coherence's real map event/filter implementation.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class RecoveryFixtureCheck
    {
    private static final Duration DEADLINE = Duration.ofSeconds(5);

    private RecoveryFixtureCheck()
        {
        }

    public static void main(String[] args) throws Exception
        {
        NamedCache<String, Integer> cache = new WrapperNamedCache<>(new ObservableHashMap<>(), "interop-recovery");
        var barriers  = new InteropBarriers();
        var reference = new InteropReferenceCache(cache, barriers);
        try
            {
            verifyEvent(reference, null, 8, Action.IGNORE);
            verifyEvent(reference, null, 12, Action.UPSERT);
            verifyEvent(reference, 9, null, Action.IGNORE);
            verifyEvent(reference, 9, 8, Action.IGNORE);
            verifyEvent(reference, 9, 12, Action.UPSERT);
            verifyEvent(reference, 11, null, Action.REMOVE);
            verifyEvent(reference, 11, 8, Action.REMOVE);
            verifyEvent(reference, 11, 12, Action.UPSERT);
            reference.clear();

            Integer stale = race(barriers, Point.MISS_AFTER_READ,
                    () -> reference.get("a", DEADLINE), () -> reference.put("a", 17));
            if (stale != null || !reference.queryGreaterThan(10).equals(Map.of("a", 17)))
                {
                throw new AssertionError("Miss did not precede the concurrent write");
                }

            var snapshot = race(barriers, Point.SNAPSHOT_BEFORE_PUBLISH,
                    () -> reference.queryGreaterThan(10, DEADLINE), () -> reference.put("b", 18));
            if (!snapshot.equals(Map.of("a", 17))
                    || !reference.queryGreaterThan(10).equals(Map.of("a", 17, "b", 18)))
                {
                throw new AssertionError("Snapshot did not isolate the concurrent write");
                }
            System.out.println("Verified eight view transitions, listener removal, stale miss and detached snapshot");
            }
        finally
            {
            cache.release();
            }
        }

    private static <T> T race(InteropBarriers barriers, Point point, Callable<T> read, Runnable write)
            throws Exception
        {
        barriers.arm(point);
        var task   = new FutureTask<>(read);
        var worker = new Thread(task, "interop-" + point);
        worker.start();
        try
            {
            barriers.awaitReached(point, DEADLINE);
            write.run();
            }
        finally
            {
            barriers.release(point);
            worker.join(DEADLINE.toMillis());
            if (worker.isAlive())
                {
                task.cancel(true);
                throw new AssertionError("Worker stuck at " + barriers.lastObservedState());
                }
            }
        return task.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        }

    private static void verifyEvent(InteropReferenceCache reference, Integer before, Integer after, Action expected)
        {
        reference.clear();
        if (before != null)
            {
            reference.put("k", before);
            }
        List<Change> changes = new ArrayList<>();
        var pair = reference.listenAboveTen(
                new SimpleMapListener<String, Integer>().addEventHandler(event ->
                        changes.add(new Change(Action.REMOVE, event.getId(), event.getKey(), null))),
                new SimpleMapListener<String, Integer>().addEventHandler(event ->
                        changes.add(new Change(Action.UPSERT, event.getId(), event.getKey(), event.getNewValue()))));
        try
            {
            if (after == null)
                {
                reference.remove("k");
                }
            else
                {
                reference.put("k", after);
                }
            int id = before == null ? MapEvent.ENTRY_INSERTED
                    : after == null ? MapEvent.ENTRY_DELETED : MapEvent.ENTRY_UPDATED;
            List<Change> wanted = expected == Action.IGNORE ? List.of()
                    : List.of(new Change(expected, id, "k", expected == Action.UPSERT ? after : null));
            if (!wanted.equals(changes))
                {
                throw new AssertionError(before + " -> " + after + " expected " + wanted + ", observed " + changes);
                }
            }
        finally
            {
            reference.removeListeners(pair);
            }
        changes.clear();
        reference.put("k", 20);
        reference.remove("k");
        if (!changes.isEmpty())
            {
            throw new AssertionError("Detached listeners received " + changes);
            }
        }

    private enum Action { IGNORE, REMOVE, UPSERT }

    private record Change(Action action, int eventId, String key, Integer value)
        {
        }
    }
