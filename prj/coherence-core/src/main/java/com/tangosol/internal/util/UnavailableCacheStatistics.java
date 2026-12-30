/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

import com.tangosol.net.cache.CacheStatistics;

/**
 * Stateless management adapter for maps that do not collect access statistics.
 * The negative sentinel distinguishes unavailable measurements from an idle
 * cache. It survives the existing CacheModel snapshot format without new fields.
 * No map, controller or application class loader is retained.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public enum UnavailableCacheStatistics implements CacheStatistics
    {
    INSTANCE;

    @Override
    public long getTotalGets()
        {
        return -1;
        }

    @Override
    public long getTotalGetsMillis()
        {
        return -1;
        }

    @Override
    public double getAverageGetMillis()
        {
        return -1;
        }

    @Override
    public long getTotalPuts()
        {
        return -1;
        }

    @Override
    public long getTotalPutsMillis()
        {
        return -1;
        }

    @Override
    public double getAveragePutMillis()
        {
        return -1;
        }

    @Override
    public long getCacheHits()
        {
        return -1;
        }

    @Override
    public long getCacheHitsMillis()
        {
        return -1;
        }

    @Override
    public double getAverageHitMillis()
        {
        return -1;
        }

    @Override
    public long getCacheMisses()
        {
        return -1;
        }

    @Override
    public long getCacheMissesMillis()
        {
        return -1;
        }

    @Override
    public double getAverageMissMillis()
        {
        return -1;
        }

    @Override
    public double getHitProbability()
        {
        return -1;
        }

    @Override
    public long getCachePrunes()
        {
        return -1;
        }

    @Override
    public long getCachePrunesMillis()
        {
        return -1;
        }

    @Override
    public void resetHitStatistics()
        {
        // no measurements to reset
        }
    }
