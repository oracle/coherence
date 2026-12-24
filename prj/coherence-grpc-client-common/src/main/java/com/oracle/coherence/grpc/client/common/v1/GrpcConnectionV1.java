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

import com.oracle.coherence.common.base.Blocking;
import com.oracle.coherence.common.base.Exceptions;
import com.oracle.coherence.common.base.Logger;
import com.oracle.coherence.common.base.Predicate;

import com.oracle.coherence.common.base.Timeout;
import com.oracle.coherence.common.collections.ConcurrentHashMap;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.LockingStreamObserver;
import com.oracle.coherence.grpc.SafeStreamObserver;

import com.oracle.coherence.grpc.client.common.BaseGrpcConnection;
import com.oracle.coherence.grpc.client.common.GrpcConnection;

import com.oracle.coherence.grpc.client.common.GrpcRemoteService;
import com.oracle.coherence.grpc.messages.common.v1.ErrorMessage;
import com.oracle.coherence.grpc.messages.common.v1.HeartbeatMessage;

import com.oracle.coherence.grpc.messages.proxy.v1.ClientMemberIdentity;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.InitResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceGrpc;

import com.tangosol.internal.net.grpc.RemoteGrpcServiceDependencies;

import com.tangosol.internal.util.Daemons;
import com.tangosol.io.Serializer;

import com.tangosol.net.Coherence;
import com.tangosol.net.Member;
import com.tangosol.net.PriorityTask;
import com.tangosol.net.RequestIncompleteException;

import com.tangosol.net.grpc.GrpcDependencies;
import com.tangosol.util.SafeClock;
import com.tangosol.util.ServiceEvent;
import com.tangosol.util.ServiceListener;
import com.tangosol.util.UUID;

import io.grpc.Channel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;

import java.net.ConnectException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import java.util.concurrent.atomic.AtomicLong;

import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The version 1 {@link GrpcConnection} implementation.
 */
