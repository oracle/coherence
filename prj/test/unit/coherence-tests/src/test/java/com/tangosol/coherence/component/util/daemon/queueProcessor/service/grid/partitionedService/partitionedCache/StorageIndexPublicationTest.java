/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.ConditionalExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AlwaysFilter;

import java.util.Map;
import java.util.Set;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** A pinned query may retain the partition map across a build or cancellation. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StorageIndexPublicationTest
    {
    @Test
    public void shouldPublishOnlyTheCompletedSubset()
        {
        var indexes = new Storage.PartitionIndexes();
        var first   = mock(MapIndex.class);
        var second  = mock(MapIndex.class);
        indexes.begin().put(SIZE, first);
        indexes.begin().put(HASH, second);
        assertTrue(indexes.isEmpty());
        assertSame(first, indexes.forUpdate().get(SIZE));

        indexes.publish(Map.of(SIZE, first));
        assertSame(first, indexes.get(SIZE));
        assertNull(indexes.get(HASH));
        assertSame(second, indexes.forUpdate().get(HASH));

        indexes.publish(Map.of(HASH, second));
        assertSame(second, indexes.get(HASH));
        assertSame(indexes, indexes.forUpdate());
        }

    @Test
    public void shouldIgnoreCancelledBuildAfterReplacement()
        {
        var indexes = new Storage.PartitionIndexes();
        var stale   = mock(MapIndex.class);
        var current = mock(MapIndex.class);
        indexes.begin().put(SIZE, stale);
        indexes.unregister(SIZE);
        indexes.begin().put(SIZE, current);
        indexes.publish(Map.of(SIZE, stale));
        assertNull(indexes.get(SIZE));
        assertSame(current, indexes.forUpdate().get(SIZE));
        indexes.publish(Map.of(SIZE, current));
        assertSame(current, indexes.get(SIZE));
        }

    @Test
    public void shouldPublishEmptyPartitionAndRemoveUnderlyingExtractorDuringAnotherBuild()
        {
        PartitionedCache service = mock(PartitionedCache.class);
        when(service.getBackingMapContext()).thenReturn(mock(PartitionedCache.BackingMapContext.class));
        Storage storage = new Storage()
            {
            @Override public void onInit() {}
            @Override public PartitionedCache get_Parent() { return service; }
            @Override protected Set getKeySet(int part) { return Set.of(); }
            };
        var indexes = (Storage.PartitionIndexes) storage.getPartitionIndexMap(0);
        var aware   = new ConditionalExtractor(AlwaysFilter.INSTANCE, SIZE, true);
        storage.preparePartitionIndex(0, aware, null);
        assertTrue(indexes.isEmpty());
        assertNotNull(indexes.forUpdate().get(SIZE));
        assertNull(storage.createPartitionIndex(0, null));
        assertNotNull(indexes.get(SIZE));

        storage.preparePartitionIndex(0, HASH, null);
        indexes.unregister(aware);
        assertFalse(indexes.containsKey(SIZE));
        assertFalse(indexes.forUpdate().containsKey(SIZE));
        assertNull(storage.createPartitionIndex(0, null));
        assertEquals(Set.of(HASH), indexes.keySet());
        }

    private static final ValueExtractor SIZE = new ReflectionExtractor("size");
    private static final ValueExtractor HASH = new ReflectionExtractor("hashCode");
    }
