/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Converted subsets retain the values attached to the original source keys.
 */
public class ConverterMapSubMapTest
    {
    @Test
    public void shouldPreserveApplicationBinaryKeysInEitherOrder()
        {
        assertSubset(new Binary(new byte[] {0, -1}), "one");
        assertSubset("one", new Binary(new byte[] {0, -1}));
        }

    @Test
    public void shouldPreserveArrayKeysInEitherOrder()
        {
        assertSubset(new byte[] {0, -1}, "one");
        assertSubset("one", new byte[] {0, -1});
        assertSubset(new int[] {1, 2}, "one");
        }

    @Test
    public void shouldPreserveMappedNullAndOmitAbsentKeys()
        {
        Map<Object, Object> source = new LinkedHashMap<>();
        source.put(new byte[] {1}, null);
        ConverterCollections.ConverterMap<Object, Binary, Object, Binary> map = converted(source);
        Binary key = map.keySet().iterator().next();
        Map<Binary, Binary> subset = map.subMap(new HashSet<>(Arrays.asList(key, ExternalizableHelper.toBinary("absent"))));
        assertEquals(1, subset.size());
        assertTrue(subset.containsKey(key));
        assertEquals(ExternalizableHelper.toBinary(null), subset.get(key));
        }

    @Test
    public void shouldPreserveDecoratedPassThroughKeys()
        {
        Binary key = ExternalizableHelper.toBinary("one");
        Binary value = ExternalizableHelper.toBinary(12);
        Map<Binary, Binary> source = Collections.singletonMap(key, value);
        ConverterCollections.ConverterMap<Binary, Binary, Binary, Binary> map =
                ConverterCollections.getMap(source,
                        bin -> ExternalizableHelper.decorateBinary(bin, 7).toBinary(),
                        ExternalizableHelper::removeIntDecoration, bin -> bin, bin -> bin);
        Binary decorated = map.keySet().iterator().next();
        Map<Binary, Binary> subset = map.subMap(Collections.singleton(decorated));
        assertEquals(Collections.singletonMap(decorated, value), new LinkedHashMap<>(subset));
        }

    @Test
    public void shouldReturnAnEmptySubsetOfAnEmptyMap()
        {
        assertTrue(converted(Collections.emptyMap()).subMap(Collections.emptySet()).isEmpty());
        }

    private void assertSubset(Object first, Object second)
        {
        Map<Object, Object> source = new LinkedHashMap<>();
        source.put(first, 11);
        source.put(second, 12);
        ConverterCollections.ConverterMap<Object, Binary, Object, Binary> map = converted(source);
        Map<Binary, Binary> expected = new LinkedHashMap<>(map);
        Map<Binary, Binary> actual = map.subMap(expected.keySet());
        assertEquals(expected, new LinkedHashMap<>(actual));
        for (Map.Entry<Binary, Binary> entry : expected.entrySet())
            {
            assertEquals(Collections.singletonMap(entry.getKey(), entry.getValue()),
                    new LinkedHashMap<>(map.subMap(Collections.singleton(entry.getKey()))));
            }
        }

    private ConverterCollections.ConverterMap<Object, Binary, Object, Binary> converted(Map<Object, Object> source)
        {
        return ConverterCollections.getMap(source, ExternalizableHelper::toBinary, ExternalizableHelper::fromBinary,
                ExternalizableHelper::toBinary, ExternalizableHelper::fromBinary);
        }
    }
