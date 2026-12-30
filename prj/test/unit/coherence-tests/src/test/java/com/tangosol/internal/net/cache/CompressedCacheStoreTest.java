/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.cache.BinaryEntryStore;
import com.tangosol.net.cache.ReadWriteBackingMap;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Preserve RWBM event and store contracts on a compressed internal cache. */
public class CompressedCacheStoreTest
    {
    @Test
    public void shouldNotSerializeAnIntermediateLoaderValue()
        {
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        var context = mock(BackingMapManagerContext.class);
        var converter = mock(com.tangosol.util.Converter.class);
        var store = mock(BinaryEntryStore.class);
        Binary key = ExternalizableHelper.toBinary(1);
        String result = "loaded".repeat(1000);
        Binary binary = ExternalizableHelper.toBinary(result);
        Object temporary = new Object();
        when(context.isKeyOwned(key)).thenReturn(true);
        when(context.getValueToInternalConverter()).thenReturn(converter);
        when(context.getValueFromInternalConverter()).thenReturn(value -> value == null ? null
                : ExternalizableHelper.fromBinary((Binary) value));
        when(converter.convert(result)).thenReturn(binary);
        doAnswer(call ->
            {
            BinaryEntry entry = call.getArgument(0);
            assertNull(entry.setValue(temporary));
            assertSame(temporary, entry.setValue(result));
            return null;
            }).when(store).load(any());
        var map = new ReadWriteBackingMap(context, heap, null, store, false, 0, 0);
        try
            {
            assertEquals(binary, map.get(key));
            verify(converter, never()).convert(temporary);
            verify(converter).convert(result);
            }
        finally
            {
            map.release();
            }
        }

    @Test
    public void shouldKeepPendingEraseAsDelete()
        {
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        Binary key = ExternalizableHelper.toBinary(1);
        var events = new ArrayList<MapEvent>();
        heap.addMapListener(listener(events));
        heap.put(key, ExternalizableHelper.toBinary("value".repeat(1000)));
        heap.put(key, ReadWriteBackingMap.BIN_ERASE_PENDING);
        assertEquals(MapEvent.ENTRY_DELETED, events.get(1).getId());
        assertEquals(ReadWriteBackingMap.BIN_ERASE_PENDING, events.get(1).getNewValue());
        assertFalse(heap.snapshot(key).value().isCompressed());
        }

    @Test
    public void shouldRetainStoredEventThroughReadWriteMap()
        {
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        var ctx = mock(BackingMapManagerContext.class);
        var map = new ReadWriteBackingMap(ctx, heap, null, (BinaryEntryStore) null, true, 0, 0);
        try
            {
            var events = new ArrayList<MapEvent>();
            map.addMapListener(listener(events));
            Binary key = ExternalizableHelper.toBinary(1);
            Binary value = ExternalizableHelper.toBinary("value".repeat(1000));
            map.put(key, value);
            assertTrue(events.get(0) instanceof CompressedLocalCache.StoredEvent);
            assertSame(map, events.get(0).getMap());
            assertEquals(value, events.get(0).getNewValue());
            }
        finally {map.release();}
        }

    @Test
    public void shouldHonorStoreRemovalOfWrittenValue()
        {
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        var ctx = mock(BackingMapManagerContext.class);
        Binary key = ExternalizableHelper.toBinary(1);
        when(ctx.isKeyOwned(key)).thenReturn(true);
        var store = mock(BinaryEntryStore.class);
        doAnswer(call -> {((BinaryEntry) call.getArgument(0)).remove(false); return null;}).when(store).store(any());
        var map = new ReadWriteBackingMap(ctx, heap, null, store, false, 0, 0);
        try
            {
            map.put(key, ExternalizableHelper.toBinary("value".repeat(1000)));
            assertNull(map.get(key));
            }
        finally {map.release();}
        }

    @Test
    public void shouldReuseStoredPayloadAfterQueuedWriteCompletes()
        {
        assertStoreCompletion(false);
        }

    @Test
    public void shouldReusePromotedPayloadAfterQueuedWriteCompletes()
        {
        assertStoreCompletion(true);
        }

    private void assertStoreCompletion(boolean promoted)
        {
        com.tangosol.net.CacheFactory.getCluster();
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        var ctx = mock(BackingMapManagerContext.class);
        when(ctx.isKeyOwned(any())).thenReturn(true);
        var store = mock(BinaryEntryStore.class);
        var map = new ReadWriteBackingMap(ctx, heap, null, store, false, 600, 0, true);
        Binary key = ExternalizableHelper.toBinary(1);
        Binary value = ExternalizableHelper.toBinary("value".repeat(1000));
        try
            {
            map.put(key, value);
            var before = heap.snapshot(key);
            if (promoted)
                {
                map.takeStoredSnapshot(key, true);
                assertEquals(0, map.getPendingWrites());
                assertTrue(map.installStoredSnapshot(key, before));
                }
            assertEquals(1, map.getPendingWrites());
            map.flush();
            var after = heap.snapshot(key);
            assertTrue(after.value().isCompressed());
            assertEquals(ExternalizableHelper.getUndecorated(before.value().binary()),
                    ExternalizableHelper.getUndecorated(after.value().binary()));
            assertFalse(ExternalizableHelper.isDecorated(after.value().binary(), BackingMapManagerContext.DECO_STORE));
            assertEquals(value, map.get(key));
            assertEquals(0, map.getPendingWrites());
            }
        finally
            {
            map.release();
            }
        }

    @Test
    public void shouldNotReplaceNewerValueOnPromotedStoreCompletion()
        {
        com.tangosol.net.CacheFactory.getCluster();
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        var ctx = mock(BackingMapManagerContext.class);
        when(ctx.isKeyOwned(any())).thenReturn(true);
        var store = mock(BinaryEntryStore.class);
        var map = new ReadWriteBackingMap(ctx, heap, null, store, false, 600, 0, true);
        Binary key = ExternalizableHelper.toBinary(1);
        Binary oldValue = ExternalizableHelper.toBinary("old".repeat(1000));
        Binary newValue = ExternalizableHelper.toBinary("new".repeat(1000));
        try
            {
            map.put(key, oldValue);
            var snapshot = map.takeStoredSnapshot(key, true);
            assertTrue(map.installStoredSnapshot(key, snapshot));
            doAnswer(call -> {map.put(key, newValue); return null;}).when(store).storeAll(anySet());
            map.flush();
            assertEquals(newValue, ExternalizableHelper.undecorate((Binary) map.get(key), BackingMapManagerContext.DECO_STORE));
            assertTrue(ExternalizableHelper.isDecorated(heap.snapshot(key).value().binary(), BackingMapManagerContext.DECO_STORE));
            assertEquals(1, map.getPendingWrites());
            }
        finally
            {
            reset(store);
            map.release();
            }
        }

    private static MapListener listener(List<MapEvent> events)
        {
        return new MapListener()
            {
            public void entryInserted(MapEvent event) {events.add(event);}
            public void entryUpdated(MapEvent event) {events.add(event);}
            public void entryDeleted(MapEvent event) {events.add(event);}
            };
        }
    }
