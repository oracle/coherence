/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import java.lang.reflect.Modifier;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Run the full statistics contract against LocalCache's actual default,
 * including compatibility boundaries established before optimization.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class LocalCacheStatisticsTest extends SimpleCacheStatisticsTest
    {
    @Override
    protected SimpleCacheStatistics newStatistics()
        {
        return (SimpleCacheStatistics) new LocalCache().getCacheStatistics();
        }

    @Test
    public void shouldPreserveSingleAndBulkTimingSentinels()
        {
        SimpleCacheStatistics stats = newStatistics();
        long before = Base.getSafeTimeMillis();
        stats.registerHit(0);
        stats.registerMiss(-7);
        long after = Base.getSafeTimeMillis();
        assertTrue(stats.getCacheHitsMillis() >= before && stats.getCacheHitsMillis() <= after);
        assertTrue(stats.getCacheMissesMillis() >= before + 7 && stats.getCacheMissesMillis() <= after + 7);
        stats.resetHitStatistics();
        stats.registerHits(3, 0);
        stats.registerMisses(2, -7);
        stats.registerPut(0);
        stats.registerPuts(4, -7);
        stats.registerCachePrune(0);
        stats.registerIncrementalCachePrune(-7);
        assertEquals(3, stats.getCacheHits());
        assertEquals(2, stats.getCacheMisses());
        assertEquals(5, stats.getTotalPuts());
        assertEquals(1, stats.getCachePrunes());
        assertEquals(0, stats.getTotalGetsMillis());
        assertEquals(0, stats.getTotalPutsMillis());
        assertEquals(0, stats.getCachePrunesMillis());
        stats.registerHits(-1, 0);
        stats.registerMisses(-1, 0);
        stats.registerPuts(-1, 0);
        assertEquals(2, stats.getCacheHits());
        assertEquals(1, stats.getCacheMisses());
        assertEquals(4, stats.getTotalPuts());
        }

    @Test
    public void shouldUseSimpleCacheStatisticsSerializedRepresentation() throws Exception
        {
        SimpleCacheStatistics actual = newStatistics();
        SimpleCacheStatistics legacy = new SimpleCacheStatistics();
        for (SimpleCacheStatistics stats : List.of(actual, legacy))
            {
            stats.registerHits(3, 0);
            stats.registerMisses(2, 0);
            stats.registerPuts(4, 0);
            stats.registerCachePrune(0);
            }
        assertArrayEquals(serialize(legacy), serialize(actual));
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(serialize(actual))))
            {
            SimpleCacheStatistics restored = (SimpleCacheStatistics) in.readObject();
            assertEquals(SimpleCacheStatistics.class, restored.getClass());
            assertEquals(5, restored.getTotalGets());
            restored.registerHit();
            assertEquals(6, restored.getTotalGets());
            restored.resetHitStatistics();
            assertEquals(0, restored.getTotalGets());
            }
        }

    @Test
    public void shouldRetainReferenceAndExactPostResetUpdates() throws Exception
        {
        LocalCache cache = new LocalCache();
        SimpleCacheStatistics stats = (SimpleCacheStatistics) cache.getCacheStatistics();
        var executor = Executors.newFixedThreadPool(8);
        CountDownLatch beforeReset = new CountDownLatch(8);
        CountDownLatch afterReset = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try
            {
            for (int i = 0; i < 8; i++)
                {
                futures.add(executor.submit(() ->
                    {
                    for (int j = 0; j < 10_000; j++)
                        {
                        stats.registerHit();
                        stats.registerMiss();
                        }
                    beforeReset.countDown();
                    assertTrue(afterReset.await(30, TimeUnit.SECONDS));
                    for (int j = 0; j < 10_000; j++)
                        {
                        stats.registerHits(3, 0);
                        stats.registerPuts(2, 0);
                        }
                    return null;
                    }));
                }
            assertTrue(beforeReset.await(30, TimeUnit.SECONDS));
            assertEquals(80_000, stats.getCacheHits());
            cache.resetHitStatistics();
            assertSame(stats, cache.getCacheStatistics());
            afterReset.countDown();
            for (Future<?> future : futures)
                {
                future.get(30, TimeUnit.SECONDS);
                }
            assertEquals(240_000, stats.getCacheHits());
            assertEquals(0, stats.getCacheMisses());
            assertEquals(160_000, stats.getTotalPuts());
            }
        finally
            {
            afterReset.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
            }
        }

    @Test
    public void shouldPreserveCoherenceSerializedRepresentation()
        {
        SimpleCacheStatistics actual = newStatistics();
        SimpleCacheStatistics legacy = new SimpleCacheStatistics();
        actual.registerHits(3, 0);
        legacy.registerHits(3, 0);
        Binary binary = ExternalizableHelper.toBinary(actual);
        assertEquals(ExternalizableHelper.toBinary(legacy), binary);
        SimpleCacheStatistics restored = ExternalizableHelper.fromBinary(binary);
        assertEquals(SimpleCacheStatistics.class, restored.getClass());
        restored.registerHit();
        assertEquals(4, restored.getCacheHits());
        }

    @Test
    public void shouldKeepSubclassSuppliedStatisticsAndProtectedFields()
        {
        class CustomStatistics extends SimpleCacheStatistics
            {
            long hitsField()
                {
                return m_cCacheHits;
                }
            }
        class CustomCache extends LocalCache
            {
            CustomCache(SimpleCacheStatistics stats)
                {
                m_stats = stats;
                }
            }
        CustomStatistics stats = new CustomStatistics();
        LocalCache cache = new CustomCache(stats);
        cache.put("key", "value");
        cache.get("key");
        cache.get("absent");
        assertSame(stats, cache.getCacheStatistics());
        assertEquals(1, stats.hitsField());
        assertEquals(1, stats.getCacheMisses());
        assertEquals(1, stats.getTotalPuts());
        assertEquals(0.5, cache.getHitProbability(), 0);
        }

    @Test
    public void shouldKeepExistingCloneStatisticsAliasing()
        {
        LocalCache cache = new LocalCache();
        cache.put("key", "value");
        LocalCache clone = (LocalCache) cache.clone();
        assertSame(cache.getCacheStatistics(), clone.getCacheStatistics());
        clone.get("key");
        assertEquals(1, cache.getCacheHits());
        clone.resetHitStatistics();
        assertEquals(0, cache.getCacheHits());
        }

    @Test
    public void shouldDetectDeterministicLostUpdateControl() throws Exception
        {
        CyclicBarrier barrier = new CyclicBarrier(2);
        SimpleCacheStatistics broken = new SimpleCacheStatistics()
            {
            public void registerHit()
                {
                long previous = m_cCacheHits;
                try
                    {
                    barrier.await(30, TimeUnit.SECONDS);
                    }
                catch (Exception e)
                    {
                    throw new AssertionError(e);
                    }
                m_cCacheHits = previous + 1;
                }
            };
        var executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> first = executor.submit((Runnable) broken::registerHit);
            Future<?> second = executor.submit((Runnable) broken::registerHit);
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
            assertThrows(AssertionError.class, () -> assertEquals(2, broken.getCacheHits()));
            }
        finally
            {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
            }
        }

    private static byte[] serialize(Object value) throws Exception
        {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes))
            {
            out.writeObject(value);
            }
        return bytes.toByteArray();
        }

    @Test
    public void shouldOverrideEveryFieldBasedStatisticsMethod() throws Exception
        {
        Class<?> implementation = newStatistics().getClass();
        assertNotEquals(SimpleCacheStatistics.class, implementation);
        for (var method : SimpleCacheStatistics.class.getDeclaredMethods())
            {
            if (Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers())
                    && !method.getName().equals("toString"))
                {
                assertEquals(method.toString(), implementation,
                        implementation.getMethod(method.getName(), method.getParameterTypes()).getDeclaringClass());
                }
            }
        SimpleCacheStatistics stats = newStatistics();
        stats.registerHits(7, 0);
        assertTrue(stats.toString().contains("CacheHits=7"));
        }

    @Test
    public void shouldIsolateUpdatesToRetiredResetGeneration() throws Exception
        {
        SimpleCacheStatistics stats = newStatistics();
        var generationField = stats.getClass().getDeclaredField("m_counters");
        generationField.setAccessible(true);
        Object oldGeneration = generationField.get(stats);
        var hitsField = oldGeneration.getClass().getDeclaredField("hits");
        hitsField.setAccessible(true);
        LongAdder oldHits = (LongAdder) hitsField.get(oldGeneration);
        stats.registerHit();
        stats.resetHitStatistics();
        assertNotSame(oldGeneration, generationField.get(stats));
        // model an in-flight registration that captured the previous generation
        oldHits.increment();
        stats.registerHits(3, 0);
        assertEquals(2, oldHits.sum());
        assertEquals(3, stats.getCacheHits());
        }
    }
