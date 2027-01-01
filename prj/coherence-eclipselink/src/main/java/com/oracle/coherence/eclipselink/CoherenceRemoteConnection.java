/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink;

import com.tangosol.internal.net.topic.impl.paged.model.PagedPosition;

import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Position;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Subscriber;

import java.util.HashMap;
import java.util.Map;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import org.eclipse.persistence.exceptions.CommunicationException;

import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.coordination.broadcast.BroadcastRemoteConnection;

import org.eclipse.persistence.sessions.Session;
import org.eclipse.persistence.sessions.coordination.Command;
import org.eclipse.persistence.sessions.coordination.CommandProcessor;
import org.eclipse.persistence.sessions.coordination.RemoteCommandManager;
import org.eclipse.persistence.sessions.serializers.JavaSerializer;

/**
 * Publishes EclipseLink coordination bytes on a Coherence topic and applies peer invalidations.
 */
class CoherenceRemoteConnection
        extends BroadcastRemoteConnection
    {
    private final Link link;

    private final boolean repair;

    private final Map<Integer, PagedPosition> positions = new HashMap<>();

    private final Thread thread;

    private volatile int invalidations;

    CoherenceRemoteConnection(RemoteCommandManager rcm, Link link, boolean repair)
        {
        super(rcm);
        this.link = link;
        this.repair = repair;
        this.thread = new Thread(this::listen, "eclipselink-coherence-invalidation");
        this.thread.setDaemon(true);
        this.thread.start();
        }

    @Override
    public Object executeCommand(Command command)
            throws CommunicationException
        {
        if (!isActive())
            {
            throw inactive();
            }
        return super.executeCommand(command);
        }

    @Override
    public Object executeCommand(byte[] command)
            throws CommunicationException
        {
        if (!isActive())
            {
            throw inactive();
            }
        return super.executeCommand(command);
        }

    @Override
    protected Object executeCommandInternal(Object command)
            throws Exception
        {
        Session session = eclipseSession();
        byte[] original = command instanceof byte[] bytes ? bytes : asBytes(command, session);
        byte[] outgoing = IdentityMessages.prepare(original, session);
        Object[] debugInfo = null;
        if (rcm.shouldLogDebugMessage())
            {
            debugInfo = logDebugBeforePublish(null);
            }
        CompletableFuture<?> accepted;
        try
            {
            accepted = link.publish(outgoing);
            }
        catch (Exception exception)
            {
            retire();
            throw exception;
            }
        try
            {
            accepted.join();
            }
        catch (CompletionException exception)
            {
            retire();
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof Exception failure)
                {
                throw failure;
                }
            throw exception;
            }
        if (!link.publisherActive())
            {
            retire();
            throw new IllegalStateException("Coherence publisher is closed");
            }
        if (debugInfo != null)
            {
            logDebugAfterPublish(debugInfo, null);
            }
        return null;
        }

    @Override
    protected void closeInternal()
        {
        link.closeSubscriber();
        link.closePublisher();
        if (thread != Thread.currentThread())
            {
            thread.interrupt();
            }
        }

    @Override
    protected boolean shouldCheckServiceId()
        {
        return true;
        }

    int invalidationCount()
        {
        return invalidations;
        }

    void closePublisher()
        {
        link.closePublisher();
        }

    static Link live(String topicName)
        {
        com.tangosol.net.Coherence coherence = com.tangosol.net.Coherence.getInstance();
        if (coherence == null || !coherence.isStarted())
            {
            throw new IllegalStateException("Coherence is not started");
            }
        com.tangosol.net.Session coherenceSession = coherence.getSession();
        NamedTopic<byte[]> topic = coherenceSession.getTopic(topicName);
        return new LiveLink(topic.createPublisher(), topic.createSubscriber());
        }

    private void listen()
        {
        if (repair)
            {
            invalidateLocalCache();
            rcm.getCommandProcessor().logMessage(CommandProcessor.LOG_WARNING,
                    "Coherence topic " + getTopicName() + " invalidated the local L2 before receiving again");
            }
        while (isActive() && !Thread.currentThread().isInterrupted())
            {
            Delivery delivery;
            try
                {
                delivery = link.receive();
                }
            catch (InterruptedException exception)
                {
                Thread.currentThread().interrupt();
                break;
                }
            catch (CancellationException exception)
                {
                break;
                }
            catch (Exception exception)
                {
                if (!isActive())
                    {
                    break;
                    }
                rcm.getCommandProcessor().logMessage(CommandProcessor.LOG_WARNING,
                        "Coherence topic " + getTopicName() + " receive failed: " + exception.getMessage());
                break;
                }
            if (delivery == null || !isActive())
                {
                break;
                }
            accept(delivery);
            }
        }

    private void accept(Delivery delivery)
        {
        boolean skipped = skipped(delivery);
        if (skipped)
            {
            invalidateLocalCache();
            rcm.getCommandProcessor().logMessage(CommandProcessor.LOG_WARNING,
                    "Coherence topic " + getTopicName() + " channel " + delivery.channel()
                            + " skipped a position; the local L2 was invalidated");
            }
        try
            {
            if (rcm.shouldLogDebugMessage())
                {
                logDebugOnReceiveMessage(null);
                }
            Object object = JavaSerializer.deserializeRemoteCommand(
                    JavaSerializer.instance, delivery.value(), eclipseSession());
            processReceivedObject(object, null);
            }
        catch (Exception exception)
            {
            failDeserializeMessage(null, exception);
            }
        finally
            {
            delivery.commit().run();
            if (delivery.position() instanceof PagedPosition paged)
                {
                positions.put(delivery.channel(), paged);
                }
            }
        }

    private boolean skipped(Delivery delivery)
        {
        PagedPosition previous = positions.get(delivery.channel());
        if (!(delivery.position() instanceof PagedPosition paged))
            {
            return previous != null;
            }
        if (previous == null)
            {
            return false;
            }
        if (paged.getPage() == previous.getPage())
            {
            return paged.getOffset() > previous.getOffset() + 1;
            }
        return paged.getOffset() > 0;
        }

    private void invalidateLocalCache()
        {
        invalidations++;
        if (eclipseSession() instanceof AbstractSession session)
            {
            session.getIdentityMapAccessor().invalidateAll();
            }
        }

    private void retire()
        {
        if (rcm.getTransportManager() instanceof CoherenceTransportManager manager)
            {
            manager.retire(this);
            }
        else
            {
            close();
            }
        }

    private CommunicationException inactive()
        {
        return CommunicationException.errorSendingMessage(getServiceId().getId(),
                new IllegalStateException("Coherence coordination connection is not active"));
        }

    private byte[] asBytes(Object command, Session session)
            throws Exception
        {
        Object serialized = JavaSerializer.serializeRemote(JavaSerializer.instance, command, session);
        if (!(serialized instanceof byte[] bytes))
            {
            throw new IllegalStateException("JavaSerializer did not return a byte array");
            }
        return bytes;
        }

    private org.eclipse.persistence.sessions.Session eclipseSession()
        {
        CommandProcessor processor = rcm.getCommandProcessor();
        if (processor instanceof org.eclipse.persistence.sessions.Session session)
            {
            return session;
            }
        return null;
        }

    interface Link
        {
        CompletableFuture<?> publish(byte[] payload);

        boolean publisherActive();

        void closePublisher();

        Delivery receive()
                throws Exception;

        void closeSubscriber();
        }

    record Delivery(byte[] value, int channel, Position position, Runnable commit)
        {
        }

    private static final class LiveLink
            implements Link
        {
        private final Publisher<byte[]> publisher;

        private final Subscriber<byte[]> subscriber;

        private LiveLink(Publisher<byte[]> publisher, Subscriber<byte[]> subscriber)
            {
            this.publisher = publisher;
            this.subscriber = subscriber;
            }

        @Override
        public CompletableFuture<?> publish(byte[] payload)
            {
            return publisher.publish(payload);
            }

        @Override
        public boolean publisherActive()
            {
            return publisher.isActive();
            }

        @Override
        public void closePublisher()
            {
            publisher.close();
            }

        @Override
        public Delivery receive()
                throws InterruptedException, ExecutionException
            {
            Subscriber.Element<byte[]> element = subscriber.receive().get();
            return new Delivery(element.getValue(), element.getChannel(), element.getPosition(), element::commit);
            }

        @Override
        public void closeSubscriber()
            {
            subscriber.close();
            }
        }
    }
