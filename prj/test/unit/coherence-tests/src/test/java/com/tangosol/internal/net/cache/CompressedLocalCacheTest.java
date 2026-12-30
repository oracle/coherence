/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.internal.net.cache.CompressedLocalCache.Snapshot;
import com.tangosol.internal.net.cache.CompressedLocalCache.StoredEvent;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.net.cache.BinaryMemoryCalculator;
import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.net.cache.LocalCache;

import com.tangosol.util.Binary;
import com.tangosol.util.listener.SimpleMapListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import static com.tangosol.internal.net.cache.ValueCompression.DISABLED;
import static com.tangosol.internal.net.cache.ValueCompression.ENABLED;

import static org.junit.Assert.*;

/**
 * Verify logical map behavior and physical reuse on a real LocalCache leaf.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressedLocalCacheTest
    {
    @Test
    public void shouldShareReturnedOldValueWithDeferredEvent()
        {
        var cache = new CompressedLocalCache(ENABLED);
        cache.put(KEY, VALUE);
        var events = new ArrayList<StoredEvent>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>()
                .addEventHandler(event -> events.add((StoredEvent) event)));
        Binary old = (Binary) cache.put(KEY, SMALL);
        assertEquals(VALUE, old);
        assertSame(old, events.get(0).getOldValue());
        assertEquals(SMALL, events.get(0).getNewValue());
        }

    @Test
    public void shouldKeepReentrantPutProjectionsSeparate()
        {
        var cache = new CompressedLocalCache(ENABLED);
        cache.put(KEY, VALUE);
        var events = new ArrayList<StoredEvent>();
        var nested = new ArrayList<Binary>();
        Binary next = new Binary(new byte[8192]);
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addEventHandler(event ->
            {
            events.add((StoredEvent) event);
            if (events.size() == 1) nested.add((Binary) cache.put(KEY, SMALL));
            }));
        Binary old = (Binary) cache.put(KEY, next);
        assertEquals(VALUE, old);
        assertSame(old, events.get(0).getOldValue());
        assertEquals(next, nested.get(0));
        assertSame(nested.get(0), events.get(1).getOldValue());
        assertEquals(next, events.get(0).getNewValue());
        assertEquals(SMALL, cache.get(KEY));
        }

    @Test
    public void shouldPreserveReentrantExpiryOnlyChange()
        {
        var cache = new CompressedLocalCache(ENABLED);
        var events = new ArrayList<StoredEvent>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addEventHandler(event ->
            {
            events.add((StoredEvent) event);
            if (events.size() == 1)
                {
                cache.updateExpiry(KEY, 120_000L);
                }
            }));
        cache.put(KEY, VALUE, 60_000L);
        assertEquals(2, events.size());
        assertTrue(events.get(1).isExpiryUpdate());
        assertEquals(events.get(1).getExpiryMillis(), cache.snapshot(KEY).expiryMillis());
        }

    @Test
    public void shouldBindQueuedVersionBeforeReentrantListenerAndKeepItsDeadline()
        {
        var cache = new CompressedLocalCache(ENABLED);
        var version = new java.util.concurrent.atomic.AtomicReference<StoredValue>();
        var events = new ArrayList<StoredEvent>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addEventHandler(event ->
            {
            StoredEvent stored = (StoredEvent) event;
            events.add(stored);
            assertSame(version.get().binary(), stored.getStoredNewValue().binary());
            if (events.size() == 1)
                {
                cache.putWithStoredVersion(KEY, SMALL, 30_000L, version::set);
                }
            }));
        cache.putWithStoredVersion(KEY, VALUE, 60_000L, version::set);
        assertEquals(2, events.size());
        assertEquals(VALUE, events.get(0).getNewValue());
        assertEquals(SMALL, events.get(1).getNewValue());
        assertFalse(events.get(0).isExpiryUpdate());
        assertFalse(events.get(1).isExpiryUpdate());
        assertTrue(events.get(0).getValueExpiryMillis() > events.get(1).getValueExpiryMillis());
        assertSame(version.get().binary(), cache.snapshot(KEY).value().binary());
        assertEquals(events.get(1).getValueExpiryMillis(), cache.snapshot(KEY).expiryMillis());
        }

    @Test
    public void shouldNotApplyAnotherMapsWriteDeadlineToAnEntryMutation()
        {
        var first = new CompressedLocalCache(ENABLED);
        var second = new CompressedLocalCache(ENABLED);
        var events = new ArrayList<StoredEvent>();
        second.put(KEY, VALUE);
        second.addMapListener(new SimpleMapListener<Binary, Binary>()
                .addEventHandler(event -> events.add((StoredEvent) event)));
        first.addMapListener(new SimpleMapListener<Binary, Binary>()
                .addEventHandler(event -> second.getCacheEntry(KEY).setValue(SMALL)));
        first.put(KEY, SMALL, 60_000L);
        assertEquals(1, events.size());
        assertEquals(-1L, events.get(0).getValueExpiryMillis());
        assertEquals(0L, second.snapshot(KEY).expiryMillis());
        }

    @Test
    public void shouldExposeOnlyLogicalValuesThroughMapAndEntryViews()
        {
        CompressedLocalCache cache = new CompressedLocalCache(ENABLED);
        assertNull(cache.put(KEY, VALUE));
        assertTrue(cache.snapshot(KEY).value().isCompressed());
        assertEquals(VALUE, cache.get(KEY));
        assertEquals(VALUE, cache.getCacheEntry(KEY).getValue());
        assertEquals(Map.of(KEY, VALUE), cache.getAll(Set.of(KEY)));
        assertTrue(cache.containsValue(VALUE));
        assertArrayEquals(new Binary[]{VALUE}, cache.values().toArray(new Binary[0]));

        Map.Entry entry = (Map.Entry) cache.entrySet().iterator().next();
        assertEquals(Map.entry(KEY, VALUE), entry);
        assertEquals(entry, Map.entry(KEY, VALUE));
        assertEquals(Map.of(KEY, VALUE).hashCode(), cache.hashCode());
        assertEquals(VALUE, entry.setValue(SMALL));
        assertSame(SMALL, cache.snapshot(KEY).value().binary());
        assertSame(SMALL, cache.put(KEY, VALUE));
        assertEquals(VALUE, cache.remove(KEY));
        assertNull(cache.snapshot(KEY));
        }

    @Test
    public void shouldCompressLoadedValuesAndKeepUpdatesLogical()
        {
        CompressedLocalCache cache = new CompressedLocalCache(ENABLED);
        cache.setCacheLoader(key -> VALUE);
        assertEquals(VALUE, cache.get(KEY));
        assertTrue(cache.snapshot(KEY).value().isCompressed());
        cache.putAll(Map.of(KEY, SMALL));
        assertSame(SMALL, cache.get(KEY));
        cache.putAll(Map.of(KEY, VALUE));
        assertTrue(cache.snapshot(KEY).value().isCompressed());
        assertEquals(VALUE, cache.get(KEY));
        }

    @Test
    public void shouldKeepRawBinariesAndCompressedEntriesDistinctAcrossCaches()
        {
        CompressedLocalCache first  = new CompressedLocalCache(ENABLED);
        CompressedLocalCache second = new CompressedLocalCache(DISABLED);
        first.putAll(Map.of(KEY, VALUE, SMALL, SMALL));
        second.put(KEY, VALUE);
        assertTrue(first.snapshot(KEY).value().isCompressed());
        assertSame(VALUE, second.snapshot(KEY).value().binary());
        assertSame(SMALL, first.get(SMALL));

        Binary frame = first.snapshot(KEY).value().binary();
        second.put(KEY, frame);
        assertSame(frame, second.get(KEY));
        assertFalse(second.snapshot(KEY).value().isCompressed());
        }

    @Test
    public void shouldReuseStoredBytesThroughExpiryUpdateInstallAndPromotion()
        {
        CompressedLocalCache primary  = new CompressedLocalCache(ENABLED);
        CompressedLocalCache backup   = new CompressedLocalCache(ENABLED);
        CompressedLocalCache promoted = new CompressedLocalCache(DISABLED);
        primary.put(KEY, VALUE);
        StoredValue original = primary.snapshot(KEY).value();
        long expiry = primary.getCurrentTimeMillis() + 60_000;
        primary.getCacheEntry(KEY).setExpiryMillis(expiry);
        Snapshot snapshot = primary.snapshot(KEY);
        assertSame(original, snapshot.value());
        assertEquals(expiry, snapshot.expiryMillis());

        assertTrue(backup.install(KEY, snapshot));
        primary.clear();
        assertSame(original, backup.snapshot(KEY).value());
        assertTrue(promoted.install(KEY, backup.snapshot(KEY)));
        backup.clear();
        StoredValue local = promoted.snapshot(KEY).value();
        assertSame(original.binary(), local.binary());
        assertNotSame(original, local);
        assertEquals(expiry, promoted.getCacheEntry(KEY).getExpiryMillis());
        assertEquals(VALUE, promoted.get(KEY));
        assertSame(local, promoted.snapshot(KEY).value());

        assertTrue(promoted.install(KEY, new Snapshot(StoredValue.raw(SMALL), 0L)));
        assertSame(SMALL, promoted.get(KEY));
        assertEquals(0L, promoted.snapshot(KEY).expiryMillis());
        }

    @Test
    public void shouldRefreshOnlyLiveEntriesAndRetainTheExactDeadlineEvent()
        {
        CompressedLocalCache cache = new CompressedLocalCache(ENABLED);
        List<StoredEvent> events = new ArrayList<>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addUpdateHandler(
                event -> events.add((StoredEvent) event)));
        assertFalse(cache.updateExpiry(KEY, 60_000));
        cache.put(KEY, VALUE);
        StoredValue original = cache.snapshot(KEY).value();
        assertFalse(cache.updateExpiry(KEY, 0L));
        assertTrue(cache.updateExpiry(KEY, 60_000));
        long deadline = cache.snapshot(KEY).expiryMillis();
        assertTrue(deadline > cache.getCurrentTimeMillis());
        assertSame(original, cache.snapshot(KEY).value());
        assertTrue(cache.updateExpiry(KEY, -1L));
        assertEquals(0L, cache.snapshot(KEY).expiryMillis());
        assertSame(original, cache.snapshot(KEY).value());

        cache.putBlind(KEY, SMALL, 0L);
        assertTrue(cache.updateExpiry(KEY, 60_000));
        assertSame(SMALL, cache.snapshot(KEY).value().binary());
        cache.getCacheEntry(KEY).setExpiryMillis(1L);
        assertFalse(cache.updateExpiry(KEY, 60_000));
        assertNull(cache.snapshot(KEY));

        assertEquals(4, events.size());
        StoredEvent first = events.get(0);
        assertTrue(first.isExpiryUpdate());
        assertEquals(deadline, first.getExpiryMillis());
        assertEquals(0L, first.getStorageSizeDelta());
        assertSame(original, first.getStoredOldValue());
        assertSame(original, first.getStoredNewValue());
        assertEquals(VALUE, first.getOldValue());
        assertSame(first.getOldValue(), first.getNewValue());
        assertEquals(0L, events.get(1).getExpiryMillis());
        assertFalse(events.get(2).isExpiryUpdate());
        assertSame(SMALL, events.get(3).getNewValue());
        }

    @Test
    public void shouldNotInstallExpiredOrOversizeSnapshots()
        {
        CompressedLocalCache target = new CompressedLocalCache(new ValueCompression(true, 1, 0, 0, 1024));
        assertFalse(target.install(KEY, new Snapshot(StoredValue.raw(SMALL), 1L)));
        assertNull(target.snapshot(KEY));

        target.put(KEY, SMALL);
        Snapshot snapshot = new Snapshot(ENABLED.store(VALUE), 0);
        assertThrows(IllegalArgumentException.class, () -> target.install(KEY, snapshot));
        assertSame(SMALL, target.get(KEY));
        }

    @Test
    public void shouldReuseOnlyTheMatchingInputDuringReentrantWrites()
        {
        CompressedLocalCache cache = new CompressedLocalCache(ENABLED);
        Binary other = new Binary(new byte[32_000]);
        List<StoredEvent> events = new ArrayList<>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addInsertHandler(event ->
            {
            events.add((StoredEvent) event);
            if (KEY.equals(event.getKey()))
                {
                cache.put(SMALL, other);
                }
            }));

        cache.put(KEY, VALUE);
        assertEquals(2, events.size());
        assertSame(VALUE, events.get(0).getNewValue());
        assertSame(other, events.get(1).getNewValue());
        assertSame(cache.snapshot(KEY).value(), events.get(0).getStoredNewValue());
        assertSame(cache.snapshot(SMALL).value(), events.get(1).getStoredNewValue());

        // a later install of a snapshot has no logical input to borrow
        cache.clear();
        cache.install(SMALL, new Snapshot(events.get(0).getStoredNewValue(), 0L));
        assertEquals(VALUE, events.get(2).getNewValue());
        assertNotSame(VALUE, events.get(2).getNewValue());
        }

    @Test
    public void shouldRetainEventVersionsAcrossLaterMutations()
        {
        CompressedLocalCache cache  = new CompressedLocalCache(ENABLED);
        List<StoredEvent>    events = new ArrayList<>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>().addEventHandler(
                event -> events.add((StoredEvent) event)));

        cache.put(KEY, VALUE);
        StoredValue first = cache.snapshot(KEY).value();
        cache.put(KEY, SMALL);
        cache.put(KEY, VALUE);
        StoredValue last = cache.snapshot(KEY).value();
        cache.evict(KEY);

        assertEquals(4, events.size());
        assertEquals(0, events.stream().mapToLong(StoredEvent::getStorageSizeDelta).sum());
        assertTrue(events.get(0).getStorageSizeDelta() > 0);
        assertTrue(events.get(1).getStorageSizeDelta() < 0);
        assertEquals(-events.get(1).getStorageSizeDelta(), events.get(2).getStorageSizeDelta());
        assertNotSame(first, last);
        assertNull(events.get(0).getOldValue());
        assertSame(first, events.get(0).getStoredNewValue());
        assertSame(first, events.get(1).getStoredOldValue());
        assertEquals(VALUE, events.get(1).getOldValue());
        assertSame(events.get(1).getOldValue(), events.get(1).getOldValue());
        assertSame(SMALL, events.get(1).getNewValue());
        assertSame(SMALL, events.get(2).getOldValue());
        assertEquals(VALUE, events.get(2).getNewValue());
        assertSame(last, events.get(3).getStoredOldValue());
        assertNull(events.get(3).getNewValue());
        assertTrue(events.get(3).isSynthetic());
        assertEquals(VALUE, events.get(0).getNewValue());
        }

    @Test
    public void shouldChargePhysicalUnitsButPassLogicalBytesToCustomCalculators()
        {
        CompressedLocalCache cache = new CompressedLocalCache(ENABLED);
        cache.setUnitCalculator(BinaryMemoryCalculator.INSTANCE);
        cache.put(KEY, VALUE);
        Binary frame = cache.snapshot(KEY).value().binary();
        int units = cache.getUnits();
        assertTrue(units > BinaryMemoryCalculator.INSTANCE.calculateUnits(KEY, frame));
        assertTrue(units < BinaryMemoryCalculator.INSTANCE.calculateUnits(KEY, VALUE));

        cache.setUnitCalculator(new ConfigurableCacheMap.UnitCalculator()
            {
            public int calculateUnits(Object key, Object value)
                {
                assertEquals(KEY, key);
                assertEquals(VALUE, value);
                return 101;
                }

            public String getName()
                {
                return "logical";
                }
            });
        assertEquals(101, cache.getUnits());
        cache.setUnitCalculatorType(LocalCache.UNIT_CALCULATOR_BINARY);
        assertEquals(units, cache.getUnits());
        cache.clear();
        assertEquals(0, cache.getUnits());
        }

    private static final Binary KEY   = new Binary(new byte[]{1});
    private static final Binary SMALL = new Binary(new byte[]{2});
    private static final Binary VALUE = new Binary(new byte[131_073]);
    }
