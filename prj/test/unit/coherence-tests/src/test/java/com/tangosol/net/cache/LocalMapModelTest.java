/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.cache;

import com.tangosol.coherence.component.net.management.model.localModel.CacheModel;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.internal.util.UnavailableCacheStatistics;
import com.tangosol.util.Binary;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Live and snapshot metrics, unwrapping and management lifetime for LocalMap.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapModelTest
    {
    @Test
    public void liveAndSnapshotMetrics() throws Exception
        {
        LocalMap   map   = new LocalMap();
        CacheModel model = new CacheModel();
        model.set_Map(map);
        assertSame(UnavailableCacheStatistics.INSTANCE, model.get_Stats());
        assertUnits(model, 0);
        Binary value = new Binary(new byte[]{1});
        for (int i = 0; i < 65_536; ++i)
            {
            map.put(new Binary(new byte[]{(byte) (i >>> 8), (byte) i}), value);
            }
        map.get(new Binary(new byte[]{0, 1}));
        map.get(value);
        assertUnits(model, 65_536);
        assertUnavailable(model);
        model.setHighUnits(1);
        model.setLowUnits(1);
        model.setExpiryDelay(1);
        assertEquals(-1, model.getHighUnits());
        assertEquals(-1, model.getLowUnits());
        assertEquals(-1, model.getExpiryDelay());
        assertEquals(65_536, map.size());
        model.resetStatistics();
        assertUnavailable(model);
        assertUnits(model, 65_536);
        java.lang.ref.Reference.reachabilityFence(map);
        }

    @Test
    public void rebindingClearsPreviousPolicyAndStore() throws Exception
        {
        var model = new CacheModel();
        var cache = new LocalCache(100, 0);
        var map   = new LocalMap();
        var rw    = mock(ReadWriteBackingMap.class);
        when(rw.getInternalCache()).thenReturn(map);

        model.set_Map(cache);
        assertSame(cache.getCacheStatistics(), model.get_Stats());
        assertEquals(100, model.getHighUnits());
        model.set_Map(rw);
        assertUnavailable(model);
        assertEquals(1, model.getUnitFactor());
        assertEquals(-1, model.getHighUnits());
        model.setHighUnits(5);
        assertEquals(100, cache.getHighUnits());
        model.set_Map(map);
        clearInvocations(rw);
        model.resetStatistics();
        verifyNoInteractions(rw);
        model.set_Map(new HashMap<>());
        assertEquals(-1, model.getUnits());
        assertEquals(-1, model.getUnitFactor());
        assertEquals(-1, model.getUnitsBytes());
        assertNotSame(UnavailableCacheStatistics.INSTANCE, model.get_Stats());
        model.set_Map(cache);
        cache.put("key", "value");
        cache.get("key");
        assertEquals(1, model.getTotalPuts());
        assertEquals(1, model.getCacheHits());
        model.setHighUnits(50);
        assertEquals(50, cache.getHighUnits());
        }

    @Test
    public void outerStatisticsAndFrontCapacity()
        {
        var model = new CacheModel();
        var map   = new LocalMap();
        Binary k  = new Binary(new byte[]{1});
        map.put(k, k);
        var near = mock(NearCache.class);
        var outer = new SimpleCacheStatistics();
        when(near.getFrontMap()).thenReturn(map);
        when(near.getCacheStatistics()).thenReturn(outer);
        model.set_Map(near);
        assertSame(outer, model.get_Stats());
        assertEquals(1, model.getUnits());
        assertEquals(0, model.getTotalPuts());

        var overflow = new OverflowMap(map, new HashMap<>());
        model.set_Map(overflow);
        assertSame(overflow.getCacheStatistics(), model.get_Stats());
        assertEquals(1, model.getUnitsBytes());
        }

    @Test
    public void statisticsDoNotKeepMapAlive() throws Exception
        {
        var model = new CacheModel();
        var ref   = bind(model);
        for (int i = 0; i < 50 && !ref.refersTo(null); i++)
            {
            System.gc();
            Thread.sleep(20);
            }
        assertTrue("CacheModel retained LocalMap", ref.refersTo(null));
        assertUnavailable(model);
        assertEquals(-1, model.getUnits());
        assertEquals(-1, model.getUnitFactor());
        assertEquals(-1, model.getUnitsBytes());
        }

    private static WeakReference<LocalMap> bind(CacheModel model)
        {
        var map = new LocalMap();
        var k   = new Binary(new byte[]{1});
        map.put(k, k);
        model.set_Map(map);
        return new WeakReference<>(map);
        }

    private static void assertUnavailable(CacheModel model) throws Exception
        {
        Map snapshot = snapshot(model);
        for (var method : CacheStatistics.class.getMethods())
            {
            if (method.getName().startsWith("get"))
                {
                String attribute = method.getName().substring(3);
                assertEquals(attribute, -1.0,
                        ((Number) CacheModel.class.getMethod(method.getName()).invoke(model)).doubleValue(), 0.0);
                assertEquals(attribute, -1.0, ((Number) snapshot.get(attribute)).doubleValue(), 0.0);
                }
            }
        }

    private static void assertUnits(CacheModel model, int count) throws Exception
        {
        assertEquals(count, model.getSize());
        assertEquals(count, model.getUnits());
        assertEquals(1, model.getUnitFactor());
        assertEquals(count, model.getUnitsBytes());
        assertFalse(model.isMemoryUnits());
        Map snapshot = snapshot(model);
        assertEquals(count, snapshot.get("Units"));
        assertEquals(1, snapshot.get("UnitFactor"));
        assertEquals((long) count, snapshot.get("UnitsBytes"));
        assertEquals(false, snapshot.get("MemoryUnits"));
        }

    private static Map snapshot(CacheModel model) throws Exception
        {
        var bytes = new ByteArrayOutputStream();
        model.writeExternal(new DataOutputStream(bytes));
        var copy = new CacheModel();
        copy.readExternal(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        return copy.get_SnapshotMap();
        }
    }
