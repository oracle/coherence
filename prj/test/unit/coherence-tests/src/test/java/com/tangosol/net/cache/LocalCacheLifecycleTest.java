/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.cache;

import com.tangosol.coherence.component.net.management.model.localModel.CacheModel;
import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.MapEventFilter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;

/**
 * Observable cache contracts across clock modes and runtime transitions.
 * These tests intentionally use only APIs also present in the unchanged
 * baseline, allowing the same fixture to qualify isolated feature artifacts.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@RunWith(Parameterized.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public class LocalCacheLifecycleTest
    {
    @Parameterized.Parameters(name = "optimized={0}")
    public static Iterable<Object[]> parameters()
        {
        return Arrays.asList(new Object[][] {{false}, {true}});
        }

    public LocalCacheLifecycleTest(boolean optimized)
        {
        this.optimized = optimized;
        }

    @Test
    public void shouldPreserveExpiryAcrossRuntimeTransitions()
        {
        ClockCache cache = cache();
        Events events = events(cache);
        cache.put("stable", "s");
        cache.put("explicit", "e", 1_024);
        cache.setExpiryDelay(2_048);
        cache.put("default", "d");
        cache.put("never", "n", -1L);
        cache.setOptimizeGetTime(!optimized);
        cache.now += 1_280;
        assertNull(cache.get("explicit"));
        assertEquals("d", cache.get("default"));
        cache.setExpiryDelay(0);
        cache.put("default", "replacement");
        cache.getCacheEntry("stable").setExpiryMillis(cache.now + 512);
        cache.setOptimizeGetTime(optimized);
        cache.now += 2_560;
        cache.evict();
        assertNull(cache.get("stable"));
        assertEquals("replacement", cache.get("default"));
        assertEquals("n", cache.get("never"));
        assertEquals(0, cache.getNextExpiryTime());
        assertEquals(2, events.deletes().size());
        assertTrue(events.deletes().stream().allMatch(e -> e.isSynthetic() && e.isExpired()));
        assertUnits(cache);
        }

    @Test
    public void shouldCancelOldSchedulesOnReplacementRemovalAndClear()
        {
        ClockCache cache = cache();
        cache.put("replace", "old", 1_024);
        cache.put("replace", "new", -1L);
        cache.put("remove", "old", 1_024);
        cache.remove("remove");
        cache.put("remove", "new");
        cache.now += 2_048;
        cache.evict();
        assertEquals(Map.of("replace", "new", "remove", "new"), cache);
        CacheStatistics stats = cache.getCacheStatistics();
        cache.put("clear", "old", 1_024);
        cache.clear();
        assertSame(stats, cache.getCacheStatistics());
        assertEquals(0, stats.getTotalGets());
        assertEquals(0, stats.getTotalPuts());
        assertEquals(0, cache.getNextExpiryTime());
        cache.put("clear", "new", 512);
        cache.now += 1_024;
        assertNull(cache.get("clear"));
        assertEquals(0, cache.getUnits());
        assertEquals(1, stats.getTotalPuts());
        assertEquals(1, stats.getCacheMisses());
        }

    @Test
    public void shouldHonorSelectiveAndGlobalEvictionApproval()
        {
        ClockCache cache = cache();
        Events events = events(cache);
        cache.put("protected", "p", 512);
        cache.put("ordinary", "o", 512);
        cache.setEvictionApprover(entry -> entry.getKey().equals("ordinary"));
        cache.now += 1_024;
        cache.evict();
        assertEquals("p", cache.get("protected"));
        assertNull(cache.get("ordinary"));
        cache.setEvictionApprover(ConfigurableCacheMap.EvictionApprover.DISAPPROVER);
        cache.setHighUnits(1);
        cache.put("second", "v");
        assertEquals(2, cache.size());
        cache.setEvictionApprover(null);
        assertNull(cache.get("protected"));
        assertEquals("v", cache.get("second"));
        assertEquals(2, events.deletes().size());
        assertTrue(events.deletes().stream().allMatch(CacheEvent::isExpired));
        assertUnits(cache);
        }

    @Test
    public void shouldPreserveBuiltInPoliciesAndIncrementalPruning()
        {
        for (int policy : new int[] {LocalCache.EVICTION_POLICY_HYBRID,
                LocalCache.EVICTION_POLICY_LRU, LocalCache.EVICTION_POLICY_LFU})
            {
            for (boolean incremental : new boolean[] {false, true})
                {
                ClockCache cache = cache();
                cache.setEvictionType(policy);
                cache.setIncrementalEviction(incremental);
                cache.setHighUnits(256);
                cache.setLowUnits(64);
                Events events = events(cache);
                boolean pending = false;
                for (int i = 0; i < 1_024; i++)
                    {
                    cache.now += 256;
                    cache.put(i, i);
                    if (i % 4 == 0)
                        {
                        // LFU may evict the newly inserted entry
                        Object key = cache.keySet().iterator().next();
                        assertEquals(key, cache.get(key));
                        }
                    pending |= cache.hasPendingEvictions();
                    assertTrue("policy=" + policy + ", incremental=" + incremental,
                            cache.getUnits() <= cache.getHighUnits());
                    }
                assertEquals(1_024, cache.getCacheStatistics().getTotalPuts());
                assertTrue(cache.getCacheStatistics().getCachePrunes() > 0);
                assertEquals(incremental, pending);
                assertEquals(1_024 - cache.size(), events.deletes().size());
                assertTrue(events.deletes().stream().allMatch(e -> e.isSynthetic() && !e.isExpired()));
                cache.setIncrementalEviction(!incremental);
                cache.setEvictionType(LocalCache.EVICTION_POLICY_LRU);
                cache.setHighUnits(32);
                assertTrue(cache.getUnits() <= 32);
                assertUnits(cache);
                }
            }
        }

    @Test
    public void shouldHonorLruAndLfuVictimOrdering()
        {
        for (int policy : new int[] {LocalCache.EVICTION_POLICY_LRU, LocalCache.EVICTION_POLICY_LFU})
            {
            ClockCache cache = cache();
            cache.setEvictionType(policy);
            cache.setIncrementalEviction(false);
            cache.setHighUnits(3);
            cache.setLowUnits(2);
            cache.put("hot", 1);
            cache.now += 512;
            cache.put("cold", 2);
            cache.now += 512;
            cache.put("warm", 3);
            for (int i = 0; i < 5; i++)
                {
                cache.now += 512;
                cache.get("hot");
                cache.get("warm");
                }
            cache.now += 512;
            cache.put("new", 4);
            assertFalse("policy=" + policy, cache.containsKey("cold"));
            if (policy == LocalCache.EVICTION_POLICY_LFU)
                {
                assertTrue(cache.containsKey("hot"));
                assertTrue(cache.containsKey("warm"));
                }
            else
                {
                assertTrue(cache.containsKey("new"));
                assertTrue(cache.containsKey("hot") || cache.containsKey("warm"));
                }
            assertUnits(cache);
            }
        }

    @Test
    public void shouldKeepExternalPolicyCallbacksAndRecoverAfterFailure()
        {
        ClockCache cache = cache();
        Policy policy = new Policy(cache);
        cache.setEvictionPolicy(policy);
        cache.setHighUnits(4);
        cache.setLowUnits(2);
        for (int i = 0; i < 5; i++) cache.put(i, i);
        assertEquals(1, policy.requests);
        assertEquals(2, cache.size());
        assertTrue(policy.events > 0);
        int before = policy.touches;
        Object key = cache.keySet().iterator().next();
        cache.get(key);
        assertEquals(before + 1, policy.touches);
        policy.fail = true;
        cache.put(10, 10);
        cache.put(11, 11);
        assertThrows(IllegalStateException.class, () -> cache.put(12, 12));
        policy.fail = false;
        cache.setHighUnits(4);
        // changing high units recomputes low units from the prune ratio
        assertEquals(3, cache.getLowUnits());
        assertEquals(cache.getLowUnits(), cache.size());
        cache.setEvictionPolicy(null);
        before = policy.events;
        cache.put(13, 13);
        assertEquals(before, policy.events);
        assertEquals(LocalCache.EVICTION_POLICY_HYBRID, cache.getEvictionType());
        assertUnits(cache);
        }

    @Test
    public void shouldRecalculateUnitsAndKeepRuntimeWatermarks()
        {
        ClockCache cache = cache();
        cache.put("a", "one");
        cache.put("b", "three");
        cache.setUnitCalculator(new ConfigurableCacheMap.UnitCalculator()
            {
            public int calculateUnits(Object key, Object value) {return value.toString().length();}
            public String getName() {return "length";}
            });
        assertEquals(8, cache.getUnits());
        cache.getCacheEntry("a").setUnits(10);
        assertEquals(15, cache.getUnits());
        cache.put("a", "x");
        assertEquals(6, cache.getUnits());
        assertThrows(IllegalStateException.class, () -> cache.setUnitFactor(4));
        cache.setUnitCalculator(null);
        assertEquals(2, cache.getUnits());
        cache.clear();
        cache.setUnitFactor(4);
        cache.setHighUnits(8);
        cache.setLowUnitsRatio(0.5);
        assertEquals(4, cache.getLowUnits());
        cache.setHighUnits(10);
        assertEquals(5, cache.getLowUnits());
        for (int i = 0; i < 80; i++) cache.put(i, i);
        assertTrue(cache.getUnits() <= 10);
        assertEquals((cache.size() + 3) / 4, cache.getUnits());
        cache.setHighUnits(0);
        for (int i = 100; i < 180; i++) cache.put(i, i);
        assertTrue(cache.size() >= 80);
        assertEquals(0, cache.getHighUnits());
        }

    @Test
    public void shouldPreserveBinaryMemoryUnitsAcrossReplacementAndExpiry()
        {
        ClockCache cache = cache();
        cache.setUnitFactor(128);
        cache.setUnitCalculator(BinaryMemoryCalculator.INSTANCE);
        Binary key = new Binary(new byte[] {1});
        Binary small = new Binary(new byte[128]);
        Binary large = new Binary(new byte[1_024]);
        cache.put(key, small);
        assertEquals(BinaryMemoryCalculator.INSTANCE.calculateUnits(key, small),
                cache.getCacheEntry(key).getUnits());
        int smallUnits = cache.getUnits();
        cache.put(key, large, 512);
        assertEquals(BinaryMemoryCalculator.INSTANCE.calculateUnits(key, large),
                cache.getCacheEntry(key).getUnits());
        assertTrue(cache.getUnits() > smallUnits);
        assertUnits(cache);
        cache.now += 1_024;
        assertNull(cache.get(key));
        assertEquals(0, cache.getUnits());
        cache.setHighUnits(8);
        cache.setLowUnits(4);
        for (int i = 0; i < 64; i++) cache.put(new Binary(new byte[] {(byte) i}), small);
        assertTrue(cache.getUnits() <= 8);
        assertTrue(cache.getCacheStatistics().getCachePrunes() > 0);
        assertUnits(cache);
        cache.clear();
        assertEquals(0, cache.getUnits());
        }

    @Test
    public void shouldPreserveExplicitLoadAndStoreSuppression()
        {
        ClockCache cache = cache();
        Store store = new Store();
        store.data.putAll(Map.of("one", "1", "two", "2", "three", "3"));
        cache.setCacheLoader(store);
        Events events = events(cache);
        cache.load("one");
        cache.loadAll(List.of("one", "two", "absent"));
        assertEquals(0, store.writes);
        assertEquals(0, cache.getCacheStatistics().getTotalGets());
        assertEquals(1, cache.getCacheStatistics().getTotalPuts());
        assertTrue(events.events.stream().map(e -> (CacheEvent) e).allMatch(CacheEvent::isSynthetic));
        cache.resetHitStatistics();
        assertEquals(Map.of("one", "1", "three", "3"), cache.getAll(List.of("one", "three", "absent")));
        assertEquals(1, cache.getCacheHits());
        assertEquals(2, cache.getCacheMisses());
        assertEquals(1, cache.getCacheStatistics().getTotalPuts());
        assertEquals(0, store.writes);
        cache.putAll(Map.of("one", "new", "four", "4"));
        assertEquals(2, store.writes);
        cache.evict("one");
        cache.evictAll(List.of("two", "three"));
        assertEquals(0, store.erases);
        assertEquals("new", cache.get("one"));
        assertEquals(2, store.writes);
        cache.remove("one");
        assertEquals(1, store.erases);
        cache.clear();
        assertEquals(2, store.erases);
        assertEquals(Set.of("two", "three"), store.data.keySet());
        }

    @Test
    public void shouldPreserveLoaderAndEraseFailureBoundaries()
        {
        ClockCache cache = cache();
        Store store = new Store();
        cache.setCacheLoader(store);
        store.failLoad = true;
        assertThrows(IllegalStateException.class, () -> cache.get("missing"));
        assertEquals(1, cache.getCacheMisses());
        assertThrows(IllegalStateException.class, () -> cache.getAll(List.of("missing")));
        assertEquals(1, cache.getCacheMisses());
        store.failLoad = false;
        store.data.put("missing", "value");
        assertEquals("value", cache.get("missing"));
        assertEquals(0, store.writes);
        store.failErase = true;
        assertThrows(IllegalStateException.class, () -> cache.remove("missing"));
        assertEquals("value", cache.peek("missing"));
        assertThrows(IllegalStateException.class, cache::clear);
        assertEquals(1, cache.size());
        store.failErase = false;
        cache.remove("missing");
        assertTrue(cache.isEmpty());
        cache.put("after", "works");
        assertEquals("works", store.data.get("after"));
        store.failStore = true;
        cache.put("store-failure", "value");
        // store listener failures are logged, not rolled back, in the existing contract
        assertEquals("value", cache.peek("store-failure"));
        assertFalse(store.data.containsKey("store-failure"));
        store.failStore = false;
        cache.put("store-failure", "retry");
        assertEquals("retry", store.data.get("store-failure"));
        }

    @Test
    public void shouldDetachAndReplaceLoadersAtRuntime()
        {
        ClockCache cache = cache();
        Store first = new Store();
        Store second = new Store();
        cache.setCacheLoader(first);
        cache.put("a", "1");
        cache.setCacheLoader(second);
        cache.put("b", "2");
        assertEquals(Map.of("a", "1"), first.data);
        assertEquals(Map.of("b", "2"), second.data);
        cache.setCacheLoader(null);
        cache.put("c", "3");
        cache.remove("b");
        assertEquals(Map.of("b", "2"), second.data);
        assertEquals(3, cache.getCacheStatistics().getTotalPuts());
        }

    @Test
    public void shouldRouteAndRemoveFullLiteKeyAndFilterListeners()
        {
        ClockCache cache = cache();
        Events full = events(cache);
        Events lite = new Events();
        Events keyed = new Events();
        Events filtered = new Events();
        Filter filter = new MapEventFilter(MapEventFilter.E_ALL,
                new EqualsFilter(IdentityExtractor.INSTANCE, "selected"));
        cache.addMapListener(lite, (Filter) null, true);
        cache.addMapListener(keyed, "key", false);
        cache.addMapListener(filtered, filter, false);
        cache.put("key", "selected");
        cache.put("key", "other");
        cache.put("unrelated", "value");
        cache.remove("key");
        assertEquals(4, full.events.size());
        assertEquals(4, lite.events.size());
        assertEquals(3, keyed.events.size());
        assertEquals(2, filtered.events.size());
        assertEquals("selected", full.events.get(1).getOldValue());
        assertEquals("other", full.events.get(1).getNewValue());
        cache.removeMapListener(full);
        cache.removeMapListener(lite, (Filter) null);
        cache.removeMapListener(keyed, "key");
        cache.removeMapListener(filtered, filter);
        cache.put("key", "selected");
        assertEquals(4, full.events.size());
        assertEquals(4, lite.events.size());
        assertEquals(3, keyed.events.size());
        assertEquals(2, filtered.events.size());
        }

    @Test
    public void shouldPreserveReentrantAndFailingListenerBehavior()
        {
        ClockCache cache = cache();
        Events observed = events(cache);
        AtomicInteger failures = new AtomicInteger();
        cache.addMapListener(new MultiplexingMapListener()
            {
            protected void onMapEvent(MapEvent event)
                {
                if (event.getKey().equals("outer") && event.isInsert())
                    {
                    assertEquals("value", cache.get("outer"));
                    cache.put("inner", "nested");
                    failures.incrementAndGet();
                    throw new IllegalStateException("expected-phase4-listener-failure");
                    }
                }
            });
        cache.put("outer", "value");
        cache.put("after", "works");
        assertEquals(1, failures.get());
        assertEquals(3, observed.events.size());
        assertEquals(3, cache.getCacheStatistics().getTotalPuts());
        assertEquals(1, cache.getCacheHits());
        assertEquals(Map.of("outer", "value", "inner", "nested", "after", "works"),
                cache.peekAll(List.of("outer", "inner", "after")));
        assertUnits(cache);
        }

    @Test
    public void shouldPreserveCollectionMutationsAndNullAccounting()
        {
        ClockCache cache = cache();
        Events events = events(cache);
        cache.put(null, null);
        cache.putAll(Map.of("a", "A", "b", "B", "c", "C", "d", "D"));
        cache.resetHitStatistics();
        assertNull(cache.get(null));
        assertEquals(1, cache.getCacheHits());
        cache.getCacheEntry("a").setValue("changed");
        assertTrue(cache.keySet().remove(null));
        assertTrue(cache.values().remove("B"));
        assertTrue(cache.entrySet().remove(Map.entry("c", "C")));
        assertTrue(cache.keySet().removeIf(k -> k.equals("d")));
        assertEquals(Map.of("a", "changed"), cache);
        assertEquals(4, events.deletes().size());
        assertEquals(0, cache.getCacheStatistics().getTotalPuts());
        assertUnits(cache);
        }

    @Test
    public void shouldResetLiveModelAndSerializedSnapshotsWithoutChangingCache() throws Exception
        {
        ClockCache cache = cache();
        cache.put("key", "value");
        cache.get("key");
        cache.get("missing");
        CacheModel model = model(cache);
        assertSame(cache.getCacheStatistics(), model.get_Stats());
        assertEquals(2L, snapshot(model).get("TotalGets"));
        assertEquals(1L, snapshot(model).get("TotalPuts"));
        model.setExpiryDelay(1_024);
        model.setHighUnits(10);
        model.setLowUnits(4);
        model.resetStatistics();
        Map snapshot = snapshot(model);
        for (String attribute : List.of("CacheHits", "CacheMisses", "TotalGets", "TotalPuts",
                "CachePrunes", "CacheHitsMillis", "CacheMissesMillis", "TotalGetsMillis",
                "TotalPutsMillis", "CachePrunesMillis"))
            {
            assertEquals(attribute, 0L, ((Number) snapshot.get(attribute)).longValue());
            }
        assertEquals(1, model.getSize());
        assertEquals(1, model.getUnits());
        assertEquals(1_024, cache.getExpiryDelay());
        assertEquals(10, cache.getHighUnits());
        assertEquals(4, cache.getLowUnits());
        assertEquals("value", cache.get("key"));
        assertEquals(1L, snapshot(model).get("CacheHits"));
        assertEquals(1.0, model.getHitProbability(), 0.0);
        }

    @Test
    public void shouldResetManagementStatisticsDuringConcurrentReads() throws Exception
        {
        ClockCache cache = cache();
        CacheModel model = model(cache);
        int workers = 8;
        for (int i = 0; i < workers; i++) cache.put(i, i);
        CountDownLatch started = new CountDownLatch(workers);
        CountDownLatch quiescent = new CountDownLatch(workers);
        CountDownLatch resume = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(workers);
        List<Future<?>> futures = new ArrayList<>();
        try
            {
            for (int i = 0; i < workers; i++)
                {
                int key = i;
                futures.add(executor.submit(() ->
                    {
                    cache.get(key);
                    started.countDown();
                    for (int n = 0; n < 5_000; n++)
                        {
                        assertEquals(key, cache.get(key));
                        assertNull(cache.get(-key - 1));
                        }
                    quiescent.countDown();
                    assertTrue(resume.await(30, TimeUnit.SECONDS));
                    for (int n = 0; n < 1_000; n++)
                        {
                        assertEquals(key, cache.get(key));
                        assertNull(cache.get(-key - 1));
                        }
                    return null;
                    }));
                }
            assertTrue(started.await(30, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) model.resetStatistics();
            assertTrue(quiescent.await(30, TimeUnit.SECONDS));
            model.resetStatistics();
            assertEquals(0, model.getTotalGets());
            resume.countDown();
            for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS);
            assertEquals(8_000, model.getCacheHits());
            assertEquals(8_000, model.getCacheMisses());
            assertEquals(16_000, model.getTotalGets());
            assertEquals(0, model.getTotalPuts());
            assertEquals(16_000L, snapshot(model).get("TotalGets"));
            assertEquals(workers, model.getSize());
            }
        finally
            {
            resume.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
            }
        }

    private ClockCache cache()
        {
        ClockCache cache = new ClockCache();
        cache.setOptimizeGetTime(optimized);
        return cache;
        }

    private static Events events(LocalCache cache)
        {
        Events events = new Events();
        cache.addMapListener(events);
        return events;
        }

    private static void assertUnits(LocalCache cache)
        {
        int units = 0;
        for (Object entry : cache.entrySet()) units += ((ConfigurableCacheMap.Entry) entry).getUnits();
        assertEquals((units + cache.getUnitFactor() - 1) / cache.getUnitFactor(), cache.getUnits());
        }

    private static CacheModel model(LocalCache cache)
        {
        CacheModel model = new CacheModel();
        model.set_Map(cache);
        return model;
        }

    private static Map snapshot(CacheModel model) throws Exception
        {
        var bytes = new ByteArrayOutputStream();
        model.writeExternal(new DataOutputStream(bytes));
        var copy = new CacheModel();
        copy.readExternal(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        return copy.get_SnapshotMap();
        }

    private static class ClockCache extends LocalCache
        {
        public long getCurrentTimeMillis() {return now;}
        boolean hasPendingEvictions() {return m_iterEvict != null;}
        volatile long now = Base.getSafeTimeMillis() & ~0xFFL;
        }

    private static class Events extends MultiplexingMapListener
        {
        protected void onMapEvent(MapEvent event) {events.add(event);}
        List<CacheEvent> deletes()
            {
            return events.stream().filter(MapEvent::isDelete).map(e -> (CacheEvent) e).toList();
            }
        final List<MapEvent> events = new ArrayList<>();
        }

    private static class Store extends AbstractCacheStore<String, String>
        {
        public String load(String key)
            {
            if (failLoad) throw new IllegalStateException("expected-phase4-load-failure");
            return data.get(key);
            }
        public void store(String key, String value)
            {
            writes++;
            if (failStore) throw new IllegalStateException("expected-phase4-store-failure");
            data.put(key, value);
            }
        public void erase(String key)
            {
            if (failErase) throw new IllegalStateException("expected-phase4-erase-failure");
            erases++;
            data.remove(key);
            }
        final Map<String, String> data = new HashMap<>();
        int writes;
        int erases;
        boolean failLoad;
        boolean failStore;
        boolean failErase;
        }

    private static class Policy extends MultiplexingMapListener implements ConfigurableCacheMap.EvictionPolicy
        {
        Policy(LocalCache cache) {this.cache = cache;}
        public void entryTouched(ConfigurableCacheMap.Entry entry) {touches++;}
        public void requestEviction(int maximum)
            {
            requests++;
            if (fail) throw new IllegalStateException("expected-phase4-policy-failure");
            for (Object key : new ArrayList<>(cache.keySet()))
                {
                if (cache.getUnits() <= maximum) break;
                cache.evict(key);
                }
            }
        public String getName() {return "phase4-external";}
        protected void onMapEvent(MapEvent event) {events++;}
        final LocalCache cache;
        int touches;
        int requests;
        int events;
        boolean fail;
        }

    private final boolean optimized;
    }
