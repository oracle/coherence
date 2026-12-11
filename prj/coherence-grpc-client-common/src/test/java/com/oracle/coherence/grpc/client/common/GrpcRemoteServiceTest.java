/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.client.common;

import com.oracle.coherence.grpc.SimpleDaemonPoolExecutor;

import com.oracle.coherence.grpc.client.common.topics.GrpcRemoteTopicService;

import com.tangosol.io.Serializer;

import io.grpc.Channel;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * @author Sebastien Tardif  2026.12.10
 * @since 27.01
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
        }

    @Test
    void shouldReleaseChannelWhenTopicConnectFails()
        {
        ManagedChannel channel = mock(ManagedChannel.class);
        SimpleDaemonPoolExecutor executor = mock(SimpleDaemonPoolExecutor.class);
        FailingConnectService service = new FailingConnectService(channel, executor);

        assertThrows(IllegalStateException.class, service::start);

        verify(channel).shutdownNow();
        verify(executor).stop();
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
            throw new IllegalStateException("proxy unavailable");
            }

        private final ManagedChannel f_channel;

        private final SimpleDaemonPoolExecutor f_executor;
        }
    }
