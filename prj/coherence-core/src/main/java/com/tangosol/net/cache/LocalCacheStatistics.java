/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import java.util.concurrent.atomic.LongAdder;

/**
 * LocalCache's scalable default accounting. Keep SimpleCacheStatistics accounting
 * and its other consumers unchanged, including statistics explicitly installed by a
 * LocalCache subclass. Each registration captures a generation before updating
 * it; reset publishes a new generation rather than resetting live adders.
 * Registrations racing with reset may belong to the discarded generation.
 * Reads remain weakly consistent until quiescence, as with the existing cache
 * statistics; post-reset registrations cannot update the old generation.
 *
 * This object has no reference to its owning cache. Java serialization replaces
 * it with the existing SimpleCacheStatistics representation so older readers
 * do not need this implementation class. The inherited protected counter fields
 * are not used by this final, package-private implementation.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
final class LocalCacheStatistics extends SimpleCacheStatistics
    {
    @Override
    public long getTotalGets()
        {
        Counters counters = m_counters;
        return counters.hits.sum() + counters.misses.sum();
        }

    @Override
    public long getTotalGetsMillis()
        {
        Counters counters = m_counters;
        return counters.hitMillis.sum() + counters.missMillis.sum();
        }

    @Override
    public double getAverageGetMillis()
        {
        Counters counters = m_counters;
        return average(counters.hitMillis.sum() + counters.missMillis.sum(),
                counters.hits.sum() + counters.misses.sum());
        }

    @Override
    public long getTotalPuts()
        {
        return m_counters.puts.sum();
        }

    @Override
    public long getTotalPutsMillis()
        {
        return m_counters.putMillis.sum();
        }

    @Override
    public double getAveragePutMillis()
        {
        Counters counters = m_counters;
        return average(counters.putMillis.sum(), counters.puts.sum());
        }

    @Override
    public long getCacheHits()
        {
        return m_counters.hits.sum();
        }

    @Override
    public long getCacheHitsMillis()
        {
        return m_counters.hitMillis.sum();
        }

    @Override
    public double getAverageHitMillis()
        {
        Counters counters = m_counters;
        return average(counters.hitMillis.sum(), counters.hits.sum());
        }

    @Override
    public long getCacheMisses()
        {
        return m_counters.misses.sum();
        }

    @Override
    public long getCacheMissesMillis()
        {
        return m_counters.missMillis.sum();
        }

    @Override
    public double getAverageMissMillis()
        {
        Counters counters = m_counters;
        return average(counters.missMillis.sum(), counters.misses.sum());
        }

    @Override
    public double getHitProbability()
        {
        Counters counters = m_counters;
        double hits = counters.hits.sum();
        double total = hits + counters.misses.sum();
        return total == 0 ? 0 : hits / total;
        }

    @Override
    public long getCachePrunes()
        {
        return m_counters.prunes.sum();
        }

    @Override
    public long getCachePrunesMillis()
        {
        return m_counters.pruneMillis.sum();
        }

    @Override
    public double getAveragePruneMillis()
        {
        Counters counters = m_counters;
        return average(counters.pruneMillis.sum(), counters.prunes.sum());
        }

    @Override
    public void resetHitStatistics()
        {
        m_counters = new Counters();
        }

    @Override
    public void registerHit()
        {
        m_counters.hits.increment();
        }

    @Override
    public void registerHit(long start)
        {
        Counters counters = m_counters;
        counters.hits.increment();
        registerMillis(counters.hitMillis, start);
        }

    @Override
    public void registerHits(int count, long start)
        {
        Counters counters = m_counters;
        counters.hits.add(count);
        if (start > 0)
            {
            registerMillis(counters.hitMillis, start);
            }
        }

    @Override
    public void registerMiss()
        {
        m_counters.misses.increment();
        }

    @Override
    public void registerMiss(long start)
        {
        Counters counters = m_counters;
        counters.misses.increment();
        registerMillis(counters.missMillis, start);
        }

    @Override
    public void registerMisses(int count, long start)
        {
        Counters counters = m_counters;
        counters.misses.add(count);
        if (start > 0)
            {
            registerMillis(counters.missMillis, start);
            }
        }

    @Override
    public void registerPut(long start)
        {
        Counters counters = m_counters;
        counters.puts.increment();
        if (start > 0)
            {
            registerMillis(counters.putMillis, start);
            }
        }

    @Override
    public void registerPuts(int count, long start)
        {
        Counters counters = m_counters;
        counters.puts.add(count);
        if (start > 0)
            {
            registerMillis(counters.putMillis, start);
            }
        }

    @Override
    public void registerCachePrune(long start)
        {
        Counters counters = m_counters;
        counters.prunes.increment();
        if (start > 0)
            {
            registerMillis(counters.pruneMillis, start);
            }
        }

    @Override
    public void registerIncrementalCachePrune(long start)
        {
        Counters counters = m_counters;
        if (start > 0)
            {
            registerMillis(counters.pruneMillis, start);
            }
        }

    private static double average(long millis, long count)
        {
        return count == 0 ? 0 : (double) millis / count;
        }

    private static void registerMillis(LongAdder millis, long start)
        {
        long stop = getSafeTimeMillis();
        if (stop > start)
            {
            millis.add(stop - start);
            }
        }

    /**
     * Serialize the same class, UID and fields as the old default. The stream
     * caches this replacement, so capture values when it is written, not here.
     */
    private Object writeReplace()
        {
        return new SimpleCacheStatistics(this::snapshot);
        }

    /**
     * Capture a weakly consistent snapshot from a single reset generation.
     */
    private SimpleCacheStatistics snapshot()
        {
        Counters counters = m_counters;
        SimpleCacheStatistics snapshot = new SimpleCacheStatistics();
        snapshot.m_cCacheHits        = counters.hits.sum();
        snapshot.m_cCacheMisses      = counters.misses.sum();
        snapshot.m_cCachePuts        = counters.puts.sum();
        snapshot.m_cCachePrunes      = counters.prunes.sum();
        snapshot.m_cHitsMillis       = counters.hitMillis.sum();
        snapshot.m_cMissesMillis     = counters.missMillis.sum();
        snapshot.m_cPutsMillis       = counters.putMillis.sum();
        snapshot.m_cCachePrunesMillis = counters.pruneMillis.sum();
        return snapshot;
        }

    /**
     * One reset generation. No map, key, entry or listener is retained here.
     */
    private static final class Counters
        {
        final LongAdder hits        = new LongAdder();
        final LongAdder misses      = new LongAdder();
        final LongAdder puts        = new LongAdder();
        final LongAdder prunes      = new LongAdder();
        final LongAdder hitMillis   = new LongAdder();
        final LongAdder missMillis  = new LongAdder();
        final LongAdder putMillis   = new LongAdder();
        final LongAdder pruneMillis = new LongAdder();
        }

    private static final long serialVersionUID = 1L;

    private transient volatile Counters m_counters = new Counters();
    }
