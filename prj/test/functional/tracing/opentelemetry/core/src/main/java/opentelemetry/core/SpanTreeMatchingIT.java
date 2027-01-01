/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package opentelemetry.core;

import io.opentelemetry.proto.trace.v1.Span;

import java.util.Map;
import java.util.stream.Stream;

import opentelemetry.core.TestingUtils.ControlNode;
import opentelemetry.core.TestingUtils.Node;
import opentelemetry.core.TestingUtils.SpanNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that bounded worker counts do not hide missing or malformed spans.
 */
public class SpanTreeMatchingIT
    {
    @ParameterizedTest
    @MethodSource("goldenCounts")
    public void shouldMatchEveryValidHelperCount(String sGolden, int cHelpers)
        {
        ControlNode expected = load(sGolden);
        assertTrue(expected.matches(actual(expected, cHelpers)));
        }

    @ParameterizedTest
    @ValueSource(strings = {"AggregateFilter", "EntrySetIteration", "EntrySetRetainAll",
            "KeySetIteration", "KeySetRetainAll", "ValuesIteration", "ValuesRetainAll"})
    public void shouldRejectExcessHelpers(String sGolden)
        {
        ControlNode expected = load(sGolden);
        assertFalse(expected.matches(actual(expected, 4)));
        }

    @Test
    public void shouldReproduceFixedThreeHelperMismatch()
        {
        ControlNode exact = new ControlNode("PartitionedQuery.process")
                .addChildren(new ControlNode("PartitionedQueryJob.process"),
                             new ControlNode("PartitionedQueryJob.process"),
                             new ControlNode("PartitionedQueryJob.process"));
        SpanNode actual = span("PartitionedQuery.process");
        actual.addChild(span("PartitionedQueryJob.process"));
        actual.addChild(span("PartitionedQueryJob.process"));
        assertFalse(exact.matches(actual));
        assertTrue(new ControlNode("PartitionedQuery.process")
                .addChildren(new ControlNode("PartitionedQueryJob.process", 0, 3)).matches(actual));
        }

    @Test
    public void shouldRejectMissingRequiredSpan()
        {
        ControlNode expected = load("ValuesRetainAll");
        SpanNode actual = actual(expected, 2);
        actual.getChildren().clear();
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldRejectDuplicateRequiredSpan()
        {
        ControlNode expected = load("ValuesRetainAll");
        SpanNode actual = actual(expected, 2);
        actual.addChild(actual.getChildren().get(0));
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldRejectHelperUnderWrongParent()
        {
        ControlNode expected = load("ValuesRetainAll");
        SpanNode actual = actual(expected, 2);
        actual.addChild(span("PartitionedQueryJob.process"));
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldRejectUnknownHelper()
        {
        ControlNode expected = load("ValuesRetainAll");
        SpanNode actual = actual(expected, 2);
        Node query = findQuery(actual);
        query.getChildren().remove(0);
        query.addChild(span("UnknownJob.process"));
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldRejectUnexpectedHelperDescendant()
        {
        ControlNode expected = load("ValuesRetainAll");
        SpanNode actual = actual(expected, 2);
        findQuery(actual).getChildren().get(0).addChild(span("Unexpected"));
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldKeepExactMultiplicityWithoutExplicitRange()
        {
        ControlNode expected = new ControlNode("parent")
                .addChildren(new ControlNode("child"), new ControlNode("child"));
        SpanNode actual = span("parent");
        actual.addChild(span("child"));
        assertFalse(expected.matches(actual));
        actual.addChild(span("child"));
        assertTrue(expected.matches(actual));
        actual.addChild(span("child"));
        assertFalse(expected.matches(actual));
        }

    @Test
    public void shouldKeepSiblingOrderIndependent()
        {
        ControlNode expected = new ControlNode("parent")
                .addChildren(new ControlNode("one"), new ControlNode("two"));
        SpanNode actual = span("parent");
        actual.addChild(span("two"));
        actual.addChild(span("one"));
        assertTrue(expected.matches(actual));
        }

    @Test
    public void shouldRejectWrongRootAndNull()
        {
        ControlNode expected = load("ValuesRetainAll");
        assertFalse(expected.matches(span("wrong")));
        assertFalse(expected.matches(null));
        }

    @Test
    public void shouldRejectInvalidOccurrenceRange()
        {
        assertThrows(IllegalArgumentException.class, () -> ControlNode.loadFrom(
                Map.of("name", "invalid", "min-occurs", -1, "max-occurs", 3), null));
        assertThrows(IllegalArgumentException.class, () -> ControlNode.loadFrom(
                Map.of("name", "invalid", "min-occurs", 3, "max-occurs", 2), null));
        }

    static Stream<Arguments> goldenCounts()
        {
        return Stream.of("AggregateFilter", "EntrySetIteration", "EntrySetRetainAll",
                        "KeySetIteration", "KeySetRetainAll", "ValuesIteration", "ValuesRetainAll")
                .flatMap(name -> Stream.of(0, 1, 2, 3).map(count -> Arguments.of(name, count)));
        }

    @SuppressWarnings("rawtypes")
    static ControlNode load(String sGolden)
        {
        Load loader = new Load(LoadSettings.builder().build());
        Map map = (Map) loader.loadFromInputStream(SpanTreeMatchingIT.class.getClassLoader()
                .getResourceAsStream(sGolden + ".yaml"));
        return ControlNode.loadFrom(map, null);
        }

    static SpanNode actual(ControlNode expected, int cHelpers)
        {
        SpanNode actual = span(expected.getName());
        for (Node child : expected.getChildren())
            {
            ControlNode control = (ControlNode) child;
            int cCopies = control.f_cMin == 0 && control.f_cMax == 3 ? cHelpers : 1;
            for (int i = 0; i < cCopies; i++)
                {
                actual.addChild(actual(control, cHelpers));
                }
            }
        return actual;
        }

    static SpanNode span(String sName)
        {
        return new SpanNode(Span.newBuilder().setName(sName).build());
        }

    static Node findQuery(Node node)
        {
        if (node.getName().equals("PartitionedQuery.process")
                && node.getChildren().stream().anyMatch(child -> child.getName().equals("PartitionedQueryJob.process")))
            {
            return node;
            }
        for (Node child : node.getChildren())
            {
            Node found = findQuery(child);
            if (found != null)
                {
                return found;
                }
            }
        return null;
        }
    }
