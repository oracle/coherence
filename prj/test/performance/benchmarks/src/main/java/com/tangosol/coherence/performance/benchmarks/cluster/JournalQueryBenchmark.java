/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.performance.benchmarks.cluster;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;

import com.tangosol.internal.util.QueryResult;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournal;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;

import com.tangosol.persistence.SafePersistenceWrappers;

import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.QueryRecord;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.aggregator.QueryRecorder;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.AndFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.LessFilter;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Supplier;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Single-member control for the cluster workload's QUERY and LONG_SUM.
 * Run in a fresh JVM. Pass "reads" for JFR diagnostics, "snapshot" for
 * partition snapshot allocation or "time", "all", "sum", "covered",
 * "residual", "entries", "sum-key" or "sum-value" for timings,
 * followed by the number of keys and payload bytes. Use -Djbm.memory=true
 * for the in-memory timing control and -Djbm.baseline=true for pre-fix reads.
 *
 * @author Aleks Seovic  2026.12.19
 * @since 27.01
 */
public class JournalQueryBenchmark
    {
    public static void main(String[] args)
            throws Exception
        {
        boolean fMemory = Boolean.getBoolean("jbm.memory");
        File    dir     = FileHelper.createTempDir();
        try
            {
            System.setProperty("coherence.cluster", "jbm-query-" + UUID.randomUUID());
            if ("reads".equals(args[0]))
                {
                System.setProperty("jbm.count.conversions", "true");
                }
            System.setProperty("coherence.serialization.allowed", ClusterWorkloadValue.class.getName());
            System.setProperty("coherence.wka", "127.0.0.1");
            System.setProperty("coherence.localhost", "127.0.0.1");
            System.setProperty("coherence.distributed.partitioncount", System.getProperty("jbm.partitions", "31"));
            System.setProperty("benchmark.cluster.backup.count", "0");
            System.setProperty("coherence.cacheconfig", fMemory
                    ? "cluster-workload-cache-config.xml" : "cluster-workload-journal-cache-config.xml");
            System.setProperty("coherence.override", "cluster-workload-persistence-coherence-override.xml");
            for (String sType : new String[] {"active", "backup", "snapshot", "trash"})
                {
                System.setProperty("benchmark.cluster.persistence." + sType + ".dir",
                        new File(dir, sType).getAbsolutePath());
                }

            NamedCache<Integer, ClusterWorkloadValue> cache = CacheFactory.getCache("cluster-workload-1");
            int cKeys = Integer.parseInt(args[1]);
            int cb    = Integer.parseInt(args[2]);
            Map<Integer, ClusterWorkloadValue> map = new HashMap<>();
            Set<Integer> setExpected = new HashSet<>();
            long lSum = 0;
            for (int i = 0; i < cKeys; i++)
                {
                map.put(i, new ClusterWorkloadValue(i % BUCKETS, i + 1L, new byte[cb]));
                if (i % BUCKETS == 0)
                    {
                    setExpected.add(i);
                    lSum += i + 1L;
                    }
                }
            cache.putAll(map);
            cache.addIndex(BUCKET, false, null);
            if ("covered".equals(args[0]))
                {
                cache.addIndex(COUNTER, false, null);
                }
            PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
            Storage storage = service.getStorage(cache.getCacheName());
            for (int nPart : service.getOwnedPartitions())
                {
                service.ensureIndexReady(nPart);
                }
            check(service.getPartitionCount(), service.getOwnedPartitions().cardinality());
            check(setExpected, new HashSet<>(cache.keySet(MATCH)));
            check(cKeys, cache.size());
            System.out.printf("keys=%d payload=%d partitions=%d matches=%d%n",
                    cKeys, cb, service.getPartitionCount(), setExpected.size());
            switch (args[0])
                {
                case "reads":
                    reads(cache, service, storage, setExpected, lSum, dir.toPath());
                    break;
                case "time":
                case "all":
                case "sum":
                case "covered":
                case "residual":
                case "entries":
                case "sum-key":
                case "sum-value":
                    time(cache, cKeys, args[0]);
                    break;
                case "snapshot":
                    snapshot(storage);
                    break;
                default:
                    throw new IllegalArgumentException("unknown benchmark mode: " + args[0]);
                }
            }
        finally
            {
            CacheFactory.getCacheFactoryBuilder().releaseAll(Thread.currentThread().getContextClassLoader());
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(dir);
            }
        }

    @SuppressWarnings("unchecked")
    private static void reads(NamedCache<Integer, ClusterWorkloadValue> cache, PartitionedCache service,
            Storage storage, Set<Integer> setExpected, long lSum, Path dir)
            throws Exception
        {
        int nPart = service.getKeyPartitioningStrategy().getKeyPartition(0);
        Map<Binary, Binary> map = storage.getPartitionAwareBackingMap().getPartitionMap(nPart);
        var store = service.getPersistentStore(nPart);
        System.out.printf("backing=%s internal=%s partitioned=%s index=%s persistent=%s%n",
                storage.getBackingMapInternal().getClass().getName(), storage.getBackingInternalCache().getClass().getName(),
                storage.getPartitionAwareBackingMap().getClass().getName(),
                storage.getPartitionIndexMap(nPart).get(BUCKET).getClass().getName(), storage.isPersistentBackingMap());
        System.out.printf("primary=%s store=%s delegate=%s%n", map.getClass().getName(),
                store.getClass().getName(), SafePersistenceWrappers.unwrap(store).getClass().getName());
        Binary key = map.keySet().iterator().next();
        int    c   = map.size();
        Path   jfr = dir.resolve("reads.jfr");
        System.out.println("sample partition keys=" + c);
        check(true, measure(jfr, "get", () -> map.get(key) != null));
        check(null, measure(jfr, "missing", () -> map.get(new Binary(new byte[] {42}))));
        check(c, measure(jfr, "size", map::size));
        check(false, measure(jfr, "isEmpty", map::isEmpty));
        check(true, measure(jfr, "contains", () -> map.containsKey(key)));
        check(c, measure(jfr, "keys", () -> map.keySet().toArray().length));
        check(c, measure(jfr, "entries", () -> map.entrySet().size()));

        QueryRecord record = cache.aggregate(MATCH, new QueryRecorder<>(QueryRecorder.RecordType.EXPLAIN));
        check(true, record.getResults().stream().flatMap(r -> r.getSteps().stream())
                .flatMap(step -> step.getIndexLookupRecords().stream())
                .anyMatch(index -> index.getIndexDescription() != null));
        long cOptimized = storage.getStatsOptimizedQueryCount().get();
        check(setExpected, measure(jfr, "QUERY", () -> new HashSet<>(cache.keySet(MATCH))));
        check(cOptimized + 1, storage.getStatsOptimizedQueryCount().get());
        QueryResult result = measure(jfr, "Storage.query", () ->
                storage.query(MATCH, Storage.QUERY_KEYS, service.getOwnedPartitions(), 0L));
        check(true, result.isOptimized());
        check(setExpected.size(), result.getCount());
        Set<Integer> setKeys = new HashSet<>();
        for (int i = 0; i < result.getCount(); i++)
            {
            setKeys.add((Integer) storage.getConverterUp().convert(result.getResults()[i]));
            }
        check(setExpected, setKeys);
        check(0, measure(jfr, "QUERY-empty", () -> cache.keySet(new EqualsFilter<>(BUCKET, -1)).size()));
        check(cache.size(), measure(jfr, "QUERY-all", () -> cache.keySet(AlwaysFilter.INSTANCE).size()));
        check(setExpected, measure(jfr, "QUERY-scan", () -> new HashSet<>(cache.keySet(
                new EqualsFilter<>(new ReflectionExtractor<>("getUnindexedBucket"), 0)))));
        check(lSum, measure(jfr, "LONG_SUM", () -> cache.aggregate(MATCH, new LongSum<>(COUNTER)), setExpected.size()));
        int cKeys = cache.size();
        int nLimit = (cKeys + 1) / 2;
        Set<Integer> subset = new HashSet<>(setExpected);
        subset.removeIf(n -> n >= nLimit);
        long lSubset = subset.stream().mapToLong(n -> n + 1L).sum();
        Filter<?> keyRange = new AndFilter(MATCH, new LessFilter<>(new KeyExtractor<>(), nLimit));
        Filter<?> valueRange = new AndFilter(MATCH, new LessFilter<>(COUNTER, nLimit + 1L));
        check(subset, measure(jfr, "KEY-residual", () -> new HashSet<>(cache.keySet(keyRange)), 0));
        check(subset, measure(jfr, "VALUE-residual", () -> new HashSet<>(cache.keySet(valueRange)), setExpected.size()));
        check(lSubset, measure(jfr, "SUM-key", () -> cache.aggregate(keyRange, new LongSum<>(COUNTER)), subset.size()));
        check(lSubset, measure(jfr, "SUM-value", () -> cache.aggregate(valueRange, new LongSum<>(COUNTER)), setExpected.size()));
        checkEntries(setExpected, measure(jfr, "ENTRY-index", () -> cache.entrySet(MATCH), setExpected.size(), -1));
        checkEntries(subset, measure(jfr, "ENTRY-key", () -> cache.entrySet(keyRange), subset.size(), -1));
        checkEntries(subset, measure(jfr, "ENTRY-value", () -> cache.entrySet(valueRange), setExpected.size(), -1));
        cache.addIndex(COUNTER, false, null);
        for (int part : service.getOwnedPartitions())
            {
            service.ensureIndexReady(part);
            }
        int cHits = 0;
        for (int i = 0; i < result.getCount(); i++)
            {
            Binary binKey = (Binary) result.getResults()[i];
            int n = (Integer) storage.getConverterUp().convert(binKey);
            var index = storage.getIndexMap(service.getKeyPartition(binKey)).get(COUNTER);
            check(n + 1L, index.get(binKey));
            cHits++;
            }
        System.out.println("counter forward probes=" + cHits);
        check(setExpected, measure(jfr, "QUERY+index", () -> new HashSet<>(cache.keySet(MATCH))));
        check(lSum, measure(jfr, "LONG_SUM+index", () -> cache.aggregate(MATCH, new LongSum<>(COUNTER)), 0));
        setKeys.add(-1); // explicit keys include an absent mapping
        check(lSum, measure(jfr, "LONG_SUM+keys", () -> cache.aggregate(setKeys, new LongSum<>(COUNTER)), 0));
        check(lSubset, measure(jfr, "SUM-key+index", () -> cache.aggregate(keyRange, new LongSum<>(COUNTER)), 0));
        check((long) cKeys * (cKeys + 1) / 2, measure(jfr, "LONG_SUM+all",
                () -> cache.aggregate(AlwaysFilter.INSTANCE, new LongSum<>(COUNTER)), 0));
        cache.removeIndex(COUNTER);
        check(lSum, measure(jfr, "LONG_SUM-removed",
                () -> cache.aggregate(MATCH, new LongSum<>(COUNTER)), setExpected.size()));
        }

    private static void checkEntries(Set<Integer> expected, Set<Map.Entry<Integer, ClusterWorkloadValue>> entries)
        {
        Set<Integer> keys = new HashSet<>();
        for (var entry : entries)
            {
            check(entry.getKey() + 1L, entry.getValue().getCounter());
            check(true, keys.add(entry.getKey()));
            }
        check(expected, keys);
        }

    private static <T> T measure(Path path, String sName, Supplier<T> operation)
            throws Exception
        {
        return measure(path, sName, operation, -1);
        }

    private static <T> T measure(Path path, String sName, Supplier<T> operation, int cExpected)
            throws Exception
        {
        return measure(path, sName, operation, cExpected, cExpected);
        }

    private static <T> T measure(Path path, String sName, Supplier<T> operation, int cExpected, int cExpectedConversions)
            throws Exception
        {
        T result;
        long cConversions = ClusterWorkloadValue.CONVERSIONS.sum();
        try (Recording recording = new Recording())
            {
            recording.enable("jdk.FileRead").withoutThreshold().withStackTrace();
            recording.start();
            result = operation.get();
            cConversions = ClusterWorkloadValue.CONVERSIONS.sum() - cConversions;
            recording.stop();
            recording.dump(path);
            }

        int  cReads = 0;
        int  cStore = 0;
        long cb     = 0;
        Map<String, Integer> mapReads = new HashMap<>();
        Map<String, Integer> mapCauses = new HashMap<>();
        try (RecordingFile file = new RecordingFile(path))
            {
            while (file.hasMoreEvents())
                {
                RecordedEvent event = file.readEvent();
                if (!"jdk.FileRead".equals(event.getEventType().getName())
                        || !event.getString("path").contains("journal-"))
                    {
                    continue;
                    }
                for (var frame : event.getStackTrace().getFrames())
                    {
                    var method = frame.getMethod();
                    if (PartitionJournal.class.getName().equals(method.getType().getName()))
                        {
                        if ("read".equals(method.getName()))
                            {
                            cReads++;
                            cb += event.getLong("bytesRead");
                            mapReads.merge(event.getString("path"), 1, Integer::sum);
                            String cause = event.getStackTrace().getFrames().stream()
                                    .map(f -> f.getMethod())
                                    .filter(m -> m.getType().getName().endsWith(".JournalBackingMap"))
                                    .map(m -> m.getName()).filter(s -> !"iterateExtent".equals(s))
                                    .findFirst().orElse("other");
                            mapCauses.merge(cause, 1, Integer::sum);
                            }
                        else if ("readStoreEntry".equals(method.getName()))
                            {
                            cStore++;
                            }
                        break;
                        }
                    }
                }
            }
        System.out.printf("%-16s reads=%d bytes=%d storeEntryReads=%d conversions=%d files=%d %s%n",
                sName, cReads, cb, cStore, cConversions, mapReads.size(), mapCauses);
        if ("get".equals(sName))
            {
            check(1, cReads);
            }
        else if (!Boolean.getBoolean("jbm.baseline") && cExpected >= 0)
            {
            check(cExpected, cReads);
            if (cExpectedConversions >= 0)
                {
                check((long) cExpectedConversions, cConversions);
                }
            check(0, cStore);
            }
        else if (!Boolean.getBoolean("jbm.baseline") && !"entries".equals(sName) && !"QUERY-scan".equals(sName))
            {
            check(0, cReads);
            check(0, cStore);
            }
        return result;
        }

    private static void snapshot(Storage storage)
        {
        var map = storage.getPartitionAwareBackingMap().getPartitionMap(0);
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        int c = map.size();
        check(true, c > 0);
        for (int i = -1; i < 5; i++)
            {
            long cb = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int j = 0; j < 100; j++)
                {
                if (map.keySet().toArray().length != c)
                    {
                    throw new AssertionError("inconsistent snapshot");
                    }
                }
            long elapsed = System.nanoTime() - start;
            long allocated = bean.getCurrentThreadAllocatedBytes() - cb;
            System.out.printf("round=%d snapshot keys=%d bytes/op=%d us/op=%.1f%n",
                    i, c, allocated / 100, elapsed / 1e5);
            }
        }

    private static void time(NamedCache<Integer, ClusterWorkloadValue> cache, int cKeys, String sMode)
        {
        boolean fAll = "all".equals(sMode);
        boolean fValue = "sum-value".equals(sMode);
        boolean fRangeSum = "sum-key".equals(sMode) || fValue;
        boolean fSum = "sum".equals(sMode) || "covered".equals(sMode) || fRangeSum;
        boolean fEntries = "entries".equals(sMode);
        boolean fResidual = "residual".equals(sMode) || fEntries || fRangeSum;
        for (int i = -1; i < 5; i++)
            {
            SplittableRandom random = new SplittableRandom(40477401 + i);
            long[] times = new long[1024];
            int c = 0;
            long start = System.nanoTime();
            long elapsed;
            do
                {
                if (c == times.length)
                    {
                    times = Arrays.copyOf(times, c * 2);
                    }
                int  bucket = random.nextInt(BUCKETS);
                int  nLimit = fResidual ? (cKeys + 1) / 2 : cKeys;
                long count  = (nLimit + BUCKETS - 1 - bucket) / BUCKETS;
                long expected = fAll ? cKeys : fSum
                        ? count * (bucket + 1L) + BUCKETS * count * (count - 1) / 2
                        : count;
                Filter<?> filter = fAll ? AlwaysFilter.INSTANCE : new EqualsFilter<>(BUCKET, bucket);
                if (fResidual)
                    {
                    filter = new AndFilter(filter, fValue
                            ? new LessFilter<>(COUNTER, nLimit + 1L)
                            : new LessFilter<>(new KeyExtractor<>(), nLimit));
                    }
                long before = System.nanoTime();
                long actual = fSum ? cache.aggregate(filter, new LongSum<>(COUNTER))
                        : fEntries ? cache.entrySet(filter).size() : cache.keySet(filter).size();
                times[c++] = System.nanoTime() - before;
                check(expected, actual);
                elapsed = System.nanoTime() - start;
                }
            while (elapsed < (i < 0 ? 3_000_000_000L : 1_000_000_000L));
            Arrays.sort(times, 0, c);
            System.out.printf("round=%d %s ops/s=%.1f p50=%.3fms p95=%.3fms%n", i, sMode,
                    c * 1e9 / elapsed, times[(c - 1) / 2] / 1e6, times[(c - 1) * 95 / 100] / 1e6);
            }
        }

    private static void check(Object expected, Object actual)
        {
        if (!Objects.equals(expected, actual))
            {
            throw new AssertionError("expected " + expected + " but got " + actual);
            }
        }

    private static final int BUCKETS = 64;
    private static final ValueExtractor<ClusterWorkloadValue, Integer> BUCKET =
            new ReflectionExtractor<>("getBucket");
    private static final ValueExtractor<ClusterWorkloadValue, Long> COUNTER =
            new ReflectionExtractor<>("getCounter");
    private static final Filter<ClusterWorkloadValue> MATCH = new EqualsFilter<>(BUCKET, 0);
    }
