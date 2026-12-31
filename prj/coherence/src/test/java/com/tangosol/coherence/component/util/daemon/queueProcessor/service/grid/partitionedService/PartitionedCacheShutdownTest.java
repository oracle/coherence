/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.DaemonPool;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Worker shutdown ordering and the bounded abandonment contract.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
public class PartitionedCacheShutdownTest
    {
    @Test
    public void shouldDrainWorkersBeforeReleasingCaches()
        {
        verifyExitOrder(true, 0);
        }

    @Test
    public void shouldContinueCleanupAfterBoundedWorkerWait()
        {
        verifyExitOrder(false, 1);
        }

    @Test
    public void shouldStopAndJoinOnlyOnce()
        {
        TestService service = mock(TestService.class, CALLS_REAL_METHODS);
        DaemonPool pool = mock(DaemonPool.class);
        AtomicBoolean started = new AtomicBoolean(true);
        when(service.getDaemonPool()).thenReturn(pool);
        when(pool.isStarted()).thenAnswer(call -> started.get());
        doAnswer(call -> { started.set(false); return null; }).when(pool).stop();
        when(pool.join(1000L)).thenReturn(true);

        doThrow(new CleanupReached()).when(service).releaseAllCache();
        service.stopWorkers();
        service.stopWorkers();

        verify(pool, times(1)).stop();
        verify(pool, times(1)).join(1000L);
        }

    @Test
    public void shouldNotWaitForUnstartedPool()
        {
        TestService service = mock(TestService.class, CALLS_REAL_METHODS);
        DaemonPool pool = mock(DaemonPool.class);
        when(service.getDaemonPool()).thenReturn(pool);

        doThrow(new CleanupReached()).when(service).releaseAllCache();
        service.stopWorkers();

        verify(pool, never()).stop();
        verify(pool, never()).join(anyLong());
        }

    private void verifyExitOrder(boolean drained, int active)
        {
        TestService service = mock(TestService.class, CALLS_REAL_METHODS);
        DaemonPool pool = mock(DaemonPool.class);
        when(service.getDaemonPool()).thenReturn(pool);
        when(pool.isStarted()).thenReturn(true);
        when(pool.join(1000L)).thenReturn(drained);
        when(pool.getActiveDaemonCount()).thenReturn(active);
        doAnswer(call ->
            {
            verify(pool).stop();
            verify(pool).join(1000L);
            throw new CleanupReached();
            }).when(service).releaseAllCache();

        assertThrows(CleanupReached.class, service::exit);
        verify(service, never()).releaseAllStorage();
        }

    public static class TestService extends PartitionedCache
        {
        public void exit()
            {
            onExit();
            }

        public void stopWorkers()
            {
            try
                {
                onExit();
                }
            catch (CleanupReached expected)
                {
                // stop at the same resource boundary without running the full service fixture
                }
            }
        }

    private static class CleanupReached extends RuntimeException
        {
        }
    }
