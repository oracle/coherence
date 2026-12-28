/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;

import com.oracle.coherence.common.base.Logger;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.GrpcServiceProtocol;
import com.oracle.coherence.grpc.GrpcSecurityContext;
import com.oracle.coherence.grpc.LockingStreamObserver;
import com.oracle.coherence.grpc.LoggingStreamObserver;
import com.oracle.coherence.grpc.SafeStreamObserver;

import com.oracle.coherence.grpc.WrapperMemberIdentity;
import com.oracle.coherence.grpc.messages.common.v1.Complete;
import com.oracle.coherence.grpc.messages.common.v1.ErrorMessage;
import com.oracle.coherence.grpc.messages.common.v1.HeartbeatMessage;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.InitResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.GrpcAcceptor;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcConnection;
import com.tangosol.io.Serializer;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;

import com.tangosol.net.messaging.Protocol;
import com.tangosol.util.SafeClock;
import com.tangosol.util.UUID;

import io.grpc.Context;
import io.grpc.Status;

import io.grpc.stub.StreamObserver;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import javax.security.auth.Subject;

/**
 * A bidirectional gRPC channel that handles requests for a gRPC proxy
 * and sends responses back down the channel.
 */
@SuppressWarnings("rawtypes")
public class ProxyServiceChannel
        implements StreamObserver<ProxyRequest>, Closeable
    {
    /**
     * Create a {@link ProxyServiceChannel}.
     *
     * @param service   the parent {@link GrpcService}
     * @param observer  the {@link StreamObserver} to send responses to
     */
    public ProxyServiceChannel(GrpcService service, StreamObserver<ProxyResponse> observer)
        {
        this(service, observer, null);
        }

    /**
     * Create a {@link ProxyServiceChannel}.
     *
     * @param service         the parent {@link GrpcService}
     * @param observer        the {@link StreamObserver} to send responses to
     * @param memberSupplier  a {@link Supplier} to supply the local {@link Member}
     */
    protected ProxyServiceChannel(GrpcService service, StreamObserver<ProxyResponse> observer, Supplier<Member> memberSupplier)
        {
        f_remoteAddress = ProxyServiceInterceptor.getRemoteAddress();
        f_context       = Context.current();
        f_subject       = GrpcSecurityContext.getCurrentSubject();
        f_memberSupplier = Objects.requireNonNullElse(memberSupplier, () -> CacheFactory.getCluster().getLocalMember());
        f_service        = service;
        f_sErrorDisclosure = service.getDependencies().getErrorDisclosure();

        if (GrpcService.LOG_MESSAGES)
            {
            observer = new LoggingStreamObserver<>(observer, "ProxyServiceChannel");
            }
        f_observer = SafeStreamObserver.ensureSafeObserver(
                LockingStreamObserver.ensureLockingObserver(observer, f_sErrorDisclosure), f_sErrorDisclosure);
        service.addCloseable(this);
        }

    // ----- StreamObserver methods -----------------------------------------

    @Override
    public void onNext(ProxyRequest request)
        {
        RequestState state = registerRequest();
        if (state != null)
            {
            dispatch(request, state);
            }
        }

    private void dispatch(ProxyRequest request, RequestState state)
        {
        synchronized (f_requests)
            {
            if (m_error != null || !f_requests.contains(state))
                {
                return;
                }
            state.m_fStarted = true;
            }
        Context previous = f_context.attach();
        try
            {
            GrpcSecurityContext.runAs(f_subject, () -> onNext(request, state));
            }
        finally
            {
            f_context.detach(previous);
            finishRequest(state, false);
            }
        }

    private void onNext(ProxyRequest request, RequestState state)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "ProxyServiceChannel: onNext() called request=" + request);
            }

        try
            {
            long                     nId         = request.getId();
            ProxyRequest.RequestCase requestCase = request.getRequestCase();

            switch (requestCase)
                {
                case INIT:
                    init(nId, request.getInit());
                    break;
                case HEARTBEAT:
                    if (request.getHeartbeat().getAck())
                        {
                        f_observer.onNext(ProxyResponse.newBuilder()
                                .setId(nId)
                                .setHeartbeat(HeartbeatMessage.getDefaultInstance())
                                .build());
                        }
                    break;
                case MESSAGE:
                    assertInit();
                    Message message;
                    try
                        {
                        Any any = request.getMessage();
                        try
                            {
                            message = any.unpack(m_clzRequest);
                            }
                        catch (InvalidProtocolBufferException e)
                            {
                            String sMsg = String.format("Failed to unpack protobuf message of type %s expected type %s uri=%s",
                                    request.getClass().getSimpleName(), m_clzRequest, any.getTypeUrl());
                            throw new IllegalArgumentException(sMsg, e);
                            }
                        synchronized (f_requests)
                            {
                            state.m_fResponseComplete = false;
                            }
                        StreamObserver<Message> observer = SafeStreamObserver.ensureSafeObserver(
                                new RequestObserver(nId, state), f_sErrorDisclosure);
                        try
                            {
                            m_protocol.onRequest(message, observer);
                            }
                        catch (Throwable error)
                            {
                            observer.onError(error);
                            }
                        }
                    catch (Throwable e)
                        {
                        sendError(nId, e);
                        }
                    break;
                case REQUEST_NOT_SET:
                default:
                    throw new UnsupportedOperationException("Unsupported request type: " + requestCase);
                }
            }
        catch (Throwable t)
            {
            onError(Status.INTERNAL.withCause(t).asRuntimeException());
            }
        }

    @Override
    public void onError(Throwable t)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "ProxyServiceChannel: onError() called error=" + t);
            }

        synchronized (f_requests)
            {
            if (m_fFinished || m_error != null)
                {
                return;
                }
            m_fInputComplete = true;
            m_error          = t;
            // queued work is retired; entered handlers retain cleanup until they return
            f_requests.removeIf(state -> !state.m_fStarted || state.m_fReturned);
            }
        try
            {
            f_observer.onError(t);
            }
        finally
            {
            finishRequests();
            }
        }

    @Override
    public void onCompleted()
        {
        synchronized (f_requests)
            {
            m_fInputComplete = true;
            }
        finishRequests();
        }

    private RequestState registerRequest()
        {
        synchronized (f_requests)
            {
            if (m_fInputComplete)
                {
                return null;
                }
            RequestState state = new RequestState();
            f_requests.add(state);
            return state;
            }
        }

    /**
     * Retire one request after both its handler and response have finished.
     * On abort, only an entered handler retains channel ownership.
     *
     * @param state      the accepted request
     * @param fResponse  true for response completion, false for handler return
     */
    private void finishRequest(RequestState state, boolean fResponse)
        {
        synchronized (f_requests)
            {
            if (fResponse)
                {
                state.m_fResponseComplete = true;
                }
            else
                {
                state.m_fReturned = true;
                }
            if (state.m_fReturned && (state.m_fResponseComplete || m_error != null))
                {
                f_requests.remove(state);
                }
            }
        finishRequests();
        }

    private void finishRequests()
        {
        Throwable error;
        synchronized (f_requests)
            {
            if (!m_fInputComplete || m_fFinished || !f_requests.isEmpty())
                {
                return;
                }
            m_fFinished = true;
            error       = m_error;
            }

        Context previous = f_context.attach();
        try
            {
            GrpcSecurityContext.runAs(f_subject, () -> closeChannel(error));
            if (error == null)
                {
                f_observer.onCompleted();
                }
            }
        catch (Throwable failure)
            {
            f_observer.onError(failure);
            }
        finally
            {
            f_context.detach(previous);
            }
        }

    private void closeChannel(Throwable error)
        {
        try
            {
            try
                {
                if (m_protocol != null)
                    {
                    if (error == null)
                        {
                        m_protocol.close();
                        }
                    else
                        {
                        m_protocol.onError(error);
                        }
                    }
                else if (error != null)
                    {
                    ErrorsHelper.logIfNotCancelled(error);
                    }
                }
            finally
                {
                if (m_connection != null)
                    {
                    if (error == null)
                        {
                        m_connection.close(true, null, false);
                        }
                    else
                        {
                        m_connection.close();
                        }
                    }
                }
            }
        finally
            {
            f_service.removeCloseable(this);
            }
        }

    /**
     * Return the serializer being used by the protocol.
     *
     * @return the serializer being used by the protocol
     */
    public Serializer getSerializer()
        {
        return m_protocol.getSerializer();
        }

    @Override
    public void close() throws IOException
        {
        onError(Status.UNAVAILABLE.withDescription("Proxy service closed").asRuntimeException());
        }

    public GrpcConnection getConnection()
        {
        return m_connection;
        }

    // ----- helper methods ---------------------------------------------

    /**
     * Return an async wrapper around this channel.
     *
     * @param executor  the {@link Executor} to use to execute tasks
     *
     * @return an async wrapper around this channel
     */
    protected StreamObserver<ProxyRequest> async(Executor executor)
        {
        return new AsyncWrapper(executor, this);
        }

    /**
     * Initialise this channel.
     *
     * @param nId      the message id of the init request
     * @param request  the {@link InitRequest} to use for initialisation
     */
    @SuppressWarnings("unchecked")
    protected void init(long nId, InitRequest request)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "ProxyServiceChannel: init() called nId=" + nId + " request=" + request);
            }

        f_lock.lock();
        try
            {
            if (m_clientUUID != null)
                {
                throw new IllegalStateException("The client connection is already initialized");
                }

            String sProtocol = request.getProtocol();
            m_protocol = loadProtocol(sProtocol)
                    .orElseThrow(() -> Status.FAILED_PRECONDITION
                            .withDescription("Failed to load proxy protocol " + sProtocol)
                            .asRuntimeException());

            GrpcAcceptor acceptor = f_service.getGrpcAcceptor();

            m_connection = acceptor.openConnection();
            m_connection.setStreamObserver(new ForwardingStreamObserver(0));

            Protocol[]   extendProtocols = m_protocol.getExtendProtocols();
            Map          mapFactory      = new HashMap();
            if (extendProtocols != null)
                {
                for (Protocol extendProtocol : extendProtocols)
                    {
                    acceptor.registerGrpcProtocol(extendProtocol);
                    mapFactory.put(extendProtocol.getName(), extendProtocol.getMessageFactory(extendProtocol.getCurrentVersion()));
                    }
                }

            m_connection.setMessageFactoryMap(mapFactory);

            int nVersion = getSupportedVersion(request);
            m_clzRequest = m_protocol.getRequestType();

            com.tangosol.coherence.component.net.Member memberClient = new com.tangosol.coherence.component.net.Member();

            InetAddress address = null;
            int nPort = 0;
            if (f_remoteAddress instanceof InetSocketAddress)
                {
                address = ((InetSocketAddress) f_remoteAddress).getAddress();
                nPort = ((InetSocketAddress) f_remoteAddress).getPort();
                }

            memberClient.configure(new WrapperMemberIdentity(request.getIdentity()), address, nPort);
            m_connection.setMember(memberClient);
            m_clientUUID = memberClient.getUuid();

            long                     nIdObserver = m_protocol.getObserverId(nId, request);
            ForwardingStreamObserver observer    = new ForwardingStreamObserver(nIdObserver);
            m_protocol.init(f_service, request, nVersion, m_clientUUID, observer, m_connection);

            Member       member   = f_memberSupplier.get();
            InitResponse response = InitResponse.newBuilder()
                    .setVersion(CacheFactory.VERSION)
                    .setEncodedVersion(CacheFactory.VERSION_ENCODED)
                    .setProtocolVersion(nVersion)
                    .setUuid(ByteString.copyFrom(m_clientUUID.toByteArray()))
                    .setProxyMemberId(member.getId())
                    .setProxyMemberUuid(ByteString.copyFrom(member.getUuid().toByteArray()))
                    .build();

            f_observer.onNext(ProxyResponse.newBuilder()
                    .setId(nId)
                    .setInit(response)
                    .build());
            }
        finally
            {
            f_lock.unlock();
            }
        }

    /**
     * Create a client {@link UUID}.
     *
     * @return the client {@link UUID}
     */
    private UUID createClientUUID()
        {
        if (f_remoteAddress instanceof InetSocketAddress inetSocketAddress)
            {
            return new UUID(
                    SafeClock.INSTANCE.getSafeTimeMillis(),
                    inetSocketAddress.getAddress(),
                    inetSocketAddress.getPort(),
                    f_cClient.incrementAndGet());
            }
        return new UUID();
        }

    /**
     * Return the supported version of the protocol to use
     *
     * @param request  the {@link InitRequest}
     *
     * @return the supported version of the protocol
     */
    private int getSupportedVersion(InitRequest request)
        {
        String sProtocol         = request.getProtocol();
        int    nVersionClient    = request.getProtocolVersion();
        int    nMinVersionClient = request.getSupportedProtocolVersion();
        int    nVersionThis      = m_protocol.getVersion();
        int    nMinVersionThis   = m_protocol.getSupportedVersion();
        int    nVersion;

        if (nVersionThis == nVersionClient)
            {
            // both versions equal
            nVersion = nVersionThis;
            }
        else if (nVersionThis > nVersionClient && nVersionClient >= nMinVersionThis)
            {
            // server is a higher version but can support the client
            nVersion = nVersionClient;
            }
        else if (nVersionClient > nVersionThis && nVersionThis >= nMinVersionClient)
            {
            // client is a higher version but can support the server version
            nVersion = nVersionThis;
            }
        else
            {
            throw Status.FAILED_PRECONDITION
                    .withDescription("Cannot support protocol version for " + sProtocol
                            + " requested=" + nMinVersionClient + ".." + nVersionClient
                            + " supported=" + nMinVersionThis + ".." + nVersionThis)
                    .asRuntimeException();
            }
        return nVersion;
        }

    /**
     * Assert that this channel has received an {@link InitRequest}.
     *
     * @throws IllegalStateException if this channel has not been initialized
     */
    protected void assertInit()
        {
        if (m_clientUUID == null)
            {
            throw new IllegalStateException("The client connection has not been initialized");
            }
        }

    /**
     * Send an error message down the channel.
     *
     * @param nId     the identifier of the request that the error corresponds to
     * @param thrown  the error to send
     */
    protected void sendError(long nId, Throwable thrown)
        {
        Serializer   serializer = m_protocol.getSerializer();
        ErrorMessage message    = ErrorsHelper.createErrorMessage(thrown, serializer, f_sErrorDisclosure);
        f_observer.onNext(ProxyResponse.newBuilder()
                .setId(nId)
                .setError(message)
                .build());
        }

    /**
     * Load the requested {@link GrpcServiceProtocol}.
     *
     * @param sProtocol  the name of the protocol to load
     *
     * @return  the requested protocol, or an empty optional if the protocol cannot be loaded
     */
    protected static Optional<GrpcServiceProtocol> loadProtocol(String sProtocol)
        {
        return ServiceLoader.load(GrpcServiceProtocol.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(s -> sProtocol.equalsIgnoreCase(s.getProtocol()))
                .max(Comparator.comparingInt(GrpcServiceProtocol::getPriority))
                .stream()
                .findFirst();
        }

    // ----- inner class: AsyncWrapper --------------------------------------

    /**
     * An async wrapper around a {@link StreamObserver}.
     */
    public static class AsyncWrapper
            implements StreamObserver<ProxyRequest>
        {
        /**
         * Create an async wrapper.
         *
         * @param executor      the {@link Executor} to use to submit requests
         * @param channel  the wrapped {@link StreamObserver}
         */
        public AsyncWrapper(Executor executor, ProxyServiceChannel channel)
            {
            f_executor = executor;
            f_wrapped  = channel;
            }

        /**
         * Return the wrapped {@link ProxyServiceChannel}.
         *
         * @return the wrapped {@link ProxyServiceChannel}
         */
        public ProxyServiceChannel getWrapped()
            {
            return f_wrapped;
            }

        @Override
        public void onNext(ProxyRequest request)
            {
            RequestState state = f_wrapped.registerRequest();
            if (state == null)
                {
                return;
                }
            try
                {
                f_executor.execute(() -> f_wrapped.dispatch(request, state));
                }
            catch (RuntimeException error)
                {
                f_wrapped.onError(error);
                }
            }

        @Override
        public void onError(Throwable t)
            {
            f_wrapped.onError(t);
            }

        @Override
        public void onCompleted()
            {
            f_wrapped.onCompleted();
            }

        // ----- data members ---------------------------------------------------

        /**
         * The {@link Executor} to use to submit requests.
         */
        private final Executor f_executor;

        /**
         * The wrapped {@link ProxyServiceChannel}.
         */
        private final ProxyServiceChannel f_wrapped;
        }

    // ----- inner class: ForwardingStreamObserver --------------------------

    /**
     * A {@link StreamObserver} used to handle responses from the
     * {@link GrpcServiceProtocol} and convert them to a
     * {@link ProxyResponse} to send down the channel.
     *
     * @param <Resp> the type of the protocol responses
     */
    protected class ForwardingStreamObserver<Resp extends Message>
            implements StreamObserver<Resp>
        {
        /**
         * Create a {@link ForwardingStreamObserver}.
         *
         * @param nId  the identifier of the request message
         */
        public ForwardingStreamObserver(long nId)
            {
            m_nId = nId;
            }

        @Override
        public void onNext(Resp response)
            {
            f_observer.onNext(ProxyResponse.newBuilder()
                    .setId(m_nId)
                    .setMessage(Any.pack(response))
                    .build());
            }

        @Override
        public void onError(Throwable t)
            {
            sendError(m_nId, t);
            }

        @Override
        public void onCompleted()
            {
            f_observer.onNext(ProxyResponse.newBuilder()
                    .setId(m_nId)
                    .setComplete(Complete.getDefaultInstance())
                    .build());
            }

        // ----- data members -----------------------------------------------

        /**
         * The identifier of the request message.
         */
        private final long m_nId;
        }

    /**
     * Tracks a request until its handler and response have both finished.
     * All fields are guarded by the enclosing channel's request monitor.
     */
    private static class RequestState
        {
        private boolean m_fStarted;
        private boolean m_fReturned;
        private boolean m_fResponseComplete = true;
        }

    private class RequestObserver
            extends ForwardingStreamObserver<Message>
        {
        RequestObserver(long nId, RequestState state)
            {
            super(nId);
            f_state = state;
            }

        @Override
        public void onError(Throwable error)
            {
            finish(error);
            }

        @Override
        public void onCompleted()
            {
            finish(null);
            }

        private void finish(Throwable error)
            {
            if (f_done.compareAndSet(false, true))
                {
                try
                    {
                    if (error == null)
                        {
                        super.onCompleted();
                        }
                    else
                        {
                        super.onError(error);
                        }
                    }
                finally
                    {
                    finishRequest(f_state, true);
                    }
                }
            }

        private final RequestState f_state;
        private final AtomicBoolean f_done = new AtomicBoolean();
        }

    // ----- data members ---------------------------------------------------

    // guarded by f_requests; no protocol or observer callback runs under this monitor
    private final Set<RequestState> f_requests = new HashSet<>();
    private boolean m_fInputComplete;
    private boolean m_fFinished;
    private Throwable m_error;

    /**
     * The lock to control thread safe access.
     */
    private static final Lock f_lock = new ReentrantLock();

    /**
     * The parent {@link GrpcService}.
     */
    private final GrpcService f_service;

    /**
     * The {@link StreamObserver} to send responses to.
     */
    private final StreamObserver<ProxyResponse> f_observer;

    /**
     * The {@link Supplier} tp use to obtain the local {@link Member}.
     */
    private final Supplier<Member> f_memberSupplier;

    /**
     * The remote address of the client.
     */
    private final SocketAddress f_remoteAddress;

    /**
     * The gRPC context captured when the channel was created.
     */
    private final Context f_context;

    /**
     * The authenticated gRPC subject.
     */
    private final Subject f_subject;

    /**
     * The gRPC error-disclosure policy.
     */
    private final String f_sErrorDisclosure;

    /**
     * The {@link UUID} of the client.
     */
    private UUID m_clientUUID;

    /**
     * An identifier for the client.
     */
    private static final AtomicInteger f_cClient = new AtomicInteger();

    /**
     * The message protocol to use.
     */
    private GrpcServiceProtocol<Message, Message> m_protocol;

    /**
     * The type of the requests.
     */
    private Class<? extends Message> m_clzRequest;

    private GrpcConnection m_connection;
    }
