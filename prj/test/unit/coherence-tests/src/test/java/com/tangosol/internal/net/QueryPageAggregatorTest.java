/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.SimpleMapEntry;
import com.tangosol.util.comparator.ExtractorComparator;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.KeyExtractor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Tests distributed prefix selection independently of the transport cursor.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class QueryPageAggregatorTest
    {
    @Test
    public void shouldCombineBoundedOwnerPrefixesWithStableTies()
        {
        for (Serializer serializer : serializers())
            {
            for (boolean descending : new boolean[] {false, true})
                {
                QueryPageAggregator result = query(serializer, descending, 8, null);
                List<QueryPageAggregator> owners = Arrays.asList(result.supply(), result.supply(), result.supply());
                List<Integer> keys = new ArrayList<>();
                for (int i = 0; i < 100; i++)
                    {
                    keys.add(i);
                    owners.get(i % 3).accumulate(new SimpleMapEntry(i, i % 4));
                    }
                keys.sort((a, b) ->
                    {
                    int rank = Integer.compare(a % 4, b % 4);
                    return rank == 0 ? binary(a, serializer).compareTo(binary(b, serializer))
                            : descending ? -rank : rank;
                    });
                for (QueryPageAggregator owner : owners)
                    {
                    assertTrue(rows(owner).size() <= 8);
                    result.combine(owner.getPartialResult());
                    }
                assertEquals(keys.subList(0, 8), keys(result, serializer));
                assertEquals(Boolean.TRUE, result.finalizeResult()[1]);
                }
            }
        }

    @Test
    public void shouldTraverseQuiescentDataWithoutLookingUpDeletedAnchor()
        {
        Serializer serializer = serializers()[0];
        Binary[] anchor = null;
        List<Object> seen = new ArrayList<>();
        for (int page = 0; page < 6; page++)
            {
            QueryPageAggregator result = query(serializer, false, 4, anchor);
            for (int i = 0; i < 23; i++)
                {
                // The anchor is deliberately absent from subsequent scans.
                if (anchor == null || !binary(i, serializer).equals(anchor[0]))
                    {
                    result.accumulate(new SimpleMapEntry(i, i));
                    }
                }
            List<Binary[]> rows = rows(result);
            seen.addAll(keys(result, serializer));
            anchor = rows.get(rows.size() - 1);
            }
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 23; i++) expected.add(i);
        assertEquals(expected, seen);
        }

    @Test
    public void shouldRetainNullRowsAndEmptyResults()
        {
        for (Serializer serializer : serializers())
            {
            QueryPageAggregator query = query(serializer, false, 3, null);
            assertEquals(Collections.emptyList(), rows(query));
            assertEquals(Boolean.FALSE, query.finalizeResult()[1]);
            query.accumulate(new SimpleMapEntry(1, 2));
            query.accumulate(new SimpleMapEntry(2, null));
            assertEquals(Arrays.asList(2, 1), keys(query, serializer));
            assertNull(ExternalizableHelper.fromBinary(rows(query).get(0)[1], serializer));
            }
        }

    @Test
    public void shouldUseEntryComparatorContext()
        {
        for (Serializer serializer : serializers())
            {
            QueryPageAggregator query = new QueryPageAggregator(
                    new ExtractorComparator(new KeyExtractor(IdentityExtractor.INSTANCE)),
                    QueryPageAggregator.ENTRY, false, 3, null, serializer);
            query.accumulate(new SimpleMapEntry(2, "a"));
            query.accumulate(new SimpleMapEntry(1, "z"));
            assertEquals(Arrays.asList(1, 2), keys(query, serializer));
            }
        }

    @Test
    public void shouldPreserveDefinitionAcrossBothSerializers()
        {
        for (Serializer serializer : serializers())
            {
            QueryPageAggregator query = query(serializer, true, 4,
                    new Binary[] {binary(9, serializer), binary(9, serializer)});
            QueryPageAggregator copy = ExternalizableHelper.fromBinary(
                    ExternalizableHelper.toBinary(query, serializer), serializer);
            copy.accumulate(new SimpleMapEntry(10, 10));
            copy.accumulate(new SimpleMapEntry(8, 8));
            assertEquals(Collections.singletonList(8), keys(copy, serializer));
            }
        }

    @Test
    public void shouldCombineSerializedPartialResults()
        {
        for (Serializer serializer : serializers())
            {
            QueryPageAggregator owner = query(serializer, false, 3, null);
            owner.accumulate(new SimpleMapEntry(1, null));
            owner.accumulate(new SimpleMapEntry(2, 7));
            Object[] partial = ExternalizableHelper.fromBinary(
                    ExternalizableHelper.toBinary(owner.getPartialResult(), serializer), serializer);
            QueryPageAggregator combiner = owner.supply();
            combiner.combine(partial);
            assertEquals(Arrays.asList(1, 2), keys(combiner, serializer));
            }
        }

    @Test
    public void shouldBoundRetainedBytesWithoutSkippingThePrefix()
        {
        Serializer serializer = serializers()[0];
        QueryPageAggregator query = new QueryPageAggregator(null, QueryPageAggregator.KEY,
                false, 100, null, serializer);
        for (int i = 20; i >= 0; i--)
            {
            query.accumulate(new SimpleMapEntry(i, new byte[600_000]));
            }
        long cb = rows(query).stream().mapToLong(r -> r[0].length() + r[1].length()).sum();
        assertTrue(cb <= QueryPageAggregator.MAX_RETAINED_BYTES);
        assertEquals(Boolean.TRUE, query.finalizeResult()[1]);
        assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5), keys(query, serializer));
        }

    @Test
    public void shouldRejectOversizedRowsAndInvalidLimits()
        {
        Serializer serializer = serializers()[0];
        QueryPageAggregator query = query(serializer, false, 1, null);
        assertThrows(IllegalArgumentException.class,
                () -> query.accumulate(new SimpleMapEntry(1, new byte[QueryPageAggregator.MAX_ROW_BYTES])));
        assertThrows(IllegalArgumentException.class, () -> query(serializer, false, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new QueryPageAggregator(null,
                QueryPageAggregator.ENTRY, false, 1, null, serializer));
        }

    @Test
    public void shouldDeduplicateRepeatedOwnerKeys()
        {
        Serializer serializer = serializers()[0];
        QueryPageAggregator query = query(serializer, false, 3, null);
        query.accumulate(new SimpleMapEntry(1, 9));
        query.accumulate(new SimpleMapEntry(1, 2));
        query.accumulate(new SimpleMapEntry(2, 5));
        assertEquals(Arrays.asList(1, 2), keys(query, serializer));
        assertEquals(2, ExternalizableHelper.<Integer>fromBinary(rows(query).get(0)[1], serializer).intValue());
        }

    @Test
    public void shouldRequireAnExplicitMemberCapability()
        {
        assertFalse(QueryPageSupport.isMemberCompatible(null));
        assertFalse(QueryPageSupport.isMemberCompatible(Collections.emptyMap()));
        assertFalse(QueryPageSupport.isMemberCompatible(Map.of(QueryPageSupport.MEMBER_CONFIG_KEY, "1")));
        assertFalse(QueryPageSupport.isMemberCompatible(Map.of(QueryPageSupport.MEMBER_CONFIG_KEY, 0)));
        assertTrue(QueryPageSupport.isMemberCompatible(Map.of(QueryPageSupport.MEMBER_CONFIG_KEY, 1)));
        }

    @Test
    public void shouldRetainNativeDoubleOrdering()
        {
        Serializer serializer = serializers()[0];
        QueryPageAggregator query = query(serializer, false, 10, null);
        Double[] values = {Double.NaN, 0.0, -0.0, Double.POSITIVE_INFINITY, null, Double.NEGATIVE_INFINITY};
        for (int i = 0; i < values.length; i++) query.accumulate(new SimpleMapEntry(i, values[i]));
        assertEquals(Arrays.asList(4, 5, 2, 1, 3, 0), keys(query, serializer));
        }

    @Test
    public void shouldReverseComparatorSignWithoutIntegerOverflow()
        {
        Serializer serializer = serializers()[0];
        QueryPageAggregator query = new QueryPageAggregator((a, b) ->
            {
            int n = ((Integer) a).compareTo((Integer) b);
            return n < 0 ? Integer.MIN_VALUE : n;
            }, QueryPageAggregator.VALUE, true, 3, null, serializer);
        query.accumulate(new SimpleMapEntry(1, 1));
        query.accumulate(new SimpleMapEntry(2, 2));
        assertEquals(Arrays.asList(2, 1), keys(query, serializer));
        }

    private static Serializer[] serializers()
        {
        return new Serializer[] {new DefaultSerializer(), new ConfigurablePofContext("coherence-pof-config.xml")};
        }

    private static QueryPageAggregator query(Serializer serializer, boolean descending, int limit, Binary[] anchor)
        {
        return new QueryPageAggregator(null, QueryPageAggregator.VALUE, descending, limit, anchor, serializer);
        }

    private static Binary binary(Object value, Serializer serializer)
        {
        return ExternalizableHelper.toBinary(value, serializer);
        }

    private static List<Binary[]> rows(QueryPageAggregator query)
        {
        return (List<Binary[]>) query.finalizeResult()[0];
        }

    private static List<Object> keys(QueryPageAggregator query, Serializer serializer)
        {
        List<Object> keys = new ArrayList<>();
        rows(query).forEach(row -> keys.add(ExternalizableHelper.fromBinary(row[0], serializer)));
        return keys;
        }
    }
