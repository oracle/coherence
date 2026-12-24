/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package netty.grpc.proxy;

import com.google.protobuf.Any;

import com.oracle.coherence.grpc.NamedCacheProtocol;
import com.oracle.coherence.grpc.client.common.GrpcConnection;
import com.oracle.coherence.grpc.client.common.GrpcRemoteCacheService;
import com.oracle.coherence.grpc.client.common.v1.GrpcConnectionV1;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;

import com.tangosol.internal.net.grpc.DefaultRemoteGrpcCacheServiceDependencies;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.CacheFactory;

import grpc.proxy.FindGrpcProxyPort;
import grpc.proxy.version_1.BaseVersionOneGrpcServiceIT;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.Context;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.ForwardingClientCallListener.SimpleForwardingClientCallListener;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks terminal delivery when a v1 cache operation races subChannel cancellation.
 *
 * @author Aleks Seovic  2026.12.24
 * @since 27.01
 */
class GrpcConnectionCancellationIT extends BaseVersionOneGrpcServiceIT
    {
    @ParameterizedTest
    @EnumSource(Delivery.class)
    void shouldDeliverOneTerminalCallback(Delivery delivery) throws Exception
        {
        FinalReplyGate gate = new FinalReplyGate();
        ManagedChannel channel = ManagedChannelBuilder.forAddress("127.0.0.1", FindGrpcProxyPort.local())
                .usePlaintext().intercept(gate).build();
        GrpcRemoteCacheService service = new GrpcRemoteCacheService();
        service.setCluster(CacheFactory.getCluster());
        var serviceDeps = new DefaultRemoteGrpcCacheServiceDependencies();
        serviceDeps.setRequestTimeoutMillis(10_000);
        var deps = new GrpcConnection.DefaultDependencies(NamedCacheProtocol.PROTOCOL_NAME, serviceDeps,
                channel, NamedCacheProtocol.VERSION, NamedCacheProtocol.VERSION, new DefaultSerializer());
        GrpcConnectionV1 connection = new GrpcConnectionV1(service, deps, NamedCacheResponse.class);

        try (Context.CancellableContext context = Context.current().withCancellation())
            {
            context.run(connection::connect);
            Probe probe = new Probe();
            connection.poll(NamedCacheRequest.newBuilder()
                    .setType(NamedCacheRequestType.EnsureCache)
                    .setMessage(Any.pack(EnsureCacheRequest.newBuilder().setCache("cancel-final-reply").build()))
                    .build(), probe);

            Runnable complete = gate.f_complete.get(10, TimeUnit.SECONDS);
            assertEquals(1, probe.f_results.size());
            assertNotEquals(0, probe.f_results.get(0).getCacheId());
            assertTrue(probe.f_terminal.isEmpty());

            switch (delivery)
                {
                case REPLY_FIRST ->
                    {
                    complete.run();
                    context.cancel(null);
                    }
                case CANCELLATION_FIRST ->
                    {
                    context.cancel(null);
                    assertEquals(Status.Code.CANCELLED, gate.f_close.get(10, TimeUnit.SECONDS));
                    complete.run();
                    }
                case CONCURRENT ->
                    {
                    var executor = Executors.newSingleThreadExecutor();
                    try
                        {
                        CyclicBarrier start = new CyclicBarrier(2);
                        var reply = executor.submit(() ->
                            {
                            start.await(10, TimeUnit.SECONDS);
                            complete.run();
                            return null;
                            });
                        start.await(10, TimeUnit.SECONDS);
                        context.cancel(null);
                        reply.get(10, TimeUnit.SECONDS);
                        }
                    finally
                        {
                        executor.shutdownNow();
                        }
                    }
                }

            assertEquals(Status.Code.CANCELLED, gate.f_close.get(10, TimeUnit.SECONDS));
            assertFalse(connection.isConnected());
            assertEquals(1, probe.f_terminal.size(), probe.f_terminal::toString);
            Status.Code outcome = probe.f_terminal.get(0);
            switch (delivery)
                {
                case REPLY_FIRST -> assertEquals(Status.Code.OK, outcome);
                case CANCELLATION_FIRST -> assertEquals(Status.Code.CANCELLED, outcome);
                case CONCURRENT -> assertTrue(outcome == Status.Code.OK || outcome == Status.Code.CANCELLED);
                }
            }
        finally
            {
            connection.close();
            channel.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
            }
        }

    enum Delivery
        {
        REPLY_FIRST, CANCELLATION_FIRST, CONCURRENT
        }

    private static class Probe implements StreamObserver<NamedCacheResponse>
        {
        @Override
        public void onNext(NamedCacheResponse response)
            {
            f_results.add(response);
            }

        @Override
        public void onError(Throwable error)
            {
            f_terminal.add(Status.fromThrowable(error).getCode());
            }

        @Override
        public void onCompleted()
            {
            f_terminal.add(Status.Code.OK);
            }

        private final List<NamedCacheResponse> f_results  = new CopyOnWriteArrayList<>();
        private final List<Status.Code>        f_terminal = new CopyOnWriteArrayList<>();
        }

    /** Hold the proxy's actual Complete envelope at the client dispatch boundary. */
    private static class FinalReplyGate implements ClientInterceptor
        {
        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method,
                CallOptions options, Channel channel)
            {
            return new SimpleForwardingClientCall<>(channel.newCall(method, options))
                {
                @Override
                public void start(Listener<RespT> listener, Metadata headers)
                    {
                    super.start(new SimpleForwardingClientCallListener<>(listener)
                        {
                        @Override
                        public void onMessage(RespT message)
                            {
                            if (message instanceof ProxyResponse response && response.hasComplete())
                                {
                                f_complete.complete(() -> listener.onMessage(message));
                                }
                            else
                                {
                                super.onMessage(message);
                                }
                            }

                        @Override
                        public void onClose(Status status, Metadata trailers)
                            {
                            super.onClose(status, trailers);
                            f_close.complete(status.getCode());
                            }
                        }, headers);
                    }
                };
            }

        private final CompletableFuture<Runnable>    f_complete = new CompletableFuture<>();
        private final CompletableFuture<Status.Code> f_close    = new CompletableFuture<>();
        }
    }
