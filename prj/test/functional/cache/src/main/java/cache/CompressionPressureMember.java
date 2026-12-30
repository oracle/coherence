/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.BinaryEntryStore;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.cache.ReadWriteBackingMap;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.MapEvent;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.listener.SimpleMapListener;

import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import jdk.jfr.Configuration;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/**
 * Three real owners retain events and queued writes while a small heap collects.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressionPressureMember
    {
    public static void main(String[] args) throws Exception
        {
        output = Path.of(args[0]); member = Integer.parseInt(args[1]);
        try (Recording recording = new Recording(Configuration.getConfiguration("profile")))
            {
            recording.enable(Phase.class);
            recording.enable(Sample.class);
            recording.enable("jdk.DataLoss");
            recording.enable("jdk.GCHeapSummary");
            recording.enable("jdk.CPULoad").withPeriod(Duration.ofMillis(100));
            if (Boolean.getBoolean("pressure.trace"))
                recording.enable("jdk.MethodTrace").with("filter",
                        "com.tangosol.internal.net.cache.ValueCompression::encode;"
                        + "com.tangosol.internal.net.cache.ValueCompression::decode;"
                        + "com.tangosol.internal.net.cache.ValueCompression::decodeReadBlock")
                        .withThreshold(Duration.ZERO).withStackTrace();
            recording.setDestination(output.resolve(member + ".jfr"));
            recording.start();
            try
                {
                cache = CacheFactory.getCache("pressure");
                service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
                backing = (ReadWriteBackingMap) service.getStorage("pressure").getBackingMapInternal();
                heap = (LocalCache) backing.getInternalCache();
                require((heap instanceof CompressedLocalCache) == ENABLED, "public policy not applied");
                await(() -> service.getOwnershipEnabledMembers().size() == 3 && service.calculateUnbalanced() == 0, "balance");
                require(service.getBackupCount() == 2, "two backups");
                if (ENABLED) await(() -> service.getOwnershipEnabledMembers().stream().allMatch(m ->
                        service.getStorage("pressure").canTransferStoredValues((com.tangosol.net.Member) m)), "stored negotiation");
                barrier("ready");
                run();
                barrier("passed");
                System.out.println("PRESSURE PASS member=" + member);
                }
            finally {CacheFactory.shutdown(); recording.stop();}
            }
        }

    private static void run() throws Exception
        {
        phase("warm", () -> write(Math.min(COUNT, 128), 1));
        drain(1, "warm");
        if (member == 0) cache.truncate();
        barrier("warm-truncate");
        // truncate replaces the backing map, so discard the prior leaf before inspecting it
        backing = (ReadWriteBackingMap) service.getStorage("pressure").getBackingMapInternal();
        heap = (LocalCache) backing.getInternalCache();
        await(() -> heap.isEmpty() && service.getStorage("pressure").getBackupMap().isEmpty(), "empty warmup");
        sample("empty");
        phase("seed", () -> write(COUNT, 1));
        copies(true, COUNT);
        drain(1, "seed");
        sample("resident");
        phase("index", () -> {if (member == 0) cache.addIndex(Field.BUCKET, false, null); indexReady(1);});
        sample("indexed");

        var listener = new SimpleMapListener<Binary, Binary>().addUpdateHandler(events::add).synchronous();
        heap.addMapListener(listener); barrier("attached");
        phase("overwrite", () -> write(COUNT, 2));
        heap.removeMapListener(listener);
        require(events.size() == heap.size(), "wrong number of held events");
        copies(true, COUNT); sample("held-unread");
        phase("read-events", CompressionPressureMember::readEvents);
        sample("held-read");
        if (ENABLED && !SHAPE.equals("random") && !SHAPE.equals("small"))
            require(projections.stream().allMatch(ref -> ref.get() == null), "logical event copies remain strongly retained");

        // a real retained allocation competes with the live roots; a bounded ring creates garbage
        ballast = new byte[Integer.getInteger("pressure.ballast.mb", 24) * 4][];
        for (int i = 0; i < ballast.length; i++) {ballast[i] = new byte[256 * 1024]; ballast[i][0] = (byte) i;}
        phase("coalesce", () -> write(COUNT, 3));
        copies(true, COUNT); sample("held-pressure");
        phase("churn", () ->
            {
            byte[][] ring = new byte[16][];
            for (int generation = 4; generation <= LAST; generation++)
                for (int key = member; key < COUNT; key += 3)
                    {
                    long start = System.nanoTime();
                    byte[] previous = cache.put(key, value(key, generation));
                    require(Arrays.equals(previous, value(key, generation - 1)), "put old " + key);
                    require(Arrays.equals(cache.get(key), value(key, generation)), "get " + key);
                    latencies.add(System.nanoTime() - start);
                    ring[key % ring.length] = new byte[256 * 1024];
                    ring[key % ring.length][0] = (byte) key;
                    }
            require(ring.length == 16, "ring");
            });
        copies(true, COUNT); verifyIndex(LAST); sample("after-churn");
        phase("reread-events", CompressionPressureMember::readEvents);
        phase("reindex", () -> {if (member == 0) {cache.removeIndex(Field.BUCKET); cache.addIndex(Field.BUCKET, false, null);} indexReady(LAST);});
        sample("reindexed");
        events.clear(); projections.clear(); ballast = null;
        sample("released-pending");
        drain(LAST, "final");
        sample("flushed");
        phase("verify", () ->
            {
            for (int key = member; key < COUNT; key += 3)
                require(Arrays.equals(cache.get(key), value(key, LAST)), "final " + key);
            });
        // prune the real distributed primary leaf; no loader is allowed to resurrect evictions
        AtomicInteger remainingCount = new AtomicInteger();
        phase("eviction", () ->
            {
            int before = heap.size();
            heap.setHighUnits(Math.max(1, heap.getUnits() / 2));
            heap.evict();
            require(heap.size() < before, "capacity pruning did not run");
            barrier("pruned");
            // size flushes deferred backing-map events and their index/backup removals
            int count = cache.size();
            require(count > 0 && count < COUNT, "eviction size " + count);
            copies(false, count);
            remainingCount.set(count);
            });
        int remaining = remainingCount.get();
        phase("verify-eviction", () ->
            {
            if (member == 0)
                {
                Set<Integer> keys = cache.keySet();
                require(keys.size() == remaining, "evicted keys");
                for (int bucket = 0; bucket < 16; bucket++)
                    {
                    final int b = bucket;
                    var expected = new java.util.HashSet<Integer>();
                    for (int key : keys) if (((key + LAST) & 15) == b) expected.add(key);
                    require(cache.keySet(new EqualsFilter(Field.BUCKET, bucket)).equals(expected), "stale index after eviction");
                    }
                for (int key : keys) require(Arrays.equals(cache.get(key), value(key, LAST)), "evicted survivor");
                }
            });
        sample("evicted");
        if (member == 0) {cache.removeIndex(Field.BUCKET); cache.truncate();}
        barrier("truncated");
        backing = (ReadWriteBackingMap) service.getStorage("pressure").getBackingMapInternal();
        heap = (LocalCache) backing.getInternalCache();
        await(() -> heap.isEmpty() && service.getStorage("pressure").getBackupMap().isEmpty(), "final empty");
        sample("empty-final");
        require(ERRORS.get() == 0, "store errors");
        }

    private static void write(int count, int generation)
        {
        if (member != 0) return;
        for (int first = 0; first < count; first += 16)
            {
            var batch = new HashMap<Integer, byte[]>();
            for (int key = first; key < Math.min(count, first + 16); key++) batch.put(key, value(key, generation));
            long start = System.nanoTime(); cache.putAll(batch); latencies.add(System.nanoTime() - start);
            }
        }

    private static void readEvents()
        {
        projections.clear();
        boolean[] seen = new boolean[COUNT];
        for (MapEvent<? extends Binary, ? extends Binary> event : events)
            {
            int key = ExternalizableHelper.fromBinary(event.getKey(), service.getSerializer());
            Binary old = event.getOldValue(), next = event.getNewValue();
            require(!seen[key], "duplicate event"); seen[key] = true;
            require(Arrays.equals(ExternalizableHelper.fromBinary(ExternalizableHelper.getUndecorated(old), service.getSerializer()), value(key, 1)), "old event " + key);
            require(Arrays.equals(ExternalizableHelper.fromBinary(ExternalizableHelper.getUndecorated(next), service.getSerializer()), value(key, 2)), "new event " + key);
            require(event.getOldValue() == old && event.getNewValue() == next, "unshared projection");
            projections.add(new WeakReference<>(old)); projections.add(new WeakReference<>(next));
            }
        }

    private static void indexReady(int generation)
        {
        barrier("index-request-" + generation);
        await(() ->
            {
            var storage = service.getStorage("pressure");
            for (Object key : heap.keySet())
                {
                Binary binary = (Binary) key;
                int id = ExternalizableHelper.fromBinary(binary, service.getSerializer());
                var index = storage.getIndexMap(service.getKeyPartition(binary)).get(Field.BUCKET);
                if (index == null || !Integer.valueOf((id + generation) & 15).equals(index.get(binary))) return false;
                }
            return true;
            }, "index completion");
        verifyIndex(generation);
        }

    private static void verifyIndex(int generation)
        {
        if (member == 0)
            for (int bucket = 0; bucket < 16; bucket++)
                {
                var expected = new java.util.HashSet<Integer>();
                for (int key = 0; key < COUNT; key++) if (((key + generation) & 15) == bucket) expected.add(key);
                require(cache.keySet(new EqualsFilter(Field.BUCKET, bucket)).equals(expected), "index bucket " + bucket);
                }
        barrier("index-" + generation);
        }

    private static void copies(boolean pending, int count)
        {
        await(() -> heap.size() + service.getStorage("pressure").getBackupMap().size() == count
                && backing.getPendingWrites() == (pending ? heap.size() : 0) && settled(pending), "copies/queue " + count);
        if (heap instanceof CompressedLocalCache compressed)
            for (Object key : heap.keySet())
                require(compressed.snapshot((Binary) key).value().isCompressed() == (!SHAPE.equals("random") && !SHAPE.equals("small")), "representation");
        }
    private static boolean settled(boolean pending)
        {
        for (Object copy : service.getStorage("pressure").getBackupMap().values())
            {
            Binary value = copy instanceof StoredValue stored ? stored.binary() : (Binary) copy;
            if (ExternalizableHelper.isDecorated(value, BackingMapManagerContext.DECO_STORE) != pending) return false;
            }
        return true;
        }
    private static void drain(int generation, String label)
        {
        expected = generation;
        barrier("drain-ready-" + label);
        int pending = backing.getPendingWrites(); WRITES.set(0);
        phase("flush-" + label, () ->
            {
            backing.flush();
            require(backing.getPendingWrites() == 0 && WRITES.get() == pending && ERRORS.get() == 0, "flush count/value");
            await(() -> settled(false), "flush backup decoration");
            });
        barrier("drained-" + label);
        }

    private static void sample(String label) throws Exception
        {
        barrier("sample-" + label);
        for (int i = 0; i < 3; i++)
            {
            System.gc(); Thread.sleep(120);
            Sample sample = new Sample(); sample.label = label; sample.used = memory.getHeapMemoryUsage().getUsed();
            sample.primary = heap.size(); sample.pending = backing.getPendingWrites(); sample.events = events.size();
            sample.units = heap.getUnits(); sample.ballast = ballast == null ? 0 : ballast.length * 256L * 1024;
            sample.commit();
            System.out.printf("HEAP,%s,%d,%d,%d,%d,%d,%d,%d%n", label, member, sample.used, sample.primary,
                    sample.pending, sample.events, sample.units, sample.ballast);
            }
        barrier("sampled-" + label);
        }

    private static void phase(String label, Task action)
        {
        barrier("phase-" + label);
        Phase phase = new Phase(); phase.label = label;
        latencies.clear(); peak.set(memory.getHeapMemoryUsage().getUsed()); sampling = true;
        Thread sampler = Thread.ofPlatform().daemon().start(() ->
            {
            while (sampling)
                {peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                try {Thread.sleep(5);} catch (InterruptedException e) {return;}}
            });
        long cpu = os.getProcessCpuTime(), allocation = threads.getTotalThreadAllocatedBytes();
        phase.begin();
        try {barrier("armed-" + label); action.run(); barrier("finished-" + label);}
        catch (Exception e) {throw new AssertionError(label, e);}
        finally
            {
            phase.end(); phase.cpu = os.getProcessCpuTime() - cpu;
            phase.allocated = threads.getTotalThreadAllocatedBytes() - allocation;
            sampling = false;
            try {sampler.join();} catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new AssertionError(e);}
            phase.peak = peak.get(); phase.operations = latencies.size();
            long[] sorted = latencies.stream().mapToLong(Long::longValue).sorted().toArray();
            phase.p50 = sorted.length == 0 ? 0 : sorted[(sorted.length - 1) / 2];
            phase.p99 = sorted.length == 0 ? 0 : sorted[(int) Math.floor((sorted.length - 1) * .99)];
            phase.commit();
            System.out.printf("PHASE,%s,%d,%d,%d,%d,%d,%d,%d%n", label, member, phase.cpu, phase.allocated,
                    phase.peak, phase.operations, phase.p50, phase.p99);
            }
        }
    private static void barrier(String label)
        {
        label = (barrierSequence++) + "-" + label;
        final String name = label;
        try {Files.createFile(output.resolve(label + "-" + member));}
        catch (Exception e) {throw new AssertionError(label, e);}
        await(() -> Files.exists(output.resolve(name + "-0")) && Files.exists(output.resolve(name + "-1"))
                && Files.exists(output.resolve(name + "-2")), label);
        }
    private static void await(BooleanSupplier check, String message)
        {
        long stop = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (!check.getAsBoolean())
            {
            if (System.nanoTime() > stop) throw new AssertionError("member " + member + " timeout " + message);
            try {Thread.sleep(30);} catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new AssertionError(e);}
            }
        }
    private static void require(boolean success, String message) {if (!success) throw new AssertionError(message);}
    private static byte[] value(int key, int generation)
        {
        byte[] data = new byte[SIZE];
        new Random(0x1234567L + 0x9e3779b9L * key + generation).nextBytes(data);
        if (SHAPE.equals("half")) System.arraycopy(data, 0, data, SIZE / 2, SIZE / 2);
        if (SHAPE.equals("large"))
            for (int offset = 16384; offset < SIZE; offset += 16384) System.arraycopy(data, 0, data, offset, 16384);
        data[0] = (byte) (key + generation);
        return data;
        }

    public static class Field implements ValueExtractor<byte[], Integer>, com.tangosol.io.pof.PortableObject
        {
        public static final Field BUCKET = new Field();
        public Integer extract(byte[] value) {return value[0] & 15;}
        public void readExternal(com.tangosol.io.pof.PofReader in) {}
        public void writeExternal(com.tangosol.io.pof.PofWriter out) {}
        public boolean equals(Object value) {return value instanceof Field;}
        public int hashCode() {return 37;}
        }
    public static class Store implements BinaryEntryStore<Integer, byte[]>
        {
        public void load(BinaryEntry<Integer, byte[]> e) {}
        public void loadAll(Set<? extends BinaryEntry<Integer, byte[]>> entries) {}
        public void store(BinaryEntry<Integer, byte[]> entry)
            {
            if (!Arrays.equals(entry.getValue(), value(entry.getKey(), expected)))
                {ERRORS.incrementAndGet(); throw new AssertionError("store value " + entry.getKey() + " generation " + expected);}
            WRITES.incrementAndGet();
            }
        public void storeAll(Set<? extends BinaryEntry<Integer, byte[]>> entries) {entries.forEach(this::store);}
        public void erase(BinaryEntry<Integer, byte[]> e) {ERRORS.incrementAndGet(); throw new AssertionError("unexpected erase");}
        public void eraseAll(Set<? extends BinaryEntry<Integer, byte[]>> entries) {entries.forEach(this::erase);}
        }
    @Name("coherence.PressurePhase") public static class Phase extends Event
        {public String label; public long cpu, allocated, peak, p50, p99; public int operations;}
    @Name("coherence.PressureSample") public static class Sample extends Event
        {public String label; public long used, units, ballast; public int primary, pending, events;}
    private interface Task {void run() throws Exception;}
    private static final boolean ENABLED = Boolean.getBoolean("pressure.enabled");
    private static final String SHAPE = System.getProperty("pressure.shape", "half");
    private static final int SIZE = SHAPE.equals("small") ? 128 : SHAPE.equals("large") ? 262144 : 16384;
    private static final int LAST = 3 + Integer.getInteger("pressure.rounds", 2);
    private static final int COUNT = Integer.getInteger("pressure.count", 1024);
    private static final AtomicInteger WRITES = new AtomicInteger(), ERRORS = new AtomicInteger();
    private static final List<MapEvent<? extends Binary, ? extends Binary>> events = Collections.synchronizedList(new ArrayList<>());
    private static final List<WeakReference<Binary>> projections = new ArrayList<>();
    private static final List<Long> latencies = new ArrayList<>();
    private static final AtomicLong peak = new AtomicLong();
    private static final java.lang.management.MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private static final com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private static final com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static volatile boolean sampling;
    private static volatile int expected;
    private static byte[][] ballast;
    private static Path output;
    private static int member;
    private static int barrierSequence;
    private static NamedCache<Integer, byte[]> cache;
    private static PartitionedCache service;
    private static ReadWriteBackingMap backing;
    private static LocalCache heap;
    }
