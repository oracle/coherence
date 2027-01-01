/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.performance.benchmarks.cluster;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.LessFilter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.Serializable;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real-cluster backing-map comparison using normal XML configuration.
 * Commands arrive on stdin; bounded orchestration owns process lifetime.
 * No reflection changes product state. Runs on both pre-LocalMap and current JARs.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class BackingMapLoad
    {
    static final int N = 6144, BATCH = 256, HOT = 3, MAX_USERS = 8;
    static final List<List<Integer>> batches = new ArrayList<>();
    static final com.sun.management.OperatingSystemMXBean os =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    static final com.sun.management.ThreadMXBean threads =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    static final Score SCORE = new Score();
    static ValueExtractor<Object,Integer> extractor;
    static final Map<Integer,Object> data = new HashMap<>(), alternate = new HashMap<>();
    static final Map<Integer,Integer> acknowledged = new ConcurrentHashMap<>();
    static NamedCache<Integer,Object> cache;
    static Storage storage;
    static PartitionedCache service;
    static String policy, map;
    static boolean expensive;
    static int clientId;
    static long cpu, bytes, collections, started;
    static long[] counters;

    static void check(boolean ok, String message)
        {
        if (!ok) throw new AssertionError(message);
        }

    public static void main(String[] args) throws Exception
        {
        boolean server = Boolean.parseBoolean(args[0]);
        clientId = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        for (int b = 0; b < N / BATCH; b++)
            {
            List<Integer> keys = new ArrayList<>();
            for (int i = 0; i < BATCH; i++) keys.add(b * BATCH + i);
            batches.add(keys);
            }
        try
            {
            CacheFactory.ensureCluster();
            System.out.println("PID " + ProcessHandle.current().pid());
            System.out.println("READY");
            var input = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = input.readLine()) != null; )
                {
                String[] cmd = line.split(" ");
                switch (cmd[0])
                    {
                    case "exit" -> { return; }
                    case "cache" ->
                        {
                        policy = cmd[2];
                        map = cmd[3];
                        expensive = cmd[1].endsWith("-nested");
                        extractor = new ReflectionExtractor<>(expensive ? "size" : "intValue");
                        cache = CacheFactory.getCache(cmd[1]);
                        service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
                        if (server) storage = service.getStorage(cache.getCacheName());
                        else prepare();
                        }
                    case "init" -> populate();
                    case "destroy" -> cache.destroy();
                    case "check" -> verify();
                    case "settle" -> local();
                    case "heap" ->
                        {
                        System.gc();
                        System.out.println("LIVE " + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                        }
                    case "first" ->
                        {
                        long before = System.nanoTime();
                        sum(-1);
                        System.out.println("FIRST " + (System.nanoTime() - before));
                        }
                    case "index" -> cache.addIndex(extractor, true, null);
                    case "unindex" -> cache.removeIndex(extractor);
                    case "begin" ->
                        {
                        counters = sample();
                        collections = gc();
                        bytes = threads.getTotalThreadAllocatedBytes();
                        cpu = os.getProcessCpuTime();
                        started = System.nanoTime();
                        }
                    case "end" -> finish();
                    case "load" -> measure(cmd[1], Integer.parseInt(cmd[2]), Integer.parseInt(cmd[3]),
                            Integer.parseInt(cmd[4]));
                    default -> throw new AssertionError(line);
                    }
                System.out.println("DONE");
                }
            }
        finally
            {
            CacheFactory.shutdown();
            if (service != null && !service.join(30000)) throw new AssertionError("shutdown");
            }
        }

    static long gc()
        {
        long total = 0;
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) total += Math.max(0, bean.getCollectionTime());
        return total;
        }

    static boolean balanced()
        {
        Map<Member,Integer> counts = new HashMap<>();
        for (int p = 0; p < service.getPartitionCount(); p++)
            {
            Member owner = service.getPartitionOwner(p);
            if (owner == null) return false;
            counts.merge(owner, 1, Integer::sum);
            }
        return counts.size() == 3 && counts.values().stream().allMatch(n -> n == 20 || n == 21);
        }

    static void populate() throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (service.getOwnershipEnabledMembers().size() != 3 || service.isTransferInProgress()
                || service.calculateUnbalanced() != 0 || !balanced())
            {
            check(System.nanoTime() < deadline, "ownership");
            Thread.sleep(100);
            }
        long start = System.nanoTime();
        for (var batch : batches)
            {
            Map<Integer,Object> values = new HashMap<>();
            for (int key : batch) values.put(key, data.get(key));
            cache.putAll(values);
            }
        check(cache.size() == N, "population");
        System.out.println("INIT " + (System.nanoTime() - start));
        }

    static void prepare()
        {
        data.clear();
        alternate.clear();
        acknowledged.clear();
        for (int key = 0; key < N; key++)
            {
            data.put(key, value(key, 0, expensive));
            alternate.put(key, value(key, 1, expensive));
            }
        }

    static Object value(int key, int version, boolean nested)
        {
        if (!nested) return (10000L + key) | ((long) version << 32);
        List<byte[]> result = new ArrayList<>();
        for (int j = 0; j < 16 + key % 4; j++)
            {
            byte[] bytes = new byte[256];
            bytes[0] = (byte) (key % 4);
            bytes[1] = (byte) version;
            bytes[2] = (byte) j;
            result.add(bytes);
            }
        return result;
        }

    static Storage.MaterializationCache controller()
        {
        if (storage != null)
            check(storage == service.getStorage(cache.getCacheName()), "Storage identity changed");
        return storage == null ? null : storage.getMaterializationCache();
        }

    static long[] sample()
        {
        var c = controller();
        if (c == null) return new long[8];
        var s = c.statistics();
        return new long[]{c.evictions(), c.rejections(), s.hits.sum(), s.misses.sum(),
                s.bypasses.sum(), s.admissions.sum(), s.copies.sum(), s.privateConversions.sum()};
        }

    static long occupancy()
        {
        var c = controller();
        if (c == null) return 0;
        long limit = policy.endsWith("Cap") ? 512 : 0;
        check(c.highUnits() == limit && (limit == 0 || c.units() <= limit)
                && c.units() == c.size() && c.failures() == 0, "budget or warmup");
        return c.size();
        }

    static void local() throws Exception
        {
        String expected = switch (map)
            {
            case "local" -> "com.tangosol.internal.util.LocalMap";
            case "hash" -> "com.tangosol.util.ObservableHashMap";
            case "cache" -> "com.tangosol.net.cache.LocalCache";
            default -> throw new AssertionError(map);
            };
        check(storage.getBackingMapInternal().getClass().getName().equals(expected), "backing map");
        int entries = 0;
        for (int part : service.getOwnedPartitions()) entries += storage.getPartitionKeys(part).size();
        var c = controller();
        check((c != null) == !policy.equals("off"), "controller");
        if (c != null) check(c.eager() == policy.startsWith("eager"), "population policy");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (policy.startsWith("eager") && occupancy() < (policy.endsWith("Cap") ? 512 : entries))
            {
            check(System.nanoTime() < deadline, "eager readiness");
            Thread.sleep(10);
            }
        System.out.println("LOCAL " + entries + " " + occupancy() + " " + service.getOwnedPartitions().cardinality());
        }

    static void finish()
        {
        long elapsed = System.nanoTime() - started;
        long used = os.getProcessCpuTime() - cpu;
        long allocated = threads.getTotalThreadAllocatedBytes() - bytes;
        long pause = gc() - collections;
        long[] now = sample();
        StringBuilder result = new StringBuilder("METRIC ").append(elapsed).append(' ').append(used)
                .append(' ').append(allocated).append(' ').append(pause);
        for (int i = 0; i < counters.length; i++) result.append(' ').append(now[i] - counters[i]);
        System.out.println(result.append(' ').append(occupancy()));
        }

    static long expectedScore(int key)
        {
        return expensive ? 16L + key % 4 : 10000L + key;
        }

    static void sum(int batch)
        {
        var agent = new LongSum<>(extractor);
        long answer = (Long) (batch < 0 ? cache.aggregate(agent) : cache.aggregate(batches.get(batch), agent));
        int n = batch < 0 ? N : BATCH;
        long expected = expensive ? 70L * n / 4
                : n * (10000L + Math.max(0, batch) * BATCH) + (n - 1L) * n / 2;
        check(answer == expected, "sum " + answer + " != " + expected);
        }

    static int version(Object value)
        {
        return value instanceof Long number ? (int) (number >>> 32) : ((List<byte[]>) value).getFirst()[1];
        }

    static void validate(int key, Object value, boolean deep)
        {
        check(value != null && SCORE.extract(value) == expectedScore(key), "value " + key);
        int version = version(value);
        check(version == 0 || version == 1, "version " + key);
        if (value instanceof List<?> list)
            {
            for (int j = 0; j < (deep ? list.size() : 1); j++)
                {
                byte[] bytes = (byte[]) list.get(j);
                check(bytes.length == 256 && bytes[0] == key % 4 && bytes[1] == version
                        && bytes[2] == j, "nested content " + key);
                if (deep) for (int i = 3; i < bytes.length; i++) check(bytes[i] == 0, "payload");
                }
            }
        }

    static void verify()
        {
        check(cache.size() == N, "size");
        for (var keys : batches)
            {
            var values = cache.getAll(keys);
            check(values.size() == keys.size(), "missing values");
            for (int key : keys)
                {
                Object value = values.get(key);
                validate(key, value, true);
                Integer expected = acknowledged.get(key);
                if (expected != null) check(version(value) == expected, "lost acknowledged update " + key);
                }
            }
        sum(-1);
        System.out.println("CHECK " + N + " " + acknowledged.size());
        }

    /** Projection ignores the version field, so sums remain exact during writes. */
    public static class Score implements ValueExtractor<Object,Long>, Serializable
        {
        public Long extract(Object value)
            {
            return value instanceof Long number ? number & 0xffffffffL : (long) ((List<?>) value).size();
            }
        public boolean equals(Object other) { return other != null && other.getClass() == getClass(); }
        public int hashCode() { return 918431; }
        }

    public static class Project implements InvocableMap.EntryProcessor<Integer,Object,Long>, Serializable
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        public Long process(InvocableMap.Entry<Integer,Object> entry) { return SCORE.extract(entry.getValue()); }
        }

    public static class Replace implements InvocableMap.EntryProcessor<Integer,Object,Long>, Serializable
        {
        public Replace(int version) { this.version = version; }
        public Long process(InvocableMap.Entry<Integer,Object> entry)
            {
            Object current = entry.getValue();
            long score = SCORE.extract(current);
            if (current instanceof Long) entry.setValue(score | ((long) version << 32));
            else
                {
                for (byte[] bytes : (List<byte[]>) current) bytes[1] = (byte) version;
                entry.setValue(current);
                }
            return score;
            }
        private final int version;
        }

    static void put(int key, boolean invoke)
        {
        int next = acknowledged.getOrDefault(key, 0) ^ 1;
        if (invoke) check(cache.invoke(key, new Replace(next)) == expectedScore(key), "invoke");
        else validate(key, cache.put(key, (next == 0 ? data : alternate).get(key)), false);
        acknowledged.put(key, next);
        }

    static void request(String op, int ticket, int lane, long since, long duration)
        {
        int batch = ticket % HOT;
        int writer = clientId * MAX_USERS + lane;
        int key = ticket % batches.size() * BATCH + writer * 16 + ticket % 16;
        if (op.equals("move")) batch += Math.min(5, (int) (since * 6 / duration)) * HOT;
        var filter = new LessFilter<>(extractor, expensive ? 18 : 10000 + N / 2);
        switch (op)
            {
            case "scan" -> sum(-1);
            case "hot" -> sum(batch);
            case "mix", "move" -> sum(ticket % 10 == 9 ? -1 : batch);
            case "get" -> validate(key, cache.get(key), false);
            case "invoke" -> check(cache.invoke(key, new Project()) == expectedScore(key), "projection");
            case "put", "update" -> put(key, op.equals("update"));
            case "putAll", "writes" ->
                {
                if (op.equals("writes") && ticket % 10 != 9) sum(batch);
                else
                    {
                    Map<Integer,Object> values = new HashMap<>();
                    Map<Integer,Integer> versions = new HashMap<>();
                    int first = ticket % batches.size() * BATCH + writer * 16;
                    for (int k = first; k < first + 16; k++)
                        {
                        int next = acknowledged.getOrDefault(k, 0) ^ 1;
                        versions.put(k, next);
                        values.put(k, (next == 0 ? data : alternate).get(k));
                        }
                    cache.putAll(values);
                    acknowledged.putAll(versions);
                    }
                }
            case "project", "filtered" ->
                {
                Map<Integer,Long> result = op.equals("project") ? cache.invokeAll(batches.get(batch), new Project())
                        : cache.invokeAll(filter, new Project());
                check(result.size() == (op.equals("project") ? BATCH : N / 2), "invokeAll size");
                result.forEach((k,v) -> check(v == expectedScore(k), "invokeAll value"));
                }
            case "query" ->
                {
                var result = cache.entrySet(filter);
                check(result.size() == N / 2, "query size");
                for (var entry : result)
                    {
                    check(expectedScore(entry.getKey()) < (expensive ? 18 : 10000L + N / 2), "query key");
                    validate(entry.getKey(), entry.getValue(), false);
                    }
                }
            default -> throw new AssertionError(op);
            }
        }

    static void measure(String op, int users, int millis, int rate) throws Exception
        {
        check(users > 0 && users <= MAX_USERS && millis > 0 && millis <= 60000 && rate >= 0, "load bounds");
        AtomicInteger ticket = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(users), start = new CountDownLatch(1);
        long[] origin = new long[1];
        List<Future<List<Long>>> tasks = new ArrayList<>();
        List<Long> samples = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(users))
            {
            for (int i = 0; i < users; i++)
                {
                int lane = i;
                tasks.add(pool.submit(() ->
                    {
                    List<Long> list = new ArrayList<>();
                    ready.countDown();
                    start.await();
                    long duration = TimeUnit.MILLISECONDS.toNanos(millis);
                    long end = origin[0] + duration;
                    while (true)
                        {
                        int t = ticket.getAndIncrement();
                        long due = rate > 0 ? origin[0] + t * 1_000_000_000L / rate : System.nanoTime();
                        if (due >= end) break;
                        long remaining;
                        while ((remaining = due - System.nanoTime()) > 0)
                            java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                        request(op, t, lane, Math.max(0, due - origin[0]), duration);
                        list.add(System.nanoTime() - due);
                        }
                    return list;
                    }));
                }
            ready.await();
            origin[0] = System.nanoTime();
            start.countDown();
            for (var task : tasks) samples.addAll(task.get(90, TimeUnit.SECONDS));
            long elapsed = System.nanoTime() - origin[0];
            Collections.sort(samples);
            int n = samples.size();
            check(n > 0 && (rate == 0 || n == (rate * millis + 999) / 1000), "offered load");
            System.out.printf("RESULT %d %d %d %d %d%n", elapsed, n, samples.get(n/2),
                    samples.get(n*95/100), samples.get(n*99/100));
            }
        }
    }
