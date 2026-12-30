/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.message.RequestMessage;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.ConverterCollections;
import com.tangosol.util.ExternalizableHelper;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Partitioning bulk writes preserves entries without reverse key lookup.
 */
public class BinaryMapBulkConversionTest
    {
    @Test
    public void shouldPreserveBinaryAndArrayKeysInBothOrders()
        {
        Object[] keys = {new Binary(new byte[] {0, -1}), new byte[] {0, -1}, new int[] {1, 2}};
        for (Object key : keys)
            {
            Map<Object, Object> source = new LinkedHashMap<>();
            source.put(key, 11);
            source.put("one", 12);
            assertPartitioned(source);
            source.clear();
            source.put("one", 11);
            source.put(key, 12);
            assertPartitioned(source);
            }
        }

    @Test
    public void shouldPreserveNullValuesAndConvertEachEntryOnce()
        {
        Map<Object, Object> source = new LinkedHashMap<>();
        for (int i = 0; i < 1024; i++)
            {
            source.put(new byte[] {(byte) (i >>> 8), (byte) i}, i % 2 == 0 ? null : i);
            }
        assertPartitioned(source);
        }

    @Test
    public void shouldPreservePassThroughDecoration()
        {
        Map<Binary, Binary> source = new LinkedHashMap<>();
        source.put(ExternalizableHelper.toBinary("one"), ExternalizableHelper.toBinary(11));
        source.put(ExternalizableHelper.toBinary("two"), ExternalizableHelper.toBinary(12));
        Map<Binary, Binary> converted = ConverterCollections.getMap(source,
                b -> ExternalizableHelper.decorateBinary(b, partition(b)).toBinary(),
                ExternalizableHelper::removeIntDecoration, b -> b, b -> b);
        assertEquals(new LinkedHashMap<>(converted), flatten(split(converted)));
        }

    private void assertPartitioned(Map<Object, Object> source)
        {
        Map<Binary, Binary> expected = new HashMap<>();
        source.forEach((k, v) -> expected.put(ExternalizableHelper.toBinary(k), ExternalizableHelper.toBinary(v)));
        AtomicInteger keys = new AtomicInteger();
        AtomicInteger values = new AtomicInteger();
        Map<Binary, Binary> converted = ConverterCollections.getMap(source,
                k -> { keys.incrementAndGet(); return ExternalizableHelper.toBinary(k); },
                ExternalizableHelper::fromBinary,
                v -> { values.incrementAndGet(); return ExternalizableHelper.toBinary(v); },
                ExternalizableHelper::fromBinary);
        Map<Integer, Map<Binary, Binary>> parts = split(converted);
        assertEquals(expected, flatten(parts));
        assertEquals(source.size(), keys.get());
        assertEquals(source.size(), values.get());
        }

    private Map<Integer, Map<Binary, Binary>> split(Map<Binary, Binary> entries)
        {
        PartitionedCache service = new PartitionedCache(null, null, false)
            {
            @Override
            public void checkQuorum(RequestMessage request, boolean readOnly)
                {
                }

            @Override
            public int getKeyPartition(Binary key)
                {
                return partition(key);
                }
            };
        PartitionedCache$BinaryMap map = new PartitionedCache$BinaryMap()
            {
            @Override
            public PartitionedCache getService()
                {
                return service;
                }
            };
        return map.ensureRequestTarget(entries, null, new PartitionedCache$PutAllRequest()).getEntriesByPartition();
        }

    private Map<Binary, Binary> flatten(Map<Integer, Map<Binary, Binary>> partitions)
        {
        Map<Binary, Binary> result = new HashMap<>();
        partitions.forEach((part, entries) -> entries.forEach((key, value) ->
            {
            assertEquals(part.intValue(), partition(key));
            assertTrue(!result.containsKey(key));
            result.put(key, value);
            }));
        return result;
        }

    private static int partition(Binary key)
        {
        return Math.floorMod(key.hashCode(), 257);
        }
    }
