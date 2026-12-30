/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.internal.net.cache.CompressionStatistics;
import com.tangosol.internal.net.cache.ValueCompression;

import com.tangosol.internal.util.DaemonPool;
import com.tangosol.internal.util.Daemons;
import com.tangosol.internal.util.DefaultDaemonPoolDependencies;
import com.tangosol.internal.util.Materializations;
import com.tangosol.internal.util.PartitionedCacheComponent;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.PartitionJournal;

import com.tangosol.net.BackingMapManager;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.partition.PartitionSplittingBackingMap;

import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.AbstractPersistenceManager.AbstractPersistentStore;
import com.tangosol.persistence.SafePersistenceWrappers.SafePersistentStore;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.LongArray;

import java.io.File;
import java.io.IOException;

import java.lang.reflect.Field;

import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link JournalBackingMap}.
 *
 * @author Aleks Seovic  2026.04.02
 * @since 26.04
 */
public class JournalBackingMapTest
    {
    @Before
    public void setup()
            throws IOException
        {
        m_file = FileHelper.createTempDir();

        DefaultDaemonPoolDependencies deps = new DefaultDaemonPoolDependencies();
        deps.setThreadCount(1);

        m_pool = Daemons.newDaemonPool(deps);
        m_pool.start();

        m_manager = new JournalPersistenceManager(m_file, null, "test-journal-backing-map");
        m_manager.setDaemonPool(m_pool);
        m_store = (AbstractPersistentStore) m_manager.open("partition-0", null);
        m_store.ensureExtent(1L);
        }

    @After
    public void cleanup()
            throws IOException
        {
        if (m_manager != null)
            {
            m_manager.release();
            }
        if (m_pool != null)
            {
            m_pool.stop();
            }
        if (m_file != null)
            {
            FileHelper.deleteDir(m_file);
            }
        }

    @Test
    public void shouldReconcileAfterFirstWriteToUnobservedExtent()
        {
        for (boolean bulk : new boolean[] {false, true})
            {
            var map = new JournalBackingMap();
            map.setStore(m_store);
            map.setExtentId(bulk ? 3L : 2L);
            var refresh = new Materializations.Refresh();
            assertTrue(refresh.beginScan());
            var before = new Materializations(null, refresh);
            assertFalse(map.observeMaterializations(before, refresh));
            before.retire(false);
            assertTrue(refresh.idle());

            Binary key   = new Binary(new byte[] {1});
            Binary value = new Binary(new byte[] {2});
            if (bulk) map.putAll(Map.of(key, value));
            else map.put(key, value);

            assertTrue(refresh.beginReconcile());
            assertEquals(value, map.get(key));
            var after = new Materializations(null, refresh);
            assertTrue(map.observeMaterializations(after, refresh));
            map.put(key, new Binary(new byte[] {3}));
            assertFalse(refresh.beginReconcile());
            assertEquals(key, refresh.poll());
            assertTrue(refresh.idle());
            }
        }

    @Test
    public void shouldFenceFailedAppendAndMovedExtent() throws Exception
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Binary key = new Binary(new byte[] {1});
        Binary one = new Binary(new byte[] {11});
        Binary two = new Binary(new byte[] {22});
        m_store.store(1L, key, one, null);
        Materializations state = new Materializations();
        assertTrue(map.observeMaterializations(state));
        assertTrue(state.publish(key, state.acquire(key), 1L));
        var ready = state.acquire(key);

        Field states = m_store.getClass().getDeclaredField("m_mapExtentState");
        states.setAccessible(true);
        Object extent = ((Map<?, ?>) states.get(m_store)).get(1L);
        Field field = extent.getClass().getDeclaredField("m_journal");
        field.setAccessible(true);
        PartitionJournal journal = (PartitionJournal) field.get(extent);
        PartitionJournal probe   = spy(journal);
        doAnswer(invocation ->
            {
            assertFalse(state.current(key, ready));
            throw new IllegalStateException("injected append failure");
            }).when(probe).appendBatch(any());
        field.set(extent, probe);
        try
            {
            assertThrows(RuntimeException.class, () -> m_store.store(1L, key, two, null));
            verify(probe).appendBatch(any());
            }
        finally
            {
            field.set(extent, journal);
            }
        var fill = state.acquire(key);
        assertEquals(one, map.get(key));
        assertTrue(state.publish(key, fill, 1L));
        m_store.store(1L, key, two, null);
        var delayed = state.acquire(key);
        assertEquals(two, map.get(key));
        m_store.moveExtent(1L, 2L);
        assertTrue(state.retired());
        m_store.moveExtent(2L, 1L);
        Materializations fresh = new Materializations();
        assertTrue(map.observeMaterializations(fresh));
        assertFalse(state.publish(key, delayed, 2L));
        assertEquals(two, map.get(key));
        assertTrue(fresh.publish(key, fresh.acquire(key), 2L));
        }

    @Test
    public void shouldFenceDirectJournalWritesAndRetireOnTruncate()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Binary key = new Binary(new byte[] {1});
        Binary one = new Binary(new byte[] {11});
        Binary two = new Binary(new byte[] {22});
        Materializations state = new Materializations();
        m_store.store(1L, key, one, null);
        assertTrue(map.observeMaterializations(state));
        var first = state.acquire(key);
        assertEquals(one, map.get(key));
        Object token = m_store.begin();
        m_store.store(1L, key, two, token);
        m_store.abort(token);
        assertTrue(state.publish(key, first, 1L));
        var ready = state.acquire(key);
        token = m_store.begin();
        m_store.erase(1L, key, token);
        m_store.store(1L, key, two, token);
        assertTrue(state.current(key, ready));
        m_store.commit(token);
        assertFalse(state.current(key, ready));
        assertEquals(two, map.get(key));
        var delayed = state.acquire(key);
        m_store.erase(1L, key, null);
        m_store.store(1L, key, one, null);
        assertFalse(state.publish(key, delayed, 2L));
        assertTrue(state.publish(key, state.acquire(key), 1L));
        m_store.truncateExtent(1L);
        assertTrue(state.retired());
        assertNull(state.acquire(key));
        Materializations fresh = new Materializations();
        assertTrue(map.observeMaterializations(fresh));
        map.setStore(null);
        assertTrue(fresh.retired());
        }

    @Test
    public void testGetWithNoStore()
        {
        JournalBackingMap map = new JournalBackingMap();

        assertNull(map.get(new Binary(new byte[] {1, 1})));
        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
        }

    @Test
    public void testGetDelegatesToStore()
        {
        Binary binKey   = new Binary(new byte[] {1, 1});
        Binary binValue = new Binary(new byte[] {11});

        m_store.store(1L, binKey, binValue, null);

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        assertEquals(binValue, map.get(binKey));
        }

    @Test
    public void testMissingExtentBehavesAsEmpty()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(2L);

        assertNull(map.get(new Binary(new byte[] {2, 1})));
        assertFalse(map.containsKey(new Binary(new byte[] {2, 2})));
        assertTrue(map.isEmpty());
        }

    @Test
    public void testPutReturnsOldValue()
        {
        Binary binKey      = new Binary(new byte[] {1, 2});
        Binary binValueOld = new Binary(new byte[] {22});
        Binary binValueNew = new Binary(new byte[] {23});

        m_store.store(1L, binKey, binValueOld, null);

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        assertEquals(binValueOld, map.put(binKey, binValueNew));
        assertEquals(binValueNew, map.get(binKey));

        Binary binKeyNew = new Binary(new byte[] {1, 9});
        assertNull(map.put(binKeyNew, binValueNew));
        assertEquals(binValueNew, map.get(binKeyNew));
        }

    @Test
    public void testPutStoresCacheMetadata()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        map.setCacheName("journal-backing-map");

        map.put(new Binary(new byte[] {1, 7}), new Binary(new byte[] {77}));

        LongArray<String> laCaches = CachePersistenceHelper.getCacheNamesForActiveRecovery(m_store);

        assertEquals("journal-backing-map", laCaches.get(1L));
        }

    @Test
    public void testRemoveReturnsOldValue()
        {
        Binary binKey   = new Binary(new byte[] {1, 3});
        Binary binValue = new Binary(new byte[] {33});

        m_store.store(1L, binKey, binValue, null);

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        assertEquals(binValue, map.remove(binKey));
        assertNull(map.get(binKey));
        assertNull(map.remove(new Binary(new byte[] {1, 8})));
        }

    @Test
    public void testContainsKey()
        {
        Binary binKey   = new Binary(new byte[] {1, 4});
        Binary binValue = new Binary(new byte[] {44});

        m_store.store(1L, binKey, binValue, null);

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        assertTrue(map.containsKey(binKey));
        assertFalse(map.containsKey(new Binary(new byte[] {1, 5})));
        }

    @Test
    public void testSameKeyAcrossExtents()
        {
        Binary binKey  = new Binary(new byte[] {7, 7});
        Binary binVal1 = new Binary(new byte[] {71});
        Binary binVal2 = new Binary(new byte[] {72});

        m_store.ensureExtent(2L);
        m_store.store(1L, binKey, binVal1, null);
        m_store.store(2L, binKey, binVal2, null);

        JournalBackingMap mapOne = new JournalBackingMap();
        mapOne.setStore(m_store);
        mapOne.setExtentId(1L);

        JournalBackingMap mapTwo = new JournalBackingMap();
        mapTwo.setStore(m_store);
        mapTwo.setExtentId(2L);

        assertEquals(binVal1, mapOne.get(binKey));
        assertEquals(binVal2, mapTwo.get(binKey));
        }

    @Test
    public void testSizeAndIsEmptyReflectStoredEntries()
        {
        Binary binKeyOne = new Binary(new byte[] {9, 1});
        Binary binKeyTwo = new Binary(new byte[] {9, 2});
        Binary binValue  = new Binary(new byte[] {91});

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        assertTrue(map.isEmpty());
        assertEquals(0, map.size());

        map.put(binKeyOne, binValue);
        map.put(binKeyTwo, binValue);

        assertFalse(map.isEmpty());
        assertEquals(2, map.size());

        map.remove(binKeyOne);
        map.remove(binKeyTwo);

        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
        }

    @Test
    public void testClear()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        map.put(new Binary(new byte[] {1}), new Binary(new byte[] {11}));
        map.put(new Binary(new byte[] {2}), new Binary(new byte[] {22}));

        map.clear();

        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
        assertNull(map.get(new Binary(new byte[] {1})));
        }

    @Test
    public void testPutAll()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        Map<Binary, Binary> mapEntries = new LinkedHashMap<>();
        mapEntries.put(new Binary(new byte[] {1, 1}), new Binary(new byte[] {11}));
        mapEntries.put(new Binary(new byte[] {1, 2}), new Binary(new byte[] {22}));
        mapEntries.put(new Binary(new byte[] {1, 3}), new Binary(new byte[] {33}));

        map.putAll(mapEntries);

        assertEquals(3, map.size());
        for (Map.Entry<Binary, Binary> entry : mapEntries.entrySet())
            {
            assertEquals(entry.getValue(), map.get(entry.getKey()));
            }
        }

    @Test
    public void testBulkUpdatesUseOneTransactionWithoutLoadingOldValues()
        {
        PersistentStore<ReadBuffer> store = spy(m_store);
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(store);
        map.setExtentId(1L);
        Binary one = new Binary(new byte[] {1});
        Binary two = new Binary(new byte[] {2});
        map.put(one, two);
        clearInvocations(store);

        map.putAll(Map.of(one, one, two, two));

        verify(store).begin();
        verify(store).commit(any());
        verify(store, never()).load(anyLong(), any());
        assertEquals(one, map.get(one));
        assertEquals(two, map.get(two));
        }

    @Test
    public void testFailedBulkUpdateAbortsQueuedWrites()
        {
        PersistentStore<ReadBuffer> store = spy(m_store);
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(store);
        map.setExtentId(1L);
        Binary one = new Binary(new byte[] {1});
        Binary two = new Binary(new byte[] {2});
        map.put(one, two);
        map.put(two, one);
        clearInvocations(store);

        Map<Binary, Binary> updates = new LinkedHashMap<>();
        updates.put(one, one);
        updates.put(two, two);
        doThrow(new IllegalStateException("second write")).when(store).store(
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq(two), any(), any());

        assertThrows(IllegalStateException.class, () -> map.putAll(updates));
        verify(store).abort(any());
        verify(store, never()).commit(any());
        assertEquals(two, map.get(one));
        assertEquals(one, map.get(two));
        }

    @Test
    public void testCollectionViews()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        Binary binKey1 = new Binary(new byte[] {4, 1});
        Binary binKey2 = new Binary(new byte[] {4, 2});
        Binary binVal1 = new Binary(new byte[] {41});
        Binary binVal2 = new Binary(new byte[] {42});

        map.put(binKey1, binVal1);
        map.put(binKey2, binVal2);

        Set<Binary>             setKeys    = map.keySet();
        Collection<Binary>      colValues  = map.values();
        Set<Map.Entry<Binary, Binary>> setEntries = map.entrySet();

        assertThat(setKeys, containsInAnyOrder(binKey1, binKey2));
        assertThat(colValues, containsInAnyOrder(binVal1, binVal2));
        assertTrue(setEntries.containsAll(Arrays.asList(
                new java.util.AbstractMap.SimpleImmutableEntry<>(binKey1, binVal1),
                new java.util.AbstractMap.SimpleImmutableEntry<>(binKey2, binVal2))));
        }

    @Test
    public void testKeySetRemovalsEraseStoredEntries()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);

        Set<Binary> keys = map.keySet();
        Binary keyOne = new Binary(new byte[] {1});
        Binary keyTwo = new Binary(new byte[] {2});
        Binary value  = new Binary(new byte[] {3});
        map.put(keyOne, value);
        map.put(keyTwo, value);

        assertTrue(keys.remove(keyOne));
        assertFalse(keys.remove(keyOne));
        assertNull(m_store.load(1L, keyOne));
        assertEquals(value, map.get(keyTwo));

        Iterator<Binary> iter = keys.iterator();
        assertEquals(keyTwo, iter.next());
        iter.remove();
        assertNull(m_store.load(1L, keyTwo));
        assertTrue(keys.isEmpty());
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testResolveStoreUsesPrimaryAccessorsByDefault()
        {
        PersistentStore<ReadBuffer>  store   = mock(PersistentStore.class);
        PartitionedCacheComponent    service = mock(PartitionedCacheComponent.class);
        Binary                       key     = new Binary(new byte[] {5, 1});
        Binary                       value   = new Binary(new byte[] {51});

        when(service.getPersistentStore(7)).thenReturn(store);
        when(service.ensureOpenPersistentStore(7)).thenReturn(store);
        when(service.getPartitionCount()).thenReturn(257);
        when(store.isOpen()).thenReturn(true);
        when(store.containsExtent(1L)).thenReturn(false);

        JournalBackingMap map = new JournalBackingMap();
        map.setPartitionedCacheService(service);
        map.setPartition(7);
        map.setExtentId(1L);

        assertNull(map.get(key));
        assertNull(map.put(key, value));

        verify(service).getPersistentStore(7);
        verify(service).ensureOpenPersistentStore(7);
        verify(service, never()).getBackupPersistentStore(7);
        verify(service, never()).ensureOpenBackupPersistentStore(7);
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testResolveStoreUsesBackupAccessorsWhenConfigured()
        {
        PersistentStore<ReadBuffer>  store   = mock(PersistentStore.class);
        PartitionedCacheComponent    service = mock(PartitionedCacheComponent.class);
        Binary                       key     = new Binary(new byte[] {6, 1});
        Binary                       value   = new Binary(new byte[] {61});

        when(service.getBackupPersistentStore(9)).thenReturn(store);
        when(service.ensureOpenBackupPersistentStore(9)).thenReturn(store);
        when(service.getPartitionCount()).thenReturn(257);
        when(store.isOpen()).thenReturn(true);
        when(store.containsExtent(1L)).thenReturn(false);

        JournalBackingMap map = new JournalBackingMap();
        map.setPartitionedCacheService(service);
        map.setPartition(9);
        map.setExtentId(1L);
        map.setBackup(true);

        assertNull(map.get(key));
        assertNull(map.put(key, value));

        verify(service).getBackupPersistentStore(9);
        verify(service).ensureOpenBackupPersistentStore(9);
        verify(service, never()).getPersistentStore(9);
        verify(service, never()).ensureOpenPersistentStore(9);
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testStoreIsSealedOnlyOnceAcrossMutations()
        {
        PersistentStore<ReadBuffer> store   = mock(PersistentStore.class);
        PartitionedCache            service = mock(PartitionedCache.class);
        Object                      token   = new Object();

        when(service.ensureOpenPersistentStore(7)).thenReturn(store);
        when(service.getPartitionCount()).thenReturn(257);
        when(store.isOpen()).thenReturn(true);
        when(store.begin()).thenReturn(token);

        JournalBackingMap map = new JournalBackingMap();
        map.setPartitionedCacheService(service);
        map.setPartition(7);
        map.setExtentId(1L);

        map.put(new Binary(new byte[] {7, 1}), new Binary(new byte[] {71}));
        map.put(new Binary(new byte[] {7, 2}), new Binary(new byte[] {72}));

        verify(store).begin();
        verify(store).commit(token);
        verify(store, times(3)).store(
                org.mockito.ArgumentMatchers.eq(CachePersistenceHelper.META_EXTENT),
                org.mockito.ArgumentMatchers.any(Binary.class),
                org.mockito.ArgumentMatchers.any(Binary.class),
                org.mockito.ArgumentMatchers.same(token));
        }

    @Test
    public void testDirectWritesDoNotSealInitializingStore()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        when(service.ensureOpenPersistentStore(7)).thenReturn(m_store);
        when(service.getPartitionCount()).thenReturn(257);
        when(service.isPartitionStoreInitializing(7)).thenReturn(true);

        JournalBackingMap map = new JournalBackingMap();
        map.setPartitionedCacheService(service);
        map.setPartition(7);
        map.setExtentId(1L);
        map.setCacheName("promotion");
        Binary key = new Binary(new byte[]{7, 1});
        Binary value = new Binary(new byte[]{71});
        map.put(key, value);
        map.putAll(Map.of(new Binary(new byte[]{7, 2}), value));
        map.remove(key);
        assertFalse(CachePersistenceHelper.isSealed(m_store));

        // a later ordinary write must not inherit a cached successful seal
        when(service.isPartitionStoreInitializing(7)).thenReturn(false);
        map.put(key, value);
        assertTrue(CachePersistenceHelper.isSealed(m_store));
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testStoreReplacementRequiresNewSeal()
        {
        PersistentStore<ReadBuffer> storeOne = mock(PersistentStore.class);
        PersistentStore<ReadBuffer> storeTwo = mock(PersistentStore.class);
        PartitionedCache            service  = mock(PartitionedCache.class);
        Object                      tokenOne = new Object();
        Object                      tokenTwo = new Object();

        when(service.ensureOpenPersistentStore(7)).thenReturn(storeOne, storeTwo);
        when(service.getPartitionCount()).thenReturn(257);
        when(storeOne.isOpen()).thenReturn(true);
        when(storeOne.begin()).thenReturn(tokenOne);
        when(storeTwo.isOpen()).thenReturn(true);
        when(storeTwo.begin()).thenReturn(tokenTwo);

        JournalBackingMap map = new JournalBackingMap();
        map.setPartitionedCacheService(service);
        map.setPartition(7);
        map.setExtentId(1L);

        map.put(new Binary(new byte[] {7, 1}), new Binary(new byte[] {71}));
        map.put(new Binary(new byte[] {7, 2}), new Binary(new byte[] {72}));

        verify(storeOne).begin();
        verify(storeOne).commit(tokenOne);
        verify(storeTwo).begin();
        verify(storeTwo).commit(tokenTwo);
        }

    @Test
    public void testSetBackupFailsAfterMapAccess()
        {
        JournalBackingMap map = new JournalBackingMap();

        assertNull(map.get(new Binary(new byte[] {7, 1})));

        try
            {
            map.setBackup(true);
            fail("expected IllegalStateException");
            }
        catch (IllegalStateException e)
            {
            assertTrue(e.getMessage().contains("setBackup"));
            }
        }

    @Test
    public void testMetadataDoesNotReadJournalValues()
            throws Exception
        {
        Binary key = (Binary) ExternalizableHelper.decorateBinary(
                ExternalizableHelper.toBinary("shared"), 37);
        Binary value = ExternalizableHelper.toBinary(null);
        m_store.store(1L, key, value, null);
        m_store.ensureExtent(2L);
        m_store.store(2L, key, new Binary(new byte[8192]), null);

        // instrument the real extent, not just calls to PersistentStore.load
        Field states = m_store.getClass().getDeclaredField("m_mapExtentState");
        states.setAccessible(true);
        Object state = ((Map<?, ?>) states.get(m_store)).get(1L);
        Field field = state.getClass().getDeclaredField("m_journal");
        field.setAccessible(true);
        PartitionJournal journal = (PartitionJournal) field.get(state);
        PartitionJournal probe   = spy(journal);
        field.set(state, probe);
        try
            {
            JournalBackingMap map = new JournalBackingMap();
            map.setExtentId(1L);
            map.setStore(m_store);
            assertEquals(value, map.get(key));
            verify(probe).read(anyLong());
            clearInvocations(probe);

            for (boolean fSafe : new boolean[] {false, true})
                {
                map.setStore(fSafe ? new SafePersistentStore<>(m_store) : m_store);
                assertEquals(1, map.size());
                assertFalse(map.isEmpty());
                assertTrue(map.containsKey(key));
                assertFalse(map.containsKey(null));
                assertFalse(map.containsKey("shared"));
                assertFalse(map.containsKey(new Binary(new byte[] {7})));
                assertTrue(map.keySet().contains(key));
                assertEquals(key, map.keySet().iterator().next());
                assertArrayEquals(new Object[] {key}, map.keySet().toArray());
                assertArrayEquals(new Binary[] {key}, map.keySet().toArray(new Binary[0]));
                }

            verify(probe, never()).read(anyLong());
            verify(probe, never()).readStoreEntry(anyLong());
            assertEquals(value, map.entrySet().iterator().next().getValue());
            verify(probe).read(anyLong());
            }
        finally
            {
            field.set(state, journal);
            }
        }

    @Test
    public void testCompressionStatisticsTrackReadsWithoutReadingMetadataValues()
        {
        ValueCompression policy = new ValueCompression(true, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE);
        Binary value = new Binary(new byte[8192]);
        m_store.store(1L, Binary.TRUE, JournalPersistenceManager.forStore(m_store, policy.store(value)), null);
        JournalBackingMap map = new JournalBackingMap();
        map.setExtentId(1L);
        map.setStore(new SafePersistentStore<>(m_store));
        map.setCompressionStatistics(policy.getStatistics());
        policy.getStatistics().reset();

        assertEquals(1, map.size());
        assertTrue(map.containsKey(Binary.TRUE));
        assertEquals(Binary.TRUE, map.keySet().iterator().next());
        assertEquals(0, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionCount));
        assertEquals(0, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionBlockCount));
        assertEquals(value, map.get(Binary.TRUE));
        assertEquals(1, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionCount));
        assertEquals(value, map.entrySet().iterator().next().getValue());
        assertEquals(2, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionCount));
        assertEquals(2, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionBlockCount));
        assertEquals(0, policy.getStatistics().get(CompressionStatistics.Counter.CompressionCount));
        }

    @Test
    public void testKeyViewTracksExtentAndStoreReplacement()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Set<Binary> keys = map.keySet();
        Binary key1 = new Binary(new byte[] {1});
        Binary key2 = new Binary(new byte[] {2});
        assertTrue(keys.isEmpty());
        map.put(key1, key1);
        map.put(key1, key2);
        assertEquals(1, keys.size());
        Iterator<Binary> iter = keys.iterator();
        map.put(key2, key1);
        assertEquals(key1, iter.next());
        assertFalse(iter.hasNext());
        assertEquals(Set.of(key1, key2), keys);
        Object[] snapshot = keys.toArray();
        snapshot[0] = "query result";
        assertEquals(Set.of(key1, key2), keys);

        m_manager.close("partition-0");
        m_store = (AbstractPersistentStore) m_manager.open("partition-0", null);
        map.setStore(m_store);
        assertEquals(Set.of(key1, key2), keys);
        m_store.truncateExtent(1L);
        assertTrue(keys.isEmpty());
        m_store.deleteExtent(1L);
        assertFalse(keys.contains(key1));
        assertEquals(0, keys.toArray().length);
        assertFalse(m_store.containsExtent(1L));
        m_store.ensureExtent(1L);
        m_store.store(1L, key2, key1, null);
        assertEquals(Set.of(key2), keys);
        }

    @Test
    public void testKeyViewMutationsReachStore()
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Binary key1 = new Binary(new byte[] {1});
        Binary key2 = new Binary(new byte[] {2});
        Binary key3 = new Binary(new byte[] {3});
        map.putAll(Map.of(key1, key1, key2, key2, key3, key3));
        Set<Binary> keys = map.keySet();
        assertThrows(UnsupportedOperationException.class, () -> keys.add(key1));
        Iterator<Binary> iter = keys.iterator();
        assertThrows(IllegalStateException.class, iter::remove);
        Binary first = iter.next();
        assertTrue(iter.hasNext());
        iter.remove();
        assertThrows(IllegalStateException.class, iter::remove);
        assertNull(m_store.load(1L, first));
        assertFalse(keys.remove(first));
        map.put(first, first);
        assertTrue(keys.removeAll(Set.of(key2)));
        assertNull(m_store.load(1L, key2));
        assertTrue(keys.retainAll(Set.of(key3)));
        assertEquals(Set.of(key3), keys);
        assertNull(m_store.load(1L, key1));
        keys.clear();
        assertTrue(keys.isEmpty());
        assertNull(m_store.load(1L, key3));
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testBlindRemovalThroughPartitionMap()
        {
        BackingMapManager        manager = mock(BackingMapManager.class);
        BackingMapManagerContext context = mock(BackingMapManagerContext.class);
        DistributedCacheService  service = mock(DistributedCacheService.class);
        JournalBackingMap        map     = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Binary key = new Binary(new byte[] {9});
        map.put(key, key);
        when(manager.getContext()).thenReturn(context);
        when(context.getCacheService()).thenReturn(service);
        when(service.getPartitionCount()).thenReturn(17);
        when(context.getKeyPartition(key)).thenReturn(3);
        when(manager.instantiateBackingMap(anyString())).thenReturn(map);

        PartitionSplittingBackingMap parts = new PartitionSplittingBackingMap(manager, "test");
        parts.createPartition(3);
        assertTrue(parts.keySet().remove(key));
        assertFalse(parts.keySet().remove(key));
        assertNull(m_store.load(1L, key));
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testGenericStoreFallback()
        {
        Binary key = new Binary(new byte[] {1});
        PersistentStore<ReadBuffer> store = mock(PersistentStore.class);
        when(store.isOpen()).thenReturn(true);
        when(store.containsExtent(1L)).thenReturn(true);
        when(store.load(1L, key)).thenReturn(key);
        doAnswer(invocation ->
            {
            PersistentStore.Visitor<ReadBuffer> visitor = invocation.getArgument(0);
            // a generic store may offer every extent to the entry visitor
            visitor.visit(2L, new Binary(new byte[] {2}), key);
            visitor.visit(1L, key, key);
            return null;
            }).when(store).iterate(any());

        JournalBackingMap map = new JournalBackingMap();
        map.setStore(new SafePersistentStore<>(store));
        map.setExtentId(1L);
        assertEquals(1, map.size());
        assertFalse(map.isEmpty());
        assertTrue(map.containsKey(key));
        assertEquals(Set.of(key), map.keySet());
        assertEquals(key, map.keySet().iterator().next());
        verify(store).load(1L, key);
        }

    @Test
    @SuppressWarnings("unchecked")
    public void testReadMetadataReopensOnlyKnownStores()
        {
        Binary key = new Binary(new byte[] {1});
        m_store.store(1L, key, key, null);
        for (boolean fBackup : new boolean[] {false, true})
            {
            PartitionedCacheComponent service = mock(PartitionedCacheComponent.class);
            PersistentStore<ReadBuffer> closed = mock(PersistentStore.class);
            JournalBackingMap map = new JournalBackingMap();
            map.setPartitionedCacheService(service);
            map.setPartition(7);
            map.setBackup(fBackup);
            map.setExtentId(1L);
            assertTrue(map.keySet().isEmpty());
            verify(service, never()).ensureOpenPersistentStore(7);
            verify(service, never()).ensureOpenBackupPersistentStore(7);
            when(service.getPersistentStore(7)).thenReturn(closed);
            when(service.getBackupPersistentStore(7)).thenReturn(closed);
            when(service.ensureOpenPersistentStore(7)).thenReturn(m_store);
            when(service.ensureOpenBackupPersistentStore(7)).thenReturn(m_store);
            assertEquals(1, map.size());
            assertTrue(map.containsKey(key));
            assertArrayEquals(new Object[] {key}, map.keySet().toArray());
            verify(service, times(fBackup ? 0 : 3)).ensureOpenPersistentStore(7);
            verify(service, times(fBackup ? 3 : 0)).ensureOpenBackupPersistentStore(7);
            }
        }

    @Test
    public void testMetadataHonorsSafeStoreFailurePolicy()
        {
        JournalPersistenceManager.JournalPersistentStore store =
                spy((JournalPersistenceManager.JournalPersistentStore) m_store);
        RuntimeException failure = new IllegalStateException("metadata read failed");
        doThrow(failure).when(store).iterate(any());
        JournalBackingMap map = new JournalBackingMap();
        map.setExtentId(1L);
        map.setStore(new SafePersistentStore<ReadBuffer, Throwable>(store, cause ->
            {
            assertSame(failure, cause);
            throw new IllegalArgumentException("handled", cause);
            }));

        assertSame(failure, assertThrows(IllegalArgumentException.class, map::size).getCause());
        assertSame(failure, assertThrows(IllegalArgumentException.class, map::isEmpty).getCause());
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> map.containsKey(new Binary(new byte[] {1}))).getCause());
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> map.keySet().toArray()).getCause());
        }

    @Test
    public void testConcurrentKeySnapshots()
            throws Exception
        {
        JournalBackingMap map = new JournalBackingMap();
        map.setStore(m_store);
        map.setExtentId(1L);
        Binary stable = new Binary(new byte[] {1});
        Binary moving = new Binary(new byte[] {1, 2});
        map.put(stable, stable);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch  start    = new CountDownLatch(1);
        try
            {
            Iterator<Binary> snapshot = map.keySet().iterator();
            Future<?> writer = executor.submit(() ->
                {
                start.await();
                for (int i = 0; i < 100; i++)
                    {
                    map.put(moving, stable);
                    map.remove(moving);
                    }
                return null;
                });
            start.countDown();
            for (int i = 0; i < 500; i++)
                {
                Binary[] keys = map.keySet().toArray(new Binary[0]);
                assertTrue(keys.length == 1 || keys.length == 2);
                assertEquals(keys.length == 1 ? Set.of(stable) : Set.of(stable, moving), Set.of(keys));
                assertTrue(map.containsKey(stable));
                }
            writer.get(30, TimeUnit.SECONDS);
            assertEquals(stable, snapshot.next());
            assertFalse(snapshot.hasNext());
            assertEquals(Set.of(stable), map.keySet());
            }
        finally
            {
            executor.shutdownNow();
            }
        }

    private File m_file;
    private DaemonPool m_pool;
    private JournalPersistenceManager m_manager;
    private AbstractPersistentStore m_store;
    }
