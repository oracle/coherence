/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.internal.net.cache.CompressedLocalCache.StoredEvent;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.net.partition.ObservableSplittingBackingMap;
import com.tangosol.net.partition.PartitionSplittingBackingMap;

import com.tangosol.util.Binary;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Logical map over UP partitions. The journal and the event producing
 * backup traffic use the same immutable cache version.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class CompressedJournalMap
        extends ObservableSplittingBackingMap
        implements PersistentBackingMap, ValueCompression.JournalTarget
    {
    public CompressedJournalMap(PartitionSplittingBackingMap map, ValueCompression policy)
        {
        super(map);
        f_policy = policy;
        }

    @Override
    public void createPartition(int partition)
        {
        super.createPartition(partition);
        ((JournalBackingMap) getPartitionMap(partition)).setCompressionStatistics(f_policy.getStatistics());
        }

    private JournalBackingMap partition(Binary key)
        {
        int part = getBackingMapManager().getContext().getKeyPartition(key);
        return (JournalBackingMap) getPartitionMap(part);
        }

    /** Read or move a version while ownership is pinned. */
    public StoredValue snapshot(Binary key, boolean remove)
        {
        JournalBackingMap map = partition(key);
        StoredValue value = map.getStored(key);
        if (remove && value != null)
            {
            map.eraseStored(key);
            publish(key, value, null, null);
            }
        return value;
        }

    /** A copied recovery store already contains this mapping. */
    public void install(Binary key, StoredValue value, boolean recovered)
        {
        value = value.withStatistics(f_policy.getStatistics());
        if (!recovered)
            {
            partition(key).putAllStored(Map.of(key, value));
            }
        publish(key, null, value, null);
        }

    @Override
    public Object put(Object key, Object value)
        {
        Binary binary = (Binary) key;
        StoredValue old = snapshot(binary, false);
        StoredValue next = encodeIfActive((Binary) value);
        partition(binary).putAllStored(Map.of(binary, next));
        StoredEvent event = publish(binary, old, next, (Binary) value);
        // share the put result with consumers of this exact event version
        return old == null ? null : event == null ? old.logical() : event.getOldValue();
        }

    @Override
    public Object put(Object key, Object value, long millis)
        {
        if (millis > 0L)
            {
            throw new UnsupportedOperationException("direct journal expiry");
            }
        return put(key, value);
        }

    @Override
    public void putAll(Map updates)
        {
        // JournalBackingMap extends AbstractMap. Avoid hashing its contents.
        Map<Integer, Map<Binary, StoredValue>> batches = new LinkedHashMap<>();
        var context = getBackingMapManager().getContext();
        for (Object item : updates.entrySet())
            {
            Map.Entry entry = (Map.Entry) item;
            Binary key = (Binary) entry.getKey();
            batches.computeIfAbsent(context.getKeyPartition(key), ignored -> new LinkedHashMap<>())
                    .put(key, encodeIfActive((Binary) entry.getValue()));
            }
        batches.forEach((part, batch) ->
            {
            JournalBackingMap map = (JournalBackingMap) getPartitionMap(part);
            Map<Binary, StoredValue> originals = new HashMap<>();
            batch.keySet().forEach(key -> originals.put(key, map.getStored(key)));
            map.putAllStored(batch);
            batch.forEach((key, next) -> publish(key, originals.get(key), next, (Binary) updates.get(key)));
            });
        }

    @Override
    public void putAllWithOriginalValues(Map updates, Map originals)
        {
        putAll(updates);
        }

    @Override
    public Object remove(Object key)
        {
        StoredValue value = snapshot((Binary) key, true);
        return value == null ? null : value.logical();
        }

    @Override
    protected boolean removeBlind(Object key)
        {
        return snapshot((Binary) key, true) != null;
        }

    private StoredEvent publish(Binary key, StoredValue old, StoredValue next, Binary original)
        {
        if (isEventFabricator())
            {
            StoredEvent event = StoredEvent.fromJournal(this, key, old, next, original);
            dispatchEvent(event);
            return event;
            }
        return null;
        }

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
