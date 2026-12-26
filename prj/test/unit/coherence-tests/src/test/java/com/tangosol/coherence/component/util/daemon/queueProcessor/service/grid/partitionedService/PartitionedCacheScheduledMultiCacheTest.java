/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.oracle.coherence.common.base.Continuation;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.util.PrimitiveSparseArray;
import com.tangosol.util.SparseArray;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Retain every cache's pending changes when a scheduled message becomes multi-cache.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PartitionedCacheScheduledMultiCacheTest
    {
    @Test
    public void shouldRetainSingleCacheChanges()
        {
        verifyBatch(1);
        }

    @Test
    public void shouldRetainFirstCacheWhenBatchIncludesMultipleCaches()
        {
        verifyBatch(3);
        }

    private void verifyBatch(int count)
        {
        var service = mock(PartitionedCache.class);
        var control = mock(PartitionedCache.PartitionControl.class);
        var message = mock(PartitionedCache.BackupAllRequest.class);
        var continuation = mock(Continuation.class);
        var parts = new PartitionSet(257);
        parts.add(17);
        var pending = new SparseArray();
        var versions = new PrimitiveSparseArray();
        var expected = new HashMap<Long, Map<Binary, Binary>>();
        Binary key = ExternalizableHelper.toBinary(17);
        for (long id = 1; id <= count; id++)
            {
            Binary value = ExternalizableHelper.toBinary("cache-" + id);
            var backing = new ObservableHashMap();
            backing.put(key, value);
            var storage = mock(Storage.class);
            when(storage.getBackingInternalCache()).thenReturn(backing);
            when(service.getStorage(id)).thenReturn(storage);
            pending.set(id, new HashMap<>(Map.of(key, Boolean.TRUE)));
            expected.put(id, Map.of(key, value));
            }
        when(service.collectOwnedPartitions(true)).thenReturn(parts);
        when(service.getPartitionControl(17)).thenReturn(control);
        when(control.hasScheduledBackups()).thenReturn(true);
        when(control.getPendingBackups()).thenReturn(pending);
        when(control.getVersionCounter()).thenReturn(new AtomicLong());
        when(service.splitByBackupOwners(parts)).thenReturn(Map.of(List.of(mock(Member.class)), parts));
        when(service.instantiateMessage("BackupAllRequest")).thenReturn(message);
        when(message.getPartitionVersions()).thenReturn(versions);
        doCallRealMethod().when(service).getScheduledBackupValue(anyMap(), isNull(), any());
        doCallRealMethod().when(service).onSendBackups(any());

        service.onSendBackups(continuation);

        ArgumentCaptor<Map> data = ArgumentCaptor.forClass(Map.class);
        verify(message).setMap(data.capture());
        verify(message).setCacheId(count == 1 ? 1L : -1L);
        assertEquals(count == 1 ? expected.get(1L) : expected, data.getValue());
        verify(service).post(message);
        verify(continuation).proceed(null);
        assertEquals(1L, versions.getPrimitive(17));
        }
    }
