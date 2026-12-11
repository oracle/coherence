/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.util.LongArray;
import com.tangosol.util.SparseArray;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Tests application defaults independently of generated constructors.
 *
 * @author Aleks Seovic  2026.10.27
 * @since 26.10
 */
public class PofReaderDefaultsTest
    {
    @Test
    public void shouldUseFallbackForEveryExcludedScalarType() throws Exception
        {
        PofReader underlying = mock(PofReader.class);
        when(underlying.getVersionId()).thenReturn(1);
        PofReader reader = new VersionedPofReader(underlying, 2);
        int count = 0;
        for (Method method : PofReader.class.getMethods())
            {
            Class<?>[] args = method.getParameterTypes();
            if (method.isDefault() && method.getName().startsWith("read") && args.length == 2
                    && args[0] == int.class && args[1] == method.getReturnType())
                {
                Object fallback = sample(args[1]);
                assertEquals(method.getName(), fallback, method.invoke(reader, 0, fallback));
                ++count;
                }
            }
        assertTrue("all primitive, reference and array reads", count >= 35);
        verify(underlying, times(1)).getVersionId();
        verifyNoMoreInteractions(underlying);
        }

    @Test
    public void shouldReturnActualZeroAndFalseForReadableVersion() throws Exception
        {
        PofReader underlying = mock(PofReader.class, CALLS_REAL_METHODS);
        when(underlying.getVersionId()).thenReturn(2);
        PofReader reader = underlying.version(2);
        assertEquals(0, reader.readInt(0, 17));
        assertEquals(0L, reader.readLong(1, 19L));
        assertEquals(false, reader.readBoolean(2, true));
        }

    @Test
    public void shouldDefaultReferenceNullAndPreserveActualValue() throws Exception
        {
        PofReader reader = mock(PofReader.class, CALLS_REAL_METHODS);
        when(reader.readBigDecimal(0)).thenReturn(null);
        when(reader.readBigDecimal(1)).thenReturn(BigDecimal.TEN);
        assertSame(BigDecimal.ZERO, reader.readBigDecimal(0, BigDecimal.ZERO));
        assertSame(BigDecimal.TEN, reader.readBigDecimal(1, BigDecimal.ZERO));
        verify(reader, times(1)).readBigDecimal(0);
        verify(reader, times(1)).readBigDecimal(1);
        }

    @Test
    public void shouldKeepTemplateAndFallbackSeparate() throws Exception
        {
        PofReader underlying = mock(PofReader.class);
        when(underlying.getVersionId()).thenReturn(1);
        PofReader reader = new VersionedPofReader(underlying, 2);
        List<String> template = new ArrayList<>();
        List<String> fallback = new ArrayList<>(List.of("default"));
        Map<String, String> map = new HashMap<>();
        Map<String, String> fallbackMap = Map.of("key", "value");
        assertSame(fallback, reader.readCollection(0, template, fallback));
        assertSame(fallbackMap, reader.readMap(1, map, fallbackMap));
        assertTrue(template.isEmpty());
        assertTrue(map.isEmpty());
        }

    @Test
    public void shouldUseFallbackForExplicitWireNullWithoutChangingLegacyTemplates() throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(128);
        SimplePofContext context = new SimplePofContext();
        PofWriter writer = new PofBufferWriter(buffer.getBufferOutput(), context);
        writer.writeCollection(-1, null);
        writer.writeMap(-1, null);
        writer.writeLongArray(-1, (LongArray<?>) null);
        writer.writeCollection(-1, null);

        PofReader reader = new PofBufferReader(buffer.getReadBuffer().getBufferInput(), context);
        List<String> list = List.of("seed");
        Map<String, Integer> map = Map.of("seed", 7);
        LongArray<String> sparse = new SparseArray<>();
        sparse.set(7L, "seed");
        assertSame(list, reader.readCollection(-1, new ArrayList<>(), list));
        assertSame(map, reader.readMap(-1, new HashMap<>(), map));
        assertSame(sparse, reader.readLongArray(-1, new SparseArray<>(), sparse));
        List<String> template = new ArrayList<>();
        assertSame(template, reader.readCollection(-1, template));
        }

    @Test
    public void shouldReadSparseArrayWithNullTemplateAndPrimitiveArrayWithFallback() throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(128);
        SimplePofContext context = new SimplePofContext();
        PofWriter writer = new PofBufferWriter(buffer.getBufferOutput(), context);
        LongArray<String> sparse = new SparseArray<>();
        sparse.set(3L, "three");
        writer.writeLongArray(-1, sparse);
        writer.writeLongArray(-1, new long[] {4L, 5L});
        PofReader reader = new PofBufferReader(buffer.getReadBuffer().getBufferInput(), context);
        LongArray<String> decoded = reader.readLongArray(-1, null);
        assertEquals("three", decoded.get(3L));
        assertArrayEquals(new long[] {4L, 5L}, reader.readLongArrayOrDefault(-1, new long[] {9L}));
        }

    @Test
    public void shouldDecodeBothEmptyEncodingsWithoutATemplate() throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(128);
        SimplePofContext context = new SimplePofContext();
        WritingPofHandler compact = new WritingPofHandler(buffer.getBufferOutput());
        for (int i = 0; i < 2; ++i)
            {
            compact.beginCollection(-1, 0);
            compact.endComplexValue();
            compact.beginMap(-1, 0);
            compact.endComplexValue();
            compact.beginSparseArray(-1, 0);
            compact.endComplexValue();
            }

        PofWriter writer = new PofBufferWriter(compact, context);
        writer.writeCollection(-1, List.of());
        writer.writeMap(-1, Map.of());
        writer.writeLongArray(-1, new SparseArray<>());

        PofReader reader = new PofBufferReader(buffer.getReadBuffer().getBufferInput(), context);
        assertNull(reader.readCollection(-1, null));
        assertNull(reader.readMap(-1, null));
        assertNull(reader.readLongArray(-1, null));
        LongArray<String> fallback = new SparseArray<>();
        fallback.set(3, "seed");
        for (int i = 0; i < 2; ++i)
            {
            assertEquals(List.of(), reader.readCollection(-1, null, List.of("seed")));
            assertEquals(Map.of(), reader.readMap(-1, null, Map.of("seed", 1)));
            assertTrue(reader.readLongArray(-1, null, fallback).isEmpty());
            }
        }

    @Test
    public void shouldExposeContainerReturnTypesWhenFallbackHasANarrowerType() throws Exception
        {
        for (Class<?> reader : List.of(PofReader.class, PofBufferReader.class, VersionedPofReader.class))
            {
            for (Class<?> kind : List.of(Collection.class, Map.class))
                {
                Method method = reader.getMethod(kind == Collection.class ? "readCollection" : "readMap",
                        int.class, kind, kind);
                assertTrue(method.getGenericReturnType() instanceof ParameterizedType);
                assertEquals(kind, ((ParameterizedType) method.getGenericReturnType()).getRawType());
                }
            }
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(64);
        WritingPofHandler compact = new WritingPofHandler(buffer.getBufferOutput());
        compact.beginCollection(-1, 0);
        compact.endComplexValue();
        compact.beginMap(-1, 0);
        compact.endComplexValue();
        PofReader reader = new PofBufferReader(buffer.getReadBuffer().getBufferInput(), new SimplePofContext());
        Collection<String> values = reader.readCollection(-1, null, Set.of("seed"));
        Map<String, Integer> map = reader.readMap(-1, null, new TreeMap<>(Map.of("seed", 1)));
        assertTrue(values.isEmpty());
        assertTrue(map.isEmpty());
        }

    private static Object sample(Class<?> type)
        {
        if (type == boolean.class) return true;
        if (type == byte.class) return (byte) 7;
        if (type == char.class) return 'x';
        if (type == short.class) return (short) 7;
        if (type == int.class) return 7;
        if (type == long.class) return 7L;
        if (type == float.class) return 7F;
        if (type == double.class) return 7D;
        if (type.isArray()) return Array.newInstance(type.componentType(), 1);
        if (type == String.class) return "fallback";
        if (type == Object.class) return new Object();
        return mock(type);
        }
    }
