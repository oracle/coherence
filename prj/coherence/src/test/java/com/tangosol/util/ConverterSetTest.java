/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Set equality and hashing through converted views.
 *
 * @author as  2027.01.02
 * @since 27.01
 */
public class ConverterSetTest
    {
    @Test
    public void shouldCompareEmptyViewsWithDifferentConverters()
        {
        assertEquivalent(strings(), strings());
        }

    @Test
    public void shouldComparePopulatedViewsWithDifferentConverters()
        {
        assertEquivalent(strings(1, 2, 3), strings(3, 2, 1));
        }

    @Test
    public void shouldCompareDifferentBackingRepresentations()
        {
        Set<String> longs = new ConverterCollections.ConverterSet<Long, String>(
                set(1L, 2L), Object::toString, Long::valueOf);
        assertEquivalent(strings(1, 2), longs);
        }

    @Test
    public void shouldComparePlainSetsSymmetrically()
        {
        assertEquivalent(strings(1, 2), set("1", "2"));
        }

    @Test
    public void shouldCompareEmptyPlainSetsSymmetrically()
        {
        assertEquivalent(strings(), Collections.emptySet());
        }

    @Test
    public void shouldRejectDifferentKeysWithSameSize()
        {
        assertDifferent(strings(1, 2), strings(1, 3));
        }

    @Test
    public void shouldRejectDifferentSizes()
        {
        assertDifferent(strings(1), strings(1, 2));
        }

    @Test
    public void shouldRejectDifferentVisibleValuesWithEqualBackingSets()
        {
        Set<String> offset = new ConverterCollections.ConverterSet<Integer, String>(
                set(1, 2), n -> Integer.toString(n + 10), s -> Integer.valueOf(s) - 10);
        assertDifferent(strings(1, 2), offset);
        }

    @Test
    public void shouldRejectConvertedCollectionThatIsNotASet()
        {
        Converter<Integer, String> up = Object::toString;
        Converter<String, Integer> down = Integer::valueOf;
        Set<String> view = new ConverterCollections.ConverterSet<>(set(1), up, down);
        assertFalse(view.equals(new ConverterCollections.ConverterCollection<>(set(1), up, down)));
        }

    @Test
    public void shouldRejectListsAndNull()
        {
        Set<String> view = strings(1);
        assertFalse(view.equals(Arrays.asList("1")));
        assertFalse(view.equals(null));
        }

    @Test
    public void shouldRejectIncompatibleElementTypes()
        {
        assertDifferent(strings(1), set(1));
        }

    @Test
    public void shouldPreserveNullElements()
        {
        Set<String> view = new ConverterCollections.ConverterSet<Integer, String>(
                set(null, 1), n -> n == null ? null : n.toString(),
                s -> s == null ? null : Integer.valueOf(s));
        assertEquivalent(view, set(null, "1"));
        }

    @Test
    public void shouldHashVisibleElements()
        {
        assertEquals(set("1", "2", "3").hashCode(), strings(1, 2, 3).hashCode());
        }

    @Test
    public void shouldFindEqualSetsInHashBasedCollections()
        {
        Set<Set<String>> outer = new HashSet<>();
        outer.add(strings(1, 2));
        assertTrue(outer.contains(set("1", "2")));
        outer.clear();
        outer.add(set("1", "2"));
        assertTrue(outer.contains(strings(1, 2)));
        }

    @Test
    public void shouldCompareSortedViews()
        {
        Set<String> sorted = new ConverterCollections.ConverterSortedSet<Integer, String>(
                new TreeSet<>(set(1, 2)), Object::toString, Integer::valueOf);
        assertEquivalent(sorted, strings(1, 2));
        }

    @Test
    public void shouldRetainConclusiveFastPath()
        {
        Converter<Integer, Integer> converter = n -> {throw new AssertionError("conversion not needed");};
        Set<Integer> first = new ConverterCollections.ConverterSet<>(set(1, 2), converter, converter);
        Set<Integer> second = new ConverterCollections.ConverterSet<>(set(2, 1), converter, converter);
        assertTrue(first.equals(second));
        assertTrue(second.equals(first));
        assertTrue(first.equals(first));
        }

    @Test
    public void shouldReflectBackingSetChanges()
        {
        Set<Integer> backing = set(1);
        Set<String> view = new ConverterCollections.ConverterSet<>(backing, Object::toString, Integer::valueOf);
        assertEquivalent(view, set("1"));
        backing.add(2);
        assertEquivalent(view, set("1", "2"));
        }

    private static Set<String> strings(Integer... values)
        {
        return new ConverterCollections.ConverterSet<>(set(values),
                new Converter<Integer, String>()
                    {
                    public String convert(Integer n) {return n.toString();}
                    },
                new Converter<String, Integer>()
                    {
                    public Integer convert(String s) {return Integer.valueOf(s);}
                    });
        }

    private static void assertEquivalent(Set<?> first, Set<?> second)
        {
        assertTrue(first.equals(second));
        assertTrue(second.equals(first));
        assertEquals(first.hashCode(), second.hashCode());
        }

    private static void assertDifferent(Set<?> first, Set<?> second)
        {
        assertFalse(first.equals(second));
        assertFalse(second.equals(first));
        }

    @SafeVarargs
    private static <T> Set<T> set(T... values)
        {
        return new HashSet<>(Arrays.asList(values));
        }
    }
