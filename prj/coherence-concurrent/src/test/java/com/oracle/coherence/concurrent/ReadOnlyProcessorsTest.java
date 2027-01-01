/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.concurrent;

import com.oracle.coherence.concurrent.internal.LatchCounter;
import com.oracle.coherence.concurrent.internal.SemaphoreStatus;

import com.tangosol.net.BackingMapManager;
import com.tangosol.net.CacheService;
import com.tangosol.net.Cluster;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.LocalMember;
import com.tangosol.net.NamedMap;

import com.tangosol.util.InvocableMap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Verify the selected processor, not just the value of the observation.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class ReadOnlyProcessorsTest
    {
    @Test
    void shouldSelectTheContractOnlyOnCompatibleServices()
        {
        NamedMap<String, LatchCounter>    latches    = mock(NamedMap.class);
        NamedMap<String, SemaphoreStatus> semaphores = mock(NamedMap.class);
        DistributedCacheService service = mock(DistributedCacheService.class);
        BackingMapManager manager = mock(BackingMapManager.class);
        Cluster cluster = mock(Cluster.class);
        when(service.getCluster()).thenReturn(cluster);
        when(cluster.getLocalMember()).thenReturn(mock(LocalMember.class));
        when(service.getBackingMapManager()).thenReturn(manager);
        when(latches.getService()).thenReturn(service);
        when(semaphores.getService()).thenReturn(service);
        when(latches.getName()).thenReturn("latches");
        when(semaphores.getName()).thenReturn("semaphores");

        RemoteCountDownLatch latch = new RemoteCountDownLatch("latch", 1, latches);
        RemoteSemaphore permits = new RemoteSemaphore("permits", 1, semaphores);
        when(latches.invoke(eq("latch"), any())).thenAnswer(call ->
                ((InvocableMap.EntryProcessor<?, ?, ?>) call.getArgument(1)).isReadOnly() ? 1L : 0L);
        when(semaphores.invoke(eq("permits"), any())).thenAnswer(call ->
                ((InvocableMap.EntryProcessor<?, ?, ?>) call.getArgument(1)).isReadOnly());

        assertEquals(0L, latch.getCount());
        assertFalse(permits.isAcquiredByCurrentThread());
        when(service.isVersionCompatible(27, 1, 0, 0, 0)).thenReturn(true);
        assertEquals(1L, latch.getCount());
        assertTrue(permits.isAcquiredByCurrentThread());

        when(manager.mayWriteOnRead(anyString())).thenReturn(true);
        assertEquals(0L, latch.getCount());
        assertFalse(permits.isAcquiredByCurrentThread());
        when(latches.getService()).thenReturn(mock(CacheService.class));
        assertEquals(0L, latch.getCount());
        }
    }
