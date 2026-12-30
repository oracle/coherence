/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.util.aggregator;

import com.tangosol.util.InvocableMap;
import com.tangosol.util.SimpleMapEntry;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Regression tests for maximum aggregation without a synthetic initial operand.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@RunWith(Parameterized.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public class DoubleMaxTest
    {
    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][]
            {
            {"empty",                 new Number[] {},                         null},
            {"all null",              new Number[] {null, null},               null},
            {"negative singleton",    new Number[] {-2.5},                     -2.5},
            {"negative values",       new Number[] {-2.5, -1.0, -9.0},         -1.0},
            {"null and negative",     new Number[] {null, -2.5, null, -1.0},   -1.0},
            {"finite lower bound",    new Number[] {-Double.MAX_VALUE},        -Double.MAX_VALUE},
            {"negative subnormal",    new Number[] {-Double.MIN_VALUE},        -Double.MIN_VALUE},
            {"positive subnormal",    new Number[] {Double.MIN_VALUE},         Double.MIN_VALUE},
            {"positive zero",         new Number[] {0.0},                      0.0},
            {"negative zero",         new Number[] {-0.0},                     -0.0},
            {"negative zero first",   new Number[] {-0.0, 0.0},                0.0},
            {"positive zero first",   new Number[] {0.0, -0.0},                0.0},
            {"negative infinity",     new Number[] {Double.NEGATIVE_INFINITY}, Double.NEGATIVE_INFINITY},
            {"infinity and null",     new Number[] {null, Double.NEGATIVE_INFINITY, null},
                                                                              Double.NEGATIVE_INFINITY},
            {"finite above infinity", new Number[] {Double.NEGATIVE_INFINITY, -2.5}, -2.5},
            {"positive infinity",     new Number[] {-2.5, Double.POSITIVE_INFINITY}, Double.POSITIVE_INFINITY},
            {"NaN singleton",         new Number[] {Double.NaN},               Double.NaN},
            {"NaN first",             new Number[] {Double.NaN, -2.5},         Double.NaN},
            {"NaN last",              new Number[] {-2.5, Double.NaN},         Double.NaN},
            {"mixed numeric widths",  new Number[] {-4L, -2.5f, -1},           -1.0},
            {"positive control",      new Number[] {1, 10L, 2.5f},             10.0},
            });
        }

    public DoubleMaxTest(String sName, Number[] anValues, Double dExpected)
        {
        m_anValues = anValues;
        m_dExpected = dExpected;
        }

    @Test
    public void shouldAggregateEntries()
        {
        DoubleMax aggregator = new DoubleMax(IdentityExtractor.INSTANCE);
        assertResult(aggregator.aggregate(entries(m_anValues)));

        List<Number> list = new ArrayList<>(Arrays.asList(m_anValues));
        Collections.reverse(list);
        assertResult(aggregator.aggregate(entries(list.toArray(new Number[0]))));
        }

    @Test
    public void shouldCombinePartitionResults()
        {
        DoubleMax first  = new DoubleMax(IdentityExtractor.INSTANCE);
        DoubleMax second = new DoubleMax(IdentityExtractor.INSTANCE);
        for (int i = 0; i < m_anValues.length; i++)
            {
            (i % 2 == 0 ? first : second).accumulate(new SimpleMapEntry(i, m_anValues[i]));
            }

        assertPartials(Arrays.asList(first.getPartialResult(), second.getPartialResult()));
        }

    @Test
    public void shouldCombineSingletonAndEmptyPartitions()
        {
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < m_anValues.length; i++)
            {
            InvocableMap.StreamingAggregator partial =
                    new DoubleMax(IdentityExtractor.INSTANCE).supply();
            partial.accumulate(new SimpleMapEntry(i, m_anValues[i]));
            list.add(partial.getPartialResult());
            }
        assertPartials(list);
        }

    @Test
    public void shouldAggregateWithinGroup()
        {
        Set<InvocableMap.Entry> set = new LinkedHashSet<>();
        for (int i = 0; i < m_anValues.length; i++)
            {
            set.add(new SimpleMapEntry(i, new SimpleMapEntry("numbers", m_anValues[i])));
            }
        GroupAggregator group = GroupAggregator.createInstance(new ReflectionExtractor("getKey"),
                new DoubleMax(new ReflectionExtractor("getValue")));
        Map result = (Map) group.aggregate(set);
        assertEquals(m_anValues.length == 0 ? 0 : 1, result.size());
        assertResult(result.get("numbers"));
        }

    private void assertPartials(List<Object> list)
        {
        for (int nOrder = 0; nOrder < 2; nOrder++)
            {
            DoubleMax result = new DoubleMax(IdentityExtractor.INSTANCE);
            result.combine(new DoubleMax(IdentityExtractor.INSTANCE).getPartialResult());
            for (Object partial : list)
                {
                result.combine(partial);
                }
            result.combine(null);
            assertResult(result.finalizeResult());
            list = new ArrayList<>(list);
            Collections.reverse(list);
            }
        }

    private static Set<InvocableMap.Entry> entries(Number[] anValues)
        {
        Set<InvocableMap.Entry> set = new LinkedHashSet<>();
        for (int i = 0; i < anValues.length; i++)
            {
            set.add(new SimpleMapEntry(i, anValues[i]));
            }
        return set;
        }

    private void assertResult(Object result)
        {
        if (m_dExpected == null)
            {
            assertNull(result);
            }
        else
            {
            // compare bits to distinguish signed zero and canonicalize NaN
            assertEquals(Double.doubleToLongBits(m_dExpected),
                    Double.doubleToLongBits(((Number) result).doubleValue()));
            }
        }

    private final Number[] m_anValues;
    private final Double m_dExpected;
    }
