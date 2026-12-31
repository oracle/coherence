/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Deterministic contracts for the no-scheduled-flush clock fast path.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class LocalCacheClockTest
    {
    @Test
    public void shouldSkipClockOnlyWhenNoFlushIsScheduled()
        {
        ClockCache cache = new ClockCache();
        cache.put("key", "value");
        cache.resetHitStatistics();
        cache.clockCalls.set(0);
        assertEquals(Long.MAX_VALUE, cache.nextFlush());
        cache.attempt();
        assertTrue(cache.containsKey("key"));
        assertNull(cache.get("absent"));
        assertEquals(0, cache.clockCalls.get());
        assertEquals("value", cache.get("key"));
        assertEquals(1, cache.clockCalls.get());
        assertEquals(1, cache.getCacheHits());
        assertEquals(1, cache.getCacheMisses());
        }

    @Test
    public void shouldKeepTouchTimeAndClockOverride()
        {
        ClockCache cache = new ClockCache();
        cache.put("key", "value");
        LocalCache.Entry entry = (LocalCache.Entry) cache.getCacheEntry("key");
        long created = entry.getCreatedMillis();
        int touches = entry.getTouchCount();
        cache.now += 1_000;
        cache.clockCalls.set(0);
        assertEquals("value", cache.get("key"));
        assertEquals(cache.now, entry.getLastTouchMillis());
        assertEquals(created, entry.getCreatedMillis());
        assertEquals(touches + 1, entry.getTouchCount());
        assertEquals(1, cache.clockCalls.get());
        }

    @Test
    public void shouldKeepScheduledClockAndEvictionOverrides()
        {
        ClockCache cache = new ClockCache();
        cache.nextFlush(cache.now);
        cache.clockCalls.set(0);
        cache.attempt();
        assertEquals(1, cache.clockCalls.get());
        assertEquals(0, cache.evictions);
        cache.now++;
        cache.attempt();
        assertEquals(1, cache.evictions);
        assertEquals(cache.now + 256, cache.nextFlush());
        // an active schedule continues to consult the overridden clock
        cache.clockCalls.set(0);
        cache.attempt();
        assertEquals(1, cache.clockCalls.get());
        assertEquals(1, cache.evictions);
        }

    @Test
    public void shouldKeepExplicitEvictionBehavior()
        {
        ClockCache cache = new ClockCache();
        cache.clockCalls.set(0);
        cache.evict();
        assertEquals(1, cache.clockCalls.get());
        assertEquals(1, cache.evictions);
        assertEquals(Long.MAX_VALUE, cache.nextFlush());
        }

    @Test
    public void shouldPublishFirstExpiryToAnIdleReader() throws Exception
        {
        var executor = Executors.newFixedThreadPool(2);
        try
            {
            for (int i = 0; i < 20; i++)
                {
                ClockCache cache = new ClockCache();
                CountDownLatch idle = new CountDownLatch(1);
                CountDownLatch published = new CountDownLatch(1);
                var reader = executor.submit(() ->
                    {
                    cache.attempt();
                    idle.countDown();
                    assertTrue(published.await(30, TimeUnit.SECONDS));
                    cache.attempt();
                    assertEquals(0, cache.getUnits());
                    assertNull(cache.get("expiring"));
                    return null;
                    });
                var writer = executor.submit(() ->
                    {
                    try
                        {
                        assertTrue(idle.await(30, TimeUnit.SECONDS));
                        cache.put("expiring", "value", 500);
                        assertEquals(0, cache.nextFlush());
                        cache.now += 1_000;
                        }
                    finally
                        {
                        published.countDown();
                        }
                    return null;
                    });
                reader.get(30, TimeUnit.SECONDS);
                writer.get(30, TimeUnit.SECONDS);
                }
            }
        finally
            {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
            }
        }

    @Test
    public void shouldActivateDefaultAndEntryExpiryAtRuntime()
        {
        ClockCache cache = new ClockCache();
        cache.put("stable", "value");
        ConfigurableCacheMap.Entry entry = cache.getCacheEntry("stable");
        entry.setExpiryMillis(cache.now + 500);
        assertEquals(0, cache.nextFlush());
        cache.now += 1_000;
        cache.attempt();
        assertEquals(0, cache.getUnits());
        cache.setExpiryDelay(500);
        cache.put("default", "value");
        cache.now += 1_000;
        assertNull(cache.get("default"));
        cache.setExpiryDelay(0);
        cache.put("per-entry", "value", 500);
        cache.put("immortal", "value");
        cache.now += 1_000;
        cache.attempt();
        assertNull(cache.get("per-entry"));
        assertEquals("value", cache.get("immortal"));
        }

    @Test
    public void shouldPreserveDisapproverAndResumeEviction()
        {
        ClockCache cache = new ClockCache();
        cache.put("expiring", "value", 500);
        cache.setEvictionApprover(ConfigurableCacheMap.EvictionApprover.DISAPPROVER);
        cache.now += 1_000;
        cache.attempt();
        assertEquals(0, cache.evictions);
        assertEquals(1, cache.getUnits());
        cache.setEvictionApprover(null);
        cache.attempt();
        assertEquals(1, cache.evictions);
        assertEquals(0, cache.getUnits());
        }

    @Test
    public void shouldReleaseEvictionLockAfterOverrideThrows()
        {
        ClockCache cache = new ClockCache();
        cache.nextFlush(0);
        cache.failEviction = true;
        assertThrows(IllegalStateException.class, cache::attempt);
        cache.failEviction = false;
        cache.attempt();
        assertEquals(2, cache.evictions);
        assertEquals(cache.now + 256, cache.nextFlush());
        }

    @Test
    public void shouldAvoidRecursiveFlushDuringExpiryNotification()
        {
        ClockCache cache = new ClockCache();
        cache.put("stable", "value");
        cache.put("expiring", "value", 500);
        AtomicInteger nestedClockCalls = new AtomicInteger(-1);
        Object[] observed = new Object[1];
        cache.addMapListener(new MultiplexingMapListener()
            {
            protected void onMapEvent(MapEvent event)
                {
                if (event.isDelete())
                    {
                    int before = cache.clockCalls.get();
                    cache.attempt();
                    nestedClockCalls.set(cache.clockCalls.get() - before);
                    observed[0] = cache.get("stable");
                    }
                }
            });
        cache.now += 1_000;
        cache.attempt();
        assertEquals(0, nestedClockCalls.get());
        assertEquals("value", observed[0]);
        assertEquals(1, cache.evictions);
        assertEquals(1, cache.getUnits());
        // draining expiry does not introduce a new idle-schedule policy
        assertEquals(cache.now + 256, cache.nextFlush());
        }

    @Test
    public void shouldKeepOptimizedClockOnOriginalPathAcrossModeChanges()
        {
        ClockCache cache = new ClockCache();
        cache.clockCalls.set(0);
        cache.attempt();
        assertEquals(0, cache.clockCalls.get());
        cache.setOptimizeGetTime(true);
        cache.attempt();
        assertEquals(1, cache.clockCalls.get());
        cache.setOptimizeGetTime(false);
        cache.attempt();
        assertEquals(1, cache.clockCalls.get());
        cache.nextFlush(cache.now + 1_000);
        cache.attempt();
        cache.setOptimizeGetTime(true);
        cache.attempt();
        assertEquals(3, cache.clockCalls.get());
        assertEquals(0, cache.evictions);
        }

    @Test
    public void shouldRecheckDeadlineAfterClockOverride()
        {
        for (boolean optimized : new boolean[] {false, true})
            {
            ClockCache cache = new ClockCache();
            cache.setOptimizeGetTime(optimized);
            cache.nextFlush(0);
            cache.clockAction = () -> cache.nextFlush(Long.MAX_VALUE);
            cache.attempt();
            assertEquals(0, cache.evictions);
            assertEquals(Long.MAX_VALUE, cache.nextFlush());
            }
        }

    private static class ClockCache extends LocalCache
        {
        @Override
        public long getCurrentTimeMillis()
            {
            if (clockCalls != null)
                {
                clockCalls.incrementAndGet();
                }
            Runnable action = clockAction;
            if (action != null)
                {
                clockAction = null;
                action.run();
                }
            return now;
            }

        @Override
        public void evict()
            {
            evictions++;
            if (failEviction)
                {
                throw new IllegalStateException("test-eviction-failure");
                }
            super.evict();
            }

        void attempt()
            {
            tryEvict();
            }

        long nextFlush()
            {
            return m_lNextFlush;
            }

        void nextFlush(long next)
            {
            m_lNextFlush = next;
            }

        volatile long now = 10_000;
        final AtomicInteger clockCalls = new AtomicInteger();
        int evictions;
        boolean failEviction;
        Runnable clockAction;
        }
    }
