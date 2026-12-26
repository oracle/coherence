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
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Executable live check for event filtering and cache recovery operations.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class LiveRecoveryCheck
    {
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(15);

    private LiveRecoveryCheck()
        {
        }

    public static void main(String[] args) throws Exception
        {
        String cacheName = args.length == 0 ? "pof-recovery-live-" + System.nanoTime() : args[0];
        if (!cacheName.startsWith("pof-recovery-"))
            {
            throw new IllegalArgumentException("Cache name must start with pof-recovery-");
            }
        System.setProperty("coherence.cluster", "grpc-recovery-" + Long.toHexString(System.nanoTime()));
        System.setProperty("coherence.ttl", "0");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder()
                .getConfigurableCacheFactory("grpc/client/interop/conversion/cache-config.xml", null);
        NamedCache<String, Integer> cache = factory.ensureCache(cacheName, null);
        EventStream stream = new EventStream();
        Recorder lite = new Recorder("lite", stream);
        Recorder full = new Recorder("full", stream);
        InteropReferenceCache reference = new InteropReferenceCache(cache, new InteropBarriers());
        InteropReferenceCache.ListenerPair listeners = reference.listenAboveTen(lite, full);
        try
            {
            List<String> observed = new ArrayList<>();
            observed.add(transition(cache, stream, "pair-1", null, 8, null));
            observed.add(transition(cache, stream, "pair-2", null, 12, MapEvent.ENTRY_INSERTED));
            observed.add(transition(cache, stream, "pair-3", 9, null, null));
            observed.add(transition(cache, stream, "pair-4", 9, 8, null));
            observed.add(transition(cache, stream, "pair-5", 9, 12, MapEvent.ENTRY_UPDATED));
            observed.add(transition(cache, stream, "pair-6", 11, null, MapEvent.ENTRY_DELETED));
            observed.add(transition(cache, stream, "pair-7", 11, 8, MapEvent.ENTRY_UPDATED));
            observed.add(transition(cache, stream, "pair-8", 11, 12, MapEvent.ENTRY_UPDATED));
            cache.put("expiry", 17, 500L);
            stream.expect("full", MapEvent.ENTRY_INSERTED, "expiry", 17);
            observed.add(stream.expect("lite", MapEvent.ENTRY_DELETED, "expiry", null));

            cache.put("clear-a", 21);
            stream.expect("full", MapEvent.ENTRY_INSERTED, "clear-a", 21);
            cache.put("clear-b", 22);
            stream.expect("full", MapEvent.ENTRY_INSERTED, "clear-b", 22);
            cache.clear();
            stream.expectDeletes(List.of("clear-a", "clear-b"));
            require(cache.isEmpty(), "clear did not empty the live cache");
            cache.put("truncate-a", 31);
            stream.expect("full", MapEvent.ENTRY_INSERTED, "truncate-a", 31);
            cache.truncate();
            require(cache.isEmpty(), "truncate did not empty the live cache");

            cache.put("query-a", 20);
            stream.expect("full", MapEvent.ENTRY_INSERTED, "query-a", 20);
            cache.put("query-b", 9);
            require(Map.of("query-a", 20).equals(reference.queryGreaterThan(10)), "uncached Java predicate query mismatch");
            cache.remove("query-a");
            stream.expect("lite", MapEvent.ENTRY_DELETED, "query-a", null);
            System.out.println("PASS cache=" + cacheName + " event-checks=" + observed.size()
                    + " pairs=8 expiry=true clear=true truncate=true query=uncached");
            System.out.println("observed=" + observed);
            }
        finally
            {
            reference.removeListeners(listeners);
            cache.clear();
            cache.release();
            factory.dispose();
            CacheFactory.shutdown();
            }
        }

    private static String transition(NamedCache<String, Integer> cache, EventStream stream, String key, Integer before, Integer after,
                                     Integer expectedId) throws InterruptedException
        {
        if (before != null)
            {
            cache.put(key, before);
            if (before > 10)
                {
                stream.expect("full", MapEvent.ENTRY_INSERTED, key, before);
                }
            }
        if (after == null)
            {
            cache.remove(key);
            }
        else
            {
            cache.put(key, after);
            }
        cache.put(key, 31);
        cache.remove(key);
        if (expectedId != null)
            {
            boolean removed = after == null || after <= 10;
            stream.expect(removed ? "lite" : "full", expectedId, key, removed ? null : after);
            }
        // a same-key marker follows even an ignored transition
        stream.expect("full", after == null ? MapEvent.ENTRY_INSERTED : MapEvent.ENTRY_UPDATED, key, 31);
        stream.expect("lite", MapEvent.ENTRY_DELETED, key, null);
        return key + ':' + before + "->" + after + " expected=" + expectedId;
        }

    private static void require(boolean condition, String message)
        {
        if (!condition)
            {
            throw new AssertionError(message);
            }
        }

    private record Observed(String listener, int id, String key, Integer oldValue, Integer newValue)
        {
        }

    private static final class EventStream
        {
        private final BlockingQueue<Observed> events = new LinkedBlockingQueue<>();

        private String expect(String listener, int id, String key, Integer value) throws InterruptedException
            {
            long deadline = System.nanoTime() + EVENT_TIMEOUT.toNanos();
            while (true)
                {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0)
                    {
                    throw new AssertionError("Timed out waiting for " + listener + " event " + id + " key=" + key);
                    }
                Observed event = events.poll(remaining, TimeUnit.NANOSECONDS);
                if (event == null)
                    {
                    throw new AssertionError("Timed out waiting for event; expected=" + listener + ':' + id + ':' + key);
                    }
                if (event.id == id && event.key.equals(key) && event.listener.equals(listener)
                        && (value == null || java.util.Objects.equals(value,
                                id == MapEvent.ENTRY_DELETED ? event.oldValue : event.newValue)))
                    {
                    return listener + ':' + event.id + ':' + event.key + ':'
                            + (id == MapEvent.ENTRY_DELETED ? event.oldValue : event.newValue);
                    }
                throw new AssertionError("Unexpected ordered event " + event + " while waiting for " + listener + ':' + id + ':' + key);
                }
            }

        private void expectDeletes(List<String> expectedKeys) throws InterruptedException
            {
            HashSet<String> remaining = new HashSet<>(expectedKeys);
            if (remaining.size() != expectedKeys.size())
                {
                throw new AssertionError("Duplicate expected clear key: " + expectedKeys);
                }
            long deadline = System.nanoTime() + EVENT_TIMEOUT.toNanos();
            while (!remaining.isEmpty())
                {
                long nanos = deadline - System.nanoTime();
                Observed event = nanos <= 0 ? null : events.poll(nanos, TimeUnit.NANOSECONDS);
                if (event == null)
                    {
                    throw new AssertionError("Timed out waiting for clear deletes; remaining=" + remaining);
                    }
                if (!"lite".equals(event.listener) || event.id != MapEvent.ENTRY_DELETED
                        || !remaining.remove(event.key))
                    {
                    throw new AssertionError("Unexpected or duplicate clear event: " + event + "; remaining=" + remaining);
                    }
                }
            }
        }

    private static final class Recorder implements MapListener<String, Integer>
        {
        private final String name;
        private final EventStream stream;

        private Recorder(String name, EventStream stream)
            {
            this.name = name;
            this.stream = stream;
            }

        @Override public void entryInserted(MapEvent<String, Integer> event) { record(event); }
        @Override public void entryUpdated(MapEvent<String, Integer> event) { record(event); }
        @Override public void entryDeleted(MapEvent<String, Integer> event) { record(event); }

        private void record(MapEvent<String, Integer> event)
            {
            stream.events.add(new Observed(name, event.getId(), String.valueOf(event.getKey()),
                    event.getOldValue(), event.getNewValue()));
            }
        }
    }