public class GrpcConnectionV1
        extends BaseGrpcConnection
        implements GrpcConnection, StreamObserver<ProxyResponse>
    {
    /**
     * Create a {@link GrpcConnectionV1}.
     *
     * @param dependencies  the dependencies to use
     * @param type          the expected response message type
     *
     * @throws NullPointerException if the expected response type is {@code null}
     */
    public GrpcConnectionV1(GrpcRemoteService<?> service, Dependencies dependencies, Class<? extends Message> type)
        {
        RemoteGrpcServiceDependencies serviceDependencies = dependencies.getServiceDependencies();

        f_responseType       = Objects.requireNonNull(type);
        m_serializer         = dependencies.getSerializer();
        m_dependencies       = dependencies;
        f_sScope             = Objects.requireNonNullElse(serviceDependencies.getRemoteScopeName(), Coherence.DEFAULT_SCOPE);
        m_channel            = dependencies.getChannel();
        m_sProtocol          = dependencies.getProtocolName();
        f_requestTimeout     = serviceDependencies.getRequestTimeoutMillis();
        f_nHeartbeatInterval = serviceDependencies.getHeartbeatInterval();
        f_fHeartbeatAck      = serviceDependencies.isRequireHeartbeatAck();
        f_service            = service;
        if (service != null)
            {
            service.addServiceListener(f_serviceListener);
            }
        }

    @Override
    public void connect()
        {
        LockingStreamObserver<ProxyRequest> observer = m_observer;
        if (observer != null && !observer.isDone())
            {
            throw new IllegalStateException("Already initialized");
            }
        ensureConnected();
        dispatchConnected();
        }

    @Override
    public boolean isConnected()
        {
        LockingStreamObserver<ProxyRequest> observer = m_observer;
        return observer != null && !observer.isDone();
        }

    @Override
    public void close()
        {
        m_fActive = false;
        closeInternal(null);
        }

    public void closeInternal(Throwable closeWithError)
        {
        LockingStreamObserver<ProxyRequest> observer;
        List<StreamObserver<?>> pending = new ArrayList<>();
        f_lock.lock();
        try
            {
            if (m_closed)
                {
                return;
                }
            m_closed       = true;
            observer       = m_observer;
            m_observer     = null;
            m_initResponse = null;
            m_uuid         = null;
            m_listeners.clear();
            if (f_service != null)
                {
                f_service.removeServiceListener(f_serviceListener);
                }

            // a terminal reply can claim a request while close is draining the map
            m_mapFuture.forEach((id, request) ->
                {
                if (m_mapFuture.remove(id, request))
                    {
                    pending.add(request.observer());
                    }
                });
            }
        finally
            {
            f_lock.unlock();
            }

        // let a result callback that already found its handler finish before delivering the terminal error
        f_observerLock.lock();
        f_observerLock.unlock();
        Throwable error = closeWithError == null
                ? new RequestIncompleteException("Channel was closed")
                : closeWithError;
        pending.forEach(handler -> notifyError(handler, error));

        if (observer != null && !observer.isDone())
            {
            observer.onCompleted();
            }
        dispatchDisconnected();
        }

    @Override
    public Channel getChannel()
        {
        return m_channel;
        }

    @Override
    public UUID getUUID()
        {
        assertInit();
        return m_uuid;
        }

    @Override
    public String getProxyVersion()
        {
        assertInit();
        return m_initResponse.getVersion();
        }

    @Override
    public int getProxyVersionEncoded()
        {
        assertInit();
        return m_initResponse.getEncodedVersion();
        }

    @Override
    public int getProtocolVersion()
        {
        assertInit();
        return m_initResponse.getProtocolVersion();
        }

    @Override
    public <T extends Message> T send(Message message)
        {
        return send(message, ensureConnected());
        }

    @Override
    public <T extends Message> CompletableFuture<T> poll(Message message)
        {
        return poll(message, ensureConnected());
        }

    @Override
    public <T extends Message> void poll(Message message, StreamObserver<T> observer)
        {
        poll(message, observer, ensureConnected());
        }

    @Override
    @SuppressWarnings("unchecked")
    public void onNext(ProxyResponse response)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "GrpcConnectionV1: onNext() called response=" + response);
            }
        f_observerLock.lock();
        try
            {
            ProxyResponse.ResponseCase responseCase = response.getResponseCase();
            if (responseCase == ProxyResponse.ResponseCase.HEARTBEAT)
                {
                f_cHeartbeatAck.increment();
                long id = response.getId();
                PendingRequest request = m_mapFuture.get(id);
                if (request != null && request.heartbeat() && m_mapFuture.remove(id, request))
                    {
                    StreamObserver<Message> handler = (StreamObserver<Message>) request.observer();
                    try
                        {
                        handler.onNext(response.getHeartbeat());
                        notifyCompleted(handler);
                        }
                    catch (Exception e)
                        {
                        notifyError(handler, e);
                        }
                    }
                return;
                }

            long id = response.getId();
            if (id == 0)
                {
                // this is a non-request related message, send it to any listeners
                try
                    {
                    Message message = response.getMessage().unpack(f_responseType);
                    if (GrpcService.LOG_MESSAGES)
                        {
                        Logger.info( "GrpcConnectionV1: onNext() called with event message=" + message + " listenerCount=" + m_listeners.size());
                        }
                    m_listeners.forEach(listener ->
                        {
                        Predicate<Message> predicate = (Predicate<Message>) listener.predicate();
                        if (predicate.evaluate(message))
                            {
                            if (GrpcService.LOG_MESSAGES)
                                {
                                Logger.info( "GrpcConnectionV1: onNext() passing event to listener, message=" + message + " listener=" + listener);
                                }
                            ((StreamObserver<Message>) listener.observer()).onNext(message);
                            }
                        else if (GrpcService.LOG_MESSAGES)
                            {
                            Logger.info( "GrpcConnectionV1: onNext() called with event message=" + message + " listener predicate returned false + " + listener);
                            }
                        });
                    }
                catch (Exception e)
                    {
                    Logger.err(e);
                    }
                }
            else
                {
                boolean fResult = responseCase == ProxyResponse.ResponseCase.MESSAGE;
                PendingRequest request = fResult ? m_mapFuture.get(id) : m_mapFuture.remove(id);
                if (request != null)
                    {
                    StreamObserver<Message> handler = (StreamObserver<Message>) request.observer();
                    try
                        {
                        if (fResult)
                            {
                            Message message = response.getMessage().unpack(f_responseType);
                            if (GrpcService.LOG_MESSAGES)
                                {
                                Logger.info( "GrpcConnectionV1: onNext() forwarding message to handler, message=" + message);
                                }
                            handler.onNext(message);
                            // we do not remove the handler from the map yet, as there may be
                            // more responses for the same request
                            }
                        else
                            {
                            switch (responseCase)
                                {
                                case INIT:
                                    m_initResponse = response.getInit();
                                    m_uuid         = new UUID(m_initResponse.getUuid().toByteArray());
                                    if (GrpcService.LOG_MESSAGES)
                                        {
                                        Logger.info( "GrpcConnectionV1: onNext() forwarding init response to handler, initResponse=" + m_initResponse);
                                        }
                                    handler.onNext(m_initResponse);
                                    notifyCompleted(handler);
                                    break;
                                case ERROR:
                                    ErrorMessage error = response.getError();
                                    Throwable cause = null;
                                    if (error.hasError())
                                        {
                                        cause = BinaryHelper.fromByteString(error.getError(), m_serializer);
                                        }
                                    var failure = new RequestIncompleteException(error.getMessage(), cause);
                                    if (GrpcService.LOG_MESSAGES)
                                        {
                                        Logger.info( "GrpcConnectionV1: onNext() forwarding exception to handler, error=" + failure);
                                        }
                                    notifyError(handler, failure);
                                    break;
                                case COMPLETE:
                                    if (GrpcService.LOG_MESSAGES)
                                        {
                                        Logger.info( "GrpcConnectionV1: onNext() calling handler onComplete()");
                                        }
                                    notifyCompleted(handler);
                                    break;
                                case RESPONSE_NOT_SET:
                                default:
                                    notifyError(handler, new RequestIncompleteException("Unexpected response case: " + responseCase));
                                }
                            }
                        }
                    catch (Exception e)
                        {
                        if (!fResult || m_mapFuture.remove(id, request))
                            {
                            notifyError(handler, e);
                            }
                        }
                    }
                else if (!m_closed)
                    {
                    Logger.err("Failed to find handler for response: " + id);
                    }
                }
            }
        finally
            {
            f_observerLock.unlock();
            }
        }

    @Override
    public void onError(Throwable t)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "GrpcConnectionV1: onError() called with: " + t);
            }

        CompletableFuture<ProxyResponse> connectFuture = m_connectFuture;
        if (connectFuture != null)
            {
            connectFuture.completeExceptionally(t);
            }

        if (!m_closed)
            {
            ErrorsHelper.logIfNotCancelled(t);
            closeInternal(t);
            }
        else
            {
            Status.Code code = Status.fromThrowable(t).getCode();
            if (code != Status.Code.UNAVAILABLE && code != Status.Code.CANCELLED)
                {
                Logger.err("onError called after close() has been called", t);
                }
            }
        }

    @Override
    public void onCompleted()
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info( "GrpcConnectionV1: onCompleted() called");
            }
        closeInternal(null);
        }

    @Override
    public <T extends Message> void addResponseObserver(Listener<T> listener)
        {
        m_listeners.add(listener);
        }

    @Override
    public <T extends Message> void removeResponseObserver(Listener<T> listener)
        {
        m_listeners.remove(listener);
        }

    @Override
    public long getHeartbeatsSent()
        {
        return f_cHeartbeat.sum();
        }

    @Override
    public long getLastHeartbeatTime()
        {
        return m_nLastHeartbeatTime;
        }

    @Override
    public long getHeartbeatsAcked()
        {
        return f_cHeartbeatAck.sum();
        }

    // ----- Object methods -------------------------------------------------

    @Override
    public String toString()
        {
        if (m_closed)
            {
            return "GrpcConnectionV1(Closed)";
            }
        if (m_initResponse == null)
            {
            return "GrpcConnectionV1(Not Initialized)";
            }
        return "GrpcConnectionV1(" +
               "scope=\"" + f_sScope + "\" " +
               ", protocol=\"" + m_sProtocol + "\" " +
               ", version=" + m_initResponse.getProtocolVersion() +
                ")";
        }


    // ----- helper methods -------------------------------------------------

    private void notifyError(StreamObserver<?> observer, Throwable error)
        {
        try
            {
            observer.onError(error);
            }
        catch (Exception e)
            {
            Logger.err("Request observer threw from onError", e);
            }
        }

    private void notifyCompleted(StreamObserver<?> observer)
        {
        try
            {
            observer.onCompleted();
            }
        catch (Exception e)
            {
            Logger.err("Request observer threw from onCompleted", e);
            }
        }

    private  <T extends Message> T send(Message message, LockingStreamObserver<ProxyRequest> observer)
        {
        CompletableFuture<T> future  = poll(message, observer);
        return awaitFuture(future, f_requestTimeout);
        }

    private <T extends Message> T awaitFuture(CompletableFuture<T> future, long nMillis)
        {
        try
            {
            if (nMillis > 0L)
                {
                return future.get(nMillis, TimeUnit.MILLISECONDS);
                }
            return future.get();
            }
        catch (ExecutionException e)
            {
            Throwable cause = e.getCause();
            if (!(cause instanceof StatusRuntimeException))
                {
                Logger.err(cause);
                }
            throw new RequestIncompleteException(e.getMessage(), e);
            }
        catch (InterruptedException | TimeoutException e)
            {
            throw new RequestIncompleteException(e.getMessage(), e);
            }
        }

    private  <T extends Message> CompletableFuture<T> poll(Message message, LockingStreamObserver<ProxyRequest> sender)
        {
        ResponseHandler<T> observer = new ResponseHandler<>();
        poll(message, observer, sender);
        return observer.getFuture();
        }

    private <T extends Message> void poll(Message message, StreamObserver<T> observer, LockingStreamObserver<ProxyRequest> sender)
        {
        long           nId         = m_nMessageId.incrementAndGet();
        PendingRequest pending     = new PendingRequest(observer, message instanceof HeartbeatMessage);
        boolean        fRegistered = false;
        try
            {
            ProxyRequest.Builder builder = ProxyRequest.newBuilder().setId(nId);
            if (message instanceof InitRequest)
                {
                builder.setInit((InitRequest) message);
                }
            else if (message instanceof HeartbeatMessage)
                {
                builder.setHeartbeat((HeartbeatMessage) message);
                }
            else
                {
                builder.setMessage(Any.pack(message));
                }

            ProxyRequest request = builder.build();
            if (!request.hasHeartbeat() || request.getHeartbeat().getAck())
                {
                m_mapFuture.put(nId, pending);
                fRegistered = true;
                }
            // the stream may have been detached while this request was being registered
            if (!m_fActive || (!request.hasInit() && sender != m_observer))
                {
                throw new RequestIncompleteException("Channel was closed");
                }
            sendRequest(request, sender);
            if (!fRegistered)
                {
                // a heartbeat without an acknowledgment is finished once sent
                notifyCompleted(observer);
                }
            }
        catch (Exception e)
            {
            if (!fRegistered || m_mapFuture.remove(nId, pending))
                {
                notifyError(observer, e);
                }
            }
        }

    private void sendRequest(ProxyRequest request, LockingStreamObserver<ProxyRequest> sender)
        {
        if (GrpcService.LOG_MESSAGES)
            {
            Logger.info("GrpcConnectionV1: Sending request: " + request);
            }
        sender.onNext(request);
        }

    protected void assertActive()
        {
        if (!m_fActive)
            {
            throw new IllegalStateException("This connection has been closed");
            }
        }

    protected LockingStreamObserver<ProxyRequest> ensureConnected()
        {
        assertActive();
        LockingStreamObserver<ProxyRequest> observer = m_observer;
        if (observer == null)
            {
            f_lock.lock();
            try(Timeout ignored = Timeout.after(f_requestTimeout))
                {
                assertActive();
                observer = m_observer;
                while (observer == null)
                    {
                    ProxyServiceGrpc.ProxyServiceStub stub = createStub(m_channel);
                    observer = LockingStreamObserver.ensureLockingObserver(
                            SafeStreamObserver.ensureSafeObserver(stub.subChannel(this)));

                    Member member = f_service.getCluster().getLocalMember();
                    ClientMemberIdentity.Builder identityBuilder = ClientMemberIdentity.newBuilder()
                            .setMachineId(member.getMachineId())
                            .setPriority(member.getPriority());

                    setIfNotNull(member::getClusterName, identityBuilder::setClusterName);
                    setIfNotNull(member::getMachineName, identityBuilder::setMachineName);
                    setIfNotNull(member::getMemberName, identityBuilder::setMemberName);
                    setIfNotNull(member::getProcessName, identityBuilder::setProcessName);
                    setIfNotNull(member::getRackName, identityBuilder::setRackName);
                    setIfNotNull(member::getSiteName, identityBuilder::setSiteName);
                    setIfNotNull(member::getRoleName, identityBuilder::setRoleName);

                    InitRequest request = InitRequest.newBuilder()
                            .setScope(f_sScope)
                            .setFormat(m_serializer.getName())
                            .setProtocol(m_sProtocol)
                            .setProtocolVersion(m_dependencies.getVersion())
                            .setSupportedProtocolVersion(m_dependencies.getSupportedVersion())
                            .setIdentity(identityBuilder.build())
                            .build();

                    ResponseHandler<ProxyResponse> handler = new ResponseHandler<>();
                    long                           nMillis = f_requestTimeout <= 0
                            ? GrpcDependencies.DEFAULT_DEADLINE_MILLIS
                            : f_requestTimeout;
                    CompletableFuture<ProxyResponse> connectFuture = handler.getFuture();
                    m_connectFuture = connectFuture;
                    try
                        {
                        poll(request, handler, observer);
                        awaitFuture(connectFuture, nMillis);
                        }
                    catch (Exception e)
                        {
                        Throwable rootCause = Exceptions.getRootCause(e);
                        if (rootCause instanceof ConnectException)
                            {
                            try
                                {
                                Blocking.sleep(1000);
                                }
                            catch (InterruptedException _ignored)
                                {
                                // ignored
                                }
                            continue;
                            }
                        throw Exceptions.ensureRuntimeException(e);
                        }
                    finally
                        {
                        m_mapFuture.values().remove(new PendingRequest(handler, false));
                        m_connectFuture = null;
                        }
                    if (m_closed)
                        {
                        if (f_service != null)
                            {
                            f_service.addServiceListener(f_serviceListener);
                            }
                        m_closed = false;
                        }
                    m_observer = observer;

                    if (f_nHeartbeatInterval > 0L)
                        {
                        Daemons.commonPool().schedule(new HeartbeatTask(f_fHeartbeatAck), f_nHeartbeatInterval);
                        }
                    }
                }
            catch (InterruptedException e)
                {
                throw Exceptions.ensureRuntimeException(e, "Timed out reconnecting");
                }
            finally
                {
                f_lock.unlock();
                }
            }
        return observer;
        }

    private <T> void setIfNotNull(Supplier<T> supplier, Consumer<T> consumer)
        {
        T t = supplier.get();
        if (t != null)
            {
            consumer.accept(t);
            }
        }

    protected void assertInit()
        {
        assertActive();
        if (m_initResponse == null)
            {
            throw new IllegalStateException("Connection has not been intialized");
            }
        }

    /**
     * Create the default {@link ProxyServiceGrpc.ProxyServiceStub}
     * to use for requests.
     *
     * @return the default {@link ProxyServiceGrpc.ProxyServiceStub}
     */
    private ProxyServiceGrpc.ProxyServiceStub createStub(Channel channel)
        {
        return createStubWithoutDeadline(channel);
        }

    /**
     * Create the default {@link ProxyServiceGrpc.ProxyServiceStub}
     * to use for requests.
     * <p/>
     * The value of {@link PriorityTask#TIMEOUT_DEFAULT TIMEOUT_DEFAULT} indicates
     * a default timeout value configured for the corresponding service; the value of
     * {@link PriorityTask#TIMEOUT_NONE TIMEOUT_NONE} indicates that the client thread
     * is willing to wait indefinitely until the task execution completes or is
     *
     * @param nDeadline the deadline to set on the stub
     * @return the default {@link ProxyServiceGrpc.ProxyServiceStub}
     */
    private ProxyServiceGrpc.ProxyServiceStub createStubWithDeadline(Channel channel, long nDeadline)
        {
        if (nDeadline == PriorityTask.TIMEOUT_NONE)
            {
            return createStubWithoutDeadline(channel);
            }
        else if (nDeadline <= PriorityTask.TIMEOUT_DEFAULT)
            {
            return createStub(channel);
            }
        return createStubWithoutDeadline(channel).withDeadlineAfter(nDeadline, TimeUnit.MILLISECONDS);
        }

    /**
     * Create the default {@link ProxyServiceGrpc.ProxyServiceStub}
     * to use for requests.
     *
     * @return the default {@link ProxyServiceGrpc.ProxyServiceStub}
     */
    private ProxyServiceGrpc.ProxyServiceStub createStubWithoutDeadline(Channel channel)
        {
        return ProxyServiceGrpc.newStub(channel);
        }

    // ----- inner class: ResponseHandler -----------------------------------

    private record PendingRequest(StreamObserver<? extends Message> observer, boolean heartbeat)
        {
        }

    @SuppressWarnings("unchecked")
    private static class ResponseHandler<T extends Message>
            implements StreamObserver<Message>
        {
        @Override
        public void onNext(Message value)
            {
            m_value = (T) value;
            }

        @Override
        public void onError(Throwable t)
            {
            f_future.completeExceptionally(t);
            }

        @Override
        public void onCompleted()
            {
            f_future.complete(m_value);
            }

        /**
         * Return the {@link CompletableFuture} that will be completed
         * with the value received by the call to {@link #onNext(Message)}.
         *
         * @return the {@link CompletableFuture} that will be completed
         *         with the value received by the call to {@link #onNext(Message)}
         */
        private CompletableFuture<T> getFuture()
            {
            return f_future;
            }

        // ----- data members -----------------------------------------------

        /**
         * The {@link CompletableFuture} that will be completed with the
         * value received by the call to {@link #onNext(Message)}.
         */
        private final CompletableFuture<T> f_future = new CompletableFuture<>();

        /**
         * The value received by the call to {@link #onNext(Message)}.
         */
        private T m_value;
        }

    // ----- inner class: HeartbeatTask -------------------------------------

    protected class HeartbeatTask
            implements Runnable
        {
        public HeartbeatTask(boolean fAck)
            {
            ByteString bytes = m_uuid == null
                       ? ByteString.EMPTY
                       : ByteString.copyFrom(m_uuid.toByteArray());

            f_message = HeartbeatMessage.newBuilder()
                    .setUuid(bytes)
                    .setAck(fAck)
                    .build();
            f_sender = m_observer;
            }

        @Override
        public void run()
            {
            if (f_sender != null && f_sender == m_observer && m_fActive && !f_sender.isDone())
                {
                m_nLastHeartbeatTime = SafeClock.INSTANCE.getSafeTimeMillis();
                f_cHeartbeat.increment();
                // periodic acknowledgments update metrics without a per-request observer
                ProxyRequest request = ProxyRequest.newBuilder()
                        .setId(m_nMessageId.incrementAndGet())
                        .setHeartbeat(f_message)
                        .build();
                sendRequest(request, f_sender);
                Daemons.commonPool().schedule(this, f_nHeartbeatInterval);
                }
            }

        /**
         * The {@link HeartbeatMessage} to send.
         */
        private final HeartbeatMessage f_message;

        /**
         * The stream on which this task was scheduled.
         */
        private final LockingStreamObserver<ProxyRequest> f_sender;
        }

    // ----- inner class RemoteServiceListener ------------------------------

    protected class RemoteServiceListener
            implements ServiceListener
        {
        @Override
        public void serviceStarting(ServiceEvent evt)
            {
            }

        @Override
        public void serviceStarted(ServiceEvent evt)
            {
            }

        @Override
        public void serviceStopping(ServiceEvent evt)
            {
            close();
            }

        @Override
        public void serviceStopped(ServiceEvent evt)
            {
            }
        }

    // ----- data members ---------------------------------------------------

    /**
     * The version of this service.
     */
    public static final int SERVICE_VERSION = 1;

    /**
     * A lock to control thread safety.
     */
    private final Lock f_lock = new ReentrantLock();


    /**
     * A lock to control thread safety for received messages.
     */
    private final Lock f_observerLock = new ReentrantLock();

    /**
     * The type of response message.
     */
    private final Class<? extends Message> f_responseType;

    /**
     * The list of response listeners.
     */
    private final List<Listener<?>> m_listeners = new CopyOnWriteArrayList<>();

    /**
     * The service dependencies.
     */
    private final GrpcConnection.Dependencies m_dependencies;

    /**
     * The scope to use on the proxy.
     */
    private final String f_sScope;

    /**
     * The client's serializer.
     */
    private final Serializer m_serializer;

    /**
     * The observers for requests waiting to be completed, keyed by request ID.
     */
    private final Map<Long, PendingRequest> m_mapFuture = new ConcurrentHashMap<>();

    /**
     * The unique request identifier.
     */
    private final AtomicLong m_nMessageId = new AtomicLong(1L);

    /**
     * The {@link StreamObserver} to send responses to.
     * <p/>
     * This must be thread safe as calls must be synchronized.
     */
    private volatile LockingStreamObserver<ProxyRequest> m_observer;

    private volatile CompletableFuture<ProxyResponse> m_connectFuture;

    /**
     * The name of the protocol this connection is using.
     */
    private final String m_sProtocol;

    /**
     * The response from the {@link InitRequest}.
     */
    private InitResponse m_initResponse;

    /**
     * This client's {@link UUID}.
     */
    private UUID m_uuid;

    /**
     * A flag to indicate that this connection is active.
     */
    private volatile boolean m_fActive = true;

    /**
     * A flag to indicate that this connection is closed.
     */
    private volatile boolean m_closed = false;

    /**
     * The underlying gRPC {@link Channel}
     */
    private final Channel m_channel;

    /**
     * The request timeout to apply.
     */
    private final long f_requestTimeout;

    /**
     * The frequency to use to send heart-beats.
     */
    private final long f_nHeartbeatInterval;

    /**
     * A flag to indicate whether the server should send ack responses for heart beat messages.
     */
    private final boolean f_fHeartbeatAck;

    /**
     * The count of heartbeat acks received.
     */
    private final LongAdder f_cHeartbeatAck = new LongAdder();

    /**
     * The count of heart beat messages sent.
     */
    private final LongAdder f_cHeartbeat = new LongAdder();

    /**
     * The timestamp of the last heart beat message.
     */
    private long m_nLastHeartbeatTime;

    /**
     * The parent {@link GrpcRemoteService}.
     */
    private final GrpcRemoteService<?> f_service;

    /**
     * The listener for the parent remote service.
     */
    private final RemoteServiceListener f_serviceListener = new RemoteServiceListener();
    }
