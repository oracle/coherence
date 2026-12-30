/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.performance.benchmarks;

import com.oracle.coherence.common.collections.ObservableNullableConcurrentMap;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.internal.util.MaterializationObserver;
import com.tangosol.internal.util.Materializations;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.cache.SimpleCacheStatistics;
import com.tangosol.util.Binary;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.util.ObservableMap;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.ThreadParams;

/**
 * Binary backing map costs, excluding transport, serializers and service threads.
 * Use the same implementation and instrumentation parameters within a comparison.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 400, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 4, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(2)
public class LocalMapBenchmark
    {
    @Param({"HASH", "MAP", "SINK", "SERIAL"})
    public String impl;

    @Param("true")
    public boolean listen;

    @SuppressWarnings("unchecked")
    @Setup
    public void setup()
        {
        var listener = new MultiplexingMapListener<Binary, Binary>()
            {
            protected void onMapEvent(MapEvent<Binary, Binary> event)
                {
                if (event.isUpdate() && (event.getNewValue() == null || event.getOldValue() == null))
                    {
                    throw new AssertionError("Missing update value");
                    }
                events.increment();
                }
            };
        boolean sink = impl.equals("SINK") || impl.equals("SERIAL");
        map = switch (impl)
            {
            case "HASH"     -> new ObservableHashMap<>();
            case "NULLABLE" -> new ObservableNullableConcurrentMap<>();
            case "CACHE"    ->
                {
                var cache = new LocalCache(Integer.MAX_VALUE, 0);
                cache.setOptimizeGetTime(true);
                yield cache;
                }
            case "MAP"      -> new LocalMap();
            case "SINK", "SERIAL" -> new LocalMap(listen ? listener : null, impl.equals("SERIAL") ? 1 : 256);
            default -> throw new IllegalArgumentException(impl);
            };

        Arrays.setAll(values, i -> binary(i, 256));
        Arrays.setAll(keys, i -> binary(i, 16));
        Arrays.setAll(misses, i -> binary(N + i, 16));
        int count = 0;
        for (int i = 0; i < N; i++)
            {
            map.put(binary(i, 16), binary(i, 256));
            misses[i].hashCode();
            int hash = keys[i].hashCode();
            if (((hash ^ (hash >>> 16)) & 255) == 0 && count < collisions.length)
                {
                collisions[count++] = keys[i];
                }
            if (i < BATCH)
                {
                batch.put(keys[i], values[i]);
                }
            }
        if (count != collisions.length)
            {
            throw new AssertionError("Not enough stripe collisions");
            }
        if (listen && !sink)
            {
            map.addMapListener(listener);
            }
        events.reset();
        }

    static Binary binary(int id, int length)
        {
        return new Binary(ByteBuffer.allocate(length).putInt(id).array());
        }

    @State(Scope.Thread)
    public static class Cursor
        {
        @Setup
        public void setup(ThreadParams params, LocalMapBenchmark trial)
            {
            trial.cursors.add(this);
            random = 0x485c61db + params.getThreadIndex() * 997;
            extra  = binary(-1 - params.getThreadIndex(), 16);
            }

        int next()
            {
            int v = random;
            v ^= v << 13;
            v ^= v >>> 17;
            v ^= v << 5;
            return random = v;
            }

        Binary extra;
        int    random;
        long   writes;
        }

    @TearDown
    public void verify()
        {
        long expected = cursors.stream().mapToLong(c -> c.writes).sum();
        if (map.size() != N || events.sum() != (listen ? expected : 0))
            {
            throw new AssertionError("Size=" + map.size() + " expected=" + expected + " events=" + events);
            }
        for (Binary key : keys)
            {
            if (map.get(key).length() != 256)
                {
                throw new AssertionError("Bad value");
                }
            }
        }

    @Benchmark
    public Binary get(Cursor c)
        {
        return map.get(keys[c.next() & MASK]);
        }

    @Benchmark
    public Binary fresh(Cursor c)
        {
        return map.get(binary(c.next() & MASK, 16));
        }

    @Benchmark
    public Binary miss(Cursor c)
        {
        return map.get(misses[c.next() & MASK]);
        }

    @Benchmark
    public Binary update(Cursor c)
        {
        c.writes++;
        return map.put(keys[c.next() & MASK], values[c.next() & 1023]);
        }

    @Benchmark
    public Binary mixed(Cursor c)
        {
        return mix(c, keys, MASK);
        }

    @Benchmark
    public Binary hot(Cursor c)
        {
        return mix(c, keys, 15);
        }

    @Benchmark
    public Binary collision(Cursor c)
        {
        return mix(c, collisions, collisions.length - 1);
        }

    private Binary mix(Cursor c, Binary[] probes, int mask)
        {
        int r = c.next();
        Binary key = probes[r & mask];
        if ((r >>> 16) < 3277)
            {
            c.writes++;
            return map.put(key, values[c.next() & 1023]);
            }
        return map.get(key);
        }

    @Benchmark
    public Binary churn(Cursor c)
        {
        c.writes += 2;
        map.put(c.extra, values[c.next() & 1023]);
        return map.remove(c.extra);
        }

    @Benchmark
    @OperationsPerInvocation(BATCH)
    public void bulk(Cursor c)
        {
        c.writes += BATCH;
        map.putAll(batch);
        }

    @Benchmark
    @OperationsPerInvocation(N)
    public long scan()
        {
        long total = 0L;
        for (var entry : map.entrySet())
            {
            total += entry.getValue().length();
            }
        return total;
        }

    @State(Scope.Benchmark)
    public static class Accounting
        {
        @Param({"ATOMIC", "STRIPED"})
        public String policy;

        @Setup
        public void setup(LocalMapBenchmark trial)
            {
            striped = policy.equals("STRIPED");
            }

        void count(boolean write)
            {
            if (striped)
                {
                (write ? puts : hits).increment();
                }
            else if (write)
                {
                stats.registerPut(0L);
                }
            else
                {
                stats.registerHit();
                }
            }

        @TearDown
        public void verify(LocalMapBenchmark trial)
            {
            if (trial.listen && puts.sum() + stats.getTotalPuts() != trial.events.sum()
                    || hits.sum() + stats.getCacheHits() == 0)
                {
                throw new AssertionError("Counter mismatch");
                }
            }

        boolean striped;
        final LongAdder hits = new LongAdder();
        final LongAdder puts = new LongAdder();
        final SimpleCacheStatistics stats = new SimpleCacheStatistics();
        }

    @Benchmark
    public Binary counted(Cursor c, Accounting counts)
        {
        long before = c.writes;
        Binary value = mixed(c);
        counts.count(c.writes != before);
        return value;
        }

    @State(Scope.Benchmark)
    public static class Observation implements MaterializationObserver
        {
        @Setup
        public void attach(LocalMapBenchmark trial)
            {
            Arrays.setAll(states, i -> new Materializations(null, null, stats));
            // unsupported controls are deliberately excluded from this case
            if (trial.map instanceof LocalMap local)
                {
                local.observeMaterializations(this);
                }
            else if (trial.map instanceof ObservableHashMap<?, ?> hash)
                {
                hash.observeMaterializations(this);
                }
            else
                {
                throw new IllegalArgumentException("Reuse requires HASH, MAP, SERIAL or SINK");
                }
            }

        Materializations state(Binary key)
            {
            return states[(key.hashCode() & Integer.MAX_VALUE) % states.length];
            }

        public void invalidate(Binary key)
            {
            state(key).invalidate(key);
            }

        public void retire()
            {
            throw new AssertionError("Unexpected reset");
            }

        public boolean retired()
            {
            return false;
            }

        @TearDown
        public void verify(LocalMapBenchmark trial)
            {
            if (stats.hits.sum() == 0 || stats.misses.sum() == 0 ||
                trial.listen && writes.sum() != trial.events.sum())
                {
                throw new AssertionError("Missing observations");
                }
            for (Binary key : trial.keys)
                {
                var slot = state(key).peek(key);
                if (slot != null && !slot.value.equals(decode(trial.map.get(key))))
                    {
                    throw new AssertionError("Stale publication");
                    }
                }
            }

        final Materializations[] states = new Materializations[257];
        final Materializations.Statistics stats = new Materializations.Statistics();
        final LongAdder reads = new LongAdder();
        final LongAdder writes = new LongAdder();
        }

    // Values are zero padded; all four ID bytes matter for the stale check.
    static int decode(Binary value)
        {
        return (value.byteAt(0) << 24) | ((value.byteAt(1) & 255) << 16)
                | ((value.byteAt(2) & 255) << 8) | (value.byteAt(3) & 255);
        }

    @Benchmark
    public int reuse(Cursor c, Observation observation)
        {
        int r = c.next();
        Binary key = keys[r & MASK];
        if ((r >>> 16) < 3277)
            {
            c.writes++;
            Binary old = map.put(key, values[c.next() & 1023]);
            observation.writes.increment();
            return decode(old);
            }

        var state = observation.state(key);
        var slot  = state.acquire(key);
        if (slot != null && slot.value != null)
            {
            observation.stats.hits.increment();
            return (Integer) slot.value;
            }

        Binary bytes;
        if (map instanceof LocalMap local)
            {
            bytes = local.readMaterializationValue(key);
            }
        else
            {
            synchronized (map)
                {
                bytes = map.get(key);
                }
            }

        observation.reads.increment();
        int result = decode(bytes);
        if (slot != null)
            {
            observation.stats.misses.increment();
            state.publish(key, slot, result);
            state.cancel(key, slot);
            }
        return result;
        }

    @State(Scope.Benchmark)
    public static class Fence
        {
        @Param({"true"})
        public boolean enabled;

        @Param({"1", "1024"})
        public int entries;
        }

    /**
     * A query-like read batch followed by Storage's notification boundary.
     * Disabled is an explicitly unsafe cost control, not a supported mode.
     * Inspect the separate query and writer secondary scores, not their sum.
     */
    @Benchmark
    @Group("fenced")
    @GroupThreads(1)
    public long queryWithFence(Cursor c, Fence fence)
        {
        long sum = 0;
        for (int i = 0; i < fence.entries; i++)
            {
            sum += map.get(keys[c.next() & MASK]).length();
            }
        return sum + (fence.enabled ? notificationVersion() : events.sum());
        }

    @Benchmark
    @Group("fenced")
    @GroupThreads(7)
    public Binary mixedWithFence(Cursor c)
        {
        return mixed(c);
        }

    @Benchmark
    public long notificationVersion()
        {
        if (map instanceof LocalMap local)
            {
            return local.getNotificationVersion(events::sum);
            }
        synchronized (map)
            {
            return events.sum();
            }
        }

    static final int N = 65536;
    static final int MASK = N - 1;
    static final int BATCH = 32;

    ObservableMap<Binary, Binary> map;
    final Binary[] keys       = new Binary[N];
    final Binary[] misses     = new Binary[N];
    final Binary[] values     = new Binary[1024];
    final Binary[] collisions = new Binary[64];
    final Map<Binary, Binary> batch = new HashMap<>();
    final LongAdder events   = new LongAdder();
    final java.util.Collection<Cursor> cursors = new java.util.concurrent.ConcurrentLinkedQueue<>();
    }
