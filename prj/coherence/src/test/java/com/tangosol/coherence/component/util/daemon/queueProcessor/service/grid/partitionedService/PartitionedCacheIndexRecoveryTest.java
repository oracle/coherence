/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Tests index request ordering during partition recovery.
 *
 * @author Aleks Seovic  2026.12.24
 * @since 27.01
 */
public class PartitionedCacheIndexRecoveryTest
    {
    @Test
    public void shouldDeferContextFreeIndexRequestWithoutResponding()
        {
        IndexRecoveryFixture f = new IndexRecoveryFixture();
        PartitionedCache$Storage storage = mock(PartitionedCache$Storage.class);
        PartitionedCache$IndexRequest request = mock(PartitionedCache$IndexRequest.class);
        com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid$Response response = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid$Response.class);
        when(f.service.instantiateMessage("Response")).thenReturn(response);
        when(f.service.validateRequestForStorage(request, response, false)).thenReturn(storage);
        org.mockito.Mockito.doCallRealMethod().when(f.service).onIndexRequest(request);

        f.service.onIndexRequest(request);

        verifyNoInteractions(storage);
        verify(f.service, org.mockito.Mockito.never()).post(response);
        org.mockito.Mockito.doNothing().when(f.service).onIndexRequest(request);
        when(f.control.isRecovering()).thenReturn(false);
        f.service.drainRecoveryIndexRequests();
        verify(f.service, org.mockito.Mockito.times(2)).onIndexRequest(request);
        }

    @Test
    public void shouldPreserveQueuedAddRemoveOrderAfterRecovery()
        {
        IndexRecoveryFixture f = new IndexRecoveryFixture();
        PartitionedCache$IndexRequest add = mock(PartitionedCache$IndexRequest.class);
        PartitionedCache$IndexRequest remove = mock(PartitionedCache$IndexRequest.class);
        when(add.isAdd()).thenReturn(true);
        when(remove.isAdd()).thenReturn(false);
        assertTrue(f.service.deferIndexRequestForRecovery(add));
        when(f.control.isRecovering()).thenReturn(false);
        // requests arriving before the queue drains must not overtake it
        assertTrue(f.service.deferIndexRequestForRecovery(remove));

        f.service.drainRecoveryIndexRequests();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(f.service);
        order.verify(f.service).onIndexRequest(add);
        order.verify(f.service).onIndexRequest(remove);
        f.service.drainRecoveryIndexRequests();
        verify(f.service).onIndexRequest(add);
        verify(f.service).onIndexRequest(remove);
        }

    @Test
    public void shouldRetainInternalIndexRequestUntilRecoveryCompletes()
        {
        IndexRecoveryFixture f = new IndexRecoveryFixture();
        PartitionedCache$IndexRequest request = mock(PartitionedCache$IndexRequest.class);
        assertTrue(f.service.deferIndexRequestForRecovery(request));
        f.service.drainRecoveryIndexRequests();
        verify(f.service, org.mockito.Mockito.never()).onIndexRequest(request);
        when(f.control.isRecovering()).thenReturn(false);
        f.service.drainRecoveryIndexRequests();
        verify(f.service).onIndexRequest(request);
        }

    @Test
    public void shouldNotDeferIndexRequestWhenRecoveryIsComplete()
        {
        IndexRecoveryFixture f = new IndexRecoveryFixture();
        when(f.control.isRecovering()).thenReturn(false);
        assertFalse(f.service.deferIndexRequestForRecovery(mock(PartitionedCache$IndexRequest.class)));
        }

    private static class IndexRecoveryFixture
        {
        final PartitionedCache service = mock(PartitionedCache.class);
        final PartitionedCache$PartitionControl control = mock(PartitionedCache$PartitionControl.class);

        IndexRecoveryFixture()
            {
            com.tangosol.net.partition.PartitionSet parts = new com.tangosol.net.partition.PartitionSet(17); parts.add(7);
            when(service.calculatePartitionSet(null, 0)).thenReturn(parts);
            when(service.getPartitionControl(7)).thenReturn(control);
            when(control.isRecovering()).thenReturn(true);
            org.mockito.Mockito.doCallRealMethod().when(service).hasRecoveringIndexPartitions();
            org.mockito.Mockito.doCallRealMethod().when(service).drainRecoveryIndexRequests();
            org.mockito.Mockito.doCallRealMethod().when(service).deferIndexRequestForRecovery(org.mockito.ArgumentMatchers.any());
            }
        }

    }
