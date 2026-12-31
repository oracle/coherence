/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Serialization contracts shared by scalar and LocalCache-striped statistics.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class CacheStatisticsSerializationTest
    {
    @Test
    public void shouldReadLegacyDefaultStream() throws Exception
        {
        // captured from unmodified main 126732, before the serialization hook
        // SHA-256: 58341d70827db8cf5d4cd250d1ad100965ddeabef44fd7ef8f3fd58dc00159cc
        byte[] bytes = Base64.getDecoder().decode(
                "rO0ABXNyACxjb20udGFuZ29zb2wubmV0LmNhY2hlLlNpbXBsZUNhY2hlU3RhdGlzdGljczrIfbOE+qIT"
              + "AgAISgAMbV9jQ2FjaGVIaXRzSgAObV9jQ2FjaGVNaXNzZXNKAA5tX2NDYWNoZVBydW5lc0oAFG1fY0Nh"
              + "Y2hlUHJ1bmVzTWlsbGlzSgAMbV9jQ2FjaGVQdXRzSgANbV9jSGl0c01pbGxpc0oAD21fY01pc3Nlc01p"
              + "bGxpc0oADW1fY1B1dHNNaWxsaXN4cAAAAAAAAAADAAAAAAAAAAIAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAQA"
              + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes)))
            {
            SimpleCacheStatistics stats = (SimpleCacheStatistics) in.readObject();
            assertEquals(SimpleCacheStatistics.class, stats.getClass());
            assertSnapshot(new long[] {3, 2, 4, 1, 0, 0, 0, 0}, stats);
            stats.registerHit();
            assertEquals(4, stats.getCacheHits());
            stats.resetHitStatistics();
            assertSnapshot(new long[8], stats);
            }
        }

    @Test
    public void shouldRefreshEveryUnsharedWrite() throws Exception
        {
        for (SimpleCacheStatistics stats : statistics())
            {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            long[][] expected = new long[5][];
            try (ObjectOutputStream out = new ObjectOutputStream(bytes))
                {
                for (int i = 0; i < expected.length; i++)
                    {
                    if (i == 2)
                        {
                        stats.resetHitStatistics();
                        }
                    if (i == 3)
                        {
                        out.reset();
                        }
                    if (i != 2)
                        {
                        stats.registerHit(1);
                        stats.registerMiss(1);
                        stats.registerPuts(i + 1, 1);
                        stats.registerCachePrune(1);
                        stats.registerIncrementalCachePrune(1);
                        }
                    expected[i] = values(stats);
                    out.writeUnshared(stats);
                    out.writeUTF("after-" + i);
                    }
                }
            try (ObjectInputStream in = input(bytes))
                {
                SimpleCacheStatistics previous = null;
                for (int i = 0; i < expected.length; i++)
                    {
                    SimpleCacheStatistics restored = (SimpleCacheStatistics) in.readUnshared();
                    assertEquals(SimpleCacheStatistics.class, restored.getClass());
                    assertNotSame(previous, restored);
                    assertSnapshot(expected[i], restored);
                    restored.registerHit();
                    assertEquals(expected[i][0] + 1, restored.getCacheHits());
                    restored.resetHitStatistics();
                    assertSnapshot(new long[8], restored);
                    assertEquals("after-" + i, in.readUTF());
                    previous = restored;
                    }
                }
            }
        }

    @Test
    public void shouldPreserveSharedHandlesAndReset() throws Exception
        {
        for (SimpleCacheStatistics stats : statistics())
            {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes))
                {
                stats.registerHit();
                out.writeObject(stats);
                stats.registerHit();
                out.writeObject(stats);
                out.writeUnshared(stats);
                stats.registerHit();
                out.writeObject(stats);
                out.reset();
                out.writeObject(stats);
                }
            try (ObjectInputStream in = input(bytes))
                {
                SimpleCacheStatistics first = (SimpleCacheStatistics) in.readObject();
                assertEquals(1, first.getCacheHits());
                assertSame(first, in.readObject());
                SimpleCacheStatistics second = (SimpleCacheStatistics) in.readUnshared();
                assertNotSame(first, second);
                assertEquals(2, second.getCacheHits());
                assertSame(first, in.readObject());
                SimpleCacheStatistics reset = (SimpleCacheStatistics) in.readObject();
                assertNotSame(first, reset);
                assertEquals(3, reset.getCacheHits());
                }
            }
        }

    @Test
    public void shouldRefreshIndependentStreamsAcrossResetGenerations() throws Exception
        {
        for (SimpleCacheStatistics stats : statistics())
            {
            CyclicBarrier barrier = new CyclicBarrier(3);
            var executor = Executors.newFixedThreadPool(2);
            try
                {
                var task = (java.util.concurrent.Callable<Void>) () ->
                    {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    try (ObjectOutputStream out = new ObjectOutputStream(bytes))
                        {
                        for (int i = 1; i <= 50; i++)
                            {
                            barrier.await(30, TimeUnit.SECONDS);
                            out.writeUnshared(stats);
                            barrier.await(30, TimeUnit.SECONDS);
                            }
                        }
                    try (ObjectInputStream in = input(bytes))
                        {
                        for (int i = 1; i <= 50; i++)
                            {
                            assertSnapshot(new long[] {i, 2L * i, 3L * i, 0, 0, 0, 0, 0},
                                    (SimpleCacheStatistics) in.readUnshared());
                            }
                        }
                    return null;
                    };
                var first = executor.submit(task);
                var second = executor.submit(task);
                for (int i = 1; i <= 50; i++)
                    {
                    stats.resetHitStatistics();
                    stats.registerHits(i, 0);
                    stats.registerMisses(2 * i, 0);
                    stats.registerPuts(3 * i, 0);
                    barrier.await(30, TimeUnit.SECONDS);
                    barrier.await(30, TimeUnit.SECONDS);
                    }
                first.get(30, TimeUnit.SECONDS);
                second.get(30, TimeUnit.SECONDS);
                }
            finally
                {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
                }
            }
        }

    @Test
    public void shouldRetainLegacyFieldSchema()
        {
        ObjectStreamClass schema = ObjectStreamClass.lookup(SimpleCacheStatistics.class);
        assertEquals(4235773659525587475L, schema.getSerialVersionUID());
        assertEquals(List.of("m_cCacheHits", "m_cCacheMisses", "m_cCachePrunes",
                        "m_cCachePrunesMillis", "m_cCachePuts", "m_cHitsMillis", "m_cMissesMillis", "m_cPutsMillis"),
                Arrays.stream(schema.getFields()).map(field -> field.getName()).toList());
        assertTrue(Arrays.stream(schema.getFields()).allMatch(field -> field.getType() == long.class));
        }

    @Test
    public void shouldSerializeProtectedFieldsRatherThanOverriddenGetters() throws Exception
        {
        FieldStatistics stats = new FieldStatistics();
        stats.m_cCacheHits = 7;
        stats.m_cCacheMisses = 2;
        stats.label = "custom";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes))
            {
            out.writeUnshared(stats);
            stats.m_cCacheHits = 11;
            out.writeUnshared(stats);
            }
        try (ObjectInputStream in = input(bytes))
            {
            for (int count : new int[] {7, 11})
                {
                FieldStatistics restored = (FieldStatistics) in.readUnshared();
                assertEquals(count, restored.m_cCacheHits);
                assertEquals(2, restored.m_cCacheMisses);
                assertEquals("custom", restored.label);
                assertEquals(-99, restored.getCacheHits());
                }
            }
        }

    private static List<SimpleCacheStatistics> statistics()
        {
        return List.of(new SimpleCacheStatistics(),
                (SimpleCacheStatistics) new LocalCache().getCacheStatistics());
        }

    private static ObjectInputStream input(ByteArrayOutputStream bytes) throws Exception
        {
        return new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        }

    private static long[] values(SimpleCacheStatistics stats)
        {
        return new long[] {stats.getCacheHits(), stats.getCacheMisses(), stats.getTotalPuts(),
                stats.getCachePrunes(), stats.getCacheHitsMillis(), stats.getCacheMissesMillis(),
                stats.getTotalPutsMillis(), stats.getCachePrunesMillis()};
        }

    private static void assertSnapshot(long[] expected, SimpleCacheStatistics actual)
        {
        assertArrayEquals(expected, values(actual));
        assertEquals(expected[0] + expected[1], actual.getTotalGets());
        assertEquals(expected[4] + expected[5], actual.getTotalGetsMillis());
        assertEquals(average(expected[4] + expected[5], expected[0] + expected[1]), actual.getAverageGetMillis(), 0);
        assertEquals(average(expected[4], expected[0]), actual.getAverageHitMillis(), 0);
        assertEquals(average(expected[5], expected[1]), actual.getAverageMissMillis(), 0);
        assertEquals(average(expected[6], expected[2]), actual.getAveragePutMillis(), 0);
        assertEquals(average(expected[7], expected[3]), actual.getAveragePruneMillis(), 0);
        assertEquals(average(expected[0], expected[0] + expected[1]), actual.getHitProbability(), 0);
        }

    private static double average(long numerator, long denominator)
        {
        return denominator == 0 ? 0 : (double) numerator / denominator;
        }

    private static class FieldStatistics extends SimpleCacheStatistics
        {
        @Override
        public long getCacheHits()
            {
            return -99;
            }

        private String label;
        private static final long serialVersionUID = 1L;
        }
    }
