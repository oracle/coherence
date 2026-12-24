/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.client.common.v1;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Message;
import com.google.protobuf.StringValue;

import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.grpc.client.common.GrpcConnection;
import com.oracle.coherence.grpc.client.common.GrpcRemoteCacheService;
import com.oracle.coherence.grpc.messages.common.v1.Complete;
import com.oracle.coherence.grpc.messages.common.v1.ErrorMessage;
import com.oracle.coherence.grpc.messages.common.v1.HeartbeatMessage;
import com.oracle.coherence.grpc.messages.proxy.v1.InitResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceGrpc;

import com.tangosol.internal.net.grpc.DefaultRemoteGrpcCacheServiceDependencies;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.Cluster;
import com.tangosol.net.LocalMember;
import com.tangosol.net.RequestIncompleteException;
import com.tangosol.util.UUID;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.Context;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.ForwardingClientCallListener.SimpleForwardingClientCallListener;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests request observer lifetimes on an in-process V1 subChannel.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
class GrpcConnectionV1CancellationTest
    {
    @Test
    void shouldNotifyPartiallyAnsweredRequestOnceOnCancellation() throws Exception
        {
        connect(0, false);
        Probe pending = new Probe();
        m_connection.poll(StringValue.of("hold"), pending);

        assertEquals(List.of(RESULT), pending.f_events);
        assertEquals(1, pendingObservers().size());

        cancelSubChannel();

        assertTrue(pendingObservers().isEmpty());
        assertEquals(List.of(RESULT, Status.Code.CANCELLED), pending.f_events);
        }

    @Test
    void shouldLeaveCompletedAndRejectedRequestsUntouchedOnCancellation() throws Exception
        {
        connect(0, false);
        Probe completed = new Probe();
        Probe rejected  = new Probe();
        m_connection.poll(StringValue.of("complete"), completed);
        m_connection.poll(StringValue.of("reject"), rejected);

        assertEquals(List.of(RESULT, "complete"), completed.f_events);
        assertEquals(List.of("request error: rejected"), rejected.f_events);
        assertTrue(pendingObservers().isEmpty());

        cancelSubChannel();

        assertEquals(List.of(RESULT, "complete"), completed.f_events);
        assertEquals(List.of("request error: rejected"), rejected.f_events);
        assertTrue(pendingObservers().isEmpty());
        }

    @Test
    void shouldRetireAcknowledgedHeartbeatBeforeCancellation() throws Exception
        {
        connect(0, false);
        Probe heartbeat = new Probe();
        m_connection.poll(HeartbeatMessage.newBuilder().setAck(true).build(), heartbeat);
        ProxyRequest request = awaitHeartbeat();

        assertTrue(request.getHeartbeat().getAck());
        assertEquals(1, m_connection.getHeartbeatsAcked());
        assertFalse(pendingObservers().containsKey(request.getId()));
        assertEquals(List.of(HeartbeatMessage.getDefaultInstance(), "complete"), heartbeat.f_events);

        cancelSubChannel();

        assertEquals(List.of(HeartbeatMessage.getDefaultInstance(), "complete"), heartbeat.f_events);
        }

    @Test
    void shouldCompleteHeartbeatWithoutAnAcknowledgmentRequest() throws Exception
        {
        connect(0, false);
        Probe heartbeat = new Probe();
        m_connection.poll(HeartbeatMessage.getDefaultInstance(), heartbeat);
        ProxyRequest request = awaitHeartbeat();

        assertFalse(request.getHeartbeat().getAck());
        assertEquals(0, m_connection.getHeartbeatsAcked());
        assertFalse(pendingObservers().containsKey(request.getId()));
        assertEquals(List.of("complete"), heartbeat.f_events);

        cancelSubChannel();

        assertEquals(List.of("complete"), heartbeat.f_events);
        }

    @Test
    void shouldCancelAHeartbeatStillAwaitingAcknowledgment() throws Exception
        {
        f_peer.m_fAcknowledge = false;
        connect(0, false);
        Probe heartbeat = new Probe();
        m_connection.poll(HeartbeatMessage.newBuilder().setAck(true).build(), heartbeat);
        ProxyRequest request = awaitHeartbeat();

        assertEquals(0, m_connection.getHeartbeatsAcked());
        assertTrue(pendingObservers().containsKey(request.getId()));
        assertTrue(heartbeat.f_events.isEmpty());

        cancelSubChannel();

        assertTrue(pendingObservers().isEmpty());
        assertEquals(List.of(Status.Code.CANCELLED), heartbeat.f_events);
        }

    @ParameterizedTest(name = "require heartbeat acknowledgment = {0}")
    @ValueSource(booleans = {true, false})
    void shouldNotAccumulatePeriodicHeartbeatObservers(boolean fAck) throws Exception
        {
        connect(100, fAck);
        List<ProxyRequest> requests = List.of(awaitHeartbeat(), awaitHeartbeat(), awaitHeartbeat());
        // the next scheduled send begins after all three sampled polls have returned
        awaitHeartbeat();
        List<Long> ids = requests.stream().map(ProxyRequest::getId).distinct().toList();

        assertEquals(requests.size(), ids.size());
        assertTrue(requests.stream().allMatch(request -> request.getHeartbeat().getAck() == fAck));
        assertTrue(m_connection.getHeartbeatsSent() >= ids.size());
        if (fAck)
            {
            Eventually.assertDeferred(m_connection::getHeartbeatsAcked, greaterThanOrEqualTo((long) ids.size()),
                    within(5, TimeUnit.SECONDS));
            }
        else
            {
            assertEquals(0, m_connection.getHeartbeatsAcked());
            }

        assertTrue(m_connection.isConnected());
        Map<?, ?> pending = pendingObservers();
        assertEquals(List.of(), ids.stream().filter(pending::containsKey).toList(),
                "periodic heartbeat request IDs still pending with ack=" + fAck);
        }

    // ----- test helpers ---------------------------------------------------

    private void connect(long cHeartbeatMillis, boolean fAck) throws Exception
        {
        String sName = InProcessServerBuilder.generateName();
        m_server = InProcessServerBuilder.forName(sName).directExecutor().addService(f_peer).build().start();
        m_channel = InProcessChannelBuilder.forName(sName).directExecutor().intercept(f_clientStatus).build();

        Cluster cluster = mock(Cluster.class);
        when(cluster.getLocalMember()).thenReturn(mock(LocalMember.class));
        GrpcRemoteCacheService service = new GrpcRemoteCacheService();
        service.setCluster(cluster);
        var serviceDeps = new DefaultRemoteGrpcCacheServiceDependencies();
        serviceDeps.setRequestTimeoutMillis(5_000);
        serviceDeps.setHeartbeatInterval(cHeartbeatMillis);
        serviceDeps.setRequireHeartbeatAck(fAck);

        var deps = new GrpcConnection.DefaultDependencies("Test", serviceDeps, m_channel, 1, 1,
                new DefaultSerializer());
        m_connection = new GrpcConnectionV1(service, deps, StringValue.class);
        f_context.run(m_connection::connect);
        assertTrue(m_connection.isConnected());
        assertEquals(1, m_connection.getProtocolVersion());
        }

    private void cancelSubChannel()
        {
        assertTrue(m_connection.isConnected());
        assertTrue(f_context.cancel(null));
        assertEquals(List.of(Status.Code.CANCELLED), f_peer.f_terminalStatuses, "server request observer");
        assertEquals(List.of(Status.Code.CANCELLED), f_clientStatus.f_terminalStatuses, "client transport");
        assertFalse(m_connection.isConnected());
        }

    private ProxyRequest awaitHeartbeat() throws InterruptedException
        {
        ProxyRequest request = f_peer.f_heartbeats.poll(5, TimeUnit.SECONDS);
        assertNotNull(request, "the peer did not receive a heartbeat");
        return request;
        }

    private Map<?, ?> pendingObservers() throws ReflectiveOperationException
        {
        // measure retention while the stream is open, before close can clear the map
        Field field = GrpcConnectionV1.class.getDeclaredField("m_mapFuture");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(m_connection);
        }

    @AfterEach
    void close()
        {
        if (m_connection != null)
            {
            m_connection.close();
            }
        f_context.close();
        if (m_channel != null)
            {
            m_channel.shutdownNow();
            }
        if (m_server != null)
            {
            m_server.shutdownNow();
            }
        }

    private static class Probe implements StreamObserver<Message>
        {
        @Override
        public void onNext(Message value)
            {
            f_events.add(value);
            }

        @Override
        public void onError(Throwable error)
            {
            f_events.add(error instanceof RequestIncompleteException
                    ? "request error: " + error.getMessage() : Status.fromThrowable(error).getCode());
            }

        @Override
        public void onCompleted()
            {
            f_events.add("complete");
            }

        private final List<Object> f_events = new CopyOnWriteArrayList<>();
        }

    private static class ClientStatus implements ClientInterceptor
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
                        public void onClose(Status status, Metadata trailers)
                            {
                            f_terminalStatuses.add(status.getCode());
                            super.onClose(status, trailers);
                            }
                        }, headers);
                    }
                };
            }

        private final List<Status.Code> f_terminalStatuses = new CopyOnWriteArrayList<>();
        }

    private static class Peer extends ProxyServiceGrpc.ProxyServiceImplBase
        {
        @Override
        public StreamObserver<ProxyRequest> subChannel(StreamObserver<ProxyResponse> replies)
            {
            return new StreamObserver<>()
                {
                @Override
                public void onNext(ProxyRequest request)
                    {
                    var reply = ProxyResponse.newBuilder().setId(request.getId());
                    switch (request.getRequestCase())
                        {
                        case INIT -> replies.onNext(reply.setInit(InitResponse.newBuilder().setProtocolVersion(1)
                                .setUuid(ByteString.copyFrom(new UUID().toByteArray()))).build());
                        case HEARTBEAT ->
                            {
                            if (request.getHeartbeat().getAck() && m_fAcknowledge)
                                {
                                replies.onNext(reply.setHeartbeat(HeartbeatMessage.getDefaultInstance()).build());
                                }
                            f_heartbeats.add(request);
                            }
                        case MESSAGE ->
                            {
                            Any message = request.getMessage();
                            if (message.equals(Any.pack(StringValue.of("reject"))))
                                {
                                replies.onNext(reply.setError(ErrorMessage.newBuilder().setMessage("rejected")).build());
                                }
                            else
                                {
                                replies.onNext(reply.setMessage(Any.pack(RESULT)).build());
                                if (message.equals(Any.pack(StringValue.of("complete"))))
                                    {
                                    replies.onNext(reply.setComplete(Complete.getDefaultInstance()).build());
                                    }
                                }
                            }
                        default -> throw new AssertionError("Unexpected request: " + request);
                        }
                    }

                @Override
                public void onError(Throwable error)
                    {
                    // observe transport cancellation without sending a terminal response
                    f_terminalStatuses.add(Status.fromThrowable(error).getCode());
                    }

                @Override
                public void onCompleted()
                    {
                    f_terminalStatuses.add(Status.Code.OK);
                    replies.onCompleted();
                    }
                };
            }

        private final BlockingQueue<ProxyRequest> f_heartbeats = new LinkedBlockingQueue<>();
        private final List<Status.Code> f_terminalStatuses = new CopyOnWriteArrayList<>();
        private boolean m_fAcknowledge = true;
        }

    private static final StringValue RESULT = StringValue.of("result");

    private final Peer                       f_peer         = new Peer();
    private final ClientStatus               f_clientStatus = new ClientStatus();
    private final Context.CancellableContext f_context      = Context.current().withCancellation();

    private Server           m_server;
    private ManagedChannel   m_channel;
    private GrpcConnectionV1 m_connection;
    }
