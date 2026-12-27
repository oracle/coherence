/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;

import com.tangosol.persistence.journal.JournalBackingMap;
import com.tangosol.persistence.journal.PersistentBackingMap;

import com.tangosol.util.Binary;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests for persistent-backup metadata and index requests during recovery.
 *
 * @author Aleks Seovic  2026.04.26
 * @since 26.04
 */
public class PartitionedCachePersistentBackupGuardTest
    {
    @Test
    public void shouldDeferStoreSealDuringPrimaryInitialization()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        when(service.getPartitionControl(7)).thenReturn(control);
        when(service.isPartitionStoreInitializing(7)).thenCallRealMethod();
        for (int lock : new int[]{PartitionedCache.PartitionControl.LOCK_PRIMARY_XFER_IN,
                PartitionedCache.PartitionControl.LOCK_PERSISTENCE})
            {
            when(control.getLockType()).thenReturn(lock);
            assertTrue(service.isPartitionStoreInitializing(7));
            }
        for (int lock : new int[]{PartitionedCache.PartitionControl.LOCK_NONE,
                PartitionedCache.PartitionControl.LOCK_PRIMARY_XFER_OUT,
                PartitionedCache.PartitionControl.LOCK_BACKUP_XFER_OUT,
                PartitionedCache.PartitionControl.LOCK_PERSISTENCE_SNAPSHOT})
            {
            when(control.getLockType()).thenReturn(lock);
            assertFalse(service.isPartitionStoreInitializing(7));
            }
        }

    @Test
    public void shouldRetireDirectBackupOnlyAfterReleasingItsMaps()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        Storage storage = mock(Storage.class);
        com.tangosol.util.SparseArray<Storage> stores = new com.tangosol.util.SparseArray<>();
        stores.set(1L, storage);
        when(service.isActivePersistence()).thenReturn(true);
        when(service.isBackupPersistence()).thenReturn(true);
        when(service.shouldRetainBackupPersistentStore(7)).thenReturn(true);
        when(service.getPartitionControl(7)).thenReturn(control);
        when(service.getStorageArray()).thenReturn(stores);
        when(storage.isValid()).thenReturn(true);
        org.mockito.Mockito.doCallRealMethod().when(service).releasePartition(7, 1);

        service.releasePartition(7, 1);

        var order = org.mockito.Mockito.inOrder(storage, control);
        order.verify(storage).releasePartition(7, false);
        order.verify(control).deleteBackupPersistentStore();
        }

    @Test
    public void shouldUsePersistentBackingMapMarkerForBackupMaps()
        {
        TestStorage storage = new TestStorage();

        assertFalse(storage.isPersistentBackup());

        storage.setBackupMapForTest(new HashMap<>());

        assertFalse(storage.isPersistentBackup());

        storage.setBackupMapForTest(new PersistentBackupMap());

        assertTrue(storage.isPersistentBackup());
        assertTrue(PersistentBackingMap.class.isAssignableFrom(JournalBackingMap.class));
        }

    @Test
    public void shouldUseBackupPersistenceSideChannelByDefault()
        {
        TestStorage                       storage = newPersistentStorage();
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        PersistentStore                   store   = mock(PersistentStore.class);
        Object                            token   = new Object();
        TestPartitionedCache              service = new TestPartitionedCache(storage, control);
        Binary                            key     = binary("key");
        Binary                            value   = binary("value");

        when(control.ensureOpenPersistentStore(isNull(), eq(true), eq(true))).thenReturn(store);
        when(store.begin(isNull(), same(control))).thenReturn(token);

        assertTrue(service.shouldPersistBackupFor(storage));

        service.persistBackupEntries(1L, Collections.singletonMap(key, value));

        verify(control).ensureBackupPersistentExtent(1L);
        verify(store).store(eq(1L), same(key), same(value), same(token));
        verify(store).commit(same(token));
        }

    @Test
    public void shouldSkipBackupPersistenceSideChannelForPersistentBackupMaps()
        {
        TestStorage                       storage = newPersistentStorage();
        PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        TestPartitionedCache              service = new TestPartitionedCache(storage, control);

        storage.setBackupMapForTest(new PersistentBackupMap());

        assertFalse(service.shouldPersistBackupFor(storage));

        service.persistBackupEntries(1L, Collections.singletonMap(binary("key"), binary("value")));

        verifyNoInteractions(control);
        }

    @Test
    public void shouldOpenBackupStoreAndPersistEveryKeyListener()
        {
        MetadataFixture f = new MetadataFixture();
        Binary key = binary("listeners");
        com.tangosol.coherence.component.net.Member first = member(1);
        com.tangosol.coherence.component.net.Member second = member(2);
        Map<Object, Object> source = new HashMap<>();
        Map<Object, Object> target = new HashMap<>();
        source.put(key, Map.of(first, false, second, true));
        when(f.service.getKeyPartition(key)).thenReturn(7);
        when(f.members.getServiceJoinTime(1)).thenReturn(101L);
        when(f.members.getServiceJoinTime(2)).thenReturn(202L);

        f.storage.moveMetadata(7, source, target, "listeners");

        assertTrue(source.isEmpty());
        org.junit.Assert.assertEquals(Map.of(first, false, second, true), target.get(key));
        verify(f.visitor).visitListener(1L, key, 101L, false);
        verify(f.visitor).visitListener(1L, key, 202L, true);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(f.control, f.store);
        order.verify(f.control).ensureOpenPersistentStore(null, false, true);
        order.verify(f.control).ensureBackupPersistentExtent(1L);
        order.verify(f.store).begin();
        verify(f.store).commit(f.token);
        }

    @Test
    public void shouldPersistEachLeaseWithoutAdvancingTheIteratorTwice()
        {
        MetadataFixture f = new MetadataFixture();
        Binary first = binary("first");
        Binary second = binary("second");
        Binary other = binary("other-partition");
        var leaseFirst = lease(first, 1, 31L);
        var leaseSecond = lease(second, 2, 32L);
        Map<Object, Object> source = new java.util.LinkedHashMap<>();
        Map<Object, Object> target = new HashMap<>();
        source.put(first, leaseFirst);
        source.put(other, lease(other, 3, 33L));
        source.put(second, leaseSecond);
        when(f.service.getKeyPartition(first)).thenReturn(7);
        when(f.service.getKeyPartition(second)).thenReturn(7);
        when(f.service.getKeyPartition(other)).thenReturn(8);
        when(f.members.getServiceJoinTime(1)).thenReturn(101L);
        when(f.members.getServiceJoinTime(2)).thenReturn(202L);

        f.storage.moveMetadata(7, source, target, "locks");

        org.junit.Assert.assertEquals(java.util.Set.of(other), source.keySet());
        org.junit.Assert.assertEquals(Map.of(first, leaseFirst, second, leaseSecond), target);
        verify(f.visitor).visitLock(1L, first, 101L, 31L);
        verify(f.visitor).visitLock(1L, second, 202L, 32L);
        verify(f.store, org.mockito.Mockito.times(2)).commit(f.token);
        }

    @Test
    public void shouldNotOpenBackupStoreForUnrelatedMetadata()
        {
        MetadataFixture f = new MetadataFixture();
        Map<Object, Object> source = new HashMap<>();
        Map<Object, Object> target = new HashMap<>();
        source.put(binary("other"), Map.of(member(1), false));
        f.storage.moveMetadata(7, source, target, "listeners");
        org.junit.Assert.assertEquals(1, source.size());
        assertTrue(target.isEmpty());
        verifyNoInteractions(f.control, f.store);
        }

    @Test
    public void shouldAbortFailedMetadataCommitAndRetainSource()
        {
        MetadataFixture f = new MetadataFixture();
        Binary key = binary("failed");
        Map<Object, Object> source = new HashMap<>();
        source.put(key, Map.of(member(1), false));
        when(f.service.getKeyPartition(key)).thenReturn(7);
        org.mockito.Mockito.doThrow(new IllegalStateException("commit failure")).when(f.store).commit(f.token);

        org.junit.Assert.assertThrows(RuntimeException.class,
                () -> f.storage.moveMetadata(7, source, new HashMap<>(), "listeners"));

        verify(f.store).abort(f.token);
        assertTrue(source.containsKey(key));
        }

    @Test
    public void shouldPersistBackupUnlockUsingRegisteredLease()
        {
        MetadataFixture f = new MetadataFixture();
        Storage storage = mock(Storage.class);
        Binary key = binary("locked");
        Map<Binary, Object> leases = new HashMap<>();
        leases.put(key, lease(key, 2, 42L));
        when(storage.isPersistent()).thenReturn(true);
        when(storage.getBackupLeaseMap()).thenReturn(leases);
        when(f.service.getKnownStorage(1L)).thenReturn(storage);
        when(f.control.getPersistentBackupStore()).thenReturn(f.store);
        when(f.members.getServiceJoinTime(2)).thenReturn(202L);
        var request = mock(PartitionedCache.BackupLockRequest.class);
        when(request.getCacheId()).thenReturn(1L);
        when(request.getPartition()).thenReturn(7);
        when(request.getKey()).thenReturn(key);
        var decoder = com.tangosol.persistence.CachePersistenceHelper.instantiatePersistenceVisitor(f.visitor);
        org.mockito.Mockito.doAnswer(call ->
            {
            decoder.visit(call.getArgument(0), call.getArgument(1), Binary.EMPTY);
            return null;
            }).when(f.store).erase(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(), isNull());
        org.mockito.Mockito.doCallRealMethod().when(f.service).onBackupLockRequest(request);

        f.service.onBackupLockRequest(request);

        assertTrue(leases.isEmpty());
        verify(f.visitor).visitLock(1L, key, 202L, 42L);
        // a repeated unlock has no registered lease and must not erase twice
        f.service.onBackupLockRequest(request);
        verify(f.store).erase(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(), isNull());
        }

    @Test
    public void shouldIgnoreBackupUnlockWithoutRegisteredLease()
        {
        MetadataFixture f = new MetadataFixture();
        Storage storage = mock(Storage.class);
        when(storage.isPersistent()).thenReturn(true);
        when(storage.getBackupLeaseMap()).thenReturn(new HashMap<>());
        when(f.service.getKnownStorage(1L)).thenReturn(storage);
        when(f.control.getPersistentBackupStore()).thenReturn(f.store);
        var request = mock(PartitionedCache.BackupLockRequest.class);
        when(request.getCacheId()).thenReturn(1L);
        when(request.getPartition()).thenReturn(7);
        when(request.getKey()).thenReturn(binary("absent"));
        org.mockito.Mockito.doCallRealMethod().when(f.service).onBackupLockRequest(request);

        f.service.onBackupLockRequest(request);

        verifyNoInteractions(f.store);
        }

    @Test
    public void shouldDeferContextFreeIndexRequestWithoutResponding()
        {
        var f = new IndexRecoveryFixture();
        Storage storage = mock(Storage.class);
        var request = mock(PartitionedCache.IndexRequest.class);
        var response = mock(PartitionedCache.Response.class);
        when(f.service.instantiateMessage("Response")).thenReturn(response);
        when(f.service.validateRequestForStorage(request, response, false)).thenReturn(storage);
        org.mockito.Mockito.doCallRealMethod().when(f.service).onIndexRequest(request);

        f.service.onIndexRequest(request);

        verifyNoInteractions(storage);
        verify(f.service, org.mockito.Mockito.never()).post(response);
        org.mockito.Mockito.doNothing().when(f.service).onIndexRequest(request);
        when(f.control.isRecovering()).thenReturn(false);
        f.service.drainRecoveryIndexRequests();
        verify(f.service, org.mockito.Mockito.times(2)).onIndexRequest(request);
        }

    @Test
    public void shouldPreserveQueuedAddRemoveOrderAfterRecovery()
        {
        var f = new IndexRecoveryFixture();
        var add = mock(PartitionedCache.IndexRequest.class);
        var remove = mock(PartitionedCache.IndexRequest.class);
        when(add.isAdd()).thenReturn(true);
        when(remove.isAdd()).thenReturn(false);
        assertTrue(f.service.deferIndexRequestForRecovery(add));
        when(f.control.isRecovering()).thenReturn(false);
        // requests arriving before the queue drains must not overtake it
        assertTrue(f.service.deferIndexRequestForRecovery(remove));

        f.service.drainRecoveryIndexRequests();

        var order = org.mockito.Mockito.inOrder(f.service);
        order.verify(f.service).onIndexRequest(add);
        order.verify(f.service).onIndexRequest(remove);
        f.service.drainRecoveryIndexRequests();
        verify(f.service).onIndexRequest(add);
        verify(f.service).onIndexRequest(remove);
        }

    @Test
    public void shouldRetainInternalIndexRequestUntilRecoveryCompletes()
        {
        var f = new IndexRecoveryFixture();
        var request = mock(PartitionedCache.IndexRequest.class);
        assertTrue(f.service.deferIndexRequestForRecovery(request));
        f.service.drainRecoveryIndexRequests();
        verify(f.service, org.mockito.Mockito.never()).onIndexRequest(request);
        when(f.control.isRecovering()).thenReturn(false);
        f.service.drainRecoveryIndexRequests();
        verify(f.service).onIndexRequest(request);
        }

    @Test
    public void shouldNotDeferIndexRequestWhenRecoveryIsComplete()
        {
        var f = new IndexRecoveryFixture();
        when(f.control.isRecovering()).thenReturn(false);
        assertFalse(f.service.deferIndexRequestForRecovery(mock(PartitionedCache.IndexRequest.class)));
        }

    private static class IndexRecoveryFixture
        {
        final PartitionedCache service = mock(PartitionedCache.class);
        final PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);

        IndexRecoveryFixture()
            {
            var parts = new com.tangosol.net.partition.PartitionSet(17); parts.add(7);
            when(service.calculatePartitionSet(null, 0)).thenReturn(parts);
            when(service.getPartitionControl(7)).thenReturn(control);
            when(control.isRecovering()).thenReturn(true);
            org.mockito.Mockito.doCallRealMethod().when(service).hasRecoveringIndexPartitions();
            org.mockito.Mockito.doCallRealMethod().when(service).drainRecoveryIndexRequests();
            org.mockito.Mockito.doCallRealMethod().when(service).deferIndexRequestForRecovery(org.mockito.ArgumentMatchers.any());
            }
        }

    private static com.tangosol.coherence.component.net.Member member(int id)
        {
        var member = mock(com.tangosol.coherence.component.net.Member.class);
        when(member.getId()).thenReturn(id);
        return member;
        }

    private static com.tangosol.coherence.component.net.Lease lease(Binary key, int id, long thread)
        {
        var lease = mock(com.tangosol.coherence.component.net.Lease.class);
        when(lease.getResourceKey()).thenReturn(key);
        when(lease.getHolderId()).thenReturn(id);
        when(lease.getHolderThreadId()).thenReturn(thread);
        return lease;
        }

    private static class MetadataFixture
        {
        final PartitionedCache service = mock(PartitionedCache.class);
        final PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        final com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet members =
                mock(com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet.class);
        final PersistentStore<com.tangosol.io.ReadBuffer> store = mock(PersistentStore.class);
        final com.tangosol.persistence.CachePersistenceHelper.Visitor visitor =
                mock(com.tangosol.persistence.CachePersistenceHelper.Visitor.class);
        final Object token = new Object();
        final MetadataStorage storage = new MetadataStorage(service);

        MetadataFixture()
            {
            when(service.getPartitionControl(7)).thenReturn(control);
            when(service.isBackupPersistence()).thenReturn(true);
            when(service.getServiceMemberSet()).thenReturn(members);
            when(control.ensureOpenPersistentStore(null, false, true)).thenReturn(store);
            when(store.begin()).thenReturn(token);
            var decoder = com.tangosol.persistence.CachePersistenceHelper.instantiatePersistenceVisitor(visitor);
            org.mockito.Mockito.doAnswer(call ->
                {
                decoder.visit(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                return null;
                }).when(store).store(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.same(token));
            }
        }

    private static class MetadataStorage extends Storage
        {
        private final PartitionedCache service;

        MetadataStorage(PartitionedCache service)
            {
            super(null, null, false);
            this.service = service;
            setPersistent(true);
            }

        public PartitionedCache getService() { return service; }
        public long getCacheId() { return 1L; }

        void moveMetadata(int partition, Map source, Map target, String kind)
            {
            moveData(partition, source, target, kind);
            }
        }

    // ----- helper methods -------------------------------------------------

    private static TestStorage newPersistentStorage()
        {
        TestStorage storage = new TestStorage();
        storage.setPersistentForTest(true);
        return storage;
        }

    private static Binary binary(String sValue)
        {
        return new Binary(sValue.getBytes(StandardCharsets.UTF_8));
        }

    // ----- helper classes -------------------------------------------------

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static class TestPartitionedCache
            extends PartitionedCache
        {
        TestPartitionedCache(Storage storage, PartitionControl control)
            {
            super(null, null, false);

            m_storage = storage;
            m_control = control;
            }

        boolean shouldPersistBackupFor(Storage storage)
            {
            return shouldPersistBackup(storage);
            }

        void persistBackupEntries(long lCacheId, Map mapEntries)
            {
            persistBackup(lCacheId, mapEntries);
            }

        @Override
        public Storage getKnownStorage(long lCacheId)
            {
            return m_storage;
            }

        @Override
        public PartitionControl getPartitionControl(int nPartition)
            {
            return m_control;
            }

        @Override
        public Map splitKeysByPartition(Iterator iterKeys)
            {
            Map mapByPartition = new HashMap();
            Set setKeys        = new HashSet();

            while (iterKeys.hasNext())
                {
                setKeys.add(iterKeys.next());
                }

            mapByPartition.put(Integer.valueOf(0), setKeys);
            return mapByPartition;
            }

        private final Storage          m_storage;
        private final PartitionControl m_control;
        }

    @Test
    public void shouldPersistGlobalIndexAddsAndRemovesToJournalBackups()
        {
        GlobalFixture f = new GlobalFixture();
        f.storage.index(true);
        verify(f.store).store(eq(-3L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        var order = org.mockito.Mockito.inOrder(f.control, f.store);
        order.verify(f.control).ensureBackupPersistentExtent(1L);
        order.verify(f.store).store(eq(-3L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        f.storage.index(false);
        verify(f.store).erase(eq(-3L), org.mockito.ArgumentMatchers.any(), isNull());
        verify(f.control, org.mockito.Mockito.never()).ensurePersistentExtent(1L);
        }

    @Test
    public void shouldPersistGlobalTriggerAndContinuousDefinitionChangesToJournalBackups()
        {
        GlobalFixture f = new GlobalFixture();
        var trigger = new com.tangosol.util.filter.FilterTrigger(com.tangosol.util.filter.AlwaysFilter.INSTANCE());
        f.storage.persistTriggerRegistration(f.storage.parts, trigger, true);
        f.storage.persistTriggerRegistration(f.storage.parts, trigger, false);
        verify(f.store).store(eq(-4L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        verify(f.store).erase(eq(-4L), org.mockito.ArgumentMatchers.any(), isNull());
        f.storage.definition(true);
        f.storage.definition(false);
        verify(f.store).store(eq(-5L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        verify(f.store).erase(eq(-5L), org.mockito.ArgumentMatchers.any(), isNull());
        }

    @Test
    public void shouldNotPersistGlobalRegistrationOnUnrelatedOrNonJournalBackup()
        {
        GlobalFixture unrelated = new GlobalFixture();
        when(unrelated.service.isBackupOwner(0)).thenReturn(false);
        unrelated.storage.index(true);
        verifyNoInteractions(unrelated.control, unrelated.store);

        GlobalFixture otherBackend = new GlobalFixture();
        when(otherBackend.persistence.getBackupManager()).thenReturn(mock(com.oracle.coherence.persistence.PersistenceManager.class));
        otherBackend.storage.index(true);
        verifyNoInteractions(otherBackend.control, otherBackend.store);
        }

    @Test
    public void shouldNotRegisterMetadataForDestroyedBackupCache()
        {
        GlobalFixture f = new GlobalFixture();
        when(f.control.ensureBackupPersistentExtent(1L)).thenReturn(false);
        f.storage.index(true);
        verifyNoInteractions(f.store);
        }

    @Test
    public void shouldKeepPrimaryMetadataPersistenceAndEnsureEmptyTriggerCache()
        {
        GlobalFixture f = new GlobalFixture();
        f.storage.parts.add(0);
        f.storage.index(true);
        var trigger = new com.tangosol.util.filter.FilterTrigger(com.tangosol.util.filter.AlwaysFilter.INSTANCE());
        f.storage.persistTriggerRegistration(f.storage.parts, trigger, true);
        verify(f.control, org.mockito.Mockito.times(2)).ensurePersistentExtent(1L);
        verify(f.control, org.mockito.Mockito.never()).ensureBackupPersistentExtent(1L);
        verify(f.store).store(eq(-3L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        verify(f.store).store(eq(-4L), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), isNull());
        }

    private static class GlobalFixture
        {
        final PartitionedCache service = mock(PartitionedCache.class);
        final PartitionedCache.PartitionControl control = mock(PartitionedCache.PartitionControl.class);
        final com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PersistenceControl
                persistence = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PersistenceControl.class);
        final PersistentStore store = mock(PersistentStore.class);
        final GlobalStorage storage = new GlobalStorage(service);

        GlobalFixture()
            {
            when(store.isOpen()).thenReturn(true);
            when(service.getPartitionCount()).thenReturn(17);
            when(service.getSerializer()).thenReturn(new com.tangosol.io.DefaultSerializer());
            when(service.isBackupPersistence()).thenReturn(true);
            when(service.isBackupOwner(0)).thenReturn(true);
            when(service.getPersistenceControl()).thenReturn(persistence);
            when(persistence.getBackupManager()).thenReturn(mock(com.tangosol.persistence.journal.JournalPersistenceManager.class));
            when(service.getPartitionControl(0)).thenReturn(control);
            when(control.ensureOpenPersistentStore(null, true, true)).thenReturn(store);
            when(control.ensureOpenPersistentStore(null, true, false)).thenReturn(store);
            when(control.ensureBackupPersistentExtent(1L)).thenReturn(true);
            }
        }

    private static class GlobalStorage extends Storage
        {
        final PartitionedCache service;
        final com.tangosol.net.partition.PartitionSet parts = new com.tangosol.net.partition.PartitionSet(17);

        GlobalStorage(PartitionedCache service)
            {
            super(null, null, false);
            this.service = service;
            setPersistent(true);
            }

        @Override public PartitionedCache getService() { return service; }
        @Override public long getCacheId() { return 1L; }

        void index(boolean add)
            {
            persistIndexRegistration(parts, com.tangosol.util.extractor.IdentityExtractor.INSTANCE, null, add);
            }

        void definition(boolean add)
            {
            persistContinuousAggregationRegistration(parts,
                    new com.tangosol.internal.net.ContinuousAggregationDefinition(
                            null, new com.tangosol.util.aggregator.Count()), add);
            }
        }

    private static class TestStorage
            extends Storage
        {
        TestStorage()
            {
            super(null, null, false);
            }

        void setPersistentForTest(boolean fPersistent)
            {
            setPersistent(fPersistent);
            }

        void setBackupMapForTest(Map mapBackup)
            {
            setBackupMap(mapBackup);
            }
        }

    private static class PersistentBackupMap
            extends HashMap
            implements PersistentBackingMap
        {
        }
    }
