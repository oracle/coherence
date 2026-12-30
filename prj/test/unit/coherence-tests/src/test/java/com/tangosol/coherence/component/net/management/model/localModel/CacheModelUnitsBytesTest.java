/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.net.management.model.localModel;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.WriteBuffer;

import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.cache.NearCache;
import com.tangosol.net.cache.OverflowMap;
import com.tangosol.net.cache.ReadWriteBackingMap;
import com.tangosol.net.cache.SimpleMemoryCalculator;

import com.tangosol.util.ObservableHashMap;

import java.lang.ref.WeakReference;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verify consistent capacity reporting by local models and remote snapshots.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class CacheModelUnitsBytesTest
    {
    @Test
    public void shouldPreserveUnavailablePlainMapUnits() throws Exception
        {
        ObservableHashMap map = new ObservableHashMap();
        assertCapacity(model(map), -1, -1, -1L);
        map.put("key", "value");
        assertCapacity(model(map), -1, -1, -1L);
        }

    @Test
    public void shouldPreserveUnavailableSnapshotOperands() throws Exception
        {
        for (int[] pair : new int[][]{{-1, -1}, {-1, 0}, {-1, 1}, {-1, 1024},
                {0, -1}, {1, -1}, {1024, -1}})
            {
            CacheModel source = new CacheModel()
                {
                public int getUnits() { return pair[0]; }
                public int getUnitFactor() { return pair[1]; }
                };
            source.set_Map(new ObservableHashMap());
            Map snapshot = snapshot(source);
            assertEquals(pair[0], snapshot.get("Units"));
            assertEquals(pair[1], snapshot.get("UnitFactor"));
            assertEquals(-1L, snapshot.get("UnitsBytes"));
            }
        }

    @Test
    public void shouldPreserveUnavailableConfigurableMapUnits() throws Exception
        {
        for (int[] pair : new int[][]{{-1, -1}, {-1, 1}, {1, -1}, {0, -1}})
            {
            assertCapacity(configurable(pair[0], pair[1]), pair[0], pair[1], -1L);
            }
        }

    @Test
    public void shouldMultiplyAvailableUnitsUsingLongArithmetic() throws Exception
        {
        for (int[] pair : new int[][]{{0, 1}, {0, 1024}, {1, 1}, {17, 1024},
                {Integer.MAX_VALUE, 1024}, {Integer.MAX_VALUE, Integer.MAX_VALUE}})
            {
            assertCapacity(configurable(pair[0], pair[1]), pair[0], pair[1], (long) pair[0] * pair[1]);
            }
        }

    @Test
    public void shouldRetainFixedUnitMeaning() throws Exception
        {
        LocalCache cache = new LocalCache();
        cache.put("key", "value");
        CacheModel model = model(cache);
        assertFalse(model.isMemoryUnits());
        assertCapacity(model, 1, 1, 1L);
        }

    @Test
    public void shouldReportScaledMemoryUnits() throws Exception
        {
        LocalCache cache = new LocalCache();
        cache.setUnitFactor(1024);
        cache.setUnitCalculator(new SimpleMemoryCalculator());
        cache.put("key", new byte[8192]);
        CacheModel model = model(cache);
        assertTrue(model.isMemoryUnits());
        assertTrue(cache.getUnits() > 1);
        assertCapacity(model, cache.getUnits(), 1024, (long) cache.getUnits() * 1024);
        }

    @Test
    public void shouldUnwrapNearCache() throws Exception
        {
        NearCache cache = mock(NearCache.class);
        when(cache.getFrontMap()).thenReturn(new ObservableHashMap());
        assertCapacity(model(cache), -1, -1, -1L);
        LocalCache front = new LocalCache();
        front.put("key", "value");
        when(cache.getFrontMap()).thenReturn(front);
        assertCapacity(model(cache), 1, 1, 1L);
        }

    @Test
    public void shouldUnwrapOverflowMap() throws Exception
        {
        OverflowMap cache = mock(OverflowMap.class);
        when(cache.getFrontMap()).thenReturn(new ObservableHashMap());
        assertCapacity(model(cache), -1, -1, -1L);
        LocalCache front = new LocalCache();
        front.put("key", "value");
        when(cache.getFrontMap()).thenReturn(front);
        assertCapacity(model(cache), 1, 1, 1L);
        }

    @Test
    public void shouldUnwrapReadWriteBackingMap() throws Exception
        {
        ReadWriteBackingMap cache = mock(ReadWriteBackingMap.class);
        when(cache.getInternalCache()).thenReturn(new ObservableHashMap());
        assertCapacity(model(cache), -1, -1, -1L);
        LocalCache internal = new LocalCache();
        internal.put("key", "value");
        when(cache.getInternalCache()).thenReturn(internal);
        assertCapacity(model(cache), 1, 1, 1L);
        }

    @Test
    public void shouldReportUnavailableAfterMapReferenceCleared() throws Exception
        {
        CacheModel model = model(new LocalCache());
        model.set_MapRef(new WeakReference(null));
        model.set_ConfigurableCacheRef(new WeakReference(null));
        assertCapacity(model, -1, -1, -1L);
        }

    private static CacheModel configurable(int units, int factor)
        {
        ConfigurableCacheMap cache = mock(ConfigurableCacheMap.class);
        when(cache.getUnits()).thenReturn(units);
        when(cache.getUnitFactor()).thenReturn(factor);
        return model(cache);
        }

    private static CacheModel model(Map map)
        {
        CacheModel model = new CacheModel();
        model.set_Map(map);
        return model;
        }

    private static void assertCapacity(CacheModel model, int units, int factor, long bytes) throws Exception
        {
        assertEquals(units, model.getUnits());
        assertEquals(factor, model.getUnitFactor());
        assertEquals(bytes, model.getUnitsBytes());
        Map snapshot = snapshot(model);
        assertEquals(units, snapshot.get("Units"));
        assertEquals(factor, snapshot.get("UnitFactor"));
        assertEquals(bytes, snapshot.get("UnitsBytes"));
        }

    private static Map snapshot(CacheModel source) throws Exception
        {
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(512);
        WriteBuffer.BufferOutput out = buffer.getBufferOutput();
        source.writeExternal(out);
        out.writeInt(0x40510993);
        ReadBuffer.BufferInput in = buffer.getReadBuffer().getBufferInput();
        CacheModel target = new CacheModel();
        target.readExternal(in);
        assertEquals(0x40510993, in.readInt());
        assertEquals(0, in.available());
        return target.get_SnapshotMap();
        }
    }
