/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.client.common;

import com.oracle.coherence.grpc.client.common.topics.GrpcRemoteTopicService;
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
 * @since 26.1.0-0-1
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
    void shouldReleaseChannelWhenTopicConnectFails()
        {
        ManagedChannel channel = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor = mock(SimpleDaemonPoolExecutor.class);
        FailingConnectService service = new FailingConnectService(channel, executor);

        assertSame(service.f_startFailure, assertThrows(IllegalStateException.class, service::start));

        verify(channel).shutdownNow();
        verify(executor).stop();
        assertFalse(service.isRunning());
        assertNull(service.getChannel());
        }

    @Test
    void shouldStopExecutorWhenChannelShutdownThrows()
        {
        ManagedChannel          channel         = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor        = mock(SimpleDaemonPoolExecutor.class);
        AssertionError           startFailure    = new AssertionError("executor start failed");
        IllegalArgumentException channelFailure  = new IllegalArgumentException("channel shutdown failed");
        IllegalArgumentException executorFailure = new IllegalArgumentException("executor stop failed");
        FailingConnectService    service         = new FailingConnectService(channel, executor);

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
    void shouldClearRunningStateWhenTopicCleanupThrows()
        {
        ManagedChannel          channel         = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor        = mock(SimpleDaemonPoolExecutor.class);
        IllegalArgumentException executorFailure = new IllegalArgumentException("executor stop failed");
        FailingConnectService    service         = new FailingConnectService(channel, executor);
        doThrow(executorFailure).when(executor).stop();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, service::start);

        verify(channel).shutdownNow();
        verify(executor).stop();
        assertSame(service.f_startFailure, thrown);
        assertArrayEquals(new Throwable[] {executorFailure}, thrown.getSuppressed());
        assertFalse(service.isRunning());
        assertNull(service.getChannel());
        }

    @Test
    void shouldRestoreInterruptAfterFailedStartupCleanup()
            throws Exception
        {
        ManagedChannel          channel     = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor    = mock(SimpleDaemonPoolExecutor.class);
        InterruptedException     interrupted = new InterruptedException("channel await interrupted");
        doAnswer(invocation ->
            {
            assertTrue(Thread.interrupted());
            throw interrupted;
            }).when(channel).awaitTermination(1, TimeUnit.MINUTES);

        FailingConnectService service = new FailingConnectService(channel, executor)
            {
            @Override
            protected GrpcConnection connect(String sProtocol, int nVersion, int nVersionMin, int nMinService)
                {
                Thread.currentThread().interrupt();
                return super.connect(sProtocol, nVersion, nVersionMin, nMinService);
                }
            };

        try
            {
            IllegalStateException thrown = assertThrows(IllegalStateException.class, service::start);

            assertTrue(Thread.currentThread().isInterrupted());
            assertSame(service.f_startFailure, thrown);
            assertArrayEquals(new Throwable[] {interrupted}, thrown.getSuppressed());
            verify(executor).stop();
            assertFalse(service.isRunning());
            }
        finally
            {
            Thread.interrupted();
            }
        }

    @Test
    void shouldMarkTopicServiceRunningAfterConnecting()
        {
        ManagedChannel           channel  = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor = mock(SimpleDaemonPoolExecutor.class);
        FailingConnectService    service  = new FailingConnectService(channel, executor)
            {
            @Override
            protected GrpcConnection connect(String sProtocol, int nVersion, int nVersionMin, int nMinService)
                {
                assertFalse(isRunning());
                return mock(GrpcConnection.class);
                }
            };

        service.start();
        try
            {
            assertTrue(service.isRunning());
            }
        finally
            {
            service.stop();
            }
        verify(executor).start();
        verify(channel).shutdownNow();
        verify(executor).stop();
        assertFalse(service.isRunning());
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

    /**
     * A topic service whose connection fails after the channel is running.
     */
    static class FailingConnectService
            extends GrpcRemoteTopicService
        {
        FailingConnectService(ManagedChannel channel, SimpleDaemonPoolExecutor executor)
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

        @Override
        protected GrpcConnection connect(String sProtocol, int nVersion, int nVersionMin, int nMinService)
            {
            throw f_startFailure;
            }

        private final ManagedChannel f_channel;

        private final SimpleDaemonPoolExecutor f_executor;

        private final IllegalStateException f_startFailure = new IllegalStateException("proxy unavailable");
        }
    }
