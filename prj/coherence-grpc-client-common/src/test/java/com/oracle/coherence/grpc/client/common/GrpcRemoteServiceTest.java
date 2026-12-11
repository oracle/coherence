/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.client.common;

import com.oracle.coherence.grpc.SimpleDaemonPoolExecutor;

import com.tangosol.io.Serializer;

import io.grpc.Channel;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * @author Sebastien Tardif  2026.12.10
 * @since 14.1.2-0-11
 */
class GrpcRemoteServiceTest
    {
    @Test
    void shouldReleaseChannelWhenStartFailsBeforeRunning()
        {
        ManagedChannel channel = mock(ManagedChannel.class);
        FailingSerializerService service = new FailingSerializerService(channel);

        assertThrows(IllegalStateException.class, service::start);

        verify(channel).shutdownNow();
        assertFalse(service.isRunning());
        }

    @Test
    void shouldStopExecutorWhenChannelShutdownThrows()
        {
        ManagedChannel          channel         = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor        = mock(SimpleDaemonPoolExecutor.class);
        AssertionError           startFailure    = new AssertionError("executor start failed");
        IllegalArgumentException channelFailure  = new IllegalArgumentException("channel shutdown failed");
        IllegalArgumentException executorFailure = new IllegalArgumentException("executor stop failed");
        ExecutorTestService    service         = new ExecutorTestService(channel, executor);

        doThrow(startFailure).when(executor).start();
        doThrow(channelFailure).when(channel).shutdownNow();
        doThrow(executorFailure).when(executor).stop();

        AssertionError thrown = assertThrows(AssertionError.class, service::start);

        verify(channel).shutdownNow();
        verify(executor).stop();
        assertSame(startFailure, thrown);
        assertArrayEquals(new Throwable[] {channelFailure, executorFailure}, thrown.getSuppressed());
        assertFalse(service.isRunning());
        assertNull(service.getChannel());
        }

    @Test
    void shouldRestoreInterruptAfterFailedStartupCleanup()
            throws Exception
        {
        ManagedChannel           channel      = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor     = mock(SimpleDaemonPoolExecutor.class);
        IllegalStateException    startFailure = new IllegalStateException("executor start failed");
        InterruptedException    interrupted  = new InterruptedException("channel await interrupted");

        doAnswer(invocation ->
            {
            Thread.currentThread().interrupt();
            throw startFailure;
            }).when(executor).start();
        doAnswer(invocation ->
            {
            assertTrue(Thread.interrupted());
            throw interrupted;
            }).when(channel).awaitTermination(1, TimeUnit.MINUTES);

        ExecutorTestService service = new ExecutorTestService(channel, executor);
        try
            {
            IllegalStateException thrown = assertThrows(IllegalStateException.class, service::start);

            assertTrue(Thread.currentThread().isInterrupted());
            assertSame(startFailure, thrown);
            assertArrayEquals(new Throwable[] {interrupted}, thrown.getSuppressed());
            verify(channel).shutdownNow();
            verify(executor).stop();
            assertFalse(service.isRunning());
            }
        finally
            {
            Thread.interrupted();
            }
        }

    /**
     * A service whose serializer cannot be created after the channel exists.
     */
    static class FailingSerializerService
            extends GrpcRemoteCacheService
        {
        FailingSerializerService(ManagedChannel channel)
            {
            f_channel = channel;
            }

        @Override
        protected Channel instantiateChannel()
            {
            return f_channel;
            }

        @Override
        protected Serializer instantiateSerializer(ClassLoader loader)
            {
            throw new IllegalStateException("serializer unavailable");
            }

        @Override
        protected ClientInterceptor instantiateTracingInterceptor()
            {
            return null;
            }

        private final ManagedChannel f_channel;
        }

    private static class ExecutorTestService
            extends GrpcRemoteCacheService
        {
        ExecutorTestService(ManagedChannel channel, SimpleDaemonPoolExecutor executor)
            {
            f_channel  = channel;
            f_executor = executor;
            }

        @Override
        protected Channel instantiateChannel()
            {
            return f_channel;
            }

        @Override
        protected Serializer instantiateSerializer(ClassLoader loader)
            {
            return mock(Serializer.class);
            }

        @Override
        protected ClientInterceptor instantiateTracingInterceptor()
            {
            return null;
            }

        @Override
        protected SimpleDaemonPoolExecutor instantiateExecutor()
            {
            return f_executor;
            }

        private final ManagedChannel f_channel;

        private final SimpleDaemonPoolExecutor f_executor;
        }
    }
