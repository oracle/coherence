/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.common.collections.AbstractStableIterator;

import com.oracle.coherence.persistence.PersistentStore;
import com.oracle.coherence.persistence.PersistentStore.Visitor;

import com.tangosol.internal.util.Materializations;
import com.tangosol.internal.util.PartitionedCacheComponent;

import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.internal.net.cache.CompressionStatistics;

import com.tangosol.io.ReadBuffer;

import com.tangosol.net.PartitionedService;

import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.SafePersistenceWrappers;
import com.tangosol.persistence.journal.JournalKeyMetadata.Operation;

import com.tangosol.util.Binary;
import com.tangosol.util.LongArray;
import com.tangosol.util.SparseArray;

import java.util.AbstractMap;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * A {@link Map} facade over a journal persistent store.
 * <p>
 * This map is used for {@code <journal-scheme>} primary storage, so the map
 * itself is the durable representation of the cache data. Service-level
 * persistence must therefore bypass the legacy side-channel for these
 * mutations; each logical update is durably recorded exactly once in the
 * journal store rather than once in the map and again in a separate
 * persistence path.
 * <p>
 * Recovery may re-apply journal-backed {@code put}/{@code remove} operations
 * while rebuilding service state. Those operations must remain idempotent
 * with respect to already-persisted journal contents so replay, restart, or
 * ownership transitions converge on the same final data set without double
 * writing.
 *
 * @author Aleks Seovic  2026.04.02
 * @since 26.04
 */
