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
import com.tangosol.util.aggregator.CompositeAggregator;
import com.tangosol.util.aggregator.Count;
import com.tangosol.util.aggregator.PriorityAggregator;
import com.tangosol.util.aggregator.ReducerAggregator;
import com.tangosol.util.extractor.IdentityExtractor;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verify reducer results with the unmodified built-in serializers.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class ReducerAggregatorSerializationTest
    {
    @ParameterizedTest
    @MethodSource("serializers")
    void shouldSerializeEmptyReduction(Serializer serializer)
        {
        assertRoundTrip(Collections.emptyMap(), reducer().aggregate(Collections.emptySet()), serializer);
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldSerializeEmptyStreamingReduction(Serializer serializer)
        {
        ReducerAggregator<String, Integer, Integer, Integer> partial = reducer();
        assertNull(partial.getPartialResult());

        ReducerAggregator<String, Integer, Integer, Integer> result = reducer();
        result.combine(partial.getPartialResult());
        result.combine(Collections.emptyMap());
        assertRoundTrip(Collections.emptyMap(), result.finalizeResult(), serializer);
        assertNull(partial.getPartialResult());
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldSerializeEmptyPriorityReduction(Serializer serializer)
        {
        PriorityAggregator aggregator = new PriorityAggregator(reducer());
        assertRoundTrip(Collections.emptyMap(), aggregator.aggregate(Collections.emptySet()), serializer);
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldSerializeEmptyCompositeReduction(Serializer serializer)
        {
        CompositeAggregator aggregator = CompositeAggregator.createInstance(
                new InvocableMap.EntryAggregator[] {reducer(), new Count()});
        assertRoundTrip(Arrays.asList(Collections.emptyMap(), 0),
                aggregator.aggregate(Collections.emptySet()), serializer);
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldPreserveNullExtractedValue(Serializer serializer)
        {
        Map<String, Integer> expected = Collections.singletonMap("null-value", null);
        Map<String, Integer> result = reducer().aggregate(
                Collections.singleton(new SimpleMapEntry<String, Integer>("null-value", null)));
        assertTrue(result.containsKey("null-value"));
        assertRoundTrip(expected, result, serializer);
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldCombineEmptyAndNonEmptyPartials(Serializer serializer)
        {
        ReducerAggregator<String, Integer, Integer, Integer> partial = reducer();
        partial.accumulate(new SimpleMapEntry<>("answer", 42));

        ReducerAggregator<String, Integer, Integer, Integer> result = reducer();
        result.combine(null);
        result.combine(partial.getPartialResult());
        result.combine(Collections.emptyMap());
        assertRoundTrip(Collections.singletonMap("answer", 42), result.finalizeResult(), serializer);
        }

    @ParameterizedTest
    @MethodSource("serializers")
    void shouldDetachFinalResultsWhenReused(Serializer serializer)
        {
        ReducerAggregator<String, Integer, Integer, Integer> aggregator = reducer();
        Map<String, Integer> first = aggregator.aggregate(
                Collections.singleton(new SimpleMapEntry<>("answer", 42)));
        Map<String, Integer> empty = aggregator.aggregate(Collections.emptySet());
        Map<String, Integer> last = aggregator.aggregate(
                Collections.singleton(new SimpleMapEntry<>("other", 7)));

        assertRoundTrip(Collections.singletonMap("answer", 42), first, serializer);
        assertRoundTrip(Collections.emptyMap(), empty, serializer);
        assertRoundTrip(Collections.singletonMap("other", 7), last, serializer);
        }

    private static ReducerAggregator<String, Integer, Integer, Integer> reducer()
        {
        return new ReducerAggregator<>(IdentityExtractor.INSTANCE());
        }

    private static void assertRoundTrip(Object expected, Object result, Serializer serializer)
        {
        assertEquals(expected, result);
        assertEquals(expected, ExternalizableHelper.fromBinary(
                ExternalizableHelper.toBinary(result, serializer), serializer));
        }

    static Stream<Serializer> serializers()
        {
        return Stream.of(new JsonSerializer(), new ConfigurablePofContext(), new DefaultSerializer());
        }
    }
