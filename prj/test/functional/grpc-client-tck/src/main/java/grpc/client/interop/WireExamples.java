/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop;

import com.tangosol.util.Binary;
import com.tangosol.util.aggregator.BigDecimalMax;
import com.tangosol.util.aggregator.Count;
import com.tangosol.util.comparator.SafeComparator;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.UniversalExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.GreaterFilter;
import com.tangosol.util.filter.MapEventFilter;
import com.tangosol.util.processor.ExtractorProcessor;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stable values used to exercise POF wire compatibility.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
final class WireExamples
    {
    private WireExamples()
        {
        }

    record Example(String id, String type, Object input, Object semantic, boolean canonical)
        {
        }

    static List<Example> examples()
        {
        int nRemove = MapEventFilter.E_DELETED | MapEventFilter.E_UPDATED_LEFT;
        int nUpsert = MapEventFilter.E_INSERTED | MapEventFilter.E_UPDATED_ENTERED | MapEventFilter.E_UPDATED_WITHIN;
        AlwaysFilter<Object> filterAlways = AlwaysFilter.INSTANCE();
        IdentityExtractor<Integer> extractorIdentity = IdentityExtractor.INSTANCE();
        GreaterFilter<Integer, Integer> filterGreater = new GreaterFilter<>(extractorIdentity, 10);

        Map<String, Object> mapForward = new LinkedHashMap<>();
        mapForward.put("number", 7);
        mapForward.put("text", "seven");
        Map<String, Object> mapReverse = new LinkedHashMap<>();
        mapReverse.put("text", "seven");
        mapReverse.put("number", 7);

        var nested = List.of(1, "two", List.of(3, "four"), Map.of("items", List.of(5, 6)));
        return List.of(
                new Example("null", "null", null, null, true),
                new Example("boolean-false", "Boolean", false, false, true),
                new Example("integer-one", "Integer", 1, 1, true),
                new Example("long-one", "Long", 1L, "1", true),
                new Example("integer-negative-65", "Integer", -65, -65, true),
                new Example("string-empty", "String", "", "", true),
                new Example("string-a", "String", "A", "A", true),
                new Example("string-unicode-nul", "String", "a\0🌍", "a\0🌍", true),
                new Example("bytes-two", "byte[]", new byte[] {0, 1}, List.of(0, 1), true),
                new Example("binary-two", "Binary", new Binary(new byte[] {0, 1}), List.of(0, 1), true),
                new Example("always-filter", "AlwaysFilter", filterAlways, Map.of(), true),
                new Example("map-event-remove-always", "MapEventFilter", new MapEventFilter<>(nRemove, filterAlways),
                        Map.of("mask", 20, "predicate", "always"), true),
                new Example("map-event-upsert-always", "MapEventFilter", new MapEventFilter<>(nUpsert, filterAlways),
                        Map.of("mask", 41, "predicate", "always"), true),
                new Example("greater-identity-ten", "GreaterFilter", filterGreater,
                        Map.of("extractor", "IdentityExtractor", "int32", 10), true),
                new Example("map-event-remove-gt10", "MapEventFilter", new MapEventFilter<>(nRemove, filterGreater),
                        Map.of("mask", 20, "predicate", "gt10"), true),
                new Example("map-event-upsert-gt10", "MapEventFilter", new MapEventFilter<>(nUpsert, filterGreater),
                        Map.of("mask", 41, "predicate", "gt10"), true),
                new Example("integer-minus-64", "Integer", -64, -64, true),
                new Example("integer-63", "Integer", 63, 63, true),
                new Example("integer-64", "Integer", 64, 64, true),
                new Example("integer-min", "Integer", Integer.MIN_VALUE, Integer.MIN_VALUE, true),
                new Example("integer-zero", "Integer", 0, 0, true),
                new Example("integer-max", "Integer", Integer.MAX_VALUE, Integer.MAX_VALUE, true),
                new Example("long-max", "Long", Long.MAX_VALUE, Long.toString(Long.MAX_VALUE), true),
                new Example("long-min", "Long", Long.MIN_VALUE, Long.toString(Long.MIN_VALUE), true),
                new Example("string-embedded-nul", "String", "left\0right", "left\0right", true),
                new Example("bytes-empty", "byte[]", new byte[0], List.of(), true),
                new Example("binary-empty", "Binary", new Binary(new byte[0]), List.of(), true),
                new Example("list-empty", "List", List.of(), List.of(), true),
                new Example("map-empty", "Map", Map.of(), Map.of(), true),
                new Example("list-nested", "List", nested, nested, false),
                new Example("map-int-string", "Map", mapForward, Map.of("number", 7, "text", "seven"), false),
                new Example("map-int-string-reversed", "Map", mapReverse, Map.of("number", 7, "text", "seven"), false),
                new Example("identity-extractor", "IdentityExtractor", IdentityExtractor.INSTANCE, "IdentityExtractor", true),
                new Example("equals-filter", "EqualsFilter", new EqualsFilter<>(IdentityExtractor.<Integer>INSTANCE(), 7),
                        Map.of("extractor", "IdentityExtractor", "value", 7), true),
                new Example("universal-extractor", "UniversalExtractor", new UniversalExtractor<>("getName"),
                        Map.of("name", "getName"), true),
                new Example("count-aggregator", "Count", new Count<>(), "Count", true),
                new Example("extractor-processor", "ExtractorProcessor", new ExtractorProcessor<>(IdentityExtractor.<Object>INSTANCE()),
                        Map.of("extractor", "IdentityExtractor"), true),
                new Example("safe-comparator", "SafeComparator", SafeComparator.INSTANCE,
                        Map.of("kind", "safe-natural-order"), true),
                new Example("raw-leading-marker", "BigDecimalMax", new BigDecimalMax<>(extractorIdentity),
                        Map.of("extractor", "IdentityExtractor"), true),
                new Example("boolean-true", "Boolean", true, true, true),
                new Example("short-min", "Short", Short.MIN_VALUE, -32768, true),
                new Example("float-fraction", "Float", 1.5f, 1.5, true),
                new Example("double-fraction", "Double", -2.25d, -2.25, true),
                new Example("int-array-boundaries", "int[]", new int[] {-1, 0, 64}, List.of(-1, 0, 64), true),
                new Example("list-null-boolean-integer", "List", Arrays.asList(null, true, 1), Arrays.asList(null, true, 1), true));
        }

    static void verify(Example example, Object decoded)
        {
        boolean matches = decoded instanceof PortableFixtures.AccountV1 account
                ? example.semantic().equals(PortableFixtures.fields(account))
                : Objects.deepEquals(example.input(), decoded);
        if (!matches)
            {
            throw new AssertionError(example.id() + ": decoded value differs: " + decoded);
            }
        }
    }
