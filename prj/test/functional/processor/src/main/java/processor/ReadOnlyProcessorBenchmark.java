/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;

import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.LocalCache;

import com.tangosol.util.Binary;
import com.tangosol.util.InvocableMap;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

/**
 * Opt-in, local-owner experiment. Never use this as a throughput gate in CI.
 * The lock-only control adds the real coordinator lock and status lifecycle
 * inside the read callback, after snapshot capture. No concurrent writers.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
public class ReadOnlyProcessorBenchmark
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void compare() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-benchmark");
        String[] keys = new String[1024];
        for (int i = 0; i < keys.length; i++)
            {
            cache.put(keys[i] = "key-" + i, 42);
            }
        java.util.Set<LocalCache> maps = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (String key : keys)
            {
            maps.add(ReadOnlyProcessorTests.backingMap(cache, key));
            }
        AtomicInteger loads = new AtomicInteger();
        maps.forEach(map -> assertNull(map.getCacheLoader()));

        for (int n : new int[] {1, 8})
            {
            for (int count : n == 1 ? new int[] {1} : new int[] {1, 1024})
                {
                ExecutorService pool = Executors.newFixedThreadPool(n);
                try
                    {
                    for (int round = -2; round < 10; round++)
                        {
                        for (int j = 0; j < 5; j++)
                            {
                            int mode = ((round < 5 ? j : 4 - j) + round + 5) % 5;
                            if (mode == 3)
                                {
                                maps.forEach(map -> map.setCacheLoader(k -> { loads.incrementAndGet(); return null; }));
                                }
                            try
                                {
                                run(cache, keys, count, pool, n, mode, round);
                                }
                            finally
                                {
                                if (mode == 3)
                                    {
                                    maps.forEach(map -> map.setCacheLoader(null));
                                    }
                                }
                            }
                        }
                    }
                finally
                    {
                    pool.shutdownNow();
                    }
                }
            }
        assertEquals(0, loads.get());
        }

    private void run(NamedCache<String, Integer> cache, String[] keys, int count,
                     ExecutorService pool, int n, int mode, int round) throws Exception
        {
        int c = (n == 1 ? 30000 : 100000) / n;
        long[] times = new long[n * c];
        Future<?>[] results = new Future<?>[n];
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch start = new CountDownLatch(1);
        InvocableMap.EntryProcessor<String, Integer, Integer> agent = mode == 0
                ? new Plain() : new Projection(mode == 2);
        for (int t = 0; t < n; t++)
            {
            int offset = t * c;
            results[t] = pool.submit(() ->
                {
                ready.countDown();
                start.await();
                long sum = 0;
                for (int i = 0; i < c; i++)
                    {
                    String key = keys[((i + offset) * 421) & (count - 1)];
                    long before = System.nanoTime();
                    int value = mode == 4 ? cache.get(key) : cache.invoke(key, agent);
                    times[offset + i] = System.nanoTime() - before;
                    sum += value;
                    }
                assertEquals(42L * c, sum);
                return null;
                });
            }
        assertTrue(ready.await(10, SECONDS));
        long begin = System.nanoTime();
        start.countDown();
        for (Future<?> result : results)
            {
            result.get(60, SECONDS);
            }
        long elapsed = System.nanoTime() - begin;
        Arrays.sort(times);
        if (round >= 0)
            {
            System.out.printf("ROEP %d %d %d %s %d %d %d %d%n", n, count, round,
                    new String[] {"plain", "direct", "lock", "coordinated", "get"}[mode],
                    times.length * 1000000000L / elapsed, times[times.length / 2],
                    times[times.length * 95 / 100], times[times.length * 99 / 100]);
            }
        }

    public static class Plain implements InvocableMap.EntryProcessor<String, Integer, Integer>
        {
        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            return entry.getValue();
            }
        }

    public static class Projection implements InvocableMap.EntryProcessor<String, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        public Projection(boolean lock)
            {
            f_lock = lock;
            }

        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            if (!f_lock)
                {
                return entry.getValue();
                }

            Storage.BinaryEntry binary = (Storage.BinaryEntry) entry;
            Storage storage = binary.getStorage();
            PartitionedCache service = storage.getService();
            Binary key = binary.getBinaryKey();
            if (!service.lockKey(storage, key, false))
                {
                throw new IllegalStateException("Lost ownership under pin");
                }
            try
                {
                return entry.getValue();
                }
            finally
                {
                service.unlockKey(storage, key, false);
                }
            }

        private final boolean f_lock;
        }
    }
