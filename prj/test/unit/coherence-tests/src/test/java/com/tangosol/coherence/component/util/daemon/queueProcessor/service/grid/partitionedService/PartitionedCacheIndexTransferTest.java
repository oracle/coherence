/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.util.PartitionedIndexMap;
import com.tangosol.util.MapIndex;
import com.tangosol.util.SparseArray;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Partition index state is retired with primary ownership, even without a registered index.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PartitionedCacheIndexTransferTest
    {
    @Test
    public void shouldRemoveEmptyMapAfterLastIndexRemoval()
        {
        Fixture fixture = new Fixture();
        Map removed = new HashMap();
        removed.put(EXTRACTOR, mock(MapIndex.class));
        fixture.maps.put(0, removed);
        removed.clear();

        fixture.complete(0);

        assertFalse(fixture.maps.containsKey(0));
        assertSame(fixture.retained, fixture.maps.get(1));
        verify(fixture.storage).removeContinuousAggregationPartition(0);
        verify(fixture.service).updatePendingIndexPartition(0, false);
        }

    @Test
    public void shouldNotKeepLaterIndexPartialAfterUnindexedExtraction()
        {
        Fixture fixture = new Fixture();
        fixture.maps.put(0, new HashMap());
        fixture.complete(0);

        MapIndex index = mock(MapIndex.class);
        fixture.retained.put(EXTRACTOR, index);
        PartitionedIndexMap view = new PartitionedIndexMap(null, fixture.maps, null);

        assertFalse(view.get(EXTRACTOR).isPartial());
        assertEquals(1, fixture.maps.size());
        }

    @Test
    public void shouldRemoveRegisteredIndexOnlyForDepartingPrimary()
        {
        Fixture fixture = new Fixture();
        when(fixture.storage.isIndexed()).thenReturn(true);
        Map indexes = new HashMap();
        indexes.put(EXTRACTOR, mock(MapIndex.class));
        fixture.maps.put(0, indexes);

        fixture.complete(0);

        assertFalse(fixture.maps.containsKey(0));
        assertSame(fixture.retained, fixture.maps.get(1));
        }

    @Test
    public void shouldLeavePrimaryIndexMapsWhenBackupTransferCompletes()
        {
        Fixture fixture = new Fixture();
        Map indexes = new HashMap();
        fixture.maps.put(0, indexes);

        fixture.complete(1);

        assertSame(indexes, fixture.maps.get(0));
        assertSame(fixture.retained, fixture.maps.get(1));
        verify(fixture.storage, never()).removeContinuousAggregationPartition(anyInt());
        verify(fixture.service, never()).updatePendingIndexPartition(anyInt(), anyBoolean());
        }

    @Test
    public void shouldNotCreateMapForCacheWithoutPartitionState()
        {
        Fixture fixture = new Fixture();
        fixture.complete(0);
        assertEquals(1, fixture.maps.size());
        assertSame(fixture.retained, fixture.maps.get(1));
        }

    private static class Fixture
        {
        Fixture()
            {
            maps.put(1, retained);
            when(storage.getPartitionedIndexMap()).thenReturn(maps);
            SparseArray stores = new SparseArray();
            stores.set(1, storage);
            when(service.getStorageArray()).thenReturn(stores);
            }

        void complete(int store)
            {
            PartitionedCache.TransferControl control = new PartitionedCache.TransferControl("TransferControl", service, true)
                {
                @Override public PartitionedCache get_Parent() { return service; }
                @Override protected void setTransferState(int partition, int state) {}
                @Override protected void reset() {}
                };
            control.getPartitionsOut().setPrimitive(0, store);
            control.onTransmitCompleted(0, store);
            assertTrue(control.getPartitionsOut().isEmpty());
            }

        final PartitionedCache service = mock(PartitionedCache.class);
        final Storage storage = mock(Storage.class);
        final Map<Integer, Map<ValueExtractor, MapIndex>> maps = new HashMap<>();
        final Map<ValueExtractor, MapIndex> retained = new HashMap<>();
        }

    private static final ValueExtractor EXTRACTOR = IdentityExtractor.INSTANCE;
    }
