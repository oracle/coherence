/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.ExternalizableHelper;

import java.util.Map;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.MapListenerSupport;
import com.tangosol.util.ObservableMap;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Objects;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Direct binary backing map. A serialized null is a Binary; Java null means absent.
 * Reads do not take a lock. Mutations of a key and their synchronous notifications
 * are ordered by a stripe or the listener monitor. The table never calls
 * listeners from a bin lock. Nested notifications are drained in commit order
 * on the writer thread before its outermost mutation returns.
 * Only capacity is exposed to management; accesses are not counted or timed.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public final class LocalMap
        extends AbstractMap<Binary, Binary>
        implements ObservableMap<Binary, Binary>, ConcurrentMap<Binary, Binary>, CacheMetrics
    {
    /** Construct a standalone binary map. */
    public LocalMap()
        {
        this(null, 256);
        }

    /**
     * A trusted storage sink may process independent keys concurrently.
     * It must not acquire other stripes, change registrations or lifecycle,
     * or acquire locks held by another writer. Same-key removal is allowed.
     * Use addMapListener for ordinary, potentially reentrant listeners.
     *
     * @param sink     key-local storage sink or null
     * @param stripes  power of two; one serializes all writers
     */
    public LocalMap(MapListener<Binary, Binary> sink, int stripes)
        {
        m_sink = sink;
        if (stripes <= 0 || Integer.bitCount(stripes) != 1)
            {
            throw new IllegalArgumentException("Stripe count must be a power of two");
            }
        f_locks = new NotificationLock[stripes];
        for (int i = 0; i < stripes; i++)
            {
            f_locks[i] = new NotificationLock();
            }
        }

    @Override
    public Binary get(Object key)
        {
        return f_map.get(key);
        }

    @Override
    public int getUnits()
        {
        return size();
        }

    @Override
    public int size()
        {
        return f_map.size();
        }

    @Override
    public boolean containsKey(Object key)
        {
        return f_map.containsKey(key);
        }

    @Override
    public boolean containsValue(Object value)
        {
        return f_map.containsValue(value);
        }

    @Override
    public void forEach(BiConsumer<? super Binary, ? super Binary> action)
        {
        f_map.forEach(action);
        }

    // ----- mutations ------------------------------------------------------

    @Override
    public Binary put(Binary key, Binary value)
        {
        Objects.requireNonNull(value);
        return ordered(key, () -> write(key, value));
        }

    @Override
    public Binary remove(Object key)
        {
        return Objects.requireNonNull(key) instanceof Binary binary
                ? ordered(binary, () -> containsKey(binary) ? write(binary, null) : null)
                : null;
        }

    // keep remappers outside locks and retry comparisons against the current value
    @Override
    public Binary compute(Binary key, BiFunction<? super Binary, ? super Binary, ? extends Binary> function)
        {
        Objects.requireNonNull(function);
        while (true)
            {
            Binary old   = f_map.get(key);
            Binary value = function.apply(key, old);
            if (old == null)
                {
                if (value == null || putIfAbsent(key, value) == null)
                    {
                    return value;
                    }
                }
            else if (value == null ? remove(key, old) : replace(key, old, value))
                {
                return value;
                }
            }
        }

    @Override
    public Binary computeIfAbsent(Binary key, Function<? super Binary, ? extends Binary> function)
        {
        Objects.requireNonNull(function);
        Binary old = f_map.get(key);
        if (old != null)
            {
            return old;
            }
        Binary value = function.apply(key);
        if (value == null)
            {
            return null;
            }
        old = putIfAbsent(key, value);
        return old == null ? value : old;
        }

    @Override
    public Binary computeIfPresent(Binary key, BiFunction<? super Binary, ? super Binary, ? extends Binary> function)
        {
        Objects.requireNonNull(function);
        return compute(key, (k, old) -> old == null ? null : function.apply(k, old));
        }

    @Override
    public Binary merge(Binary key, Binary value, BiFunction<? super Binary, ? super Binary, ? extends Binary> function)
        {
        Objects.requireNonNull(value);
        Objects.requireNonNull(function);
        return compute(key, (k, old) -> old == null ? value : function.apply(old, value));
        }

    @Override
    public void replaceAll(BiFunction<? super Binary, ? super Binary, ? extends Binary> function)
        {
        Objects.requireNonNull(function);
        f_map.forEach((key, value) ->
            {
            while (!replace(key, value, function.apply(key, value)) && (value = f_map.get(key)) != null)
                {
                // retry with the latest value
                }
            });
        }

    @Override
    public Binary putIfAbsent(Binary key, Binary value)
        {
        Objects.requireNonNull(value);
        return ordered(key, () ->
            {
            Binary old = f_map.get(key);
            return old == null ? write(key, value) : old;
            });
        }

    @Override
    public Binary replace(Binary key, Binary value)
        {
        Objects.requireNonNull(value);
        return ordered(key, () -> containsKey(key) ? write(key, value) : null);
        }

    @Override
    public boolean replace(Binary key, Binary old, Binary value)
        {
        Objects.requireNonNull(old);
        Objects.requireNonNull(value);
        return ordered(key, () -> old.equals(f_map.get(key)) && write(key, value) != null);
        }

    @Override
    public boolean remove(Object key, Object value)
        {
        Objects.requireNonNull(value);
        return Objects.requireNonNull(key) instanceof Binary binary && value instanceof Binary old
                && ordered(binary, () -> old.equals(f_map.get(binary)) && write(binary, null) != null);
        }

    @Override
    public void putAll(Map<? extends Binary, ? extends Binary> values)
        {
        // Validate a stable local batch before the first mapping is committed.
        Map<Binary, Binary> copy = new java.util.LinkedHashMap<>();
        values.forEach((key, value) ->
            {
            Objects.requireNonNull(key);
            validateValue(Objects.requireNonNull(value));
            copy.put(key, value);
            });
        copy.forEach(this::put);
        }

    /** Reject expiry decorations on direct, transfer and recovery writes. */
    public static void validateValue(Binary value)
        {
        if (value != null && ExternalizableHelper.decodeExpiry(value) > 0L)
            {
            throw new IllegalArgumentException("LocalMap does not support entry expiry");
            }
        }

    /** Only called under the mutation boundary after all conditions succeed. */
    private Binary write(Binary key, Binary value)
        {
        validateValue(value);
        if (m_observer != null)
            {
            m_observer.invalidate(key);
            }
        Binary old = value == null ? f_map.remove(key) : f_map.put(key, value);
        fire(key, old, value);
        return old;
        }

    @Override
    public void clear()
        {
        clear(false);
        }

    /** Discard the contents without individual delete notifications. */
    public void truncate()
        {
        clear(true);
        }

    private synchronized void clear(boolean silent)
        {
        lockAll();
        try
            {
            if (m_observer != null)
                {
                m_observer.retire();
                m_observer = null;
                }
            if (silent || (m_sink == null && !m_serial))
                {
                f_map.clear();
                return;
                }

            // snapshot all deletions before a callback can reinsert a key
            f_map.forEach((k, v) -> enqueue(new MapEvent<>(this, MapEvent.ENTRY_DELETED, k, v, null)));
            f_map.clear();
            if (!m_dispatching && m_pending != null)
                {
                dispatch(m_pending.remove());
                }
            }
        finally
            {
            unlockAll();
            }
        }

    // ----- materialization boundary ----------------------------------------

    /**
     * Fetch after reservation and before conversion. No new fill may read
     * bytes between a writer's invalidate and the corresponding commit.
     */
    public Binary readMaterializationValue(Binary key)
        {
        return ordered(key, () -> get(key), false);
        }

    /** Attach exactly one live observer, idempotently by identity. */
    public synchronized boolean observeMaterializations(MaterializationObserver observer)
        {
        lockAll();
        try
            {
            if (observer.retired())
                {
                return false;
                }
            if (m_observer == null || m_observer.retired())
                {
                m_observer = observer;
                }
            return m_observer == observer;
            }
        finally
            {
            unlockAll();
            }
        }

    /** Detach only this lifetime. An old fill must not publish after return. */
    public synchronized void stopObservingMaterializations(MaterializationObserver observer)
        {
        Objects.requireNonNull(observer);
        lockAll();
        try
            {
            if (m_observer == observer)
                {
                observer.retire();
                m_observer = null;
                }
            }
        finally
            {
            unlockAll();
            }
        }

    /**
     * Read Storage's submitted version after notifications for values observed
     * before this call have completed. This is a read-completion barrier, not
     * a snapshot or an exclusion boundary for subsequent mutations. The version
     * supplier must only read the version, never mutate the map or acquire
     * external locks.
     *
     * Lock order is lifecycle monitor, then at most one stripe at a time.
     * Idle stripes need only a volatile pending-state read; busy stripes are
     * acquired and immediately released. Normal writers still take only
     * their key's stripe. New writes to drained stripes can proceed while
     * this call waits for other stripes, including during the version read.
     * Callers must not hold an EntryStatus, partition monitor, index lock or
     * another lock needed by a callback.
     * Logical invocation entry locks and entered partition gates are not such
     * monitors: notification records events without waiting for those locks.
     *
     * This fences callback completion, not deferred transfer actions or index
     * publication. Storage's partition and committed-version protocols still
     * govern those. Reentry from a mutation/notification is rejected before
     * taking the lifecycle monitor, avoiding a stripe-to-monitor inversion.
     *
     * @param version  a side-effect-free submitted-version read
     *
     * @return the submitted version at the completed-notification boundary
     */
    public long getNotificationVersion(LongSupplier version)
        {
        Objects.requireNonNull(version);
        if (!m_serial || Thread.holdsLock(this))
            {
            for (NotificationLock lock : f_locks)
                {
                if (lock.isHeldByCurrentThread())
                    {
                    throw new IllegalStateException("Notification barrier cannot run within a mutation");
                    }
                }
            }
        synchronized (this)
            {
            if (m_dispatching)
                {
                throw new IllegalStateException("Notification barrier cannot run within a notification");
                }
            if (m_serial)
                {
                // registration drained all stripes before publishing the permanent mode
                return version.getAsLong();
                }
            for (NotificationLock lock : f_locks)
                {
                // a value read precedes this check; its mutation acquired this
                // lock and published pending before the value; false is published
                // only after the outermost notification, or before a later mutation
                if (lock.m_pending)
                    {
                    lock.lockRead();
                    lock.unlockRead();
                    }
                }
            return version.getAsLong();
            }
        }

    /**
     * Install Storage's trusted key-local listener before exposing the empty map.
     * Lifecycle changes drain all writers; ordinary listener registrations retain
     * their permanent monitor-based fallback.
     *
     * @param listener  the Storage listener
     */
    public synchronized void attachStorageListener(MapListener<Binary, Binary> listener)
        {
        Objects.requireNonNull(listener);
        lockAll();
        try
            {
            if (m_sink == listener)
                {
                return;
                }
            if (m_sink != null || !isEmpty())
                {
                throw new IllegalStateException("Storage listener requires an empty, unattached map");
                }
            m_sink = listener;
            }
        finally
            {
            unlockAll();
            }
        }

    /**
     * Drain and detach only the specified Storage lifetime. A stale release
     * cannot remove a subsequent listener.
     *
     * @param listener  the listener to detach
     */
    public synchronized void detachStorageListener(MapListener<Binary, Binary> listener)
        {
        Objects.requireNonNull(listener);
        lockAll();
        try
            {
            if (m_sink == listener)
                {
                m_sink = null;
                }
            }
        finally
            {
            unlockAll();
            }
        }

    // ----- ordering and event delivery -------------------------------------

    /**
     * First registration of an arbitrary listener switches permanently to
     * the reentrant lifecycle monitor. It can now write any key without
     * acquiring two stripes in opposite orders. A writer that sampled the
     * previous mode must recheck inside its stripe and release it before
     * acquiring the monitor. Lifecycle order: monitor, then all stripes.
     */
    private <T> T ordered(Binary key, Supplier<T> operation)
        {
        return ordered(key, operation, true);
        }

    private <T> T ordered(Binary key, Supplier<T> operation, boolean notify)
        {
        Objects.requireNonNull(key);
        if (!m_serial)
            {
            int hash = key.hashCode();
            NotificationLock lock = f_locks[(hash ^ (hash >>> 16)) & (f_locks.length - 1)];
            if (notify)
                {
                lock.lock();
                }
            else
                {
                lock.lockRead();
                }
            try
                {
                if (!m_serial)
                    {
                    return operation.get();
                    }
                }
            finally
                {
                if (notify)
                    {
                    lock.unlock();
                    }
                else
                    {
                    lock.unlockRead();
                    }
                }
            }
        synchronized (this)
            {
            return operation.get();
            }
        }

    private void lockAll()
        {
        for (NotificationLock lock : f_locks)
            {
            lock.lock();
            }
        }

    private void unlockAll()
        {
        for (int i = f_locks.length - 1; i >= 0; --i)
            {
            f_locks[i].unlock();
            }
        }

    private void fire(Binary key, Binary old, Binary value)
        {
        if (m_sink == null && !m_serial)
            {
            return;
            }
        int id = old == null ? MapEvent.ENTRY_INSERTED
                : value == null ? MapEvent.ENTRY_DELETED : MapEvent.ENTRY_UPDATED;
        MapEvent<Binary, Binary> event = new MapEvent<>(this, id, key, old, value);
        if (!m_serial)
            {
            event.dispatch(m_sink);
            }
        else if (m_dispatching)
            {
            // nested writes must not overtake the outer event at other listeners
            enqueue(event);
            }
        else
            {
            dispatch(event);
            }
        }

    private void enqueue(MapEvent<Binary, Binary> event)
        {
        if (m_pending == null)
            {
            m_pending = new ArrayDeque<>();
            }
        m_pending.add(event);
        }

    private void dispatch(MapEvent<Binary, Binary> event)
        {
        m_dispatching = true;
        try
            {
            do
                {
                if (m_sink != null)
                    {
                    event.dispatch(m_sink);
                    }
                f_listeners.fireEvent(event, false);
                }
            while (m_pending != null && (event = m_pending.poll()) != null);
            }
        finally
            {
            m_dispatching = false;
            m_pending = null;
            }
        }

    @Override
    public synchronized void addMapListener(MapListener<? super Binary, ? super Binary> listener)
        {
        addMapListener(listener, (Filter) null, false);
        }

    @Override
    public synchronized void removeMapListener(MapListener<? super Binary, ? super Binary> listener)
        {
        removeMapListener(listener, (Filter) null);
        }

    @Override
    public synchronized void addMapListener(MapListener<? super Binary, ? super Binary> listener, Binary key, boolean lite)
        {
        lockAll();
        try
            {
            f_listeners.addListener(Objects.requireNonNull(listener), Objects.requireNonNull(key), lite);
            m_serial = true;
            }
        finally
            {
            unlockAll();
            }
        }

    @Override
    public synchronized void addMapListener(MapListener<? super Binary, ? super Binary> listener, Filter filter, boolean lite)
        {
        lockAll();
        try
            {
            f_listeners.addListener(Objects.requireNonNull(listener), filter, lite);
            m_serial = true;
            }
        finally
            {
            unlockAll();
            }
        }

    @Override
    public synchronized void removeMapListener(MapListener<? super Binary, ? super Binary> listener, Binary key)
        {
        f_listeners.removeListener(Objects.requireNonNull(listener), Objects.requireNonNull(key));
        }

    @Override
    public synchronized void removeMapListener(MapListener<? super Binary, ? super Binary> listener, Filter filter)
        {
        f_listeners.removeListener(Objects.requireNonNull(listener), filter);
        }

    // ----- views -----------------------------------------------------------

    @Override
    public Set<Entry<Binary, Binary>> entrySet()
        {
        return f_entries;
        }

    @Override
    public Set<Binary> keySet()
        {
        return f_keys;
        }

    /** Storage performs blind deletes via keySet.remove; never scan for these. */
    private final class Keys extends AbstractSet<Binary>
        {
        @Override
        public int size()
            {
            return LocalMap.this.size();
            }

        @Override
        public boolean contains(Object key)
            {
            return containsKey(key);
            }

        @Override
        public void clear()
            {
            LocalMap.this.clear();
            }

        @Override
        public boolean remove(Object key)
            {
            return LocalMap.this.remove(key) != null;
            }

        @Override
        public Iterator<Binary> iterator()
            {
            return LocalMap.super.keySet().iterator();
            }
        }

    /** AbstractMap builds values and the key iterator from this controlled view. */
    private final class Entries extends AbstractSet<Entry<Binary, Binary>>
        {
        @Override
        public int size()
            {
            return LocalMap.this.size();
            }

        @Override
        public void clear()
            {
            LocalMap.this.clear();
            }

        @Override
        public boolean contains(Object value)
            {
            return value instanceof Entry<?, ?> e && e.getValue() instanceof Binary binary
                    && binary.equals(f_map.get(e.getKey()));
            }

        @Override
        public boolean remove(Object value)
            {
            return value instanceof Entry<?, ?> e && LocalMap.this.remove(e.getKey(), e.getValue());
            }

        @Override
        public Iterator<Entry<Binary, Binary>> iterator()
            {
            return new Iterator<>()
                {
                @Override
                public boolean hasNext()
                    {
                    return f_iterator.hasNext();
                    }

                @Override
                public Entry<Binary, Binary> next()
                    {
                    Entry<Binary, Binary> entry = f_iterator.next();
                    m_key = entry.getKey();
                    return new SimpleEntry<>(entry)
                        {
                        @Override
                        public Binary setValue(Binary value)
                            {
                            Binary old = LocalMap.this.put(getKey(), value);
                            super.setValue(value);
                            return old;
                            }
                        };
                    }

                @Override
                public void remove()
                    {
                    if (m_key == null)
                        {
                        throw new IllegalStateException();
                        }
                    LocalMap.this.remove(m_key);
                    m_key = null;
                    }

                private final Iterator<Entry<Binary, Binary>> f_iterator = f_map.entrySet().iterator();
                private Binary m_key;
                };
            }
        }

    /**
     * Publish pending work before any value can be observed, and completion
     * only after the outermost callback returns. A nested same-key mutation
     * must not clear the enclosing notification's pending state.
     */
    private static final class NotificationLock extends ReentrantLock
        {
        @Override
        public void lock()
            {
            super.lock();
            m_pending = true;
            }

        @Override
        public void unlock()
            {
            if (getHoldCount() == 1)
                {
                m_pending = false;
                }
            super.unlock();
            }

        // reads retain invalidation/byte-capture exclusion without publishing work
        private void lockRead()
            {
            super.lock();
            }

        private void unlockRead()
            {
            super.unlock();
            }

        private volatile boolean m_pending;
        }

    /**
     * A failed explicit LocalMap configuration must never silently fall back
     * to Storage's default backing map.
     */
    public static class ConfigurationException extends com.tangosol.config.ConfigurationException
        {
        public ConfigurationException(String message, String advice)
            {
            super(message, advice);
            }
        }

    // ----- data members ----------------------------------------------------

    private final ConcurrentHashMap<Binary, Binary> f_map = new ConcurrentHashMap<>();
    private final Entries f_entries = new Entries();
    private final Keys f_keys = new Keys();
    private final NotificationLock[] f_locks;
    private MapListener<Binary, Binary> m_sink;
    private final MapListenerSupport f_listeners = new MapListenerSupport();
    private ArrayDeque<MapEvent<Binary, Binary>> m_pending;

    private volatile boolean m_serial;
    private boolean m_dispatching;
    private MaterializationObserver m_observer;
    }
