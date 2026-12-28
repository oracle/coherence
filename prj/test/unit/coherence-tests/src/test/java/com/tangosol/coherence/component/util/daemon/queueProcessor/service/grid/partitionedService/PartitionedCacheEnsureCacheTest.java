/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.message.RequestMessage;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.BinaryMap;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Verify cache acquisition when shutdown or cache removal races a request.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class PartitionedCacheEnsureCacheTest
    {
    @Test
    public void shouldReportStoppedServiceWhenCreationPollReturnsWithoutMap()
        {
        Fixture f = new Fixture();
        when(f.service.poll(any(RequestMessage.class))).thenAnswer(call ->
            {
            f.running.set(false);
            return null;
            });
        expectStopped(f);
        verify(f.service, times(1)).poll(any(RequestMessage.class));
        }

    @Test
    public void shouldReportStoppedServiceAfterConfirmationInvalidatesMap()
        {
        Fixture f = new Fixture();
        f.maps.put(NAME, f.map);
        when(f.map.confirmCache()).thenAnswer(call ->
            {
            f.maps.clear();
            f.running.set(false);
            return false;
            });
        expectStopped(f);
        verify(f.service, never()).poll(any(RequestMessage.class));
        verify(f.map, times(1)).confirmCache();
        }

    @Test
    public void shouldRetryMissingMapWhileServiceStillRuns()
        {
        Fixture f = new Fixture();
        when(f.service.poll(any(RequestMessage.class))).thenReturn(null).thenAnswer(call ->
            {
            f.maps.put(NAME, f.map);
            return null;
            });
        assertSame(f.map, f.service.ensureCache(NAME));
        verify(f.service, times(2)).poll(any(RequestMessage.class));
        verify(f.map).confirmCache();
        }

    @Test
    public void shouldRetryUnconfirmedCacheWhileServiceStillRuns()
        {
        Fixture f = new Fixture();
        f.maps.put(NAME, f.map);
        when(f.map.confirmCache()).thenAnswer(call ->
            {
            f.maps.clear();
            return false;
            });
        BinaryMap replacement = mock(BinaryMap.class);
        when(replacement.confirmCache()).thenReturn(true);
        when(f.service.poll(any(RequestMessage.class))).thenAnswer(call ->
            {
            f.maps.put(NAME, replacement);
            return null;
            });
        assertSame(replacement, f.service.ensureCache(NAME));
        verify(replacement).confirmCache();
        }

    @Test
    public void shouldPreserveCreationFailure()
        {
        Fixture f = new Fixture();
        IllegalArgumentException expected = new IllegalArgumentException("creation failure");
        when(f.service.poll(any(RequestMessage.class))).thenThrow(expected);
        try
            {
            f.service.ensureCache(NAME);
            fail("expected creation failure");
            }
        catch (IllegalArgumentException actual)
            {
            assertSame(expected, actual);
            }
        }

    @Test
    public void shouldConfirmExistingCache()
        {
        Fixture f = new Fixture();
        f.maps.put(NAME, f.map);
        assertSame(f.map, f.service.ensureCache(NAME));
        verify(f.map).confirmCache();
        verify(f.service, never()).poll(any(RequestMessage.class));
        }

    private void expectStopped(Fixture f)
        {
        try
            {
            f.service.ensureCache(NAME);
            fail("expected stopped service");
            }
        catch (IllegalStateException expected)
            {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Service is not running"));
            }
        }

    private static class Fixture
        {
        Fixture()
            {
            when(service.isRunning()).thenAnswer(call -> running.get());
            when(service.getReferencesBinaryMap()).thenReturn(maps);
            when(service.instantiateMessage("StorageIdRequest")).thenReturn(mock(PartitionedCache.StorageIdRequest.class));
            when(service.getThisMember()).thenReturn(mock(Member.class));
            when(service.ensureCache(NAME)).thenCallRealMethod();
            when(map.confirmCache()).thenReturn(true);
            }

        final PartitionedCache service = mock(PartitionedCache.class);
        final BinaryMap map = mock(BinaryMap.class);
        final Map<String, BinaryMap> maps = new ConcurrentHashMap<>();
        final AtomicBoolean running = new AtomicBoolean(true);
        }

    private static final String NAME = "shutdown-regression";
    }
