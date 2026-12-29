/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.oracle.coherence.persistence.PersistenceManager;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.io.ReadBuffer;
import com.tangosol.net.BackingMapManager;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.LongArray;
import com.tangosol.util.SparseArray;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests complete cache-name metadata independently of value persistence.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PartitionedCacheMetadataTest
    {
    @Test
    public void shouldSeparateMetadataFromValuePersistence()
        {
        Fixture f = new Fixture();
        assertEquals(1, f.service.getPersistentCacheIds().getSize());
        assertEquals("heap", f.service.getPersistentCacheIds().get(3L));
        assertNames(f.service.getPersistentCacheNames(false), true);
        }

    @Test
    public void shouldKeepSnapshotFilteringAndOnDemandCaches()
        {
        Fixture f = new Fixture();
        when(f.manager.isBackingMapPersistent(anyString(), eq(true))).thenReturn(true);
        when(f.manager.isBackingMapPersistent("other", true)).thenReturn(false);
        LongArray names = f.service.getPersistentCacheNames(true);
        assertEquals(3, names.getSize());
        assertEquals("data", names.get(1L));
        assertEquals("heap", names.get(3L));
        assertEquals("transient", names.get(4L));
        assertFalse(names.exists(2L));
        assertFalse(names.exists(5L));
        assertFalse(f.service.getPersistentCacheIds(true).exists(1L));
        }

    @Test
    public void shouldPreserveJournalNamesWhenEnsuringPrimaryExtent()
        {
        Fixture f = new Fixture();
        f.seedDataName();
        f.control.preparePersistentExtent(2L, null, false);
        assertTrue(f.control.ensurePersistentExtent(2L));
        assertNames(CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store), true);
        assertFalse(f.control.getPersistentExtents().contains(2L));
        }

    @Test
    public void shouldPreserveJournalNamesWhenEnsuringBackupExtent()
        {
        Fixture f = new Fixture();
        f.seedDataName();
        f.control.preparePersistentExtent(2L, null, true);
        assertTrue(f.control.ensureBackupPersistentExtent(2L));
        assertNames(CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store), true);
        assertFalse(f.control.getPersistentBackupExtents().contains(2L));
        }

    @Test
    public void shouldRepairMissingBackupNameForExistingExtent()
        {
        Fixture f = new Fixture();
        f.seedDataName();
        f.store.ensureExtent(2L);
        f.control.preparePersistentExtent(2L, null, true);
        assertTrue(f.control.ensureBackupPersistentExtent(2L));
        assertNames(CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store), true);
        }

    @Test
    public void shouldPrepareJournalExtentsAfterOwnershipChange()
        {
        Fixture f = new Fixture();
        f.control.preparePersistentExtents();
        f.control.preparePersistentBackupExtents();
        assertEquals(Set.of(1L, 2L, 3L), f.control.getPersistentExtents());
        assertEquals(Set.of(1L, 2L, 3L), f.control.getPersistentBackupExtents());
        f.control.getPersistentExtents().clear();
        LongArray excluded = new SparseArray();
        excluded.set(1L, "data");
        f.control.preparePersistentExtents(excluded);
        assertEquals(Set.of(2L, 3L), f.control.getPersistentExtents());
        }

    @Test
    public void shouldPreserveOtherJournalNamesWhenDestroyingCache()
        {
        Fixture f = new Fixture();
        f.service.destroyPersistentExtent(f.service.storages.get(2L));
        assertNames(CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store), false);
        }

    @Test
    public void shouldWriteCompleteMetadataWithoutEnsuringDirectValueExtents()
        {
        Fixture f = new Fixture();
        f.service.ensurePersistentExtents(f.store, false);
        assertNames(CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store), true);
        assertFalse(f.extents.contains(1L));
        assertFalse(f.extents.contains(2L));
        assertTrue(f.extents.contains(3L));
        }

    @Test
    public void shouldRetainCacheNameForGlobalMetadataWithoutPartitionValues()
        {
        Fixture f = new Fixture();
        f.seedDataName();
        Storage storage = globalStorage(f.service);
        org.mockito.Mockito.doCallRealMethod().when(storage)
                .persistGlobalMetadata(0, f.store, null);

        storage.persistGlobalMetadata(0, f.store, null);

        LongArray names = CachePersistenceHelper.getCacheNamesForActiveRecovery(f.store);
        assertEquals("data", names.get(1L));
        assertEquals("other", names.get(2L));
        assertTrue(f.extents.contains(-4L));
        }

    @Test
    public void shouldOpenTheBackupForGlobalMetadataInsteadOfCreatingAPrimary()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        PersistentStore backup = mock(PersistentStore.class);
        PersistentStore primary = mock(PersistentStore.class);
        Storage storage = globalStorage(service);
        when(service.getPartitionControl(0)).thenReturn(control);
        when(service.getSerializer()).thenReturn(new com.tangosol.io.DefaultSerializer());
        when(control.ensurePersistentStore(null, false, true)).thenReturn(backup);
        when(control.ensureOpenPersistentStore(null, false, true)).thenAnswer(call ->
            {
            when(backup.isOpen()).thenReturn(true);
            return backup;
            });
        when(control.ensureOpenPersistentStore()).thenReturn(primary);
        when(primary.isOpen()).thenReturn(true);
        org.mockito.Mockito.doCallRealMethod().when(storage).persistGlobalMetadata(0, true, null);
        org.mockito.Mockito.doCallRealMethod().when(storage)
                .persistGlobalMetadata(eq(0), any(PersistentStore.class), isNull());

        storage.persistGlobalMetadata(0, true, null);

        org.mockito.Mockito.verify(control, org.mockito.Mockito.never()).ensureOpenPersistentStore();
        org.mockito.Mockito.verify(backup).store(eq(-4L),
                any(), any(), isNull());
        org.mockito.Mockito.verifyNoInteractions(primary);
        }

    @Test
    public void shouldRejectAClosedExplicitMetadataStoreWithoutOpeningAPrimary()
        {
        Fixture f = new Fixture();
        Storage storage = globalStorage(f.service);
        when(f.store.isOpen()).thenReturn(false);
        org.mockito.Mockito.doCallRealMethod().when(storage).persistGlobalMetadata(0, f.store, null);
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> storage.persistGlobalMetadata(0, f.store, null));
        org.mockito.Mockito.verify(f.store, org.mockito.Mockito.never()).store(anyLong(), any(), any(), any());
        }

    @Test
    public void shouldLeaveNonGlobalBackupPlaceholdersClosed()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        PersistentStore store = mock(PersistentStore.class);
        Storage storage = globalStorage(service);
        when(service.getPartitionControl(1)).thenReturn(control);
        when(control.ensurePersistentStore(null, false, true)).thenReturn(store);
        org.mockito.Mockito.doCallRealMethod().when(storage).persistGlobalMetadata(1, true, null);
        org.mockito.Mockito.doCallRealMethod().when(storage).persistGlobalMetadata(1, store, null);

        storage.persistGlobalMetadata(1, true, null);

        org.mockito.Mockito.verifyNoInteractions(control, store);
        }

    @Test
    public void shouldStopBeforeRegisteringMetadataWhenCacheNamePersistenceFails()
        {
        Fixture f = new Fixture();
        f.seedDataName();
        Storage storage = globalStorage(f.service);
        org.mockito.Mockito.doCallRealMethod().when(storage).persistGlobalMetadata(0, f.store, null);
        org.mockito.Mockito.doThrow(new IllegalStateException("cache-name write failed"))
                .when(f.store).store(eq(0L), any(), any(), isNull());

        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> storage.persistGlobalMetadata(0, f.store, null));

        org.mockito.Mockito.verify(f.store, org.mockito.Mockito.never())
                .store(eq(-4L), any(), any(), any());
        }

    private static Storage globalStorage(PartitionedCache service)
        {
        Storage storage = mock(Storage.class);
        when(storage.getService()).thenReturn(service);
        when(storage.getCacheId()).thenReturn(2L);
        when(storage.getCacheName()).thenReturn("other");
        when(storage.getIndexExtractorMap()).thenReturn(java.util.Collections.singletonMap(
                com.tangosol.util.extractor.IdentityExtractor.INSTANCE, null));
        when(storage.getTriggerSet()).thenReturn(java.util.Collections.emptySet());
        when(storage.getContinuousAggregationMap()).thenReturn(java.util.Collections.emptyMap());
        return storage;
        }

    private static void assertNames(LongArray names, boolean fOther)
        {
        assertEquals(fOther ? 3 : 2, names.getSize());
        assertEquals("data", names.get(1L));
        assertEquals("heap", names.get(3L));
        assertEquals(fOther ? "other" : null, names.get(2L));
        }

    private static class Fixture
        {
        final BackingMapManager manager = mock(BackingMapManager.class);
        final PersistentStore<ReadBuffer> store = mock(PersistentStore.class);
        final Set<Long> extents = new HashSet<>();
        final Map<ReadBuffer, ReadBuffer> metadata = new HashMap<>();
        final TestService service = new TestService(manager);
        final PartitionedCache.PartitionControl control =
                new PartitionedCache.PartitionControl("PartitionControl", service, true)
                    {
                    @Override
                    public PersistentStore getPersistentStore()
                        {
                        return store;
                        }

                    @Override
                    public PersistentStore ensureOpenPersistentStore()
                        {
                        return store;
                        }

                    @Override
                    public PersistentStore ensureOpenPersistentStore(PersistentStore from, boolean seal, boolean backup)
                        {
                        return store;
                        }
                    };

        Fixture()
            {
            service.control = control;
            when(store.isOpen()).thenReturn(true);
            when(store.ensureExtent(anyLong())).thenAnswer(call -> extents.add(call.getArgument(0)));
            when(store.containsExtent(anyLong())).thenAnswer(call -> extents.contains(call.getArgument(0)));
            when(store.load(eq(0L), any())).thenAnswer(call -> metadata.get(call.getArgument(1)));
            doAnswer(call ->
                {
                metadata.put(call.getArgument(1), call.getArgument(2));
                return null;
                }).when(store).store(eq(0L), any(), any(), isNull());
            add(1L, "data", true, true, true);
            add(2L, "other", true, true, true);
            add(3L, "heap", true, false, true);
            add(4L, "transient", false, false, true);
            add(5L, "invalid", true, true, false);
            }

        void add(long id, String name, boolean persistent, boolean direct, boolean valid)
            {
            Storage storage = mock(Storage.class);
            when(storage.getCacheId()).thenReturn(id);
            when(storage.getCacheName()).thenReturn(name);
            when(storage.isPersistent()).thenReturn(persistent);
            when(storage.isPersistentBackingMap()).thenReturn(direct);
            when(storage.isValid()).thenReturn(valid);
            service.storages.set(id, storage);
            }

        void seedDataName()
            {
            LongArray names = new SparseArray();
            names.set(1L, "data");
            CachePersistenceHelper.storeCacheNames(store, names);
            }
        }

    private static class TestService extends PartitionedCache
        {
        final LongArray<Storage> storages = new SparseArray<>();
        final BackingMapManager manager;
        PartitionControl control;

        TestService(BackingMapManager manager)
            {
            super(null, null, false);
            this.manager = manager;
            setStorageGraveyard(new HashMap<>());
            }

        @Override public com.tangosol.io.Serializer getSerializer() { return new com.tangosol.io.DefaultSerializer(); }
        @Override public LongArray getStorageArray() { return storages; }
        @Override public BackingMapManager getBackingMapManager() { return manager; }
        @Override public PersistenceManager getPersistenceManager() { return mock(PersistenceManager.class); }
        @Override public PartitionControl getPartitionControl(int partition) { return control; }
        @Override
        public PartitionSet calculatePartitionSet(com.tangosol.net.Member member, int backup)
            {
            PartitionSet parts = new PartitionSet(17);
            parts.add(0);
            return parts;
            }
        }
    }
