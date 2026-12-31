/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.io.json;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.SimpleMapEntry;
import com.tangosol.util.ValueExtractor;

import com.tangosol.util.aggregator.CompositeAggregator;
import com.tangosol.util.aggregator.GroupAggregator;
import com.tangosol.util.aggregator.LongMax;
import com.tangosol.util.aggregator.LongMin;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.aggregator.PriorityAggregator;

import com.tangosol.util.extractor.IdentityExtractor;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Numeric aggregation through the stock JSON serializer, without test aliases.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 14.1.1.2206.21
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class NumericAggregatorJsonTest
    {
    // ----- tests ----------------------------------------------------------

    @ParameterizedTest
    @MethodSource("aliases")
    void shouldReadBothAliasForms(String sPrefix, String sName, Number expected)
        {
        JsonSerializer serializer = new JsonSerializer();
        String sJson = "{\"@class\":\"" + sPrefix + sName
                + "\",\"extractor\":{\"@class\":\"extractor.IdentityExtractor\"}}";
        InvocableMap.EntryAggregator aggr = serializer.underlying()
                .deserialize(sJson, InvocableMap.EntryAggregator.class);

        assertEquals("com.tangosol.util.aggregator." + sName, aggr.getClass().getName());
        assertEquals(expected, aggr.aggregate(entries(-3L, null, -1L)));
        }

    @ParameterizedTest
    @MethodSource("aggregators")
    void shouldRoundTripAndExecute(String sName, Number expected)
            throws Exception
        {
        InvocableMap.StreamingAggregator aggr = roundTrip(aggregator(sName));
        assertEquals(expected, aggr.aggregate(entries(-3L, null, -1L)));
        }

    @ParameterizedTest
    @MethodSource("aggregators")
    void shouldKeepEmptyAndNullResults(String sName, Number ignored)
            throws Exception
        {
        InvocableMap.StreamingAggregator aggr = roundTrip(aggregator(sName));
        assertNull(aggr.aggregate(Collections.emptySet()));
        assertNull(aggr.aggregate(entries(null, null)));
        }

    @ParameterizedTest
    @MethodSource("aggregators")
    void shouldCombineStorageSerializedPartialResults(String sName, Number expected)
            throws Exception
        {
        // Partials travel between storage members, not across the client JSON boundary.
        for (Serializer serializer : new Serializer[] {new DefaultSerializer(), new ConfigurablePofContext()})
            {
            InvocableMap.StreamingAggregator aggr  = roundTrip(aggregator(sName));
            InvocableMap.StreamingAggregator left  = aggr.supply();
            InvocableMap.StreamingAggregator right = aggr.supply();

            left.accumulate(new SimpleMapEntry<>(1, -3L));
            right.accumulate(new SimpleMapEntry<>(2, -1L));
            aggr.combine(ExternalizableHelper.fromBinary(
                    ExternalizableHelper.toBinary(left.getPartialResult(), serializer), serializer));
            aggr.combine(ExternalizableHelper.fromBinary(
                    ExternalizableHelper.toBinary(right.getPartialResult(), serializer), serializer));
            assertEquals(expected, aggr.finalizeResult());
            }
        }

    @ParameterizedTest
    @MethodSource("aggregators")
    void shouldPreserveNestedAggregators(String sName, Number expected)
            throws Exception
        {
        InvocableMap.StreamingAggregator aggr = aggregator(sName);
        PriorityAggregator priority = roundTrip(new PriorityAggregator(aggr));
        assertEquals(expected, priority.aggregate(entries(-3L, null, -1L)));

        CompositeAggregator composite = roundTrip(new CompositeAggregator(
                new InvocableMap.EntryAggregator[] {new PriorityAggregator(aggregator(sName)),
                        aggregator(sName)}));
        assertEquals(Arrays.asList(expected, expected), composite.aggregate(entries(-3L, null, -1L)));

        GroupAggregator grouped = roundTrip(GroupAggregator.createInstance(
                IdentityExtractor.INSTANCE, new PriorityAggregator(aggregator(sName))));
        Map groups = (Map) grouped.aggregate(entries(-3L, null, -1L));
        Number negative = sName.startsWith("Long") ? (Number) Long.valueOf(-3) : Double.valueOf(-3);
        assertEquals(negative, groups.get(-3L));
        assertNull(groups.get(null));
        assertEquals(3, groups.size());
        }

    @Test
    void shouldKeepExactLongArithmetic()
            throws Exception
        {
        LongSum sum = roundTrip(new LongSum<>(IdentityExtractor.INSTANCE));
        assertEquals(2305843009213693953L, sum.aggregate(entries(1152921504606846977L, 1152921504606846976L)));
        assertEquals(Long.MIN_VALUE, sum.aggregate(entries(Long.MAX_VALUE, 1L)));
        assertEquals(Long.MIN_VALUE, roundTrip(new LongMin<>(IdentityExtractor.INSTANCE))
                .aggregate(entries(Long.MIN_VALUE, Long.MAX_VALUE)));
        assertEquals(Long.MAX_VALUE, roundTrip(new LongMax<>(IdentityExtractor.INSTANCE))
                .aggregate(entries(Long.MIN_VALUE, Long.MAX_VALUE)));
        }

    @ParameterizedTest
    @ValueSource(strings = {"DoubleMin", "DoubleMax", "DoubleSum", "DoubleAverage"})
    void shouldPreserveDoubleBoundarySemantics(String sName)
            throws Exception
        {
        Number[][] arrays = {
                {-0.0}, {0.0}, {-0.0, 0.0}, {0.0, -0.0},
                {Double.NEGATIVE_INFINITY}, {Double.POSITIVE_INFINITY},
                {Double.NaN, -1.0}, {-1.0, Double.NaN},
                {-Double.MAX_VALUE, -Double.MIN_VALUE},
                {Double.MIN_VALUE, Double.MAX_VALUE}};
        for (Number[] values : arrays)
            {
            InvocableMap.StreamingAggregator original = aggregator(sName);
            InvocableMap.StreamingAggregator decoded  = roundTrip(original);
            Set entries = entries(values);
            Double expected = (Double) original.aggregate(entries);
            Double actual   = (Double) decoded.aggregate(entries);
            assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual),
                    sName + " " + Arrays.toString(values));
            }
        }

    @Test
    void shouldPreserveDefaultNumericResultEncoding()
        {
        JsonSerializer serializer = new JsonSerializer();
        assertEquals("2305843009213693953", serializer.underlying().serialize(2305843009213693953L));
        assertEquals("-9223372036854775808", serializer.underlying().serialize(Long.MIN_VALUE));
        assertEquals("-0.0", serializer.underlying().serialize(-0.0d));
        assertEquals("null", serializer.underlying().serialize(null));
        assertEquals("\"NaN\"", serializer.underlying().serialize(Double.NaN));
        assertEquals("\"Infinity\"", serializer.underlying().serialize(Double.POSITIVE_INFINITY));
        assertEquals("\"-Infinity\"", serializer.underlying().serialize(Double.NEGATIVE_INFINITY));
        }

    // ----- helpers --------------------------------------------------------

    private static Stream<Arguments> aggregators()
        {
        return Stream.of(
                Arguments.of("LongMin", Long.valueOf(-3)),
                Arguments.of("LongMax", Long.valueOf(-1)),
                Arguments.of("LongSum", Long.valueOf(-4)),
                Arguments.of("DoubleMin", Double.valueOf(-3)),
                Arguments.of("DoubleMax", Double.valueOf(-1)),
                Arguments.of("DoubleSum", Double.valueOf(-4)),
                Arguments.of("DoubleAverage", Double.valueOf(-2)));
        }

    private static Stream<Arguments> aliases()
        {
        return Stream.of("aggregator.", "util.aggregator.").flatMap(sPrefix ->
                aggregators().map(args -> Arguments.of(sPrefix, args.get()[0], args.get()[1])));
        }

    private static InvocableMap.StreamingAggregator aggregator(String sName)
            throws Exception
        {
        return (InvocableMap.StreamingAggregator) Class.forName("com.tangosol.util.aggregator." + sName)
                .getConstructor(ValueExtractor.class).newInstance(IdentityExtractor.INSTANCE);
        }

    private static Set<InvocableMap.Entry> entries(Number... values)
        {
        Set<InvocableMap.Entry> entries = new LinkedHashSet<>();
        for (int i = 0; i < values.length; i++)
            {
            entries.add(new SimpleMapEntry<>(i, values[i]));
            }
        return entries;
        }

    private static <T> T roundTrip(T value)
        {
        JsonSerializer serializer = new JsonSerializer();
        return ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value, serializer), serializer);
        }
    }
