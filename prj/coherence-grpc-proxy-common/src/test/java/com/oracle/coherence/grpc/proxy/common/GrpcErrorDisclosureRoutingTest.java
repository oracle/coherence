/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common;

import com.google.protobuf.Message;
import com.google.protobuf.Any;
import com.google.protobuf.Int32Value;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.GrpcServiceProtocol;
import com.oracle.coherence.grpc.SafeStreamObserver;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerErrorResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.proxy.common.v0.MapListenerProxy;
import com.oracle.coherence.grpc.proxy.common.v0.NamedCacheService;
import com.oracle.coherence.grpc.proxy.common.v0.ResponseHandlers;

import com.tangosol.application.Context;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.GrpcAcceptor;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcConnection;
import com.tangosol.internal.util.DaemonPool;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.grpc.GrpcDependencies;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;
import com.tangosol.net.messaging.Protocol;
import com.tangosol.util.UUID;

import io.grpc.BindableService;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.services.HealthStatusManager;
import io.grpc.stub.StreamObserver;

import java.io.Closeable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for configured gRPC diagnostics routing.
 *
 * @author Aleks Seovic  2026.05.20
 * @since 26.04
 */
class GrpcErrorDisclosureRoutingTest
    {
    @Test
    void shouldApplySafeDisclosureToV0ResponseHandlerErrors()
        {
        CapturingObserver<String> observer = new CapturingObserver<>();
        StreamObserver<String>    safe     = SafeStreamObserver.ensureSafeObserver(observer,
                GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);

        ResponseHandlers.handleUnary(null, new IllegalStateException("secret token"), safe);

        StatusRuntimeException error = (StatusRuntimeException) observer.getError();
        assertEquals(Status.INTERNAL.getCode(), error.getStatus().getCode());
        assertEquals(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE, error.getStatus().getDescription());
        assertTrue(ErrorsHelper.getRemoteStack(error).isEmpty());
        }

    @Test
    void shouldApplySafeDisclosureToV1ProxyChannelErrors()
            throws Exception
        {
        CapturingObserver<ProxyResponse> observer = new CapturingObserver<>();
        TestProxyServiceChannel          channel  = new TestProxyServiceChannel(
                new TestGrpcService(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE), observer);

        setProtocol(channel, new TestProtocol());
        channel.send(7, new IllegalStateException("secret token"));

        ProxyResponse response = observer.getValues().get(0);
        assertEquals(7, response.getId());
        assertEquals(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE, response.getError().getMessage());
        assertFalse(response.getError().hasError());
        }

    @Test
    void shouldApplySafeDisclosureToV0MapListenerPayloadErrors()
        {
        TestMapListenerProxy       proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        MapListenerErrorResponse  error = proxy.error("listener-one", new IllegalStateException("secret token"));

        assertEquals("listener-one", error.getUid());
        assertEquals(Status.Code.FAILED_PRECONDITION.value(), error.getCode());
        assertEquals(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE, error.getMessage());
        assertEquals(0, error.getStackCount());
        }

    @Test
    void shouldMapDirectSecurityFailureInV0MapListenerPayload()
        {
        TestMapListenerProxy      proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_DIAGNOSTIC);
        MapListenerErrorResponse error = proxy.error("listener-security-direct", new SecurityException("denied"));

        assertEquals("listener-security-direct", error.getUid());
        assertEquals(Status.Code.PERMISSION_DENIED.value(), error.getCode());
        assertEquals("denied", error.getMessage());
        assertTrue(error.getStackCount() > 0);
        }

    @Test
    void shouldMapWrappedSecurityFailureInSafeV0MapListenerPayload()
        {
        TestMapListenerProxy proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        MapListenerErrorResponse error = proxy.error("listener-security-wrapped",
                new CompletionException(new SecurityException("secret denial detail")));

        assertEquals("listener-security-wrapped", error.getUid());
        assertEquals(Status.Code.PERMISSION_DENIED.value(), error.getCode());
        assertEquals(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE, error.getMessage());
        assertEquals(0, error.getStackCount());
        }

    @Test
    void shouldPreserveInvalidArgumentV0MapListenerPayloadErrors()
        {
        TestMapListenerProxy      proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_DIAGNOSTIC);
        MapListenerErrorResponse error = proxy.error("listener-invalid", new IllegalArgumentException("bad request"));

        assertEquals("listener-invalid", error.getUid());
        assertEquals(Status.Code.INVALID_ARGUMENT.value(), error.getCode());
        assertEquals("bad request", error.getMessage());
        assertTrue(error.getStackCount() > 0);
        }

    @Test
    void shouldPreserveBoundedStatusDescriptionForSafeV0MapListenerPayloadErrors()
        {
        TestMapListenerProxy       proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        MapListenerErrorResponse  error = proxy.error("listener-two",
                Status.INVALID_ARGUMENT.withDescription("bad listener request").asRuntimeException());

        assertEquals("listener-two", error.getUid());
        assertEquals(Status.Code.INVALID_ARGUMENT.value(), error.getCode());
        assertEquals("bad listener request", error.getMessage());
        assertEquals(0, error.getStackCount());
        }

    @Test
    void shouldPreserveDiagnosticV0MapListenerPayloadErrors()
        {
        TestMapListenerProxy      proxy = new TestMapListenerProxy(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_DIAGNOSTIC);
        MapListenerErrorResponse error = proxy.error("listener-three", new IllegalStateException("secret token"));

        assertEquals("listener-three", error.getUid());
        assertEquals(Status.Code.FAILED_PRECONDITION.value(), error.getCode());
        assertEquals("secret token", error.getMessage());
        assertTrue(error.getStackCount() > 0);
        }

    @Test
    void shouldGateChannelzButKeepHealth()
        {
        TestGrpcAcceptorController controller = new TestGrpcAcceptorController();
        HealthStatusManager        health     = new HealthStatusManager();

        com.tangosol.internal.net.service.peer.acceptor.DefaultGrpcAcceptorDependencies deps =
                new com.tangosol.internal.net.service.peer.acceptor.DefaultGrpcAcceptorDependencies();
        deps.setChannelz(GrpcDiagnosticsPolicy.CHANNELZ_DISABLED);

        List<BindableService> list = controller.bindables(deps, health);
        assertEquals(1, list.size());
        assertEquals("grpc.health.v1.Health", list.get(0).bindService().getServiceDescriptor().getName());

        deps.setChannelz(GrpcDiagnosticsPolicy.CHANNELZ_ENABLED);
        list = controller.bindables(deps, health);
        assertEquals(2, list.size());
        assertEquals("grpc.channelz.v1.Channelz", list.get(0).bindService().getServiceDescriptor().getName());
        assertEquals("grpc.health.v1.Health", list.get(1).bindService().getServiceDescriptor().getName());
        }

    @Test
    void shouldCompleteLegacyHalfCloseExactlyOnce() throws Exception
        {
        LifecycleFixture f = new LifecycleFixture((request, observer) -> observer.onCompleted());
        f.channel.onCompleted();
        f.channel.onCompleted();
        f.channel.close();
        f.channel.onNext(request(3));
        assertEquals(1, f.output.completions);
        assertEquals(0, f.output.failures);
        assertEquals(1, f.closes);
        assertEquals(1, f.service.removals);
        assertEquals(0, f.calls);
        assertEquals(1, f.connection.closes);
        assertFalse(f.connection.wait);
        }

    @Test
    void shouldDrainLegacyRepliesBeforeHalfClose() throws Exception
        {
        List<StreamObserver<Message>> replies = new ArrayList<>();
        LifecycleFixture f = new LifecycleFixture((request, observer) -> replies.add(observer));
        f.channel.onNext(request(1));
        f.channel.onNext(request(2));
        f.channel.onCompleted();
        assertEquals(0, f.closes);
        replies.get(0).onNext(Int32Value.of(7));
        replies.get(0).onCompleted();
        assertEquals(0, f.output.completions);
        replies.get(1).onError(Status.INVALID_ARGUMENT.asRuntimeException());
        assertEquals(1, f.output.completions);
        assertEquals(0, f.output.failures);
        assertEquals(3, f.output.getValues().size());
        assertTrue(f.output.getValues().get(1).hasComplete());
        assertTrue(f.output.getValues().get(2).hasError());
        assertEquals(1, f.closes);
        }

    @Test
    void shouldRetainLegacyHandlerAfterInlineReply() throws Exception
        {
        LifecycleFixture[] box = new LifecycleFixture[1];
        int[] duringHandler = {-1, -1};
        box[0] = new LifecycleFixture((request, observer) ->
            {
            observer.onCompleted();
            box[0].channel.onCompleted();
            duringHandler[0] = box[0].closes;
            duringHandler[1] = box[0].output.completions;
            });
        box[0].channel.onNext(request(1));
        assertEquals(0, duringHandler[0]);
        assertEquals(0, duringHandler[1]);
        assertEquals(1, box[0].closes);
        assertEquals(1, box[0].output.completions);
        }

    @Test
    void shouldDrainExecutorQueuedLegacyRequests() throws Exception
        {
        List<Runnable> tasks = new ArrayList<>();
        LifecycleFixture f = new LifecycleFixture((request, observer) -> observer.onCompleted());
        StreamObserver<ProxyRequest> input = f.channel.async(tasks::add);
        input.onNext(request(1));
        input.onNext(request(2));
        input.onCompleted();
        assertEquals(0, f.closes);
        tasks.get(0).run();
        assertEquals(0, f.closes);
        tasks.get(1).run();
        assertEquals(2, f.calls);
        assertEquals(1, f.output.completions);
        assertEquals(1, f.service.removals);
        }

    @Test
    void shouldRetireQueuedLegacyRequestsAfterCancellation() throws Exception
        {
        List<Runnable> tasks = new ArrayList<>();
        LifecycleFixture f = new LifecycleFixture((request, observer) -> observer.onCompleted());
        StreamObserver<ProxyRequest> input = f.channel.async(tasks::add);
        input.onNext(request(1));
        input.onNext(request(2));
        input.onError(Status.CANCELLED.asRuntimeException());
        input.onCompleted();
        tasks.forEach(Runnable::run);
        assertEquals(0, f.calls);
        assertEquals(1, f.output.failures);
        assertEquals(0, f.output.completions);
        assertEquals(1, f.closes);
        assertEquals(1, f.service.removals);
        }

    @Test
    void shouldAbortLegacyServiceWithoutWaitingForAsyncResponse() throws Exception
        {
        List<StreamObserver<Message>> replies = new ArrayList<>();
        LifecycleFixture f = new LifecycleFixture((request, observer) -> replies.add(observer));
        f.channel.onNext(request(1));
        f.channel.close();
        replies.get(0).onNext(Int32Value.of(9));
        replies.get(0).onCompleted();
        f.channel.close();
        assertEquals(1, f.output.failures);
        assertEquals(0, f.output.completions);
        assertTrue(f.output.getValues().isEmpty());
        assertEquals(1, f.closes);
        assertEquals(1, f.service.removals);
        assertEquals(1, f.connection.closes);
        assertTrue(f.connection.wait);
        }

    @Test
    void shouldRetainLegacyHandlerDuringServiceClose() throws Exception
        {
        LifecycleFixture[] box = new LifecycleFixture[1];
        int[] duringHandler = {-1, -1};
        box[0] = new LifecycleFixture((request, observer) ->
            {
            box[0].channel.onError(Status.UNAVAILABLE.asRuntimeException());
            duringHandler[0] = box[0].closes;
            duringHandler[1] = box[0].service.removals;
            });
        box[0].channel.onNext(request(1));
        assertEquals(0, duringHandler[0]);
        assertEquals(0, duringHandler[1]);
        assertEquals(1, box[0].closes);
        assertEquals(1, box[0].output.failures);
        }

    @Test
    void shouldRetireLegacyRequestAfterExecutorRejection() throws Exception
        {
        LifecycleFixture f = new LifecycleFixture((request, observer) -> observer.onCompleted());
        f.channel.async(task -> { throw new RejectedExecutionException(); }).onNext(request(1));
        assertEquals(0, f.calls);
        assertEquals(1, f.output.failures);
        assertEquals(1, f.closes);
        assertEquals(1, f.service.removals);
        }

    @Test
    void shouldRemoveLegacyChannelWhenProtocolCloseFails() throws Exception
        {
        LifecycleFixture f = new LifecycleFixture((request, observer) -> observer.onCompleted());
        f.failClose = true;
        f.channel.onCompleted();
        f.channel.onCompleted();
        assertEquals(0, f.output.completions);
        assertEquals(1, f.output.failures);
        assertEquals(1, f.closes);
        assertEquals(1, f.service.removals);
        assertEquals(1, f.connection.closes);
        assertFalse(f.connection.wait);
        }

    @Test
    void shouldFinishLegacyRequestWhenHandlerThrows() throws Exception
        {
        LifecycleFixture f = new LifecycleFixture((request, observer) ->
            { throw Status.INVALID_ARGUMENT.asRuntimeException(); });
        f.channel.onNext(request(1));
        f.channel.onCompleted();
        assertTrue(f.output.getValues().get(0).hasError());
        assertEquals(1, f.output.completions);
        assertEquals(1, f.closes);
        }

    private static ProxyRequest request(long id)
        {
        return ProxyRequest.newBuilder().setId(id).setMessage(Any.pack(Int32Value.of(7))).build();
        }

    private static class LifecycleFixture
        {
        LifecycleFixture(BiConsumer<Message, StreamObserver<Message>> handler) throws Exception
            {
            setProtocol(channel, new TestProtocol()
                {
                @Override
                public void onRequest(Message request, StreamObserver<Message> observer)
                    {
                    calls++;
                    handler.accept(request, observer);
                    }

                @Override
                public void close()
                    {
                    closes++;
                    if (failClose)
                        {
                        throw new IllegalStateException("close failed");
                        }
                    }
                });
            Field connectionField = ProxyServiceChannel.class.getDeclaredField("m_connection");
            connectionField.setAccessible(true);
            connectionField.set(channel, connection);
            for (String name : List.of("m_clientUUID", "m_clzRequest"))
                {
                Field field = ProxyServiceChannel.class.getDeclaredField(name);
                field.setAccessible(true);
                field.set(channel, name.equals("m_clientUUID") ? new UUID() : Int32Value.class);
                }
            }

        final RecordingConnection connection = new RecordingConnection();
        final TestGrpcService service = new TestGrpcService(GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        final CapturingObserver<ProxyResponse> output = new CapturingObserver<>();
        final TestProxyServiceChannel channel = new TestProxyServiceChannel(service, output);
        int calls;
        int closes;
        boolean failClose;
        }

    private static class RecordingConnection extends GrpcConnection<Message>
        {
        @Override
        public void close(boolean notify, Throwable error, boolean waitForClose)
            {
            closes++;
            wait = waitForClose;
            }

        int closes;
        boolean wait;
        }

    private static void setProtocol(ProxyServiceChannel channel, GrpcServiceProtocol<?, ?> protocol)
            throws Exception
        {
        Field field = ProxyServiceChannel.class.getDeclaredField("m_protocol");
        field.setAccessible(true);
        field.set(channel, protocol);
        }

    private static class TestProxyServiceChannel
            extends ProxyServiceChannel
        {
        TestProxyServiceChannel(GrpcService service, StreamObserver<ProxyResponse> observer)
            {
            super(service, observer, () -> null);
            }

        void send(long nId, Throwable thrown)
            {
            sendError(nId, thrown);
            }
        }

    private static class TestGrpcService
            implements GrpcService
        {
        TestGrpcService(String sErrorDisclosure)
            {
            f_sErrorDisclosure = sErrorDisclosure;
            }

        @Override
        public ConfigurableCacheFactory getCCF(String sScope)
            {
            throw new UnsupportedOperationException();
            }

        @Override
        public Serializer getSerializer(String sFormat, ClassLoader loader)
            {
            throw new UnsupportedOperationException();
            }

        @Override
        public Dependencies getDependencies()
            {
            return new Dependencies()
                {
                @Override
                public Optional<Context> getContext()
                    {
                    return Optional.empty();
                    }

                @Override
                public String getErrorDisclosure()
                    {
                    return f_sErrorDisclosure;
                    }
                };
            }

        @Override
        public void addCloseable(Closeable closeable)
            {
            }

        @Override
        public void removeCloseable(Closeable closeable)
            {
            removals++;
            }

        int removals;

        @Override
        public GrpcAcceptor getGrpcAcceptor()
            {
            throw new UnsupportedOperationException();
            }

        private final String f_sErrorDisclosure;
        }

    private static class TestMapListenerProxy
            extends MapListenerProxy
        {
        TestMapListenerProxy(String sErrorDisclosure)
            {
            super((NamedCacheService) null, new CapturingObserver<>(), 0, sErrorDisclosure);
            }

        @Override
        public MapListenerErrorResponse error(String uid, Throwable t)
            {
            return super.error(uid, t);
            }
        }

    private static class TestProtocol
            implements GrpcServiceProtocol<Message, Message>
        {
        @Override
        public String getProtocol()
            {
            return "test";
            }

        @Override
        public int getVersion()
            {
            return 1;
            }

        @Override
        public int getSupportedVersion()
            {
            return 1;
            }

        @Override
        public Class<Message> getRequestType()
            {
            return Message.class;
            }

        @Override
        public Class<Message> getResponseType()
            {
            return Message.class;
            }

        @Override
        public Serializer getSerializer()
            {
            return new DefaultSerializer();
            }

        @Override
        public void init(GrpcService service, InitRequest request, int nVersion, UUID clientUUID,
                StreamObserver<Message> observer, GrpcConnection<Message> connection)
            {
            }

        @Override
        public void onRequest(Message request, StreamObserver<Message> observer)
            {
            }

        @Override
        public void close()
            {
            }

        @Override
        public Protocol[] getExtendProtocols()
            {
            return new Protocol[0];
            }
        }

    private static class TestGrpcAcceptorController
            extends BaseGrpcAcceptorController
        {
        List<BindableService> bindables(
                com.tangosol.internal.net.service.peer.acceptor.GrpcAcceptorDependencies dependencies,
                HealthStatusManager health)
            {
            return createBindableServices(dependencies, health);
            }

        @Override
        protected GrpcServiceDependencies createServiceDeps(GrpcServiceDependencies defaultDeps)
            {
            return defaultDeps;
            }

        @Override
        protected void startInternal(List<io.grpc.ServerServiceDefinition> listService, List<BindableService> listBindable)
            {
            }

        @Override
        protected void stopInternal()
            {
            }

        @Override
        public GrpcDependencies.ServerType getServerType()
            {
            return GrpcDependencies.ServerType.Asynchronous;
            }

        @Override
        public String getInProcessName()
            {
            return null;
            }

        @Override
        public int getLocalPort()
            {
            return -1;
            }

        @Override
        public void setDaemonPool(DaemonPool pool)
            {
            }
        }

    private static class CapturingObserver<T>
            implements StreamObserver<T>
        {
        @Override
        public void onNext(T value)
            {
            f_listValue.add(value);
            }

        @Override
        public void onError(Throwable t)
            {
            f_error = t;
            failures++;
            }

        @Override
        public void onCompleted()
            {
            f_fCompleted = true;
            completions++;
            }

        int completions;
        int failures;

        List<T> getValues()
            {
            return f_listValue;
            }

        Throwable getError()
            {
            return f_error;
            }

        @SuppressWarnings("unused")
        boolean isCompleted()
            {
            return f_fCompleted;
            }

        private final List<T> f_listValue = new ArrayList<>();

        private Throwable f_error;

        private boolean f_fCompleted;
        }
    }
