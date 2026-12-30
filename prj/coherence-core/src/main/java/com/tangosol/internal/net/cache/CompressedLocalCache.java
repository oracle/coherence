/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.internal.net.cache.ValueCompression.EventValue;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.io.pof.PofWriter;

import com.tangosol.net.cache.BinaryMemoryCalculator;
import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.cache.ReadWriteBackingMap;
import com.tangosol.net.cache.SimpleMemoryCalculator;

import com.tangosol.util.Binary;
import com.tangosol.util.MapEvent;
import com.tangosol.util.SafeHashMap;
import com.tangosol.util.ObservableMap;

import java.io.IOException;

import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Binary heap storage with a logical LocalCache view. Physical installs are
 * separate from ordinary writes, so the map never guesses what a Binary means.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class CompressedLocalCache
        extends LocalCache
        implements ValueCompression.JournalTarget
    {
    /**
     * Construct a binary storage leaf with the specified per-cache policy.
     */
    public CompressedLocalCache(ValueCompression policy)
        {
        f_policy = Objects.requireNonNull(policy);
        }

    /** Preserve the local scheme's capacity and default expiry. */
    public CompressedLocalCache(ValueCompression policy, int units, int expiryMillis)
        {
        super(units, expiryMillis);
        f_policy = Objects.requireNonNull(policy);
        }

    // ----- storage operations ---------------------------------------------

    /**
     * Capture the value and its absolute expiry from the same entry version.
     * No value is materialized and the entry is not touched.
     */
    public synchronized Snapshot snapshot(Binary key)
        {
        CompressedEntry entry = (CompressedEntry) getEntryInternal(key);
        return entry == null || entry.getInternalValue() == null ? null
                : new Snapshot(stored(entry.getInternalValue()), entry.getExpiryMillis());
        }

    /** Read an immutable version with the same hit accounting and touch as get. */
    public synchronized Snapshot readSnapshot(Binary key)
        {
        CompressedEntry entry = (CompressedEntry) getCacheEntry(key);
        return entry == null || entry.getInternalValue() == null ? null
                : new Snapshot(stored(entry.getInternalValue()), entry.getExpiryMillis());
        }

    /**
     * Update the deadline of a live entry without replacing its payload.
     * The caller resolves the default delay and schedules service eviction.
     * A missing or already expired entry must never be reinserted here.
     */
    public synchronized boolean updateExpiry(Binary key, long cMillis)
        {
        CompressedEntry entry = (CompressedEntry) getEntryInternal(key);
        if (entry == null || cMillis == 0L)
            {
            return false;
            }

        long lExpiry = cMillis > 0L ? getCurrentTimeMillis() + cMillis : 0L;
        entry.refreshExpiry(lExpiry);
        if (hasListeners())
            {
            Object value = entry.getInternalValue();
            KeyMask mask = getKeyMask();
            dispatchEvent(new StoredEvent(this, MapEvent.ENTRY_UPDATED, (Binary) entry.getKey(),
                    value, value, mask.isSynthetic(), mask.isExpired(), lExpiry));
            }
        m_stats.registerPut(0L);
        return true;
        }

    /** Version one accepts frames through the service-wide maximum. */
    public boolean supportsStoredTransfer()
        {
        return f_policy.maximumDecodedSize() == ValueCompression.MAX_DECODED_SIZE && getCacheLoader() == null;
        }

    /** Capture and demote under the same lock. Removal still fires the map event. */
    public synchronized Snapshot takeSnapshot(Binary key)
        {
        Snapshot snapshot = snapshot(key);
        if (snapshot != null)
            {
            removeInternal(key, true);
            }
        return snapshot;
        }

    /**
     * Reuse a local immutable snapshot without decoding or re-encoding it.
     * The caller must use the same service clock and own the destination key.
     *
     * @return true if the snapshot was installed and retained
     */
    public synchronized boolean install(Binary key, Snapshot snapshot)
        {
        StoredValue value = snapshot.value().withStatistics(f_policy.getStatistics());
        f_policy.checkReadable(value);

        long lExpiry = snapshot.expiryMillis();
        if (lExpiry != 0 && lExpiry <= getCurrentTimeMillis())
            {
            return false;
            }

        Object oStored = physical(value);
        super.put(key, new Install(oStored, null), 0L);
        CompressedEntry entry = (CompressedEntry) getEntryInternal(key);
        if (entry == null || entry.getInternalValue() != oStored)
            {
            return false;
            }
        entry.setExpiryMillis(lExpiry);
        return true;
        }

    // ----- LocalCache methods ---------------------------------------------

    @Override
    public Object put(Object key, Object value, long cMillis)
        {
        return logical(putBinary((Binary) key, (Binary) value, cMillis));
        }

    @Override
    public void putAll(Map map)
        {
        // a blind write does not need the previous logical value
        map.forEach((key, value) -> putBinary((Binary) key, (Binary) value, 0L));
        }

    /** Store a replacement without projecting the previous value. */
    public void putBlind(Binary key, Binary value, long cMillis)
        {
        putBinary(key, value, cMillis);
        }

    /** Store a validated replacement using the ordinary put expiry semantics. */
    public void putStored(Binary key, StoredValue value, long cMillis)
        {
        f_policy.checkReadable(value);
        putInstall(key, physical(value.withStatistics(f_policy.getStatistics())), null, cMillis);
        }

    /** Install a negotiated producer result, returning the old value only when requested. */
    public Binary putStored(Binary key, StoredValue value, long cMillis, boolean blind)
        {
        f_policy.checkReadable(value);
        Object previous = putInstall(key, physical(value.withStatistics(f_policy.getStatistics())), null, cMillis);
        return blind ? null : (Binary) logical(previous);
        }

    /** Remove a mapping without projecting the previous value. */
    public void removeBlind(Binary key)
        {
        removeInternal(key, true);
        }

    /**
     * Bind a queued write to its physical version before any listener can reenter.
     * The callback must not mutate this map.
     */
    public Object putWithStoredVersion(Binary key, Binary value, long cMillis, Consumer<StoredValue> consumer)
        {
        return putWithStoredVersion(key, value, cMillis, false, consumer);
        }

    /** Publish the queued version before dispatch, skipping projection for a blind write. */
    public Object putWithStoredVersion(Binary key, Binary value, long cMillis, boolean fBlind,
                                       Consumer<StoredValue> consumer)
        {
        StoredValue stored = value == null ? null : encodeIfActive(value);
        consumer.accept(stored);
        Object previous = putInstall(key, stored == null ? null : physical(stored), value, cMillis);
        return fBlind ? null : logical(previous);
        }

    private Object putBinary(Binary key, Binary value, long cMillis)
        {
        // do codec work outside the map monitor
        return putInstall(key, value == null ? null : physical(encodeIfActive(value)), value, cMillis);
        }

    private synchronized Object putInstall(Binary key, Object value, Binary original, long cMillis)
        {
        long delay = cMillis == 0L ? getExpiryDelay() : cMillis;
        long expiry = delay > 0L ? getCurrentTimeMillis() + delay : 0L;
        Install install = new Install(value, original, expiry, this, key);

        // synchronous events carry this version's deadline and may reuse its logical bytes
        Install previous = CURRENT_WRITE.get();
        CURRENT_WRITE.set(install);
        try
            {
            // CompressedEntry schedules this exact deadline before dispatching its event.
            Object old = super.put(key, install, 0L);
            // share a live old-value projection between the put result and its event
            EventValue projection = install.previous;
            return projection != null && projection.stored() == old ? projection : old;
            }
        finally
            {
            if (previous == null)
                {
                CURRENT_WRITE.remove();
                }
            else
                {
                CURRENT_WRITE.set(previous);
                }
            }
        }

    @Override
    protected SafeHashMap.Entry instantiateEntry(Object key, Object value, int nHash)
        {
        // LocalCache.load can also insert directly through SafeHashMap
        Object oStored = value == null ? null
                : value instanceof Install install ? install.value() : physical(encodeIfActive((Binary) value));
        return super.instantiateEntry(key, oStored, nHash);
        }

    @Override
    protected SafeHashMap.Entry instantiateEntry()
        {
        return new CompressedEntry();
        }

    @Override
    protected MapEvent instantiateMapEvent(int nId, Object key, Object oldValue, Object newValue)
        {
        KeyMask mask = getKeyMask();
        return new StoredEvent(this, nId, (Binary) key, oldValue, newValue, mask.isSynthetic(), mask.isExpired(), -1L);
        }

    // ----- helpers --------------------------------------------------------

    private static int storageSize(Object key, Object value)
        {
        if (value == null)
            {
            return 0;
            }
        return value instanceof StoredValue stored
                ? BinaryMemoryCalculator.INSTANCE.calculateUnits(key, stored.binary()) + HOLDER_SIZE
                : BinaryMemoryCalculator.INSTANCE.calculateUnits(key, value);
        }

    private static Object physical(StoredValue value)
        {
        return value.isCompressed() ? value : value.binary();
        }

    private static Binary logical(Object value)
        {
        return value instanceof EventValue event ? event.logical()
                : value instanceof StoredValue stored ? stored.logical() : (Binary) value;
        }

    private static StoredValue stored(Object value)
        {
        return value instanceof StoredValue stored ? stored : StoredValue.raw((Binary) value);
        }

    // ----- inner class: Snapshot ------------------------------------------

    /** The expiry is an absolute time, or zero for no expiry. */
    public record Snapshot(StoredValue value, long expiryMillis)
        {
        public Snapshot
            {
            Objects.requireNonNull(value);
            if (expiryMillis < 0)
                {
                throw new IllegalArgumentException("Negative absolute expiry");
                }
            }
        }

    /** Distinguish an internal install from a direct Map.Entry.setValue call. */
    private static final class Install
        {
        private Install(Object value, Binary original, long expiry, ObservableMap map, Binary key)
            {
            this.value = value; this.original = original; this.expiry = expiry; this.map = map; this.key = key;
            }
        Object value() {return value;}
        Binary original() {return original;}
        long expiry() {return expiry;}
        ObservableMap map() {return map;}
        Binary key() {return key;}
        private final Object value;
        private final Binary original;
        private final long expiry;
        private final ObservableMap map;
        private final Binary key;
        private EventValue previous;

        private Install(Object value, Binary original)
            {
            this(value, original, -1L, null, null);
            }
        }

    // ----- inner class: CompressedEntry -----------------------------------

    private final class CompressedEntry
            extends LocalCache.Entry
        {
        private void refreshExpiry(long lExpiry)
            {
            touch();
            setEvictable(false);
            setExpiryMillis(lExpiry);
            }

        @Override
        protected void scheduleExpiry()
            {
            Install write = CURRENT_WRITE.get();
            if (write != null && write.map() == CompressedLocalCache.this && getKey().equals(write.key())
                    && write.value() == m_oValue)
                {
                setExpiryMillis(write.expiry());
                }
            else
                {
                super.scheduleExpiry();
                }
            }

        @Override
        public Object getValue()
            {
            return logical(m_oValue);
            }

        @Override
        protected Object getInternalValue()
            {
            return m_oValue;
            }

        @Override
        public Object setValue(Object value)
            {
            if (value instanceof Install install)
                {
                return super.setValue(install.value());
                }
            return logical(super.setValue(value == null ? null : physical(encodeIfActive((Binary) value))));
            }

        @Override
        protected int calculateUnits(Object value)
            {
            if (value instanceof StoredValue stored)
                {
                return switch (getUnitCalculatorType())
                    {
                    case UNIT_CALCULATOR_BINARY   -> storageSize(getKey(), stored);
                    case UNIT_CALCULATOR_EXTERNAL -> super.calculateUnits(stored.logical());
                    default -> 1;
                    };
                }
            return super.calculateUnits(value);
            }
        }

    // ----- inner class: StoredEvent ---------------------------------------

    /**
     * Keep the actual versions that fired the event, even if a subsequent
     * mutation replaces the mapping before the listener consumes the event.
     * A compressed version can share a live projection without pinning it.
     */
    public static final class StoredEvent
            extends CacheEvent<Binary, Binary>
        {
        private StoredEvent(ObservableMap map, int nId, Binary key, Object oldValue, Object newValue,
                            boolean fSynthetic, boolean fExpired, long lExpiry)
            {
            super(map, nId == MapEvent.ENTRY_UPDATED && ReadWriteBackingMap.BIN_ERASE_PENDING.equals(newValue)
                    ? MapEvent.ENTRY_DELETED : nId, key, null, null, fSynthetic,
                    TransformationState.TRANSFORMABLE, false, fExpired);
            Install current = CURRENT_WRITE.get();
            boolean matches = current != null && current.map() == map && key.equals(current.key())
                    && current.value() == newValue;

            // raw binaries and relayed projections already have the desired representation
            f_old = oldValue instanceof StoredValue stored ? new EventValue(stored) : oldValue;
            if (matches && f_old instanceof EventValue projection)
                {
                current.previous = projection;
                }
            f_new = newValue == oldValue ? f_old : newValue instanceof StoredValue stored
                    ? new EventValue(stored, matches ? current.original() : null) : newValue;
            f_lExpiry      = lExpiry;
            m_lValueExpiry = matches ? current.expiry() : -1L;
            }

        /** Retain the exact journal versions, sharing a live input during dispatch. */
        public static StoredEvent fromJournal(ObservableMap map, Binary key, StoredValue old,
                                              StoredValue next, Binary original)
            {
            int id = next == null ? MapEvent.ENTRY_DELETED
                    : old == null ? MapEvent.ENTRY_INSERTED : MapEvent.ENTRY_UPDATED;
            return new StoredEvent(map, id, key, old == null ? null : physical(old),
                    next == null ? null : next.isCompressed() ? new EventValue(next, original) : next.binary(),
                    false, false, -1L);
            }

        /** Relay the exact versions through a wrapper without resolving their values. */
        public StoredEvent relay(ObservableMap map, boolean synthetic)
            {
            StoredEvent event = new StoredEvent(map, getId(), getKey(), f_old, f_new,
                    synthetic, isExpired(), f_lExpiry);
            event.m_lValueExpiry = m_lValueExpiry;
            return event;
            }

        /**
         * Return the change in resident bytes, including the holder on
         * transitions between raw and compressed values.
         */
        public long getStorageSizeDelta()
            {
            return isExpiryUpdate() ? 0L : (long) storageSize(getKey(), version(f_new))
                    - storageSize(getKey(), version(f_old));
            }

        private static Object version(Object value)
            {
            return value instanceof EventValue event ? event.stored() : value;
            }

        /** True only for a deadline change made without a value replacement. */
        public boolean isExpiryUpdate()
            {
            return f_lExpiry >= 0L;
            }

        /** Local deadline captured at the update, zero for never, or -1 for ordinary writes. */
        public long getExpiryMillis()
            {
            return f_lExpiry;
            }

        /** Deadline of a value replacement, or -1 when not captured by this event. */
        public long getValueExpiryMillis()
            {
            return m_lValueExpiry;
            }

        public StoredValue getStoredOldValue()
            {
            return f_old == null ? null : stored(version(f_old));
            }

        public StoredValue getStoredNewValue()
            {
            return f_new == null ? null : stored(version(f_new));
            }

        @Override
        public Binary getOldValue()
            {
            return f_old instanceof EventValue event ? event.logical() : (Binary) f_old;
            }

        @Override
        public Binary getNewValue()
            {
            return f_new instanceof EventValue event ? event.logical() : (Binary) f_new;
            }

        @Override
        public void writeExternal(PofWriter out)
                throws IOException
            {
            logicalEvent().writeExternal(out);
            }

        // ObjectOutputStream requires the exact Object return type
        private Object writeReplace()
            {
            return logicalEvent();
            }

        private MapEvent<Binary, Binary> logicalEvent()
            {
            return new CacheEvent<Binary, Binary>(getMap(), getId(), getKey(), getOldValue(), getNewValue(),
                    isSynthetic(), getTransformationState(), isPriming(), isExpired()).with(getPartition(), getVersion());
            }

        private final Object f_old;
        private final Object f_new;
        private final long   f_lExpiry;
        private long         m_lValueExpiry;
        }

    // ----- data members ---------------------------------------------------

    private static final ThreadLocal<Install> CURRENT_WRITE = new ThreadLocal<>();

    private static final int HOLDER_SIZE = SimpleMemoryCalculator.calculateShallowSize(StoredValue.class);

    public ValueCompression getCompressionPolicy()
        {
        return f_policy;
        }

    public void setJournalWriteGate(java.util.function.BooleanSupplier gate)
        {
        m_gate = java.util.Objects.requireNonNull(gate);
        }

    public boolean isCompressionActive()
        {
        var gate = m_gate;
        return f_policy.isEnabled() && (gate == null || gate.getAsBoolean());
        }

    private StoredValue encodeIfActive(Binary value)
        {
        var gate = m_gate;
        return gate == null || gate.getAsBoolean() ? f_policy.store(value) : f_policy.defer(value);
        }

    private volatile java.util.function.BooleanSupplier m_gate;
    private final ValueCompression f_policy;
    }
