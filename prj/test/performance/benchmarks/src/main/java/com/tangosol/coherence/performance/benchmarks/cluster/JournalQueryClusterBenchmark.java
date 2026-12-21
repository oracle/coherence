/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.performance.benchmarks.cluster;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournal;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;

import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.QueryRecord;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.aggregator.QueryRecorder;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AndFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.LessFilter;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.PrintWriter;

import java.lang.management.ManagementFactory;

import java.net.InetAddress;
import java.net.ServerSocket;

import java.nio.file.Files;

import java.time.Duration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

import static java.util.concurrent.TimeUnit.SECONDS;

/**
 * Bounded local multi-JVM qualification for journal queries. The parent
 * owns no partitions. Each child owns an independent persistence directory
 * and exits on control-pipe EOF. See the Phase 5 results for run arguments.
 *
 * @author Aleks Seovic  2026.12.19
 * @since 27.01
 */
public class JournalQueryClusterBenchmark
    {
    public static void main(String[] args)
            throws Exception
        {
        if (args.length == 1 && args[0].equals("--storage"))
            {
            serve();
            return;
            }
        if (args.length == 0)
            {
            throw new IllegalArgumentException("Specify at least one workload");
            }

        File dir = FileHelper.createTempDir();
        try
            {
            new JournalQueryClusterBenchmark().run(args, dir);
            }
        finally
            {
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(dir);
            }
        }

    private void run(String[] args, File dir)
            throws Exception
        {
        if (BUCKETS <= 0 || KEYS < BUCKETS * 2 || KEYS % (BUCKETS * 2) != 0
                || THREADS < 1 || DURATION < 1 || ROUNDS < 1 || WARMUP < 1 || BYTES < 0)
            {
            throw new IllegalArgumentException("Use a positive multiple of twice the bucket count and positive load");
            }

        try (ServerSocket port = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
            System.setProperty("coherence.clusterport", String.valueOf(port.getLocalPort()));
            }
        System.setProperty("coherence.cluster", "jbm-load-" + UUID.randomUUID());
        System.setProperty("coherence.distributed.localstorage", "false");
        System.setProperty("coherence.cacheconfig", Boolean.getBoolean("jbm.memory")
                ? "cluster-workload-cache-config.xml" : "cluster-workload-journal-cache-config.xml");
        System.setProperty("coherence.benchmark.daemonpool", System.getProperty("jbm.pool", "platform"));
        System.setProperty("coherence.distributed.partitioncount", System.getProperty("jbm.partitions", "127"));
        System.setProperty("coherence.serialization.allowed", ClusterWorkloadValue.class.getName());
        System.setProperty("coherence.override", "cluster-workload-persistence-coherence-override.xml");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.ttl", "0");
        System.setProperty("benchmark.cluster.backup.count", "1");
        System.out.printf("SETUP cluster=%s keys=%d buckets=%d bytes=%d concurrency=%d pool=%s memory=%s%n",
                System.getProperty("coherence.cluster"), KEYS, BUCKETS, BYTES, THREADS,
                System.getProperty("coherence.benchmark.daemonpool"), Boolean.getBoolean("jbm.memory"));

        try
            {
            for (int i = 0; i < 3; i++)
                {
                members.add(new StorageProcess(dir, i));
                }
            for (StorageProcess member : members)
                {
                member.awaitReady();
                }

            cache = CacheFactory.getCache(CACHE);
            awaitOwners(3);
            byte[] payload = new byte[BYTES];
            new SplittableRandom(40477401).nextBytes(payload);
            Map<Integer, ClusterWorkloadValue> batch = new HashMap<>();
            for (int i = 0; i < KEYS; i++)
                {
                batch.put(i, new ClusterWorkloadValue(i % BUCKETS, i + 1L, payload));
                if (batch.size() == 512 || i == KEYS - 1)
                    {
                    cache.putAll(batch);
                    batch.clear();
                    }
                }
            cache.addIndex(BUCKET, false, null);
            checkIndex(new EqualsFilter<>(BUCKET, 0));
            verify();

            boolean indexed = false;
            for (String op : args)
                {
                boolean cover = op.startsWith("covered") || op.equals("failover")
                        || op.equals("churn") || op.equals("churn-index");
                if (cover != indexed)
                    {
                    if (cover)
                        {
                        cache.addIndex(COUNTER, false, null);
                        checkIndex(new EqualsFilter<>(COUNTER, 1L));
                        }
                    else
                        {
                        cache.removeIndex(COUNTER);
                        }
                    indexed = cover;
                    }
                if (op.equals("failover"))
                    {
                    failover(dir);
                    }
                else if (op.equals("churn") || op.equals("churn-index")
                        || op.equals("churn-key") || op.equals("churn-value"))
                    {
                    churn(op);
                    }
                else if (Boolean.getBoolean("jbm.probe"))
                    {
                    execute(op, 0);
                    record("reads");
                    execute(op, 0);
                    report(op);
                    }
                else
                    {
                    measure(op, -1, WARMUP);
                    if (Boolean.getBoolean("jbm.monitors"))
                        {
                        record("monitors");
                        }
                    for (int i = 0; i < ROUNDS; i++)
                        {
                        measure(op, i, DURATION);
                        }
                    if (Boolean.getBoolean("jbm.monitors"))
                        {
                        report(op);
                        }
                    }
                }
            awaitOwners(3);
            verify();
            System.out.println("VERIFIED");
            }
        finally
            {
            for (StorageProcess member : members)
                {
                member.stop();
                }
            }
        }

    private void awaitOwners(int expected)
            throws Exception
        {
        PartitionedService service = (PartitionedService) cache.getCacheService();
        long deadline = System.nanoTime() + SECONDS.toNanos(60);
        while (System.nanoTime() < deadline)
            {
            Set<Member> owners = service.getOwnershipEnabledMembers();
            int parts = service.getPartitionCount();
            boolean ready = owners.size() == expected && service.getBackupCount() == 1
                    && !owners.contains(service.getCluster().getLocalMember());
            Map<Integer, Integer> counts = new HashMap<>();
            for (int i = 0; ready && i < parts; i++)
                {
                Member primary = service.getPartitionOwner(i);
                Member backup  = service.getBackupOwner(i, 1);
                ready = primary != null && backup != null && !primary.equals(backup)
                        && owners.contains(primary) && owners.contains(backup);
                if (ready)
                    {
                    counts.merge(primary.getId(), 1, Integer::sum);
                    }
                }
            if (ready && counts.size() == expected
                    && counts.values().stream().allMatch(c -> Math.abs(c - parts / (double) expected) < 2))
                {
                System.out.println("OWNERS partitions=" + parts + " primary=" + counts + " backup=1");
                return;
                }
            Thread.sleep(100);
            }
        throw new IllegalStateException("ownership did not stabilize: " + service.getOwnershipEnabledMembers());
        }

    private void checkIndex(Filter<?> filter)
        {
        QueryRecord record = cache.aggregate(filter, new QueryRecorder<>(QueryRecorder.RecordType.EXPLAIN));
        if (record.getResults().isEmpty() || record.getResults().stream().anyMatch(
                r -> r.getSteps().stream().flatMap(s -> s.getIndexLookupRecords().stream())
                        .noneMatch(i -> i.getIndexDescription() != null)))
            {
            throw new AssertionError("missing index: " + record);
            }
        System.out.println("INDEX " + filter);
        }

    private void verify()
        {
        check(KEYS, cache.size());
        check((long) KEYS * (KEYS + 1) / 2, cache.aggregate(Filters.always(), new LongSum<>(COUNTER)));
        for (int b : new int[] {0, BUCKETS / 2, BUCKETS - 1})
            {
            Set<Integer> keys = new HashSet<>();
            for (int key = b; key < KEYS; key += BUCKETS)
                {
                keys.add(key);
                }
            Filter<?> filter = new EqualsFilter<>(BUCKET, b);
            check(keys, new HashSet<>(cache.keySet(filter)));
            keys.removeIf(k -> k >= KEYS / 2);
            for (Filter<?> range : List.of(keyRange(filter), valueRange(filter)))
                {
                check(keys, new HashSet<>(cache.keySet(range)));
                check(keys.stream().mapToLong(k -> k + 1L).sum(), cache.aggregate(range, new LongSum<>(COUNTER)));
                Set<Integer> entries = new HashSet<>();
                for (var entry : cache.entrySet(range))
                    {
                    check(true, entries.add(entry.getKey()));
                    check(entry.getKey() + 1L, entry.getValue().getCounter());
                    check(entry.getKey() % BUCKETS, entry.getValue().getBucket());
                    check(BYTES, entry.getValue().getPayload().length);
                    }
                check(keys, entries);
                }
            }
        }

    private static Filter<?> keyRange(Filter<?> filter)
        {
        return new AndFilter(filter, new LessFilter<>(new KeyExtractor<>(), KEYS / 2));
        }

    private static Filter<?> valueRange(Filter<?> filter)
        {
        return new AndFilter(filter, new LessFilter<>(COUNTER, KEYS / 2 + 1L));
        }

    private void execute(String op, int key)
        {
        int bucket = key % BUCKETS;
        int count = KEYS / BUCKETS;
        Filter<?> match = new EqualsFilter<>(BUCKET, bucket);
        switch (op)
            {
            case "get":
                check(key + 1L, cache.get(key).getCounter());
                break;
            case "put":
                cache.put(key, new ClusterWorkloadValue(bucket, key + 1L, new byte[BYTES]));
                break;
            case "query":
                check(count, cache.keySet(match).size());
                break;
            case "scan":
                check(count, cache.keySet(new EqualsFilter<>(UNINDEXED, bucket)).size());
                break;
            case "keys":
                check(count / 2, cache.keySet(keyRange(match)).size());
                break;
            case "entries":
                check(count / 2, cache.entrySet(keyRange(match)).size());
                break;
            case "full":
                check(count, cache.entrySet(match).size());
                break;
            case "covered":
            case "sum":
                check(sum(bucket, count), cache.aggregate(match, new LongSum<>(COUNTER)));
                break;
            case "sum-key":
            case "covered-key":
                check(sum(bucket, count / 2), cache.aggregate(keyRange(match), new LongSum<>(COUNTER)));
                break;
            case "sum-value":
                check(sum(bucket, count / 2), cache.aggregate(valueRange(match), new LongSum<>(COUNTER)));
                break;
            default:
                throw new IllegalArgumentException(op);
            }
        }

    private static long sum(int bucket, long count)
        {
        return count * (bucket + 1L) + BUCKETS * count * (count - 1) / 2;
        }

    private void measure(String op, int round, int seconds)
            throws Exception
        {
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<LatencyHistogram>> futures = new ArrayList<>();
        try (var workers = Executors.newFixedThreadPool(THREADS))
            {
            for (int i = 0; i < THREADS; i++)
                {
                int id = i;
                futures.add(workers.submit(() ->
                    {
                    SplittableRandom random = new SplittableRandom(40477401L + round * THREADS + id);
                    LatencyHistogram histogram = new LatencyHistogram();
                    ready.countDown();
                    start.await();
                    do
                        {
                        int key = random.nextInt(KEYS);
                        long before = System.nanoTime();
                        execute(op, key);
                        histogram.record(System.nanoTime() - before);
                        }
                    while (System.nanoTime() < end);
                    return histogram;
                    }));
                }
            long[] before;
            long t;
            try
                {
                check(true, ready.await(30, SECONDS));
                before = sample();
                t = System.nanoTime();
                end = t + SECONDS.toNanos(seconds);
                }
            finally
                {
                start.countDown();
                }
            LatencyHistogram total = new LatencyHistogram();
            for (Future<LatencyHistogram> future : futures)
                {
                total.add(future.get(seconds + 90, SECONDS));
                }
            double elapsed = (System.nanoTime() - t) / 1e9;
            long[] after = sample();
            long n = total.getSampleCount();
            System.out.printf(java.util.Locale.ROOT,
                    "RESULT op=%s round=%d n=%d sec=%.3f ops=%.1f p50=%d p95=%d p99=%d cpuUs=%.1f alloc=%.0f%n",
                    op, round, n, elapsed, n / elapsed, total.percentile(50), total.percentile(95),
                    total.percentile(99), (after[0] - before[0]) / (n * 1000.0), (after[1] - before[1]) / (double) n);
            }
        }

    private long[] sample()
            throws Exception
        {
        long[] total = new long[2];
        for (StorageProcess member : members)
            {
            member.commands.println("sample");
            String[] fields = member.receive().split(" ");
            for (int i = 0; i < total.length; i++)
                {
                total[i] += Long.parseLong(fields[i]);
                }
            }
        return total;
        }

    private void record(String mode)
            throws Exception
        {
        for (StorageProcess member : members)
            {
            member.commands.println(mode);
            check("recording", member.receive());
            }
        }

    private void report(String op)
            throws Exception
        {
        long[] total = new long[5];
        for (StorageProcess member : members)
            {
            member.commands.println("stop");
            String[] fields = member.receive().split(" ");
            for (int i = 0; i < total.length; i++)
                {
                total[i] += Long.parseLong(fields[i]);
                }
            }
        System.out.printf("PROFILE op=%s reads=%d bytes=%d storeEntry=%d waits=%d blockedNs=%d%n",
                op, total[0], total[1], total[2], total[3], total[4]);
        }

    // Only one key changes. Any returned entry must match both its own
    // bucket and the predicate; different requests need not share a snapshot.
    private void churn(String op)
            throws Exception
        {
        int key = 0;
        ClusterWorkloadValue original = cache.get(key);
        Filter<?> bucket = new EqualsFilter<>(BUCKET, 0);
        Filter<?> filter = switch (op)
            {
            case "churn-index" -> bucket;
            case "churn-value" -> valueRange(bucket);
            default -> keyRange(bucket);
            };
        int limit = op.equals("churn-index") ? KEYS : KEYS / 2;
        long expected = sum(0, limit / BUCKETS);
        try (var workers = Executors.newFixedThreadPool(4))
            {
            CountDownLatch ready = new CountDownLatch(4);
            List<Future<Integer>> queries = new ArrayList<>();
            running = true;
            try
                {
                for (int i = 0; i < 4; i++)
                    {
                    queries.add(workers.submit(() ->
                        {
                        int n = 0;
                        ready.countDown();
                        do
                            {
                            Set<Integer> seen = new HashSet<>();
                            for (var entry : cache.entrySet(filter))
                                {
                                int k = entry.getKey();
                                check(true, k >= 0 && k < limit && k % BUCKETS == 0 && seen.add(k));
                                check(0, entry.getValue().getBucket());
                                check(k + 1L, entry.getValue().getCounter());
                                }
                            // Only key zero may legitimately disappear.
                            seen.remove(key);
                            check(limit / BUCKETS - 1, seen.size());
                            Long result = cache.aggregate(filter, new LongSum<>(COUNTER));
                            if (result == null || result != expected && result != expected - 1)
                                {
                                throw new AssertionError("mixed or duplicate contribution: " + result);
                                }
                            ++n;
                            }
                        while (running);
                        return n;
                        }));
                    }
                check(true, ready.await(10, SECONDS));
                ClusterWorkloadValue changed = new ClusterWorkloadValue(1, -1L, new byte[BYTES]);
                for (int i = 0; i < 500; i++)
                    {
                    cache.put(key, changed);
                    cache.remove(key);
                    cache.put(key, original);
                    }
                }
            finally
                {
                running = false;
                }
            int count = 0;
            for (Future<Integer> f : queries)
                {
                count += 2 * f.get();
                }
            System.out.println("CHURN op=" + op + " checked=" + count);
            }
        }

    private void failover(File dir)
            throws Exception
        {
        try (var workers = Executors.newFixedThreadPool(4))
            {
            List<Future<Integer>> futures = new ArrayList<>();
            try
                {
                running = true;
                CountDownLatch ready = new CountDownLatch(4);
                for (int i = 0; i < 4; i++)
                    {
                    futures.add(workers.submit(() ->
                        {
                        int n = 0;
                        do
                            {
                            execute("query", n);
                            execute("covered-key", n);
                            execute("entries", n++);
                            if (n == 1)
                                {
                                ready.countDown();
                                }
                            }
                        while (running);
                        return n;
                        }));
                    }
                check(true, ready.await(30, SECONDS));
                members.remove(0).crash();
                awaitOwners(2);
                verify();
                StorageProcess replacement = new StorageProcess(dir, nextMember++);
                members.add(replacement);
                replacement.awaitReady();
                awaitOwners(3);
                cache.removeIndex(COUNTER);
                cache.addIndex(COUNTER, false, null);
                checkIndex(new EqualsFilter<>(COUNTER, 1L));
                verify();
                }
            finally
                {
                running = false;
                }
            int count = 0;
            for (Future<Integer> f : futures)
                {
                count += 3 * f.get();
                }
            System.out.println("FAILOVER checked=" + count);
            }
        }

    private static void check(Object expected, Object actual)
        {
        if (!expected.equals(actual))
            {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
            }
        }

    private static void serve()
            throws Exception
        {
        try
            {
            var cache = CacheFactory.getCache(CACHE);
            PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
            System.out.println("JBM READY " + service.getDaemonPool().getClass().getSimpleName());
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
            String command;
            while ((command = in.readLine()) != null)
                {
                if ("sample".equals(command))
                    {
                    sendSample();
                    }
                else
                    {
                    profile(in, command);
                    }
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void sendSample()
        {
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        System.out.println("JBM " + os.getProcessCpuTime() + " " + threads.getTotalThreadAllocatedBytes());
        }

    private static void profile(BufferedReader in, String mode)
            throws Exception
        {
        try (Recording recording = new Recording())
            {
            if (mode.equals("monitors"))
                {
                recording.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(1)).withoutStackTrace();
                }
            else
                {
                recording.enable("jdk.FileRead").withoutThreshold().withStackTrace();
                }
            recording.start();
            System.out.println("JBM recording");
            while (true)
                {
                String command = in.readLine();
                if (command == null)
                    {
                    return;
                    }
                if (command.equals("stop"))
                    {
                    break;
                    }
                check("sample", command);
                sendSample();
                }
            recording.stop();
            var path = Files.createTempFile("jbm-profile-", ".jfr");
            try
                {
                recording.dump(path);
                long reads = 0, bytes = 0, alternate = 0, waits = 0, nanos = 0;
                try (RecordingFile file = new RecordingFile(path))
                    {
                    while (file.hasMoreEvents())
                        {
                        var event = file.readEvent();
                        String type = event.getEventType().getName();
                        if (type.equals("jdk.JavaMonitorEnter")
                                && event.getClass("monitorClass").getName().equals(PartitionJournal.class.getName()))
                            {
                            ++waits;
                            nanos += event.getDuration().toNanos();
                            }
                        if (type.equals("jdk.FileRead") && event.getStackTrace() != null)
                            {
                            for (var frame : event.getStackTrace().getFrames())
                                {
                                var method = frame.getMethod();
                                if (method.getType().getName().equals(PartitionJournal.class.getName()))
                                    {
                                    if (method.getName().equals("read"))
                                        {
                                        ++reads;
                                        bytes += event.getLong("bytesRead");
                                        }
                                    else if (method.getName().equals("readStoreEntry"))
                                        {
                                        ++alternate;
                                        }
                                    break;
                                    }
                                }
                            }
                        }
                    }
                System.out.println("JBM " + reads + " " + bytes + " " + alternate + " " + waits + " " + nanos);
                }
            finally
                {
                Files.deleteIfExists(path);
                }
            }
        }

    /** Own only the children launched by this fixture. */
    private static class StorageProcess
        {
        StorageProcess(File dir, int id)
                throws Exception
            {
            List<String> command = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java",
                    "-Xms256m", "-Xmx768m", "-XX:ActiveProcessorCount=2", "-Dcoherence.distributed.localstorage=true",
                    "-Dcoherence.member=storage-" + id, "-Dcoherence.machine=jbm-host-" + id));
            for (String name : List.of("coherence.cluster", "coherence.clusterport", "coherence.localhost",
                    "coherence.wka", "coherence.ttl", "coherence.management", "coherence.log.level",
                    "coherence.distributed.partitioncount", "coherence.cacheconfig", "coherence.override",
                    "coherence.benchmark.daemonpool", "coherence.serialization.allowed", "benchmark.cluster.backup.count"))
                {
                command.add("-D" + name + "=" + System.getProperty(name));
                }
            for (String kind : List.of("active", "backup", "snapshot", "trash"))
                {
                command.add("-Dbenchmark.cluster.persistence." + kind + ".dir=" + new File(dir, id + "/" + kind));
                }
            command.addAll(List.of("-cp", System.getProperty("java.class.path"),
                    JournalQueryClusterBenchmark.class.getName(), "--storage"));
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            commands = new PrintWriter(process.getOutputStream(), true);
            Thread.ofPlatform().daemon().start(() ->
                {
                try (BufferedReader reader = process.inputReader())
                    {
                    reader.lines().filter(line -> line.startsWith("JBM ")).forEach(line -> replies.add(line.substring(4)));
                    }
                catch (java.io.IOException e)
                    {
                    throw new IllegalStateException(e);
                    }
                finally
                    {
                    replies.add("EOF");
                    }
                });
            }

        void awaitReady()
                throws Exception
            {
            String reply = receive();
            check("READY " + ("virtual".equals(System.getProperty("coherence.benchmark.daemonpool"))
                    ? "VirtualDaemonPool" : "DaemonPool"), reply);
            System.out.println(reply);
            }

        String receive()
                throws Exception
            {
            String reply = replies.poll(90, SECONDS);
            if (reply == null || reply.equals("EOF"))
                {
                throw new IllegalStateException("no reply from storage " + process.pid());
                }
            return reply;
            }

        void crash()
                throws Exception
            {
            process.destroyForcibly();
            check(true, process.waitFor(10, SECONDS));
            }

        void stop()
                throws Exception
            {
            commands.close();
            if (!process.waitFor(10, SECONDS))
                {
                crash();
                }
            }

        private final Process process;
        private final PrintWriter commands;
        private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
        }

    private static final String CACHE = "cluster-workload-1";
    private static final int KEYS = Integer.getInteger("jbm.keys", 16384);
    private static final int BUCKETS = Integer.getInteger("jbm.buckets", 128);
    private static final int BYTES = Integer.getInteger("jbm.bytes", 512);
    private static final int THREADS = Integer.getInteger("jbm.threads", 32);
    private static final int DURATION = Integer.getInteger("jbm.seconds", 2);
    private static final int WARMUP = Integer.getInteger("jbm.warmup", 2);
    private static final int ROUNDS = Integer.getInteger("jbm.rounds", 3);
    private static final ReflectionExtractor<ClusterWorkloadValue, Integer> BUCKET =
            new ReflectionExtractor<>("getBucket");
    private static final ReflectionExtractor<ClusterWorkloadValue, Integer> UNINDEXED =
            new ReflectionExtractor<>("getUnindexedBucket");
    private static final ReflectionExtractor<ClusterWorkloadValue, Long> COUNTER =
            new ReflectionExtractor<>("getCounter");

    private final List<StorageProcess> members = new ArrayList<>();
    private int nextMember = 3;
    private NamedCache<Integer, ClusterWorkloadValue> cache;
    private long end;
    private volatile boolean running;
    }
