/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.topic;

import com.tangosol.internal.net.DebouncedFlowControl;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicCaches;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicChannelPublisherConnector;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicDependencies;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberGroupId;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberId;
import com.tangosol.internal.net.topic.impl.paged.model.Usage;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.PagedTopicService;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Subscriber;
import com.tangosol.net.topic.TopicException;

import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Tests cancellation at the retry points used by topic publishers and subscribers.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class ReconnectRetryTest
    {
    @Test
    public void shouldCancelPublisherOfferWhenReconnectIsInterrupted() throws Exception
        {
        PublisherChannelConnector<Object> connector = mock(PublisherChannelConnector.class);
        PagedTopicDependencies deps = dependencies();
        when(connector.getTopicDependencies()).thenReturn(deps);
        doThrow(new IllegalStateException("disconnected"), new TopicException("unexpected retry"))
                .when(connector).ensureConnected();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        NamedTopicPublisherChannel<Object> publisher = new NamedTopicPublisherChannel<>(connector, 1L, 0, 1,
                new DebouncedFlowControl(1, 2), null, new DefaultSerializer(), value -> 1,
                (error, channel) -> failure.set(error));
        PublishResult result = mock(PublishResult.class);
        when(result.getStatus()).thenReturn(PublishResult.Status.Retry);
        try
            {
            interruptDuringReconnect(NamedTopicPublisherChannel.class, () ->
                {
                publisher.handleOfferCompletion(result);
                assertInterrupted(failure.get());
                });
            verify(connector).ensureConnected();
            verify(connector, never()).prepareOfferRetry(any());
            }
        finally
            {
            publisher.stop();
            publisher.close();
            }
        }

    @Test
    public void shouldStopPagedPublisherWhenRetryIsInterrupted() throws Exception
        {
        PagedTopicCaches caches = caches();
        doThrow(new IllegalStateException("disconnected"), new TopicException("unexpected retry"))
                .when(caches).ensureConnected();
        checkPagedReconnect(caches);
        }

    @Test
    public void shouldStopPagedPublisherWhenSuspendedWaitIsInterrupted() throws Exception
        {
        PagedTopicCaches caches = caches();
        doNothing().doThrow(new TopicException("unexpected retry")).when(caches).ensureConnected();
        when(caches.getService().isSuspended()).thenReturn(true);
        when(caches.getDependencies().getReconnectRetryMillis()).thenReturn(1L);
        checkPagedReconnect(caches);
        }

    @Test
    public void shouldStopSubscriberWhenRetryIsInterrupted() throws Exception
        {
        NamedTopic topic = mock(NamedTopic.class, RETURNS_DEEP_STUBS);
        SubscriberConnector connector = mock(SubscriberConnector.class);
        when(topic.getName()).thenReturn("interrupt-test");
        when(topic.getService().getCluster().getDependencies().getPublisherCloggedCount()).thenReturn(100);
        when(connector.getSubscriberId()).thenReturn(new SubscriberId(1, 1, null));
        when(connector.getSubscriberGroupId()).thenReturn(SubscriberGroupId.withName("group"));
        PagedTopicDependencies deps = dependencies();
        when(connector.getTopicDependencies()).thenReturn(deps);
        // construction can start a reconnect task that also calls these mocks
        AtomicBoolean suspended = new AtomicBoolean(true);
        when(topic.getService().isSuspended()).thenAnswer(invocation -> suspended.get());
        doThrow(new IllegalStateException("disconnected"), new TopicException("unexpected retry"))
                .when(connector).ensureConnected();
        NamedTopicSubscriber subscriber = new NamedTopicSubscriber(topic, connector, new Subscriber.Option[0])
            {
            @Override protected void registerMBean() {}
            @Override protected void unregisterMBean() {}
            };
        try
            {
            suspended.set(false);
            interruptDuringReconnect(NamedTopicSubscriber.class, () ->
                    assertInterrupted(assertThrows(RuntimeException.class, subscriber::ensureConnected)));
            verify(connector).ensureConnected();
            }
        finally
            {
            subscriber.close();
            }
        }

    private static void checkPagedReconnect(PagedTopicCaches caches) throws Exception
        {
        PagedTopicChannelPublisherConnector publisher = new PagedTopicChannelPublisherConnector(1, 0, 1, caches, 1);
        interruptDuringReconnect(PagedTopicChannelPublisherConnector.class, () ->
                assertInterrupted(assertThrows(RuntimeException.class, publisher::ensureConnected)));
        verify(caches).ensureConnected();
        }

    private static void interruptDuringReconnect(Class<?> caller, Runnable check) throws Exception
        {
        FutureTask<Void> task   = new FutureTask<>(check, null);
        Thread           worker = new Thread(task, "topic-reconnect-test");
        worker.setDaemon(true);
        worker.start();
        try
            {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!task.isDone() && System.nanoTime() < deadline)
                {
                StackTraceElement[] trace = worker.getStackTrace();
                if (Arrays.stream(trace).anyMatch(frame -> frame.getClassName().equals(Thread.class.getName())
                        && frame.getMethodName().startsWith("sleep"))
                        && Arrays.stream(trace).anyMatch(frame -> frame.getClassName().equals(caller.getName())
                        && frame.getMethodName().equals("ensureConnected")))
                    {
                    worker.interrupt();
                    task.get(5, TimeUnit.SECONDS);
                    return;
                    }
                Thread.sleep(1);
                }
            if (task.isDone())
                {
                task.get();
                }
            fail("reconnect did not reach its retry wait");
            }
        finally
            {
            task.cancel(true);
            }
        }

    private static void assertInterrupted(Throwable failure)
        {
        assertTrue("the reconnect must preserve the interrupt flag", Thread.currentThread().isInterrupted());
        assertNotNull(failure);
        assertTrue(failure.getCause() instanceof InterruptedException);
        }

    private static PagedTopicCaches caches()
        {
        PagedTopicCaches caches = mock(PagedTopicCaches.class);
        when(caches.getService()).thenReturn(mock(PagedTopicService.class));
        when(caches.getUsageSyncKey(0)).thenReturn(new Usage.Key(0, 0));
        PagedTopicDependencies deps = dependencies();
        when(caches.getDependencies()).thenReturn(deps);
        return caches;
        }

    private static PagedTopicDependencies dependencies()
        {
        PagedTopicDependencies dependencies = mock(PagedTopicDependencies.class);
        when(dependencies.getReconnectTimeoutMillis()).thenReturn(60_000L);
        when(dependencies.getReconnectRetryMillis()).thenReturn(60_000L);
        return dependencies;
        }
    }
