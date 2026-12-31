/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Cache behavior that must remain intact when replacing its accounting.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class LocalCacheAccountingContractTest
    {
    @Test
    public void shouldPreserveTouchMetadataAndPolicyCallbacks()
        {
        ClockCache cache = new ClockCache();
        List<Object> touched = new ArrayList<>();
        cache.setEvictionPolicy(new ConfigurableCacheMap.EvictionPolicy()
            {
            public void entryTouched(ConfigurableCacheMap.Entry entry)
                {
                touched.add(entry.getKey());
                }
            public void requestEviction(int maximum)
                {
                fail("Unbounded cache requested eviction");
                }
            public String getName()
                {
                return "test-policy";
                }
            });
        cache.put("key", "value");
        LocalCache.Entry entry = (LocalCache.Entry) cache.getCacheEntry("key");
        int touches = entry.getTouchCount();
        long created = entry.getCreatedMillis();
        touched.clear();
        cache.resetHitStatistics();
        cache.now += 1_000;
        assertTrue(cache.containsKey("key"));
        assertEquals(0, cache.getCacheHits());
        assertEquals(touches, entry.getTouchCount());
        assertEquals("value", cache.get("key"));
        assertEquals(touches + 1, entry.getTouchCount());
        assertEquals(cache.now, entry.getLastTouchMillis());
        assertEquals(created, entry.getCreatedMillis());
        assertEquals(List.of("key"), touched);
        assertEquals(1, cache.getCacheHits());
        assertEquals(0, cache.getCacheStatistics().getTotalGetsMillis());
        }

    @Test
    public void shouldPreserveFirstExpiryAndScheduleReactivation()
        {
        ClockCache cache = new ClockCache();
        List<CacheEvent> expired = new ArrayList<>();
        cache.addMapListener(new MultiplexingMapListener()
            {
            protected void onMapEvent(MapEvent event)
                {
                if (event.isDelete())
                    {
                    expired.add((CacheEvent) event);
                    }
                }
            });
        cache.put("stable", "value");
        cache.now += 1_000;
        cache.put("first", "value", 500);
        cache.resetHitStatistics();
        assertEquals("value", cache.get("first"));
        cache.now += 1_000;
        assertNull(cache.get("first"));
        assertEquals(1, cache.getCacheHits());
        assertEquals(1, cache.getCacheMisses());
        cache.setExpiryDelay(500);
        cache.put("second", "value");
        cache.now += 1_000;
        assertNull(cache.get("second"));
        assertEquals("value", cache.get("stable"));
        assertEquals(2, expired.size());
        assertTrue(expired.stream().allMatch(event -> event.isSynthetic() && event.isExpired()));
        }

    @Test
    public void shouldKeepLoaderStoreBulkAndFailureAccounting()
        {
        LocalCache cache = new LocalCache();
        Map<String, String> source = new HashMap<>(Map.of("loaded", "one", "bulk", "two"));
        List<String> stored = new ArrayList<>();
        cache.setCacheLoader(new AbstractCacheStore<String, String>()
            {
            public String load(String key)
                {
                if (key.equals("failure"))
                    {
                    throw new IllegalStateException("test-load-failure");
                    }
                return source.get(key);
                }
            public void store(String key, String value)
                {
                source.put(key, value);
                stored.add(key);
                }
            public void erase(String key)
                {
                source.remove(key);
                }
            });
        CacheStatistics stats = cache.getCacheStatistics();
        assertEquals("one", cache.get("loaded"));
        assertEquals("one", cache.get("loaded"));
        assertEquals(Map.of("loaded", "one", "bulk", "two"),
                cache.getAll(List.of("loaded", "bulk", "absent")));
        assertEquals(2, stats.getCacheHits());
        assertEquals(3, stats.getCacheMisses());
        // bulk loading counts inserted values; single-key loading does not
        assertEquals(1, stats.getTotalPuts());
        assertTrue(stored.isEmpty());
        cache.putAll(Map.of("x", "three", "y", "four"));
        assertEquals(3, stats.getTotalPuts());
        assertEquals(2, stored.size());
        assertThrows(IllegalStateException.class, () -> cache.get("failure"));
        assertEquals(4, stats.getCacheMisses());
        cache.clear();
        assertSame(stats, cache.getCacheStatistics());
        assertEquals(0, stats.getTotalGets());
        assertEquals(0, stats.getTotalPuts());
        }

    @Test
    public void shouldKeepBoundedRuntimePruningAndUnits()
        {
        LocalCache cache = new LocalCache();
        cache.setIncrementalEviction(false);
        for (int i = 0; i < 32; i++)
            {
            cache.put(i, i);
            }
        assertEquals(32, cache.getCacheStatistics().getTotalPuts());
        cache.setLowUnits(4);
        cache.setHighUnits(8);
        assertTrue(cache.getUnits() <= 8);
        assertEquals(cache.size(), cache.getUnits());
        assertTrue(cache.getCacheStatistics().getCachePrunes() > 0);
        assertThrows(IllegalStateException.class, () -> cache.setUnitFactor(2));
        cache.clear();
        cache.setUnitFactor(2);
        assertEquals(2, cache.getUnitFactor());
        cache.setHighUnits(Integer.MAX_VALUE);
        cache.setUnitCalculator(new ConfigurableCacheMap.UnitCalculator()
            {
            public int calculateUnits(Object key, Object value)
                {
                return 6;
                }
            public String getName()
                {
                return "six-units";
                }
            });
        cache.put("key", "value");
        assertEquals(3, cache.getUnits());
        assertEquals(1, cache.getCacheStatistics().getTotalPuts());
        }

    @Test
    public void shouldAccountReentrantListenerReads()
        {
        LocalCache cache = new LocalCache();
        List<String> events = new ArrayList<>();
        cache.put("key", "old");
        cache.resetHitStatistics();
        cache.addMapListener(new MultiplexingMapListener()
            {
            protected void onMapEvent(MapEvent event)
                {
                events.add(event.getOldValue() + ":" + event.getNewValue());
                assertEquals(event.getNewValue(), cache.get(event.getKey()));
                }
            });
        assertEquals("old", cache.put("key", "new"));
        assertEquals(List.of("old:new"), events);
        assertEquals(1, cache.getCacheHits());
        assertEquals(1, cache.getCacheStatistics().getTotalPuts());
        }

    @Test
    public void shouldKeepViewMutationAndNullValueAccounting()
        {
        LocalCache cache = new LocalCache();
        List<MapEvent> events = new ArrayList<>();
        cache.addMapListener(new MultiplexingMapListener()
            {
            protected void onMapEvent(MapEvent event)
                {
                events.add(event);
                }
            });
        cache.put(null, null);
        cache.resetHitStatistics();
        events.clear();
        assertNull(cache.get(null));
        assertEquals(1, cache.getCacheHits());
        Map.Entry entry = (Map.Entry) cache.entrySet().iterator().next();
        entry.setValue("value");
        assertTrue(cache.keySet().remove(null));
        assertEquals(2, events.size());
        assertTrue(events.get(0).isUpdate());
        assertTrue(events.get(1).isDelete());
        assertEquals(0, cache.getCacheStatistics().getTotalPuts());
        }

    private static class ClockCache extends LocalCache
        {
        public long getCurrentTimeMillis()
            {
            return now;
            }
        long now = 10_000;
        }
    }
