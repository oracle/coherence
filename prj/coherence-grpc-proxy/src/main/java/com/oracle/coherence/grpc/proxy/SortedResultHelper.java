/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy;

import com.google.protobuf.BytesValue;
import com.google.protobuf.ByteString;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.CacheRequestHolder;
import com.oracle.coherence.grpc.Entry;

import com.tangosol.net.NamedCache;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Helpers for sorted results from a v0 cache.
 *
 * @author Aleksandar Seovic  2026.12.26
 * @since 27.01
 */
public final class SortedResultHelper
    {
    private SortedResultHelper()
        {
        }

    /**
     * Execute an entry query using the logical cache API and serialize its sorted result
     * in the request format.
     *
     * @param holder      the request holder
     * @param filter      the filter deserialized with the request serializer
     * @param comparator  the comparator deserialized with the request serializer
     *
     * @return the sorted entries serialized in the request format
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List<Entry> entrySet(CacheRequestHolder<?, ?> holder, Filter<?> filter, Comparator<?> comparator)
        {
        NamedCache cache = holder.getNonPassThruCache();
        Set<Map.Entry> entries = cache.entrySet((Filter) filter, (Comparator) comparator);
        List<Entry> result = new ArrayList<>(entries.size());
        for (Map.Entry entry : entries)
            {
            result.add(Entry.newBuilder()
                    .setKey(toByteString(entry.getKey(), holder))
                    .setValue(toByteString(entry.getValue(), holder))
                    .build());
            }
        return result;
        }

    /**
     * Execute a values query using the logical cache API and serialize its sorted result
     * in the request format.
     *
     * @param holder      the request holder
     * @param filter      the filter deserialized with the request serializer
     * @param comparator  the comparator deserialized with the request serializer
     *
     * @return the sorted values serialized in the request format
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List<BytesValue> values(CacheRequestHolder<?, ?> holder, Filter<?> filter, Comparator<?> comparator)
        {
        NamedCache cache = holder.getNonPassThruCache();
        Set<Map.Entry> entries = cache.entrySet((Filter) filter, (Comparator) comparator);
        List<BytesValue> result = new ArrayList<>(entries.size());
        for (Map.Entry entry : entries)
            {
            result.add(BytesValue.of(toByteString(entry.getValue(), holder)));
            }
        return result;
        }

    private static ByteString toByteString(Object value, CacheRequestHolder<?, ?> holder)
        {
        return BinaryHelper.toByteString(ExternalizableHelper.toBinary(value, holder.getSerializer()));
        }
    }
