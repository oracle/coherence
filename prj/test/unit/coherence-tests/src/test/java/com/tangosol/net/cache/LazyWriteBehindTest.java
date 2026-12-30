/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.cache;

import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.listener.SimpleMapListener;

import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Verify the actual queue slots without resolving a value to inspect it.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class LazyWriteBehindTest
    {
    @Before
    public void setup()
        {
        CacheFactory.getCluster();
        var context = mock(BackingMapManagerContext.class);
        when(context.isKeyOwned(any())).thenReturn(true);
        when(context.getKeyFromInternalConverter()).thenReturn(key -> ExternalizableHelper.fromBinary((Binary) key));
        when(context.getValueFromInternalConverter()).thenReturn(value -> value == null ? null
                : ExternalizableHelper.fromBinary((Binary) value));
        m_store = mock(BinaryEntryStore.class);
        m_heap = new CompressedLocalCache(ValueCompression.ENABLED);
        m_map = new ReadWriteBackingMap(context, m_heap, null, m_store, false, 600, 0, true);
        }

    @After
    public void release()
        {
        reset(m_store);
        m_map.release();
        }

    @Test
    public void shouldRetainOnlyTheLatestVersionOfAnInsert()
        {
        assertNull(m_map.put(KEY, FIRST));
        var entry = queued();
        assertFalse(entry.isOriginalPresent());
        assertLazy(entry);

        long ripe = entry.getRipeMillis();
        m_map.putAll(Map.of(KEY, LAST));
        assertSame(entry, queued());
        assertEquals(ripe, entry.getRipeMillis());
        assertFalse(entry.isOriginalPresent());
        assertLazy(entry);
        assertNull(entry.getOriginalBinaryValue());
        assertEquals(LAST, undecorate((Binary) m_map.getWriteQueue().checkPending(KEY)));
        assertSame(entry.getBinaryValue(), entry.getBinaryValue());
        }

    @Test
    public void shouldCoalesceWithoutReplacingTheOriginalOrChangingPutResults()
        {
        m_heap.put(KEY, ORIGINAL);
        assertEquals(ORIGINAL, m_map.put(KEY, FIRST));
        var entry = queued();
        assertTrue(entry.isOriginalPresent());
        assertTrue(entry.isPresent());
        assertLazy(entry);
        assertEquals(FIRST, undecorate((Binary) m_map.put(KEY, LAST, 120_000L)));
        assertSame(entry, queued());
        assertTrue(entry.getExpiry() > 100_000L && entry.getExpiry() <= 120_000L);
        assertLazy(entry);

        assertEquals(ORIGINAL, entry.getOriginalBinaryValue());
        assertSame(entry.getOriginalBinaryValue(), entry.getOriginalBinaryValue());
        assertNull(entry.m_binValue);
        assertEquals(LAST, undecorate(entry.getBinaryValue()));
        m_map.flush();
        assertEquals(LAST, m_map.get(KEY));
        }

    @Test
    public void shouldDropMaterializedInputsOnRetryAndRespectNewerWrites()
        {
        m_heap.put(KEY, ORIGINAL);
        m_map.putAll(Map.of(KEY, FIRST));
        var queue = m_map.getWriteQueue();
        var failed = queue.removeImmediate();
        assertEquals("original".repeat(1024), failed.getOriginalValue());
        assertEquals("first".repeat(1024), failed.getValue());
        m_map.getCacheStore().requeue(queue, 10, failed);
        var retry = queued();
        assertLazy(retry);
        assertNotSame(failed.m_oValue, retry.m_oValue);
        assertNotSame(failed.m_oValueOrig, retry.m_oValueOrig);
        m_map.putAll(Map.of(KEY, LAST));
        m_map.getCacheStore().requeue(queue, 10, failed);
        assertLazy(queued());
        assertEquals(ORIGINAL, queued().getOriginalBinaryValue());
        assertEquals(LAST, undecorate(queued().getBinaryValue()));
        m_map.flush();
        assertEquals(LAST, m_map.get(KEY));
        }

    @Test
    public void shouldCoalesceOverAPromotedPendingWriteAndHandleRawValues()
        {
        m_map.put(KEY, FIRST);
        var snapshot = m_map.takeStoredSnapshot(KEY, true);
        assertTrue(m_map.installStoredSnapshot(KEY, snapshot));
        Binary small = ExternalizableHelper.toBinary("small");
        m_map.putAll(Map.of(KEY, small));
        assertFalse(m_heap.snapshot(KEY).value().isCompressed());
        assertLazy(queued());
        assertEquals(small, undecorate(queued().getBinaryValue()));
        m_map.putAll(Map.of(KEY, LAST));
        assertTrue(m_heap.snapshot(KEY).value().isCompressed());
        assertLazy(queued());
        assertNull(queued().getOriginalBinaryValue());
        m_map.flush();
        assertEquals(LAST, m_map.get(KEY));
        }

    @Test
    public void shouldBindTheVersionBeforeReentrantListenerDispatch()
        {
        m_heap.addMapListener(new SimpleMapListener<Binary, Binary>().addInsertHandler(event ->
            {
            assertLazy(queued());
            m_map.putAll(Map.of(KEY, LAST));
            }).synchronous());
        m_map.put(KEY, FIRST);
        assertLazy(queued());
        assertEquals(LAST, undecorate(queued().getBinaryValue()));
        m_map.flush();
        assertEquals(LAST, m_map.get(KEY));
        }

    @Test
    public void shouldKeepTheOriginalLazyForAPendingErase()
        {
        m_heap.put(KEY, ORIGINAL);
        assertEquals(ORIGINAL, m_map.remove(KEY));
        var entry = queued();
        assertTrue(entry.isOriginalPresent());
        assertNull(entry.m_binValueOrig);
        assertEquals(ReadWriteBackingMap.BIN_ERASE_PENDING, entry.getBinaryValue());
        assertEquals(ORIGINAL, entry.getOriginalBinaryValue());
        m_map.flush();
        verify(m_store).eraseAll(anySet());
        assertFalse(m_heap.containsKey(KEY));
        }

    @Test
    public void shouldNotOverwriteANewerWriteOnStaleCompletion()
        {
        assertStaleCompletion(LAST);
        }

    @Test
    public void shouldNotClearPendingStateForANewerWriteWithIdenticalBytes()
        {
        assertStaleCompletion(FIRST);
        }

    private void assertStaleCompletion(Binary replacement)
        {
        m_map.put(KEY, FIRST);
        doAnswer(call ->
            {
            Set<ReadWriteBackingMap.Entry> entries = call.getArgument(0);
            var entry = entries.iterator().next();
            assertLazy(entry);
            entry.updateBinaryValue(ORIGINAL);
            m_map.putAll(Map.of(KEY, replacement));
            return null;
            }).when(m_store).storeAll(anySet());
        m_map.flush();
        assertLazy(queued());
        assertTrue(ExternalizableHelper.isDecorated(m_heap.snapshot(KEY).value().binary(),
                BackingMapManagerContext.DECO_STORE));
        assertEquals(replacement, undecorate((Binary) m_map.get(KEY)));
        reset(m_store);
        m_map.flush();
        assertEquals(replacement, m_map.get(KEY));
        }

    @Test
    public void shouldConvertOnlyTheLatestValueForAnObjectStore()
        {
        var context = m_map.getContext();
        m_map.release();
        var writes = new java.util.HashMap<Integer, String>();
        var store = new AbstractCacheStore<Integer, String>()
            {
            public String load(Integer key)
                {
                return null;
                }

            public void store(Integer key, String value)
                {
                writes.put(key, value);
                }
            };
        m_heap = new CompressedLocalCache(ValueCompression.ENABLED);
        m_map = new ReadWriteBackingMap(context, m_heap, null, store, false, 600, 0, true);
        m_map.putAll(Map.of(KEY, FIRST));
        m_map.putAll(Map.of(KEY, LAST));
        assertLazy(queued());
        assertTrue(writes.isEmpty());
        m_map.flush();
        assertEquals(Map.of(1, "last".repeat(1024)), writes);
        assertEquals(LAST, m_map.get(KEY));
        }

    private ReadWriteBackingMap.Entry queued()
        {
        assertEquals(1, m_map.getPendingWrites());
        return (ReadWriteBackingMap.Entry) m_map.getWriteQueue().getEntryMap().get(KEY);
        }

    private static void assertLazy(ReadWriteBackingMap.Entry entry)
        {
        assertNull("retained current binary", entry.m_binValue);
        assertNull("retained original binary", entry.m_binValueOrig);
        }

    private static Binary undecorate(Binary value)
        {
        return ExternalizableHelper.undecorate(value, BackingMapManagerContext.DECO_STORE);
        }

    private static final Binary KEY      = ExternalizableHelper.toBinary(1);
    private static final Binary ORIGINAL = ExternalizableHelper.toBinary("original".repeat(1024));
    private static final Binary FIRST    = ExternalizableHelper.toBinary("first".repeat(1024));
    private static final Binary LAST     = ExternalizableHelper.toBinary("last".repeat(1024));

    private CompressedLocalCache m_heap;
    private ReadWriteBackingMap  m_map;
    private BinaryEntryStore     m_store;
    }
