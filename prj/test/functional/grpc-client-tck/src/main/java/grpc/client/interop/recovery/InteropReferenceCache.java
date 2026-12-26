/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.recovery;

import com.tangosol.net.NamedCache;
import com.tangosol.util.Filter;
import com.tangosol.util.MapListener;
import com.tangosol.util.filter.GreaterFilter;
import com.tangosol.util.filter.MapEventFilter;
import com.tangosol.util.extractor.IdentityExtractor;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Java reference writer and uncached query for client event/view conformance tests.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class InteropReferenceCache
    {
    public static final int REMOVE_MASK = MapEventFilter.E_DELETED | MapEventFilter.E_UPDATED_LEFT;
    public static final int UPSERT_MASK = MapEventFilter.E_INSERTED | MapEventFilter.E_UPDATED_ENTERED
                                          | MapEventFilter.E_UPDATED_WITHIN;

    private final NamedCache<String, Integer> m_cache;
    private final InteropBarriers m_barriers;

    public InteropReferenceCache(NamedCache<String, Integer> cache, InteropBarriers barriers)
        {
        m_cache = Objects.requireNonNull(cache);
        m_barriers = Objects.requireNonNull(barriers);
        }

    public Integer get(String key, Duration timeout) throws InterruptedException
        {
        m_barriers.pause(InteropBarriers.Point.MISS_BEFORE_READ, "reference get before cache read for " + key, timeout);
        Integer value = m_cache.get(key);
        m_barriers.pause(InteropBarriers.Point.MISS_AFTER_READ, "reference get observed " + value + " for " + key, timeout);
        return value;
        }

    public Integer put(String key, Integer value)
        {
        return m_cache.put(key, value);
        }

    public Integer remove(String key)
        {
        return m_cache.remove(key);
        }

    public void clear()
        {
        m_cache.clear();
        }

    public void truncate()
        {
        m_cache.truncate();
        }

    /** Perform an uncached server-side predicate query and return a detached copy. */
    public Map<String, Integer> queryGreaterThan(int threshold)
        {
        Filter<Integer> predicate = new GreaterFilter<>(IdentityExtractor.<Integer>INSTANCE(), threshold);
        Map<String, Integer> result = new HashMap<>();
        m_cache.entrySet(predicate).forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(result);
        }

    /** Query while exposing deterministic read and publish checkpoints to an adapter. */
    public Map<String, Integer> queryGreaterThan(int threshold, Duration timeout) throws InterruptedException
        {
        Map<String, Integer> result = queryGreaterThan(threshold);
        m_barriers.pause(InteropBarriers.Point.SNAPSHOT_BEFORE_PUBLISH,
                "reference snapshot read " + result.size() + " rows; before publish", timeout);
        return result;
        }

    /** Attach the two event shapes required by values greater than ten. */
    public ListenerPair listenAboveTen(MapListener<String, Integer> removals, MapListener<String, Integer> upserts)
        {
        Filter<Integer> predicate = new GreaterFilter<>(IdentityExtractor.<Integer>INSTANCE(), 10);
        MapEventFilter<String, Integer> filterRemove = new MapEventFilter<>(REMOVE_MASK, predicate);
        MapEventFilter<String, Integer> filterUpsert = new MapEventFilter<>(UPSERT_MASK, predicate);
        m_cache.addMapListener(removals, filterRemove, true);
        try
            {
            m_cache.addMapListener(upserts, filterUpsert, false);
            }
        catch (RuntimeException | Error e)
            {
            m_cache.removeMapListener(removals, filterRemove);
            throw e;
            }
        return new ListenerPair(removals, upserts, predicate);
        }

    public void removeListeners(ListenerPair pair)
        {
        try
            {
            m_cache.removeMapListener(pair.removals(), new MapEventFilter<>(REMOVE_MASK, pair.predicate()));
            }
        finally
            {
            m_cache.removeMapListener(pair.upserts(), new MapEventFilter<>(UPSERT_MASK, pair.predicate()));
            }
        }

    public record ListenerPair(MapListener<String, Integer> removals, MapListener<String, Integer> upserts,
                               Filter<Integer> predicate)
        {
        }
    }
