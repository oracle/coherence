/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package partition;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.DefaultConfigurableCacheFactory;
import com.tangosol.net.ExtensibleConfigurableCacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.run.xml.XmlHelper;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.Filter;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapEvent;
import com.tangosol.util.Processors;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.GreaterEqualsFilter;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Standalone local/OCI fixture for direct LocalMap Storage and ownership changes.
 * Control files affect only the process's private test directory.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class LocalMapProcess
    {
    public static void main(String[] args) throws Exception
        {
        String action = args[0];
        Path root = Path.of(args[1]);
        Files.createDirectories(root);
        Thread.ofPlatform().daemon().name("LocalMap fixture abort").start(() ->
            {
            try
                {
                while (!Files.exists(root.resolve("abort"))) Thread.sleep(100);
                Runtime.getRuntime().halt(90);
                }
            catch (InterruptedException ignored)
                {
                Thread.currentThread().interrupt();
                }
            });
        ConfigurableCacheFactory factory = Boolean.getBoolean("localmap.legacy")
                ? new DefaultConfigurableCacheFactory(XmlHelper.loadFileOrResource(
                        "local-map-cache-config.xml", "test configuration", LocalMapProcess.class.getClassLoader()))
                : new ExtensibleConfigurableCacheFactory(
                        ExtensibleConfigurableCacheFactory.DependenciesHelper.newInstance("local-map-cache-config.xml"));
        CacheFactory.setConfigurableCacheFactory(factory);
        try
            {
            NamedCache<Integer, Integer> cache = factory.ensureCache("local-map-data", null);
            var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
            if ("server".equals(action))
                {
                var storage = service.getStorage(cache.getCacheName());
                check(storage.getBackingMapInternal() instanceof LocalMap, "factory substituted another map");
                check(!storage.isPreferPutAllPrimary(), "singleton putAll optimization");
                check(!storage.isPotentiallyEvicting(), "unexpected expiry or eviction");
                if (Boolean.getBoolean("localmap.materialized"))
                    {
                    for (String profile : PROFILES) factory.ensureCache(profile, null);
                    }
                Files.writeString(root.resolve("ready"), "LocalMap member=" + service.getThisMember().getId());
                while (!Files.exists(root.resolve("stop")))
                    {
                    if (Files.exists(root.resolve("halt")))
                        {
                        Runtime.getRuntime().halt(89);
                        }
                    Thread.sleep(100);
                    }
                }
            else
                {
                awaitOwners(service, Integer.getInteger("localmap.owners", 2));
                StringBuilder ownership = new StringBuilder();
                for (int p = 0; p < service.getPartitionCount(); p++)
                    ownership.append(p).append(':').append(service.getPartitionOwner(p).getId())
                            .append(':').append(service.getBackupOwner(p, 1).getId()).append('\n');
                Files.writeString(root.resolve("ownership"), ownership);
                if (Boolean.getBoolean("localmap.materialized") && !"owners".equals(action))
                    {
                    materialized(factory, action, root);
                    Files.writeString(root.resolve("result"), action + " PASS");
                    return;
                    }
                switch (action)
                    {
                    case "owners":
                        break;
                    case "seed":
                        cache.addIndex(IdentityExtractor.INSTANCE, true, null);
                        normalize(cache);
                        verify(cache);
                        exercise(factory);
                        break;
                    case "load":
                        load(cache, root);
                        break;
                    case "verify":
                        verify(cache);
                        break;
                    case "normalize":
                        normalize(cache);
                        verify(cache);
                        break;
                    case "lifecycle":
                        // Verify the preceding join/departure before truncate can hide loss.
                        verify(cache);
                        exercise(factory);
                        cache.truncate();
                        check(cache.isEmpty(), "truncate retained values");
                        normalize(cache);
                        verify(cache);
                        cache.destroy();
                        cache = factory.ensureCache("local-map-data", null);
                        check(cache.isEmpty(), "destroy/recreate retained values");
                        cache.addIndex(IdentityExtractor.INSTANCE, true, null);
                        normalize(cache);
                        verify(cache);
                        break;
                    default:
                        throw new IllegalArgumentException(action);
                    }
                Files.writeString(root.resolve("result"), action + " PASS");
                }
            }
        finally
            {
            factory.dispose();
            CacheFactory.shutdown();
            }
        }

    public static void normalize(NamedCache<Integer, Integer> cache)
        {
        Map<Integer, Integer> values = new HashMap<>();
        for (int i = 0; i < KEYS; i++) values.put(i, i);
        cache.putAll(values);
        }

    public static void verify(NamedCache<Integer, Integer> cache)
        {
        check(cache.size() == KEYS, "size=" + cache.size());
        for (int i = 0; i < KEYS; i++)
            check(Integer.valueOf(i).equals(cache.get(i)), "value key=" + i);
        var filter = new GreaterEqualsFilter(IdentityExtractor.INSTANCE, KEYS / 2);
        var entries = cache.entrySet(filter);
        check(entries.size() == KEYS / 2, "indexed query size=" + entries.size());
        for (var entry : entries)
            check(entry.getKey().equals(entry.getValue()) && entry.getValue() >= KEYS / 2, "indexed value");
        check(cache.invokeAll(filter, Processors.readOnly(InvocableMap.Entry::getValue)).size() == KEYS / 2,
                "read-only filtered invokeAll");
        check(cache.invokeAll(java.util.Set.of(1, 2, 3), Processors.readOnly(InvocableMap.Entry::getValue))
                .equals(Map.of(1, 1, 2, 2, 3, 3)), "read-only keyed invokeAll");
        }

    public static void load(NamedCache<Integer, Integer> cache, Path root) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Integer.getInteger("localmap.seconds", 40));
        var acknowledged = new java.util.concurrent.atomic.AtomicIntegerArray(KEYS);
        for (int i = 0; i < KEYS; i++) acknowledged.set(i, i);
        AtomicLong writes = new AtomicLong();
        AtomicLong queries = new AtomicLong();
        Files.writeString(root.resolve("running"), "started");
        try (var pool = Executors.newFixedThreadPool(6))
            {
            List<Future<?>> tasks = new ArrayList<>();
            for (int writer = 0; writer < 4; writer++)
                {
                final int slot = writer;
                tasks.add(pool.submit(() ->
                    {
                    int round = 0;
                    while (System.nanoTime() < deadline)
                        {
                        Map<Integer, Integer> batch = new HashMap<>();
                        for (int i = KEYS / 4 + slot; i < KEYS; i += 4)
                            {
                            int value = i + (round % 8) * KEYS;
                            if ((round & 1) == 0)
                                batch.put(i, value);
                            else
                                {
                                cache.invoke(i, new SetValue(value, 0));
                                acknowledged.set(i, value);
                                writes.incrementAndGet();
                                }
                            }
                        if (!batch.isEmpty())
                            {
                            cache.putAll(batch);
                            batch.forEach(acknowledged::set);
                            writes.addAndGet(batch.size());
                            }
                        round++;
                        }
                    }));
                }
            for (int reader = 0; reader < 2; reader++)
                tasks.add(pool.submit(() ->
                    {
                    Filter filter = new GreaterEqualsFilter(IdentityExtractor.INSTANCE, KEYS * 4);
                    while (System.nanoTime() < deadline)
                        {
                        for (var entry : cache.entrySet(filter))
                            check(entry.getValue() >= KEYS * 4, "index returned nonmatching value");
                        cache.invokeAll(filter, Processors.readOnly(InvocableMap.Entry::getValue));
                        queries.incrementAndGet();
                        }
                    }));
            for (Future<?> task : tasks) task.get(180, TimeUnit.SECONDS);
            }
        // Check acknowledged state BEFORE normalization can hide a lost value.
        // The first quarter is never rewritten during load, so failure recovery
        // must also preserve old values that subsequent writes cannot repair.
        check(cache.size() == KEYS, "post-load size");
        Map<Integer, Integer> expectedMatches = new HashMap<>();
        for (int i = 0; i < KEYS; i++)
            {
            int expected = acknowledged.get(i);
            check(Integer.valueOf(expected).equals(cache.get(i)), "acknowledged value lost at key " + i);
            if (expected >= KEYS * 4) expectedMatches.put(i, expected);
            }
        var finalFilter = new GreaterEqualsFilter(IdentityExtractor.INSTANCE, KEYS * 4);
        check(cache.entrySet(finalFilter).equals(expectedMatches.entrySet()), "post-load indexed values");
        check(cache.invokeAll(finalFilter, Processors.readOnly(InvocableMap.Entry::getValue))
                .equals(expectedMatches), "post-load indexed invokeAll");
        Files.writeString(root.resolve("acknowledged"), "verified " + KEYS + " keys including " + KEYS / 4 + " unchanged canaries");
        normalize(cache);
        verify(cache);
        Files.writeString(root.resolve("counts"), "writes=" + writes + " queries=" + queries);
        check(writes.get() > 0 && queries.get() > 0, "no concurrent progress");
        }

    public static void exercise(ConfigurableCacheFactory factory) throws Exception
        {
        NamedCache<Integer, Integer> cache = factory.ensureCache("local-map-contract", null);
        cache.clear();
        List<MapEvent<? extends Integer, ? extends Integer>> events = java.util.Collections.synchronizedList(new ArrayList<>());
        var received = new java.util.concurrent.CountDownLatch(4);
        var listener = new SimpleMapListener<Integer, Integer>().addEventHandler(event ->
            {
            events.add(event);
            received.countDown();
            }).synchronous();
        cache.addMapListener(listener);
        try
            {
            cache.put(1, 1);
            cache.put(1, 2, -1L);
            cache.invoke(1, new SetValue(3, 0));
            cache.remove(1);
            // Synchronous selects the client service thread; it is not an
            // acknowledgment barrier between response and event delivery.
            check(received.await(30, TimeUnit.SECONDS), "missing events: " + events);
            check(events.size() == 4, "event count=" + events.size());
            check(events.get(0).getOldValue() == null && events.get(0).getNewValue() == 1, "insert event");
            check(events.get(1).getOldValue() == 1 && events.get(1).getNewValue() == 2, "update event");
            check(events.get(2).getOldValue() == 2 && events.get(2).getNewValue() == 3, "invoke event");
            check(events.get(3).getOldValue() == 3 && events.get(3).getNewValue() == null, "delete event");
            expectExpiryFailure(() -> cache.put(2, 2, 10000L));
            expectExpiryFailure(() -> cache.invoke(2, new SetValue(2, 10000L)));
            check(!cache.containsKey(2) && events.size() == 4, "rejected TTL mutated data/events");
            cache.putAll(Map.of(3, 3, 4, 4));
            cache.invokeAll(java.util.Set.of(3, 4), new SetValue(7, -1));
            check(cache.getAll(java.util.Set.of(3, 4)).equals(Map.of(3, 7, 4, 7)), "invokeAll");
            cache.clear();
            check(cache.isEmpty(), "clear");
            }
        finally
            {
            cache.removeMapListener(listener);
            cache.destroy();
            }
        }

    private static void expectExpiryFailure(Runnable operation)
        {
        try
            {
            operation.run();
            }
        catch (RuntimeException expected)
            {
            for (Throwable cause = expected; cause != null; cause = cause.getCause())
                if (cause.getMessage() != null && cause.getMessage().contains("LocalMap does not support entry expiry"))
                    return;
            throw expected;
            }
        throw new AssertionError("Positive TTL was accepted");
        }

    static void awaitOwners(PartitionedCache service, int owners) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (System.nanoTime() < deadline)
            {
            if (ownershipReady(service, owners)) return;
            Thread.sleep(100);
            }
        throw new AssertionError("Ownership did not stabilize with " + owners + " storage members");
        }

    /** Membership on a client can precede the new member's first assignment. */
    static boolean ownershipReady(PartitionedCache service, int owners)
        {
        var members = new java.util.HashSet<>(service.getOwnershipEnabledMembers());
        if (members.size() != owners || service.isDistributionInProgress() || service.isTransferInProgress())
            return false;
        Map<com.tangosol.net.Member, Integer> primaryCounts = new HashMap<>();
        for (int p = 0; p < service.getPartitionCount(); p++)
            {
            var primary = service.getPartitionOwner(p);
            var backup  = service.getBackupOwner(p, 1);
            if (!members.contains(primary) || !members.contains(backup) || primary.equals(backup))
                return false;
            primaryCounts.merge(primary, 1, Integer::sum);
            }
        // these equal-capacity fixtures require completed, balanced primary assignment
        int minimum = service.getPartitionCount() / owners;
        return primaryCounts.keySet().equals(members)
                && primaryCounts.values().stream().allMatch(count -> count >= minimum && count <= minimum + 1);
        }

    private static void check(boolean condition, String message)
        {
        if (!condition) throw new AssertionError(message);
        }

    public static class SetValue implements InvocableMap.EntryProcessor<Integer, Integer, Integer>, Serializable
        {
        public SetValue(int value, long expiry) { this.value = value; this.expiry = expiry; }
        @Override public Integer process(InvocableMap.Entry<Integer, Integer> entry)
            {
            entry.setValue(value);
            ((BinaryEntry) entry).expire(expiry);
            return value;
            }
        private final int value;
        private final long expiry;
        }


    /** Qualify the four population/budget combinations through the same service. */
    public static void materialized(ConfigurableCacheFactory factory, String action, Path root) throws Exception
        {
        if ("load".equals(action))
            {
            try (var pool = Executors.newFixedThreadPool(PROFILES.length))
                {
                List<Future<?>> tasks = new ArrayList<>();
                for (String profile : PROFILES)
                    {
                    Path directory = root.resolve(profile);
                    Files.createDirectories(directory);
                    tasks.add(pool.submit(() ->
                        {
                        try
                            {
                            load(factory.ensureCache(profile, null), directory);
                            }
                        catch (Exception e)
                            {
                            throw new RuntimeException(e);
                            }
                        }));
                    }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                for (String profile : PROFILES)
                    {
                    while (!Files.exists(root.resolve(profile).resolve("running")))
                        {
                        check(System.nanoTime() < deadline, "load did not start: " + profile);
                        Thread.sleep(10);
                        }
                    }
                Files.writeString(root.resolve("running"), "all four profiles started");
                for (Future<?> task : tasks) task.get(210, TimeUnit.SECONDS);
                }
            }
        for (String profile : PROFILES)
            {
            NamedCache<Integer, Integer> cache = factory.ensureCache(profile, null);
            if ("seed".equals(action))
                {
                normalize(cache);
                var initial = metrics(cache);
                if (profile.contains("lazy"))
                    check(total(initial, "size") == 0, "lazy profile populated before a read: " + initial);
                else
                    awaitRetained(cache, profile.contains("bounded")
                            ? 256L * initial.size() : KEYS);
                recordMetrics(root, profile, "before-first-read", metrics(cache));
                check(sum(cache) == (long) KEYS * (KEYS - 1) / 2, "first aggregation");
                check(sum(cache) == (long) KEYS * (KEYS - 1) / 2, "repeated aggregation");
                check(total(metrics(cache), "hits") > 0, "materialization was bypassed: " + profile);
                cache.addIndex(IdentityExtractor.INSTANCE, true, null);
                }
            if ("lifecycle".equals(action))
                {
                // check ownership changes before any clearing can hide lost data
                verify(cache);
                cache.truncate();
                check(cache.isEmpty(), "truncate retained data: " + profile);
                awaitRetained(cache, 0);
                normalize(cache);
                verify(cache);
                cache.destroy();
                cache = factory.ensureCache(profile, null);
                check(cache.isEmpty(), "destroy/recreate retained data: " + profile);
                check(total(metrics(cache), "size") == 0, "old materializations survived recreation");
                normalize(cache);
                cache.addIndex(IdentityExtractor.INSTANCE, true, null);
                }
            if (!java.util.Set.of("seed", "load", "verify", "lifecycle").contains(action))
                throw new IllegalArgumentException(action);
            verify(cache);
            // remove the identity index so the sum must read values, not index contents
            cache.removeIndex(IdentityExtractor.INSTANCE);
            long before = total(metrics(cache), "hits");
            check(sum(cache) == (long) KEYS * (KEYS - 1) / 2, "unindexed sum: " + profile);
            check(sum(cache) == (long) KEYS * (KEYS - 1) / 2, "repeat unindexed sum: " + profile);
            var after = metrics(cache);
            check(total(after, "hits") > before, "no resident reuse: " + profile);
            check(total(after, "failures") == 0, "warmup failure: " + after);
            if (!profile.contains("bounded"))
                check(total(after, "size") == KEYS, "unlimited population incomplete: " + after);
            else
                check(total(after, "size") > 0 && after.stream().allMatch(m -> m.get("size") <= 256
                        && m.get("units") <= 256), "budget violated or empty: " + after);
            recordMetrics(root, profile, action, after);
            cache.addIndex(IdentityExtractor.INSTANCE, true, null);
            verify(cache);
            }
        }

    private static long sum(NamedCache<Integer, Integer> cache)
        {
        return cache.aggregate(new com.tangosol.util.aggregator.LongSum<Integer>(IdentityExtractor.INSTANCE));
        }

    private static void awaitRetained(NamedCache<Integer, Integer> cache, long expected) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        List<Map<String, Long>> samples;
        do
            {
            samples = metrics(cache);
            if (total(samples, "size") == expected) return;
            Thread.sleep(20);
            }
        while (System.nanoTime() < deadline);
        throw new AssertionError("retained size expected " + expected + ": " + samples);
        }

    private static long total(List<Map<String, Long>> samples, String field)
        {
        return samples.stream().mapToLong(m -> m.get(field)).sum();
        }

    private static List<Map<String, Long>> metrics(NamedCache<Integer, Integer> cache)
        {
        var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
        Map<Integer, Integer> keys = new HashMap<>();
        for (int i = 0; i < KEYS; i++)
            {
            var key = (com.tangosol.util.Binary) service.getBackingMapContext().getKeyToInternalConverter().convert(i);
            var owner = service.getPartitionOwner(service.getKeyPartition(key));
            if (owner != null) keys.putIfAbsent(owner.getId(), i);
            }
        check(keys.size() == service.getOwnershipEnabledMembers().size(), "incomplete metrics ownership");
        List<Map<String, Long>> result = new ArrayList<>();
        for (int key : keys.values()) result.add(cache.invoke(key, new Metrics()));
        return result;
        }

    private static void recordMetrics(Path root, String profile, String stage, List<Map<String, Long>> samples)
            throws Exception
        {
        StringBuilder text = new StringBuilder(stage).append('\n');
        for (Map<String, Long> sample : samples)
            {
            sample.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(e -> text.append(e.getKey()).append('=').append(e.getValue()).append(' '));
            text.append('\n');
            }
        Files.writeString(root.resolve(profile + ".stats"), text,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }

    public static class Metrics implements InvocableMap.EntryProcessor<Integer, Integer, Map<String, Long>>,
            Serializable
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        public Map<String, Long> process(InvocableMap.Entry<Integer, Integer> entry)
            {
            var storage = ((com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService
                    .partitionedCache.Storage.BinaryEntry) entry).getStorage();
            check(storage.getBackingMapInternal() instanceof LocalMap, "not LocalMap");
            var controller = storage.getMaterializationCache();
            check(controller != null, "materialization not enabled");
            String name = storage.getCacheName();
            check(controller.eager() == name.contains("eager"), "population mismatch");
            check(controller.highUnits() == (name.contains("bounded") ? 256 : 0), "limit mismatch");
            var statistics = controller.statistics();
            Map<String, Long> result = new HashMap<>();
            result.put("member", (long) storage.getService().getThisMember().getId());
            result.put("size", controller.size());
            result.put("units", controller.units());
            result.put("highUnits", controller.highUnits());
            result.put("eager", controller.eager() ? 1L : 0L);
            result.put("hits", statistics.hits.sum());
            result.put("misses", statistics.misses.sum());
            result.put("admissions", statistics.admissions.sum());
            result.put("invalidations", statistics.invalidations.sum());
            result.put("evictions", controller.evictions());
            result.put("failures", controller.failures());
            return result;
            }
        }

    public static final String[] PROFILES = {"local-map-lazy-all", "local-map-lazy-bounded",
            "local-map-eager-all", "local-map-eager-bounded"};

    public static final int KEYS = 2048;
    }