public class JournalBackingMap
        extends AbstractMap<Binary, Binary>
        implements PersistentBackingMap
    {
    @Override
    public Binary get(Object oKey)
        {
        if (!(oKey instanceof Binary))
            {
            return null;
            }

        if (m_compressionStatistics != null)
            {
            StoredValue value = getStored((Binary) oKey);
            return value == null ? null : value.logical();
            }
        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return null;
            }

        return (Binary) store.load(m_lExtentId, (Binary) oKey);
        }

    @Override
    public Binary put(Binary key, Binary value)
        {
        PersistentStore<ReadBuffer> store = resolveStore(true);
        if (store == null)
            {
            return null;
            }

        long   lExtentId = m_lExtentId;
        Binary binPrev   = store.containsExtent(lExtentId)
                ? (Binary) store.load(lExtentId, key)
                : null;

        store.ensureExtent(lExtentId);
        ensureCacheMetadata(store);
        store.store(lExtentId, key, value, null);
        signalFirstWrite();
        sealStore(store);

        return binPrev;
        }

    /**
     * Write the updates for this partition and extent in one synchronous batch.
     * Unlike put, putAll does not return the previous values.
     */
    @Override
    public void putAll(Map<? extends Binary, ? extends Binary> map)
        {
        putAllStored(map);
        }

    void putAllStored(Map<? extends Binary, ?> map)
        {
        if (map.isEmpty())
            {
            return;
            }

        PersistentStore<ReadBuffer> store = resolveStore(true);
        if (store == null)
            {
            return;
            }

        long lExtentId = m_lExtentId;
        store.ensureExtent(lExtentId);
        ensureCacheMetadata(store);

        Object token = store.begin();
        try
            {
            for (Entry<? extends Binary, ?> entry : map.entrySet())
                {
                store.store(lExtentId, entry.getKey(), JournalPersistenceManager.forStore(store, entry.getValue()), token);
                }
            }
        catch (RuntimeException | Error e)
            {
            store.abort(token);
            throw e;
            }

        store.commit(token);
        signalFirstWrite();
        sealStore(store);
        }

    /**
     * Fabricated map events may precede the write that creates the extent.
     * Retry an eager attach only after data is visible. Reconciliation skips
     * partitions already scanned and never captures a key or a value here.
     */
    private void signalFirstWrite()
        {
        if (m_pendingRefresh != null)
            {
            synchronized (this)
                {
                Materializations.Refresh refresh = m_pendingRefresh;
                if (refresh != null)
                    {
                    m_pendingRefresh = null;
                    refresh.reconcile();
                    }
                }
            }
        }

    @Override
    public Binary remove(Object key)
        {
        PersistentStore<ReadBuffer> store = resolveStore(true);
        if (store == null || !(key instanceof Binary) || !store.containsExtent(m_lExtentId))
            {
            return null;
            }

        Binary binKey  = (Binary) key;
        Binary binPrev = (Binary) store.load(m_lExtentId, binKey);
        if (binPrev != null)
            {
            store.erase(m_lExtentId, binKey, null);
            sealStore(store);
            }

        return binPrev;
        }

    @Override
    public boolean containsKey(Object key)
        {
        if (!(key instanceof Binary binKey))
            {
            return false;
            }

        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return false;
            }

        // only probe the capability here; dispatch through the original wrapper
        if (!(SafePersistenceWrappers.unwrap(store) instanceof JournalPersistenceManager.JournalPersistentStore))
            {
            return store.load(m_lExtentId, binKey) != null;
            }

        JournalKeyMetadata request = new JournalKeyMetadata(m_lExtentId, Operation.CONTAINS, binKey);
        store.iterate(request);
        return request.m_cKeys != 0;
        }

    @Override
    public int size()
        {
        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return 0;
            }

        JournalKeyMetadata request = new JournalKeyMetadata(m_lExtentId, Operation.SIZE);
        store.iterate(request);
        return request.m_cKeys;
        }

    @Override
    public boolean isEmpty()
        {
        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return true;
            }

        JournalKeyMetadata request = new JournalKeyMetadata(m_lExtentId, Operation.EMPTY);
        store.iterate(request);
        return request.m_cKeys == 0;
        }

    @Override
    public Set<Binary> keySet()
        {
        return f_setKeys;
        }

    /**
     * A live view with a detached snapshot per traversal. Mutations must
     * go through the map, including partition-splitting blind removes.
     */
    private final Set<Binary> f_setKeys = new KeySet();

    private class KeySet extends AbstractSet<Binary>
        {
        @Override
        public int size()
            {
            return JournalBackingMap.this.size();
            }

        @Override
        public boolean isEmpty()
            {
            return JournalBackingMap.this.isEmpty();
            }

        @Override
        public boolean contains(Object key)
            {
            return containsKey(key);
            }

        @Override
        public boolean remove(Object key)
            {
            return key instanceof Binary && JournalBackingMap.this.remove(key) != null;
            }

        @Override
        public void clear()
            {
            JournalBackingMap.this.clear();
            }

        @Override
        public Object[] toArray()
            {
            PersistentStore<ReadBuffer> store = resolveStoreForRead();
            if (!isReadableStore(store))
                {
                return JournalKeyMetadata.EMPTY_KEYS;
                }

            JournalKeyMetadata request = new JournalKeyMetadata(m_lExtentId, Operation.KEYS);
            store.iterate(request);
            return request.keys();
            }

        @Override
        public <T> T[] toArray(T[] a)
            {
            return Arrays.asList(toArray()).toArray(a);
            }

        @Override
        public Iterator<Binary> iterator()
            {
            Object[] aoKeys = toArray();
            return new AbstractStableIterator<>()
                {
                @Override
                protected void advance()
                    {
                    if (m_iNext < aoKeys.length)
                        {
                        setNext((Binary) aoKeys[m_iNext++]);
                        }
                    }

                @Override
                protected void remove(Binary binKey)
                    {
                    KeySet.this.remove(binKey);
                    }

                private int m_iNext;
                };
            }
        }

    @Override
    public Set<Entry<Binary, Binary>> entrySet()
        {
        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return Collections.emptySet();
            }

        Set<Entry<Binary, Binary>> setEntries = new LinkedHashSet<>();
        iterateExtent(store, m_lExtentId, (lExtentId, key, value) ->
            {
            setEntries.add(new SimpleImmutableEntry<>(key.toBinary(), value.toBinary()));
            return true;
            });
        return setEntries;
        }

    @Override
    public void clear()
        {
        PersistentStore<ReadBuffer> store = resolveStore(true);
        if (store != null && store.containsExtent(m_lExtentId))
            {
            store.truncateExtent(m_lExtentId);
            sealStore(store);
            }
        }

    /** A single-key request that preserves safe wrappers and store lifecycle locks. */
    static final class Lookup implements Visitor<ReadBuffer>
        {
        Lookup(long extent, Binary key)
            {
            this.extent = extent;
            this.key = key;
            }

        public boolean visit(long id, ReadBuffer key, ReadBuffer value)
            {
            throw new IllegalStateException("Physical lookup requires a journal store");
            }

        final long extent;
        final Binary key;
        StoredValue value;
        }

    StoredValue getStored(Binary key)
        {
        var store = resolveStoreForRead();
        if (!isReadableStore(store))
            {
            return null;
            }
        Lookup lookup = new Lookup(m_lExtentId, key);
        store.iterate(lookup);
        return lookup.value == null || m_compressionStatistics == null
                ? lookup.value : lookup.value.withStatistics(m_compressionStatistics);
        }

    void eraseStored(Binary key)
        {
        var store = resolveStore(true);
        if (store != null && store.containsExtent(m_lExtentId))
            {
            store.erase(m_lExtentId, key, null);
            sealStore(store);
            }
        }

    /** Internal backup view. No cache API exposes these values to callers. */
    public class StoredBackup extends AbstractMap<Binary, Object>
        {
        @Override
        public int size()
            {
            return JournalBackingMap.this.size();
            }

        @Override
        public boolean containsKey(Object key)
            {
            return JournalBackingMap.this.containsKey(key);
            }

        @Override
        public Set<Binary> keySet()
            {
            return f_storedKeys;
            }

        // keep both direct and iterator removals on the stored representation
        private final Set<Binary> f_storedKeys = new KeySet()
            {
            @Override
            public boolean remove(Object key)
                {
                return key instanceof Binary && StoredBackup.this.remove(key) != null;
                }
            };

        @Override
        public void clear()
            {
            JournalBackingMap.this.clear();
            }

        @Override
        public Object get(Object key)
            {
            StoredValue value = getStored((Binary) key);
            return value == null || value.isCompressed() ? value : value.binary();
            }

        @Override
        public Object put(Binary key, Object value)
            {
            Object old = get(key);
            putAllStored(Collections.singletonMap(key, value));
            return old;
            }

        @Override
        public void putAll(Map<? extends Binary, ?> values)
            {
            putAllStored(values);
            }

        @Override
        public Object remove(Object key)
            {
            Object old = get(key);
            if (old != null)
                {
                eraseStored((Binary) key);
                }
            return old;
            }

        @Override
        public Set<Entry<Binary, Object>> entrySet()
            {
            return entries(false);
            }

        /**
         * Preserve an existing raw decision on promotion. A bare Binary would
         * otherwise enter the primary's write policy as a new user value.
         * Keep the ordinary backup map view unchanged for delta processing.
         */
        public Iterator<Entry<Binary, Object>> promotionIterator()
            {
            return entries(true).iterator();
            }

        private Set<Entry<Binary, Object>> entries(boolean promotion)
            {
            var store = resolveStoreForRead();
            Set<Entry<Binary, Object>> entries = new LinkedHashSet<>();
            if (isReadableStore(store))
                {
                store.iterate(new JournalPersistenceManager.StoredVisitor()
                    {
                    public boolean visitExtent(long extent)
                        {
                        return extent == m_lExtentId;
                        }

                    public boolean visit(long id, ReadBuffer key, ReadBuffer value)
                        {
                        return entries.add(new SimpleImmutableEntry<>(key.toBinary(), value.toBinary()));
                        }

                    public boolean visitStored(long id, Binary key, StoredValue value)
                        {
                        // Empty backup markers still need the ordinary erase handling.
                        boolean stored = value.isCompressed() || (promotion && value.binary().length() != 0);
                        return entries.add(new SimpleImmutableEntry<>(key, stored ? value : value.binary()));
                        }
                    });
                }
            return entries;
            }

        public JournalBackingMap journal()
            {
            return JournalBackingMap.this;
            }
        }
    /**
     * Bind only to the actual primary journal, through the store's normal
     * lifecycle wrapper. Do not install a listener on a fallback store.
     */
    public boolean observeMaterializations(Materializations state)
        {
        return observeMaterializations(state, null);
        }

    /** Arm an eager retry before checking for an extent, so the first write cannot be missed. */
    public synchronized boolean observeMaterializations(Materializations state, Materializations.Refresh refresh)
        {
        PersistentStore<ReadBuffer> store = resolveStoreForRead();
        if (!m_fBackup && refresh != null && !state.retired() && !isReadableStore(store))
            {
            // publish before rechecking: a commit that saw no waiter is now visible
            m_pendingRefresh = refresh;
            store = resolveStoreForRead();
            }
        if (m_fBackup || state.retired() || !isReadableStore(store)
                || !(SafePersistenceWrappers.unwrap(store) instanceof JournalPersistenceManager.JournalPersistentStore))
            {
            return false;
            }
        JournalKeyMetadata request = new JournalKeyMetadata(m_lExtentId, Operation.OBSERVE);
        request.observer = state;
        store.iterate(request);
        if (request.attached && store == m_store)
            {
            m_observer = state;
            signalFirstWrite();
            return true;
            }
        state.retire(false);
        return false;
        }

    /**
     * Check the active store binding before a scan or snapshot, without
     * reading a value. Extent retirement is signalled by the observer.
     */
    public boolean isObserving(Materializations state)
        {
        PersistentStore<ReadBuffer> store = m_store;
        return state == m_observer && store != null && store.isOpen()
                && (m_service == null || m_service.getPersistentStore(m_nPartition) == store)
                && !state.retired();
        }

    private void retireObserver()
        {
        Materializations observer = m_observer;
        if (observer != null)
            {
            observer.retire();
            m_observer = null;
            }
        }

    private volatile Materializations m_observer;
    private volatile Materializations.Refresh m_pendingRefresh;

    public void setStore(PersistentStore<ReadBuffer> store)
        {
        retireObserver();
        m_store = store;
        m_pendingRefresh = null;
        m_fMetadataEnsured = false;
        m_fStoreSealed = false;
        }

    public PersistentStore<ReadBuffer> getStore()
        {
        return m_store;
        }

    public void setPartitionedCacheService(PartitionedCacheComponent service)
        {
        retireObserver();
        m_service = service;
        }

    public void setPartition(int nPartition)
        {
        retireObserver();
        m_nPartition = nPartition;
        }

    /**
     * Configure this map to resolve the backup store rather than the active store.
     * This selector must only be set before the map resolves a store from the service.
     *
     * @param fBackup  {@code true} to resolve backup stores; {@code false} for active stores
     */
    public void setBackup(boolean fBackup)
        {
        if (m_fStoreResolved)
            {
            throw new IllegalStateException("setBackup must be called before the backing map resolves a persistent store");
            }

        m_fBackup = fBackup;
        }

    public void setExtentId(long lExtentId)
        {
        retireObserver();
        m_lExtentId = lExtentId;
        m_fMetadataEnsured = false;
        }

    public long getExtentId()
        {
        return m_lExtentId;
        }

    public void setCacheName(String sCacheName)
        {
        retireObserver();
        m_sCacheName = sCacheName;
        m_fMetadataEnsured = false;
        }

    public String getCacheName()
        {
        return m_sCacheName;
        }

    /**
     * Ensure the store metadata tracks this cache/extent mapping.
     *
     * @param store  the backing persistent store
     */
    private void ensureCacheMetadata(PersistentStore<ReadBuffer> store)
        {
        if (m_fMetadataEnsured)
            {
            return;
            }

        String sCacheName = m_sCacheName;
        long   lExtentId  = m_lExtentId;
        if (store == null || sCacheName == null || lExtentId <= 0L)
            {
            return;
            }

        LongArray<String> laCaches = store.containsExtent(CachePersistenceHelper.META_EXTENT)
                ? CachePersistenceHelper.getCacheNamesForActiveRecovery(store)
                : new SparseArray<>();

        if (!sCacheName.equals(laCaches.get(lExtentId)))
            {
            laCaches.set(lExtentId, sCacheName);
            CachePersistenceHelper.storeCacheNames(store, laCaches);
            }

        m_fMetadataEnsured = true;
        }

    /**
     * Resolve the current store for this partition.
     *
     * @return the current persistent store
     */
    private PersistentStore<ReadBuffer> resolveStore(boolean fEnsureOpen)
        {
        m_fStoreResolved = true;

        PartitionedCacheComponent service = m_service;
        if (service != null && m_nPartition >= 0)
            {
            PersistentStore<ReadBuffer> store = m_fBackup
                    ? (fEnsureOpen
                        ? service.ensureOpenBackupPersistentStore(m_nPartition)
                        : service.getBackupPersistentStore(m_nPartition))
                    : (fEnsureOpen
                        ? service.ensureOpenPersistentStore(m_nPartition)
                        : service.getPersistentStore(m_nPartition));
            if (store != null)
                {
                if (store != m_store)
                    {
                    retireObserver();
                    m_fMetadataEnsured = false;
                    m_fStoreSealed = false;
                    }
                m_store = store;
                }
        }

        return m_store;
        }

    /**
     * Resolve the current store for read access, reopening a known closed store
     * without creating a store when the partition has not yet realized one.
     *
     * @return the current persistent store
     */
    private PersistentStore<ReadBuffer> resolveStoreForRead()
        {
        PersistentStore<ReadBuffer> store = resolveStore(false);
        return store == null || store.isOpen() ? store : resolveStore(true);
        }

    /**
     * Return {@code true} iff the store can be read for this map extent.
     *
     * @param store  the store to inspect
     *
     * @return {@code true} iff this map extent is readable
     */
    private boolean isReadableStore(PersistentStore<ReadBuffer> store)
        {
        return store != null && store.isOpen() && store.containsExtent(m_lExtentId);
        }

    /**
     * Ensure the store is marked recoverable after a direct persistent-store mutation.
     *
     * @param store  the backing persistent store
     */
    private void sealStore(PersistentStore<ReadBuffer> store)
        {
        PartitionedCacheComponent service = m_service;
        if (store != null && service instanceof PartitionedService && !m_fStoreSealed)
            {
            synchronized (this)
                {
                if (!m_fStoreSealed && !service.isPartitionStoreInitializing(m_nPartition))
                    {
                    CachePersistenceHelper.seal(store, (PartitionedService) service, null);
                    m_fStoreSealed = true;
                    }
                }
            }
        }

    private PersistentStore<ReadBuffer> m_store;

    private PartitionedCacheComponent m_service;

    private int m_nPartition = -1;

    /**
     * {@code true} iff this map should resolve backup persistent stores.
     * Threading: configured during partition setup before concurrent store resolution.
     */
    private boolean m_fBackup;

    /**
     * {@code true} once this map has attempted to resolve its store from the service.
     * Threading: same single-threaded setup/first-resolution guard as the store fields above.
     */
    private boolean m_fStoreResolved;

    private long m_lExtentId;

    private String m_sCacheName;

    /** Bind direct-journal primary reads to the cache incarnation, without owning the cache. */
    void setCompressionStatistics(CompressionStatistics statistics)
        {
        m_compressionStatistics = statistics;
        }

    private CompressionStatistics m_compressionStatistics;

    /**
     * Visit all entries belonging to the supplied extent.
     *
     * @param store      the backing store
     * @param lExtentId  the extent id
     * @param visitor    the visitor to apply
     */
    private void iterateExtent(PersistentStore<ReadBuffer> store, long lExtentId, Visitor<ReadBuffer> visitor)
        {
        Visitor<ReadBuffer> filter = new Visitor<>()
            {
            @Override
            public boolean visit(long id, ReadBuffer key, ReadBuffer value)
                {
                return id != lExtentId || visitor.visit(id, key, value);
                }

            @Override
            public boolean visitExtent(long id)
                {
                return id == lExtentId && visitor.visitExtent(id);
                }
            };
        CompressionStatistics statistics = m_compressionStatistics;
        store.iterate(statistics == null ? filter : new JournalPersistenceManager.StoredVisitor()
            {
            @Override
            public boolean visit(long id, ReadBuffer key, ReadBuffer value)
                {
                return filter.visit(id, key, value);
                }

            @Override
            public boolean visitStored(long id, Binary key, StoredValue value)
                {
                return id != lExtentId || visitor.visit(id, key, value.withStatistics(statistics).logical());
                }

            @Override
            public boolean visitExtent(long id)
                {
                return filter.visitExtent(id);
                }
            });
        }

    /**
     * {@code true} once cache metadata has been written to the current store.
     */
    private volatile boolean m_fMetadataEnsured;

    /**
     * {@code true} once the current store has been sealed by this map.
     * A seal marks the initialized store, not an individual mutation, so it
     * remains valid across subsequent journal commits. The flag is reset
     * whenever store resolution selects a different store.
     */
    private volatile boolean m_fStoreSealed;

    }
