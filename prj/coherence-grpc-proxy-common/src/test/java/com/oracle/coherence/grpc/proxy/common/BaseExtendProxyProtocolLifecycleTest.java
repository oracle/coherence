/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Message;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.tangosol.coherence.component.net.extend.message.GrpcMessageWrapper;
import com.tangosol.coherence.component.net.extend.message.response.GrpcResponse;
import com.tangosol.coherence.component.net.extend.messageFactory.GrpcMessageFactory;
import com.tangosol.coherence.component.net.extend.proxy.GrpcExtendProxy;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcChannel;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcConnection;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.net.messaging.Channel;
import com.tangosol.net.messaging.Protocol;
import com.tangosol.util.ThreadGate;
import com.tangosol.util.UUID;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for Extend request admission while a gRPC proxy channel closes.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
class BaseExtendProxyProtocolLifecycleTest
    {
    @Test
    void shouldReturnTerminalErrorForClosedChannel()
        {
        TestChannel channel = new TestChannel(new TestConnection(), 0);
        channel.closeInternal(false, null, 0L);
        Observer<Any> observer = new Observer<>();
        protocol(channel).process(request(0), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error instanceof StatusRuntimeException);
        assertEquals(0, channel.cReceived);
        assertFalse(observer.fCompleted);
        }

    @Test
    void shouldDispatchServiceAndSubChannelRequests()
        {
        TestConnection connection = new TestConnection();
        TestChannel channel = new TestChannel(connection, 0);
        TestChannel subChannel = new TestChannel(connection, 17);
        channel.subChannel = subChannel;
        TestProtocol protocol = protocol(channel);
        Observer<Any> mainObserver = new Observer<>();
        Observer<Any> subObserver = new Observer<>();
        protocol.process(request(0), mainObserver);
        protocol.process(request(17), subObserver);
        assertEquals(1, channel.cReceived);
        assertEquals(1, subChannel.cReceived);
        assertEquals(1, mainObserver.values.size());
        assertEquals(1, subObserver.values.size());
        assertEquals(1, mainObserver.cCompleted);
        assertEquals(1, subObserver.cCompleted);
        assertEquals(0, mainObserver.cErrors);
        assertEquals(0, subObserver.cErrors);
        }

    @Test
    void shouldFinishRequestAdmittedBeforeChannelClose()
        {
        TestConnection connection = new TestConnection();
        TestChannel channel = new TestChannel(connection, 0);
        channel.setTestMessageFactory(new TestFactory(false, () -> closeOnOtherThread(channel)));
        Observer<Any> observer = new Observer<>();

        protocol(channel).process(request(0), observer);

        assertEquals(1, observer.cCompleted);
        assertEquals(0, observer.cErrors);
        assertEquals(1, channel.cReceived);
        assertFalse(channel.isOpen());
        }

    @Test
    void shouldPreserveInvalidProxyIdError()
        {
        TestChannel channel = new TestChannel(new TestConnection(), 0);
        Observer<Any> observer = new Observer<>();
        protocol(channel).process(request(19), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error.getCause() instanceof IllegalArgumentException);
        assertEquals(0, channel.cReceived);
        }

    @Test
    void shouldReleaseGateWhenRequestCreationFails()
        {
        TestChannel channel = new TestChannel(new TestConnection(), 0);
        channel.setTestMessageFactory(new TestFactory(true));
        Observer<Any> observer = new Observer<>();
        protocol(channel).process(request(0), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error.getCause() instanceof IllegalStateException);
        closeOnOtherThread(channel);
        assertFalse(channel.isOpen());
        }

    @Test
    void shouldRejectRequestAfterProtocolClose()
        {
        TestProtocol protocol = protocol(new TestChannel(new TestConnection(), 0));
        protocol.close();
        Observer<Any> observer = new Observer<>();
        protocol.process(request(0), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error.getCause() instanceof IllegalStateException);
        }

    @Test
    void shouldRejectRequestWhenServiceChannelIsMissing()
        {
        Observer<Any> observer = new Observer<>();
        protocol(null).process(request(0), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error.getCause() instanceof IllegalStateException);
        }

    @Test
    void shouldRejectRequestWhenServiceProxyIsMissing()
        {
        Observer<Any> observer = new Observer<>();
        new TestProtocol().process(request(0), observer);
        assertEquals(1, observer.cErrors);
        assertTrue(observer.error.getCause() instanceof IllegalStateException);
        assertEquals(0, observer.cCompleted);
        }

    private static void closeOnOtherThread(TestChannel channel)
        {
        FutureTask<Boolean> close = new FutureTask<>(() -> channel.closeInternal(false, null, 0L));
        Thread thread = new Thread(close, "grpc-proxy-lifecycle-closer");
        thread.setDaemon(true);
        thread.start();
        try
            {
            close.get(5L, TimeUnit.SECONDS);
            }
        catch (Exception e)
            {
            throw new AssertionError("channel close did not finish", e);
            }
        }

    private static TestProtocol protocol(TestChannel channel)
        {
        TestProtocol protocol = new TestProtocol();
        protocol.proxy = (GrpcExtendProxy<Any>) Proxy.newProxyInstance(GrpcExtendProxy.class.getClassLoader(),
                new Class<?>[]{GrpcExtendProxy.class}, (proxy, method, args) ->
                    method.getName().equals("getChannel") || method.getName().equals("getGrpcChannel") ? channel : null);
        protocol.m_serviceProxy = protocol.proxy;
        return protocol;
        }

    private static Any request(int nId)
        {
        return Any.newBuilder().setValue(ByteString.copyFrom(new byte[]{(byte) nId})).build();
        }

    private static class TestProtocol extends BaseExtendProxyProtocol<Any, Any>
        {
        private GrpcExtendProxy<Any> proxy;
        private TestProtocol()
            {
            m_serializer = new DefaultSerializer();
            }
        private void process(Any request, StreamObserver<Any> observer)
            {
            onRequestInternal(request, observer);
            }
        @Override protected int getProxyId(Any request)
            {
            return request.getValue().isEmpty() ? 0 : Byte.toUnsignedInt(request.getValue().byteAt(0));
            }
        @Override protected GrpcExtendProxy<Any> initInternal(GrpcService service, InitRequest request, int version, UUID clientUUID)
            {
            return proxy;
            }
        @Override
        protected Any response(int id, Any any)
            {
            return any;
            }
        @Override
        protected Any getMessage(Any request)
            {
            return request;
            }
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
        public Class<Any> getRequestType()
            {
            return Any.class;
            }
        @Override
        public Class<Any> getResponseType()
            {
            return Any.class;
            }
        @Override
        public Protocol[] getExtendProtocols()
            {
            return new Protocol[0];
            }
        }

    private static class TestConnection extends GrpcConnection<Any>
        {
        private TestConnection()
            {
            setThreadGate(new ThreadGate());
            setOpen(true);
            }
        }

    private static class TestChannel extends GrpcChannel<Any>
        {
        private TestChannel subChannel;
        private int cReceived;
        private TestChannel(TestConnection connection, int id)
            {
            setConnection(connection);
            setId(id);
            setSerializer(new DefaultSerializer());
            setMessageFactory(new TestFactory(false));
            setOpen(true);
            }

        private void setTestMessageFactory(TestFactory factory)
            {
            setOpen(false);
            setMessageFactory(factory);
            setOpen(true);
            }

        @Override
        public void close(boolean notify, Throwable error)
            {
            closeInternal(false, error, 0L);
            }

        @Override
        public Peer getConnectionManager()
            {
            return f_peer;
            }

        private final Peer f_peer = new Peer("TestPeer", null, false)
            {
            @Override
            public void onChannelClosed(Channel channel)
                {
                }
            };

        @Override
        public GrpcChannel<Any> getSubChannel(int id)
            {
            return id == 17 ? subChannel : null;
            }
        }

    private static class TestFactory implements GrpcMessageFactory<Any, Any>
        {
        private final boolean fFail;
        private final Runnable fBeforeCreate;

        private TestFactory(boolean fail)
            {
            this(fail, null);
            }

        private TestFactory(boolean fail, Runnable beforeCreate)
            {
            fFail = fail;
            fBeforeCreate = beforeCreate;
            }

        @Override
        public Protocol getProtocol()
            {
            return null;
            }

        @Override
        public int getVersion()
            {
            return 1;
            }

        @Override @SuppressWarnings("unchecked") public <M extends GrpcMessageWrapper> M createRequestMessage(Any request, Serializer serializer)
            {
            if (fFail) { throw new IllegalStateException("test factory failure"); }
            if (fBeforeCreate != null)
                {
                fBeforeCreate.run();
                }
            return (M) message();
            }
        @Override
        public Any createResponse(GrpcResponse response)
            {
            return Any.getDefaultInstance();
            }
        @Override public Any toProtoMessage(com.tangosol.net.messaging.Message message, int id)
            {
            return Any.getDefaultInstance();
            }
        @Override
        public com.tangosol.net.messaging.Message createMessage(int type)
            {
            return message();
            }

        private GrpcMessageWrapper message()
            {
            TestResponse response = new TestResponse();
            return (GrpcMessageWrapper) Proxy.newProxyInstance(GrpcMessageWrapper.class.getClassLoader(),
                    new Class<?>[]{GrpcMessageWrapper.class}, new java.lang.reflect.InvocationHandler()
                        {
                        private Channel channel;
                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args)
                            {
                            switch (method.getName())
                                {
                                case "getResponse":
                                    return response;
                                case "setChannel":
                                    channel = (Channel) args[0];
                                    return null;
                                case "getChannel":
                                    return channel;
                                case "getTypeId":
                                    return 1;
                                case "isExecuteInOrder":
                                    return false;
                                case "run":
                                    if (channel instanceof TestChannel)
                                        {
                                        ((TestChannel) channel).cReceived++;
                                        }
                                    @SuppressWarnings("unchecked") StreamObserver<Any> observer =
                                            (StreamObserver<Any>) response.getStreamObserver();
                                    observer.onNext(Any.getDefaultInstance());
                                    observer.onCompleted();
                                    return null;
                                case "setProtoMessage":
                                    return null;
                                default:
                                    return null;
                                }
                            }
                        });
            }
        }

    private static class TestResponse extends GrpcResponse
        {
        @Override
        public Message getProtoResponse()
            {
            return Any.getDefaultInstance();
            }
        }

    private static class Observer<T> implements StreamObserver<T>
        {
        private final List<T> values = new ArrayList<>();
        private Throwable error;
        private int cErrors;
        private int cCompleted;
        private boolean fCompleted;
        @Override
        public void onNext(T value)
            {
            values.add(value);
            }
        @Override
        public void onError(Throwable t)
            {
            error = t; cErrors++;
            }
        @Override
        public void onCompleted()
            {
            cCompleted++; fCompleted = true;
            }
        }
    }
