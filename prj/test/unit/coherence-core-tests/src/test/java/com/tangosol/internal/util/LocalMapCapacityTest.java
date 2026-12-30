/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

import com.tangosol.net.cache.CacheStatistics;
import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.util.Binary;

import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Capacity-only contract, without per-access instrumentation.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class LocalMapCapacityTest
    {
    @Test
    public void exposesCapacityButNotCacheStatistics()
        {
        assertFalse(CacheStatistics.class.isAssignableFrom(LocalMap.class));
        assertFalse(ConfigurableCacheMap.class.isAssignableFrom(LocalMap.class));
        assertThrows(NoSuchMethodException.class, () -> LocalMap.class.getMethod("getCacheStatistics"));
        var map = new LocalMap();
        Binary key = key(1);
        assertEquals(0, map.getUnits());
        map.put(key, key);
        map.put(key, key(2));
        assertNotNull(map.get(key));
        assertNull(map.get(key(3)));
        assertEquals(1, map.getUnits());
        map.remove(key);
        assertEquals(0, map.getUnits());
        }

    @Test
    public void concurrentWritesPreserveExactQuiescentCapacity() throws Exception
        {
        var map = new LocalMap();
        Binary value = new Binary(new byte[]{1});
        try (var pool = Executors.newFixedThreadPool(8))
            {
            var work = new ArrayList<Future<?>>();
            for (int thread = 0; thread < 8; thread++)
                {
                final int offset = thread * 1000;
                work.add(pool.submit(() ->
                    {
                    for (int i = offset; i < offset + 1000; i++)
                        {
                        Binary key = key(i);
                        map.put(key, value);
                        assertEquals(value, map.get(key));
                        if ((i & 1) == 0)
                            {
                            assertEquals(value, map.remove(key));
                            }
                        }
                    }));
                }
            for (var task : work)
                {
                task.get(30, TimeUnit.SECONDS);
                }
            }
        assertEquals(4000, map.size());
        assertEquals(4000, map.getUnits());
        map.truncate();
        assertEquals(0, map.getUnits());
        }

    @Test
    public void unavailableStatisticsRemainUnavailableAfterReset() throws Exception
        {
        var stats = UnavailableCacheStatistics.INSTANCE;
        for (int reset = 0; reset < 2; reset++)
            {
            for (var method : CacheStatistics.class.getMethods())
                {
                if (method.getName().startsWith("get"))
                    {
                    assertEquals(method.getName(), -1.0, ((Number) method.invoke(stats)).doubleValue(), 0.0);
                    }
                }
            stats.resetHitStatistics();
            }
        }

    private static Binary key(int value)
        {
        return new Binary(new byte[]{(byte) (value >>> 8), (byte) value});
        }
    }
