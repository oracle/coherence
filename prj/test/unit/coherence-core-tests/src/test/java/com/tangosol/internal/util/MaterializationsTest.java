/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.util.Binary;
import com.tangosol.util.ObservableHashMap;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Conditional fill and authoritative heap mutation tests.
 *
 * @author Aleks Seovic  2026.12.24
 * @since 27.01
 */
public class MaterializationsTest
    {
    @Test
    public void shouldRejectStalePublicationAndLateCancellation() throws Exception
        {
        for (int step = 0; step < 3; step++)
            {
            Materializations state = new Materializations();
            ObservableHashMap<Binary,Binary> map = new ObservableHashMap<>();
            map.put(KEY, ONE);
            assertTrue(map.observeMaterializations(state));
            CountDownLatch paused = new CountDownLatch(1);
            CountDownLatch resume = new CountDownLatch(1);
            int phase = step;
            FutureTask<Boolean> task = new FutureTask<>(() ->
                {
                var slot = state.acquire(KEY);
                try
                    {
                    pause(phase == 0, paused, resume);
                    Binary bytes;
                    synchronized (map)
                        {
                        bytes = map.get(KEY);
                        }
                    pause(phase == 1, paused, resume);
                    Long value = bytes.equals(ONE) ? 1L : 2L;
                    pause(phase == 2, paused, resume);
                    return state.publish(KEY, slot, value);
                    }
                finally
                    {
                    state.cancel(KEY, slot);
                    }
                });
            Thread.ofPlatform().daemon().start(task);
            try
                {
                assertTrue(paused.await(10, TimeUnit.SECONDS));
                assertNull(state.acquire(KEY));
                map.remove(KEY);
                map.put(KEY, TWO);
                assertTrue(state.publish(KEY, state.acquire(KEY), 2L));
                }
            finally
                {
                resume.countDown();
                }
            assertFalse(task.get(10, TimeUnit.SECONDS));
            assertEquals(2L, state.acquire(KEY).value);
            }
        }

    private static void pause(boolean wait, CountDownLatch paused, CountDownLatch resume)
            throws InterruptedException
        {
        if (wait)
            {
            paused.countDown();
            assertTrue(resume.await(10, TimeUnit.SECONDS));
            }
        }

    @Test
    public void shouldFenceAllHeapViewsAndRetireOnClear()
        {
        ObservableHashMap<Binary,Binary> map = new ObservableHashMap<>();
        Materializations state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        map.put(KEY, ONE);
        assertTrue(state.publish(KEY, state.acquire(KEY), 1L));
        map.entrySet().iterator().next().setValue(TWO);
        assertTrue(state.publish(KEY, state.acquire(KEY), 2L));
        map.putAll(Map.of(KEY, ONE));
        assertTrue(state.publish(KEY, state.acquire(KEY), 1L));
        map.keySet().remove(KEY);
        var reserved = state.acquire(KEY);
        map.clear();
        assertTrue(state.retired());
        assertFalse(state.publish(KEY, reserved, 1L));
        assertNull(state.acquire(KEY));
        Materializations next = new Materializations();
        assertTrue(map.observeMaterializations(next));
        map.put(KEY, ONE);
        var fill = next.acquire(KEY);
        map.truncate();
        assertFalse(next.current(KEY, fill));
        }

    @Test
    public void shouldDetachTableEvenWhenAnObserverRemainsBound() throws Exception
        {
        var map = new ObservableHashMap<Binary, Binary>();
        var state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        assertTrue(state.publish(KEY, state.acquire(KEY), 1L));
        var ready = state.acquire(KEY);
        var pending = state.acquire(TWO);
        state.retire();
        state.retire();
        state.cancel(TWO, pending);
        map.put(KEY, TWO); // the retired observer is still installed
        assertFalse(state.current(KEY, ready));
        assertFalse(state.publish(TWO, pending, 2L));
        assertNull(state.acquire(KEY));
        var field = Materializations.class.getDeclaredField("m_slots");
        field.setAccessible(true);
        assertNull(field.get(state));
        assertTrue(map.observeMaterializations(new Materializations()));
        }

    @Test
    public void shouldRejectDelayedBulkFillsBeforeAndAfterReservation()
        {
        Materializations state = new Materializations();
        long before = state.stamp();
        state.invalidate(KEY);
        assertNull(state.reserveUnchanged(KEY, before));
        long now = state.stamp();
        var slot = state.reserveUnchanged(KEY, now);
        assertNotNull(slot);
        assertNull(state.ready(KEY));
        state.invalidate(KEY);
        assertFalse(state.publish(KEY, slot, 1L));
        assertTrue(state.publish(KEY, state.acquire(KEY), 2L));
        assertNull(state.reserveUnchanged(KEY, now));
        assertEquals(2L, state.ready(KEY).value);
        state.retire();
        assertNull(state.reserveUnchanged(KEY, state.stamp()));
        }

    @Test
    public void shouldRecoverCapacityAndRejectValueBuffers()
        {
        Materializations state = new Materializations();
        for (int i = 0; i < 2048; ++i)
            {
            var fill = state.acquire(KEY);
            assertNotNull(fill);
            assertFalse(state.publish(KEY, fill, ONE));
            state.cancel(KEY, fill);
            }
        var first = state.acquire(KEY);
        state.cancel(KEY, first);
        var next = state.acquire(KEY);
        state.cancel(KEY, first);
        assertTrue(state.current(KEY, next));
        assertFalse(state.publish(KEY, first, 1L));
        assertTrue(state.publish(KEY, next, 2L));
        }

    @Test
    public void shouldShareOneBudgetAndKeepRepeatedHitsAcrossScans()
        {
        var budget = new Materializations.Budget(8, Materializations.FIXED);
        var hot = new Materializations(budget, null);
        var scan = new Materializations(budget, null);
        for (int i = 0; i < 6; ++i)
            {
            Binary key = key(i);
            assertTrue(hot.publish(key, hot.acquire(key), i));
            assertEquals(i, hot.ready(key).value);
            }
        for (int i = 0; i < 10000; ++i)
            {
            Binary key = key(i);
            var slot = scan.acquireForScan(key);
            if (i < 2)
                {
                assertTrue(scan.publish(key, slot, i, 0, true));
                }
            else
                {
                assertNull(slot);
                }
            }
        assertEquals(6, hot.size());
        assertEquals(2, scan.size());
        assertEquals(0, budget.evictions());

        // demand replacements should spare keys that remain in active use
        for (int i = 2; i < 10000; ++i)
            {
            Binary key = key(i);
            assertTrue(scan.publish(key, scan.acquire(key), i));
            assertEquals(8, budget.units());
            if (i % 4 == 2)
                {
                for (int k = 0; k < 6; ++k)
                    {
                    assertEquals(k, hot.ready(key(k)).value);
                    }
                }
            }
        assertEquals(6, hot.size());
        assertEquals(2, scan.size());
        assertEquals(9998, budget.evictions());
        budget.resize(3);
        assertEquals(3, budget.units());
        assertEquals(3, budget.size());
        scan.retire();
        hot.retire();
        assertEquals(0, budget.size());
        assertEquals(0, budget.units());
        }

    @Test
    public void shouldAgeIdleProtectedEntriesWithoutColdPromotions()
        {
        for (boolean scans : new boolean[] {false, true})
            {
            var budget = new Materializations.Budget(16, Materializations.FIXED);
            var old = new Materializations(budget, null);
            var demand = new Materializations(budget, null);
            for (int i = 0; i < 16; ++i)
                {
                assertTrue(old.publish(key(i), old.acquire(key(i)), i));
                assertEquals(i, old.ready(key(i)).value);
                }

            // two disjoint half-budget working sets, each larger than the cold share
            for (int base : new int[] {0, 8})
                {
                for (int round = 0; round < 4; ++round)
                    {
                    long before = budget.evictions();
                    for (int i = base; i < base + 8; ++i)
                        {
                        var slot = demand.acquire(key(i));
                        if (slot.value == null)
                            {
                            assertTrue(demand.publish(key(i), slot, i));
                            }
                        else
                            {
                            assertEquals(i, slot.value);
                            }
                        }
                    if (scans)
                        {
                        long evictions = budget.evictions();
                        for (int i = 0; i < 16; ++i)
                            {
                            old.acquireForScan(key(i));
                            demand.acquireForScan(key(i));
                            }
                        assertEquals(evictions, budget.evictions());
                        }
                    if (round >= 2)
                        {
                        assertEquals(before, budget.evictions());
                        }
                    assertEquals(16, budget.units());
                    }
                }
            }
        }

    @Test
    public void shouldAgeWeightedEntriesWithoutErasingDemandReferences()
        {
        var budget = new Materializations.Budget(8, (k, n, v) -> (Long) v);
        var state = new Materializations(budget, null);
        for (int i = 0; i < 4; ++i)
            {
            assertTrue(state.publish(key(i), state.acquire(key(i)), 2L));
            assertEquals(2L, state.ready(key(i)).value);
            }
        assertTrue(state.publish(key(4), state.acquire(key(4)), 2L));
        assertNull(state.peek(key(0)));
        var active = state.ready(key(1));

        // a scan must not renew an idle protected entry or erase a demand hit
        for (int i = 5; i < 9; ++i)
            {
            state.acquireForScan(key(1));
            state.acquireForScan(key(2));
            assertTrue(state.publish(key(i), state.acquire(key(i)), 2L));
            assertEquals(8, budget.units());
            assertEquals(4, budget.size());
            }
        assertSame(active, state.peek(key(1)));
        assertNull(state.peek(key(2)));
        assertEquals(5, budget.evictions());
        state.retire();
        assertEquals(0, budget.units());
        }

    @Test
    public void shouldHitWithoutTakingTheBudgetMonitor() throws Exception
        {
        var budget = new Materializations.Budget(2, Materializations.FIXED);
        var state = new Materializations(budget, null);
        assertTrue(state.publish(KEY, state.acquire(KEY), 1));
        assertTrue(state.publish(ONE, state.acquire(ONE), 2));

        var hits = new FutureTask<Void>(() ->
            {
            assertEquals(1, state.acquire(KEY).value);
            assertEquals(2, state.ready(ONE).value);
            return null;
            });
        synchronized (budget)
            {
            Thread.ofPlatform().daemon().start(hits);
            hits.get(10, TimeUnit.SECONDS);
            }
        }

    @Test
    public void shouldBypassFullScansAndResumeAfterReleasingSpace() throws Exception
        {
        var budget = new Materializations.Budget(1, Materializations.FIXED);
        var state = new Materializations(budget, null);
        var first = state.acquireForScan(KEY);
        assertTrue(state.publish(KEY, first, 1, 0, true));
        var hits = new FutureTask<Void>(() ->
            {
            assertEquals(1, state.acquireForScan(KEY).value);
            assertNull(state.acquireForScan(ONE));
            return null;
            });
        synchronized (budget)
            {
            Thread.ofPlatform().daemon().start(hits);
            hits.get(10, TimeUnit.SECONDS);
            }
        assertTrue(state.publish(ONE, state.acquire(ONE), 2));
        assertEquals(1, budget.evictions());
        assertNull(state.ready(KEY));
        budget.resize(2);
        assertTrue(state.publish(KEY, state.acquireForScan(KEY), 3, 0, true));
        assertNull(state.acquireForScan(TWO));
        state.invalidate(KEY);
        assertTrue(state.publish(TWO, state.acquireForScan(TWO), 4, 0, true));
        state.retire();
        var replacement = new Materializations(budget, null);
        assertTrue(replacement.publish(KEY, replacement.acquireForScan(KEY), 5, 0, true));
        assertEquals(1, budget.units());
        }

    @Test
    public void shouldRecheckScanCapacityAtPublication()
        {
        var budget = new Materializations.Budget(3, (k, n, v) -> (Long) v);
        var scan = new Materializations(budget, null);
        var demand = new Materializations(budget, null);
        var pending = scan.acquireForScan(KEY);
        assertTrue(demand.publish(ONE, demand.acquire(ONE), 2L));
        assertFalse(scan.publish(KEY, pending, 2L, 0, true));
        budget.resize(2);
        assertFalse(scan.publish(KEY, pending, 1L, 0, true));
        scan.cancel(KEY, pending);
        assertNull(scan.acquireForScan(KEY));
        assertEquals(0, budget.evictions());
        assertEquals(2L, demand.ready(ONE).value);
        budget.resize(3);
        assertTrue(scan.publish(KEY, scan.acquireForScan(KEY), 1L, 0, true));
        assertEquals(3, budget.units());
        }

    @Test
    public void shouldShareTheLastScanSlotAcrossPartitions() throws Exception
        {
        var budget = new Materializations.Budget(2, Materializations.FIXED);
        var demand = new Materializations(budget, null);
        assertTrue(demand.publish(KEY, demand.acquire(KEY), 1));
        var start = new CountDownLatch(1);
        var fills = new java.util.ArrayList<FutureTask<Boolean>>();
        for (int i = 0; i < 4; ++i)
            {
            var partition = new Materializations(budget, null);
            Binary key = key(i);
            var pending = partition.acquireForScan(key);
            assertNotNull(pending);
            var fill = new FutureTask<>(() ->
                {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                try
                    {
                    return partition.publish(key, pending, 2, 0, true);
                    }
                finally
                    {
                    partition.cancel(key, pending);
                    }
                });
            fills.add(fill);
            Thread.ofPlatform().daemon().start(fill);
            }
        start.countDown();
        int accepted = 0;
        for (var fill : fills)
            {
            if (fill.get(10, TimeUnit.SECONDS))
                {
                ++accepted;
                }
            }
        assertEquals(1, accepted);
        assertEquals(3, budget.rejections());
        assertEquals(0, budget.evictions());
        assertEquals(2, budget.units());
        assertEquals(1, demand.ready(KEY).value);
        }

    @Test
    public void shouldGiveOnlyDemandHitsASecondChance()
        {
        for (boolean full : new boolean[] {false, true})
            {
            for (boolean demand : new boolean[] {false, true})
                {
                var budget = new Materializations.Budget(2, Materializations.FIXED);
                var state = new Materializations(budget, null);
                assertTrue(state.publish(KEY, state.acquire(KEY), 1));
                if (full)
                    {
                    assertTrue(state.publish(ONE, state.acquire(ONE), 2));
                    }
                if (demand)
                    {
                    assertEquals(1, state.ready(KEY).value);
                    }
                assertEquals(1, state.acquireForScan(KEY).value);
                assertEquals(1, state.peek(KEY).value);
                assertNull(state.reserveUnchanged(KEY, state.stamp(), true));
                if (!full)
                    {
                    assertTrue(state.publish(ONE, state.acquire(ONE), 2));
                    }
                assertTrue(state.publish(TWO, state.acquire(TWO), 3));
                assertEquals(1, budget.evictions());
                assertNull(state.peek(demand ? ONE : KEY));
                assertNotNull(state.peek(demand ? KEY : ONE));
                }
            }
        }

    @Test
    public void shouldAdvanceBothHandsAndIgnoreWarmupHits()
        {
        var budget = new Materializations.Budget(4, Materializations.FIXED);
        var state = new Materializations(budget, null);
        for (int i = 0; i < 4; ++i)
            {
            assertTrue(state.publish(key(i), state.acquire(key(i)), i));
            assertEquals(i, state.acquire(key(i)).value);
            }

        // All four have a second chance, but at most three stay protected.
        assertTrue(state.publish(key(4), state.acquire(key(4)), 4));
        assertNull(state.ready(key(0)));
        assertEquals(1, state.ready(key(1)).value);
        assertEquals(4, state.acquire(key(4)).value);

        // Promoting 4 must skip referenced 1 and demote 2 instead.
        assertTrue(state.publish(key(5), state.acquire(key(5)), 5));
        assertNull(state.ready(key(2)));
        assertEquals(5, state.reserveForWarmup(key(5)).value);
        assertTrue(state.publish(key(6), state.acquire(key(6)), 6));
        assertNull(state.ready(key(5)));
        for (int i : new int[] {1, 3, 4, 6})
            {
            assertEquals(i, state.ready(key(i)).value);
            }
        assertEquals(3, budget.evictions());
        assertEquals(4, budget.units());
        }

    @Test
    public void shouldBoundSecondChancesForWeightedResidents()
        {
        var budget = new Materializations.Budget(10, (k, n, v) -> (Long) v);
        var state = new Materializations(budget, null);
        assertTrue(state.publish(KEY, state.acquire(KEY), 9L));
        assertTrue(state.publish(ONE, state.acquire(ONE), 1L));
        assertEquals(9L, state.ready(KEY).value);
        assertTrue(state.publish(TWO, state.acquire(TWO), 1L));
        assertNull(state.ready(ONE));
        assertEquals(9L, state.ready(KEY).value);
        assertEquals(1L, state.ready(TWO).value);
        budget.resize(1);
        assertNull(state.ready(KEY));
        assertEquals(1L, state.ready(TWO).value);
        assertEquals(1, budget.units());
        assertEquals(2, budget.evictions());
        state.retire();
        assertEquals(0, budget.units());
        }

    @Test
    public void shouldRejectOversizeAndBrokenWeightsWithoutDisplacingResidents()
        {
        assertThrows(IllegalArgumentException.class, () -> new Materializations.Budget(0, Materializations.FIXED));
        var budget = new Materializations.Budget(70, Materializations.BINARY);
        var state = new Materializations(budget, null);
        assertTrue(state.publish(KEY, state.acquire(KEY), 1, 5, false));
        assertEquals(70, budget.units());
        var pending = state.acquire(ONE);
        assertFalse(state.publish(ONE, pending, 2, Integer.MAX_VALUE, false));
        state.cancel(ONE, pending);
        assertEquals(1, state.ready(KEY).value);
        assertThrows(IllegalArgumentException.class, () -> budget.resize(-1));
        assertEquals(70, budget.units());
        for (var weigh : java.util.List.<Materializations.Weigher>of(
                (k, n, v) -> 0, (k, n, v) -> -1, (k, n, v) -> { throw new IllegalStateException(); }))
            {
            var invalid = new Materializations.Budget(1, weigh);
            var map = new Materializations(invalid, null);
            assertFalse(map.publish(KEY, map.acquire(KEY), 1));
            assertEquals(0, invalid.units());
            assertEquals(1, invalid.rejections());
            }
        }

    @Test
    public void shouldNotWrapOrLetSpeculationDisplaceDemand()
        {
        var budget = new Materializations.Budget(Long.MAX_VALUE, (k, n, v) -> (Long) v);
        var state = new Materializations(budget, null);
        assertTrue(state.publish(KEY, state.acquire(KEY), Long.MAX_VALUE));
        var pending = state.acquire(ONE);
        assertFalse(state.publish(ONE, pending, 2L, 0, true));
        assertEquals(Long.MAX_VALUE, budget.units());
        assertTrue(state.publish(ONE, pending, 2L));
        assertEquals(2, budget.units());
        assertNull(state.ready(KEY));
        state.invalidate(ONE);
        assertEquals(0, budget.units());
        }

    @Test
    public void shouldCancelAStalledCalculatorWithoutEvictingReplacement() throws Exception
        {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        var budget = new Materializations.Budget(1, (key, n, value) ->
            {
            if (value.equals(1))
                {
                entered.countDown();
                try
                    {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                    }
                catch (InterruptedException e)
                    {
                    throw new AssertionError(e);
                    }
                }
            return 1;
            });
        var state = new Materializations(budget, null);
        var late = new FutureTask<>(() -> state.publish(KEY, state.acquire(KEY), 1));
        Thread.ofPlatform().daemon().start(late);
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        state.invalidate(KEY);
        assertTrue(state.publish(KEY, state.acquire(KEY), 2));
        resume.countDown();
        assertFalse(late.get(10, TimeUnit.SECONDS));
        assertEquals(2, state.ready(KEY).value);
        assertEquals(0, budget.evictions());
        }

    @Test
    public void shouldBoundConcurrentResizingAndRetirement() throws Exception
        {
        var budget = new Materializations.Budget(128, Materializations.FIXED);
        var states = java.util.stream.IntStream.range(0, 4)
                .mapToObj(i -> new Materializations(budget, null)).toList();
        var tasks = new java.util.ArrayList<FutureTask<Void>>();
        for (var state : states)
            {
            var task = new FutureTask<Void>(() ->
                {
                for (int i = 0; i < 12000; i++)
                    {
                    Binary key = key(i % 257);
                    var slot = state.acquire(key);
                    if (slot != null && slot.value == null)
                        {
                        state.publish(key, slot, i);
                        state.cancel(key, slot);
                        }
                    if (i % 5 == 0)
                        {
                        state.invalidate(key);
                        }
                    }
                return null;
                });
            tasks.add(task);
            Thread.ofPlatform().daemon().start(task);
            }
        for (int i = 0; i < 1000; i++)
            {
            int limit = 1 + i % 127;
            budget.resize(limit);
            assertTrue(budget.units() <= limit);
            }
        states.get(0).retire();
        for (var task : tasks)
            {
            task.get(30, TimeUnit.SECONDS);
            }
        assertEquals(states.stream().mapToInt(Materializations::size).sum(), budget.units());
        states.forEach(Materializations::retire);
        assertEquals(0, budget.units());
        }

    @Test
    public void shouldNotLoseAnEagerFillToAnAbandonedReader()
        {
        var refresh = new Materializations.Refresh();
        assertTrue(refresh.beginScan());
        var state = new Materializations(null, refresh);
        var pending = state.acquire(KEY);
        var warm = state.reserveForWarmup(KEY);
        assertNotNull(warm);
        assertNotSame(pending, warm);
        assertFalse(state.publish(KEY, pending, 1));
        state.cancel(KEY, pending);
        assertTrue(state.publish(KEY, warm, 2));
        assertEquals(1, state.size());
        assertEquals(2, state.ready(KEY).value);
        assertTrue(refresh.idle());
        state.retire(false);
        assertTrue(refresh.idle());
        }

    @Test
    public void shouldReconcileOnlyRetiredLifetimesAndPreserveOverflow()
        {
        var refresh = new Materializations.Refresh();
        assertTrue(refresh.beginScan());
        var retained = new Materializations(null, refresh);
        var lost = new Materializations(null, refresh);
        retained.markScanned();
        lost.markScanned();
        lost.retire();
        assertTrue(refresh.beginReconcile());
        assertFalse(refresh.beginScan());
        assertTrue(retained.scanned());
        assertFalse(new Materializations(null, refresh).scanned());
        assertTrue(refresh.idle());

        refresh.rescan();
        refresh.reconcile();
        assertTrue(refresh.beginReconcile());
        assertTrue(refresh.beginScan());
        refresh.close();
        retained.retire();
        assertTrue(refresh.idle());
        }

    @Test
    public void shouldCoalesceRefreshAndRescanOnOverflow()
        {
        var refresh = new Materializations.Refresh();
        assertTrue(refresh.beginScan());
        for (int i = 0; i < 4096; ++i)
            {
            refresh.changed(key(i));
            refresh.changed(key(i));
            }
        assertTrue(refresh.beginScan());
        int count = 0;
        while (refresh.poll() != null)
            {
            ++count;
            }
        assertEquals(1024, count);
        refresh.changed(KEY);
        refresh.close();
        refresh.changed(ONE);
        assertTrue(refresh.idle());
        }

    private static Binary key(int i)
        {
        return new Binary(new byte[] {(byte) (i >>> 8), (byte) i});
        }

    private static final Binary KEY = new Binary(new byte[] {0});
    private static final Binary ONE = new Binary(new byte[] {1});
    private static final Binary TWO = new Binary(new byte[] {2});
    }
