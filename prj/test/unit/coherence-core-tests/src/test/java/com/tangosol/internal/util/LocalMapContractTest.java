/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

import com.google.common.collect.testing.ConcurrentMapTestSuiteBuilder;
import com.google.common.collect.testing.SampleElements;
import com.google.common.collect.testing.TestMapGenerator;
import com.google.common.collect.testing.features.CollectionFeature;
import com.google.common.collect.testing.features.CollectionSize;
import com.google.common.collect.testing.features.MapFeature;
import com.tangosol.util.Binary;

import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import junit.framework.TestCase;
import junit.framework.TestSuite;

/**
 * General map, concurrent conditional operation and derived view contracts.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapContractTest extends TestCase
    {
    public static TestSuite suite()
        {
        return ConcurrentMapTestSuiteBuilder.using(new Generator())
                .named("LocalMap")
                .withFeatures(CollectionSize.ANY, MapFeature.GENERAL_PURPOSE,
                        CollectionFeature.SUPPORTS_ITERATOR_REMOVE)
                .createTestSuite();
        }

    private static class Generator implements TestMapGenerator<Binary, Binary>
        {
        public SampleElements<Entry<Binary, Binary>> samples()
            {
            return new SampleElements<>(sample(1), sample(2), sample(3), sample(4), sample(5));
            }

        private Entry<Binary, Binary> sample(int n)
            {
            return Map.entry(new Binary(new byte[]{(byte) n}), new Binary(new byte[]{(byte) -n}));
            }

        @SuppressWarnings("unchecked")
        public LocalMap create(Object... entries)
            {
            LocalMap map = new LocalMap();
            for (Object item : entries)
                {
                Entry<Binary, Binary> e = (Entry<Binary, Binary>) item;
                map.put(e.getKey(), e.getValue());
                }
            return map;
            }

        @SuppressWarnings("unchecked")
        public Entry<Binary, Binary>[] createArray(int length)
            {
            return new Entry[length];
            }

        public Binary[] createKeyArray(int length)
            {
            return new Binary[length];
            }

        public Binary[] createValueArray(int length)
            {
            return new Binary[length];
            }

        public Iterable<Entry<Binary, Binary>> order(List<Entry<Binary, Binary>> order)
            {
            return order;
            }
        }
    }
