/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.common.base.Continuation;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache$PartitionControl;
import com.tangosol.net.Guardian.GuardContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Deferred backup delivery when a partition control is released.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class PartitionedServiceBackupReleaseTest
    {
    @Test
    public void shouldReplayAfterOwnershipNotificationsAndDetachEveryRequest()
        {
        Service service = new Service();
        Control old = service.control;
        GuardContext guard = mock(GuardContext.class);
        old.setContext(guard);
        List<String> order = new ArrayList<>();
        Message expected = request(service, order, "expected");
        Message gap = request(service, order, "gap");
        old.setDeferredBackup(expected);
        old.getDeferredBackups().add(null);
        old.getDeferredBackups().add(gap);

        service.releasePartitionControl(0);
        verify(guard).release();
        assertNull(service.control);
        assertNull(old.getDeferredBackup());
        assertTrue(old.getDeferredBackups().isEmpty());
        assertTrue(order.isEmpty());
        order.add("ownership notification");
        service.releasePartitionControl(0);
        assertEquals(1, service.callbacks.size());
        service.callbacks.remove().run();
        assertEquals(Arrays.asList("ownership notification", "expected", "gap"), order);
        verify(expected).onReceived();
        verify(gap).onReceived();
        }

    @Test
    public void shouldNotEnqueueWorkWhenNoBackupsAreDeferred()
        {
        Service service = new Service();
        service.releasePartitionControl(0);
        assertNull(service.control);
        assertTrue(service.callbacks.isEmpty());
        }

    private Message request(Service service, List<String> order, String name)
        {
        Message request = mock(Message.class);
        doAnswer(call ->
            {
            assertNull("revalidate only after detaching the old control", service.control);
            order.add(name);
            return null;
            }).when(request).onReceived();
        return request;
        }

    private static class Service extends PartitionedCache
        {
        Service()
            {
            super(null, null, false);
            doAnswer(call ->
                {
                Continuation continuation = call.getArgument(0);
                return (Continuation) result -> callbacks.add(() -> continuation.proceed(result));
                }).when(continuations).wrapAsMessage(any());
            }

        @Override public PartitionedService$Continuations getContinuations() {return continuations;}
        @Override public Control getPartitionControl(int partition) {return control;}
        @Override protected void setPartitionControl(int partition, PartitionedService$PartitionControl replacement)
            {control = (Control) replacement;}

        Control control = new Control();
        final PartitionedService$Continuations continuations = spy(new PartitionedService$Continuations("Continuations", this, true));
        final java.util.Queue<Runnable> callbacks = new ArrayDeque<>();
        }

    private static class Control extends PartitionedCache$PartitionControl
        {
        Control()
            {
            super(null, null, false);
            setDeferredBackups(new ArrayList<>());
            }
        }
    }
