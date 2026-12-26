/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common;

import com.google.protobuf.Message;

import com.oracle.coherence.common.base.Logger;

import com.tangosol.coherence.component.net.extend.message.GrpcMessageWrapper;

import com.tangosol.coherence.component.net.extend.message.response.GrpcResponse;

import com.tangosol.coherence.component.net.extend.messageFactory.GrpcMessageFactory;
import com.tangosol.coherence.component.net.extend.proxy.GrpcExtendProxy;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcChannel;

import com.tangosol.io.Serializer;

import io.grpc.Status;

import io.grpc.stub.StreamObserver;

/**
 * The {@link com.oracle.coherence.grpc.GrpcServiceProtocol} that uses
 * Extend messages.
 *
 * @author Jonathan Knight  2025.01.25
 */
@SuppressWarnings("unchecked")
public abstract class BaseExtendProxyProtocol<Req extends Message, Resp extends Message>
        extends BaseProxyProtocol<Req, Resp>
    {
    @Override
    public void close()
        {
        f_lock.lock();
        try
            {
            m_fClosed = true;
            m_destroyedIds.clear();
            }
        finally
            {
            f_lock.unlock();
            }
        super.close();
        }

    @Override
    protected void onRequestInternal(Req request, StreamObserver<Resp> observer)
        {
        GrpcChannel<Resp> channel = null;
        boolean fEntered = false;
        try
            {
            int proxyId = getProxyId(request);

            // Coordinate admission with close, then hold the channel gate across receive.
            // Channel.receive silently returns if it loses a race to channel close.
            f_lock.lock();
            try
                {
                if (m_fClosed)
                    {
                    throw new IllegalStateException("this proxy channel is closed");
                    }

                GrpcExtendProxy<Resp> proxy = m_serviceProxy;
                if (proxy == null)
                    {
                    throw new IllegalStateException("this proxy channel has no service channel");
                    }

                channel = proxy.getGrpcChannel();
                if (channel == null)
                    {
                    throw new IllegalStateException("this proxy channel has no service channel");
                    }

                if (proxyId != 0)
                    {
                    GrpcChannel<Resp> subChannel = channel.getSubChannel(proxyId);
                    if (subChannel == null)
                        {
                        throw new IllegalArgumentException("Invalid proxy id " + proxyId + " request=" + request);
                        }
                    channel = subChannel;
                    }

                channel.gateEnter();
                fEntered = true;
                }
            finally
                {
                f_lock.unlock();
                }

            Serializer                    serializer = getSerializer();
            GrpcMessageFactory<Req, Resp> factory    = (GrpcMessageFactory<Req, Resp>) channel.getMessageFactory();
            GrpcMessageWrapper            message    = factory.createRequestMessage(request, serializer);
            message.setChannel(channel);

            GrpcResponse response = message.getResponse();
            response.setProxyId(proxyId);
            response.setStreamObserver(observer);
            response.setSerializer(serializer);
            response.setErrorDisclosure(getErrorDisclosure());
            channel.receive(message);
            }
        catch (Throwable t)
            {
            Logger.err("Failed to process request", t);
            observer.onError(Status.INTERNAL
                    .withDescription("Failed to process request")
                    .withCause(t)
                    .asRuntimeException());
            }
        finally
            {
            if (fEntered)
                {
                channel.gateExit();
                }
            }
        }

    /**
     * Return the proxy identifier for a request.
     *
     * @param request  the request containing the proxy identifier
     *
     * @return the proxy identifier for the request
     */
    protected abstract int getProxyId(Req request);

    // ----- data members ---------------------------------------------------

    /**
     * A flag indicating whether this proxy protocol is closed.
     */
    protected boolean m_fClosed;
    }
