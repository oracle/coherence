/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.performance.benchmarks.cluster;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.extractor.ReflectionExtractor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Validate the comparison fixture independently of timing and remote orchestration.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class BackingMapLoadTest
    {
    @Test
    public void shouldRoundTripBothValueShapesAndVersions()
        {
        for (boolean nested : new boolean[]{false, true})
            {
            BackingMapLoad.expensive = nested;
            for (int key : new int[]{0, 1, 2, 3, 6143})
                for (int version = 0; version < 2; version++)
                    {
                    Object value = BackingMapLoad.value(key, version, nested);
                    Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value));
                    BackingMapLoad.validate(key, copy, true);
                    assertEquals(version, BackingMapLoad.version(copy));
                    }
            }
        }

    @Test
    public void shouldUseSupportedStableExtractors()
        {
        for (boolean nested : new boolean[]{false, true})
            {
            var extractor = new ReflectionExtractor<Object,Integer>(nested ? "size" : "intValue");
            for (int key : new int[]{0, 1, 2, 3, 6143})
                {
                Object zero = BackingMapLoad.value(key, 0, nested);
                Object one = BackingMapLoad.value(key, 1, nested);
                assertEquals(extractor.extract(zero), extractor.extract(one));
                assertEquals(BackingMapLoad.SCORE.extract(zero).longValue(), extractor.extract(zero).longValue());
                }
            }
        }

    @Test
    public void shouldDetectDeepCorruption()
        {
        BackingMapLoad.expensive = true;
        var value = (List<byte[]>) BackingMapLoad.value(2, 0, true);
        value.getLast()[255] = 1;
        assertThrows(AssertionError.class, () -> BackingMapLoad.validate(2, value, true));
        }

    @Test
    public void shouldKeepPrebuiltVariantsIndependent()
        {
        var zero = (List<byte[]>) BackingMapLoad.value(3, 0, true);
        var one = (List<byte[]>) BackingMapLoad.value(3, 1, true);
        zero.getFirst()[1] = 7;
        assertEquals(1, one.getFirst()[1]);
        }

    @Test
    public void shouldKeepWritersDisjointForSingleAndBulkUpdates()
        {
        Map<Integer,Integer> owner = new HashMap<>();
        for (int writer = 0; writer < 16; writer++)
            for (int ticket = 0; ticket < 96; ticket++)
                {
                int first = ticket % 24 * 256 + writer * 16;
                for (int key = first; key < first + 16; key++)
                    {
                    assertTrue(key >= 0 && key < 6144);
                    Integer old = owner.putIfAbsent(key, writer);
                    if (old != null) assertEquals(writer, old.intValue());
                    }
                int single = first + ticket % 16;
                assertEquals(writer, owner.get(single).intValue());
                }
        assertEquals(6144, owner.size());
        }
    }

