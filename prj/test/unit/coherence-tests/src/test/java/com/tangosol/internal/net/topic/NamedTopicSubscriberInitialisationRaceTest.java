/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.topic;

import com.tangosol.internal.net.topic.impl.paged.PagedTopicSubscriberConnector.PagedTopicChannel;
import com.tangosol.internal.net.topic.impl.paged.model.PagedPosition;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberGroupId;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberId;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.TopicService;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Position;
import com.tangosol.net.topic.Subscriber;
import com.tangosol.net.topic.TopicDependencies;
import com.tangosol.util.ServiceEvent;
import com.tangosol.util.ServiceListener;
import com.tangosol.util.UUID;

import org.junit.Test;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Service callbacks can run while construction is obtaining the channel count.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class NamedTopicSubscriberInitialisationRaceTest
    {
    @Test
    public void shouldInitializeChannelsWhenServiceResumesDuringConstruction() throws Exception
        {
        assertInitialisationDuringConstruction(true);
        }

    @Test
    public void shouldInitializeChannelsWhenServiceStartsDuringConstruction() throws Exception
        {
        assertInitialisationDuringConstruction(false);
        }

    private void assertInitialisationDuringConstruction(boolean resumed) throws Exception
        {
        NamedTopic<String> topic = mock(NamedTopic.class);
        TopicService service = mock(TopicService.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        SubscriberConnector<String> connector = mock(SubscriberConnector.class);
        TopicDependencies dependencies = mock(TopicDependencies.class);
        AtomicReference<ServiceListener> listener = new AtomicReference<>();
        AtomicBoolean signalled = new AtomicBoolean();
        CountDownLatch initialized = new CountDownLatch(1);
        AtomicReferenceArray<PagedTopicChannel> channels = new AtomicReferenceArray<>(2);
        AtomicReferenceArray<Position> initializedHeads = new AtomicReferenceArray<>(2);
        Position[] heads = {new PagedPosition(3, 7), new PagedPosition(4, 9)};

        when(topic.getName()).thenReturn("construction-callback-topic");
        when(topic.getService()).thenReturn(service);
        when(topic.getTopicService()).thenReturn(service);
        when(service.getSerializer()).thenReturn(new DefaultSerializer());
        when(service.getCluster().getDependencies().getPublisherCloggedCount()).thenReturn(100);
        when(service.isSuspended()).thenReturn(false);
        doAnswer(call ->
            {
            listener.set(call.getArgument(0));
            return null;
            }).when(service).addServiceListener(any(ServiceListener.class));

        when(dependencies.getReconnectTimeoutMillis()).thenReturn(500L);
        when(dependencies.getReconnectRetryMillis()).thenReturn(10L);
        when(dependencies.getReconnectWaitMillis()).thenReturn(1L);
        when(connector.getSubscriberId()).thenReturn(new SubscriberId(1, 1, new UUID()));
        when(connector.getSubscriberGroupId()).thenReturn(SubscriberGroupId.withName("construction-callback-group"));
        when(connector.getTopicDependencies()).thenReturn(dependencies);
        when(connector.getTypeName()).thenReturn("test");
        when(connector.isActive()).thenReturn(true);
        when(connector.getConnectionTimestamp()).thenReturn(1L);
        when(connector.getOwnedChannels(any())).thenReturn(new TreeSet<>(Set.of(0, 1)));
        when(connector.initialize(any(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(heads);
        when(connector.createChannel(any(), anyInt())).thenAnswer(call ->
            {
            int index = call.getArgument(1);
            PagedTopicChannel channel = spy(new PagedTopicChannel(index));
            channels.set(index, channel);
            return channel;
            });
        doAnswer(call ->
            {
            for (int i = 0; i < 2; i++)
                {
                initializedHeads.set(i, channels.get(i).getHead());
                }
            initialized.countDown();
            return null;
            }).when(connector).onInitialized(any());

        when(topic.getChannelCount()).thenAnswer(call ->
            {
            if (signalled.compareAndSet(false, true))
                {
                ServiceListener registered = listener.get();
                assertNotNull("service listener must already be registered", registered);
                ServiceEvent event = new ServiceEvent(service,
                        resumed ? ServiceEvent.SERVICE_RESUMED : ServiceEvent.SERVICE_STARTED);
                if (resumed)
                    {
                    registered.serviceResumed(event);
                    }
                else
                    {
                    registered.serviceStarted(event);
                    }
                // Hold construction at its channel-count call until the callback
                // initializes the connection. This deterministically exposes the race.
                assertTrue("service callback could not initialize before the channel-count call returned",
                        initialized.await(5, TimeUnit.SECONDS));
                }
            return 2;
            });

        try (TestSubscriber subscriber = new TestSubscriber(topic, connector,
                new Subscriber.Option[] {Subscriber.Name.of("construction-callback-group")}))
            {
            assertTrue(subscriber.isConnected());
            assertEquals(2, subscriber.getChannelCount());
            for (int i = 0; i < 2; i++)
                {
                assertSame("construction must retain the initialized channel", channels.get(i), subscriber.getChannel(i));
                verify(channels.get(i)).setHead(heads[i]);
                assertNotNull(initializedHeads.get(i));
                assertEquals("construction must preserve the initialized channel state",
                        initializedHeads.get(i), channels.get(i).getHead());
                }
            verify(connector, times(2)).createChannel(any(), anyInt());
            verify(connector, times(1)).onInitialized(any());
            }
        }

    private static class TestSubscriber extends NamedTopicSubscriber<String>
        {
        TestSubscriber(NamedTopic<?> topic, SubscriberConnector<String> connector, Subscriber.Option[] options)
            {
            super(topic, connector, options);
            }

        @Override protected void registerMBean() {}
        @Override protected void unregisterMBean() {}
        }
    }
