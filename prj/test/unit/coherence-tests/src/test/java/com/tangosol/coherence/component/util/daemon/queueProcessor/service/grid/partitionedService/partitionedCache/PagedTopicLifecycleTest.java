/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.internal.net.topic.impl.paged.PagedTopicCaches;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberGroupId;
import com.tangosol.net.RequestPolicyException;
import com.tangosol.net.RequestTimeoutException;
import com.tangosol.net.ServiceDependencies;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.atMost;

/** Regression coverage for subscriber confirmation after topic removal or deadline expiry. */
public class PagedTopicLifecycleTest
    {
    @Test
    public void shouldFailPromptlyWhenTopicIsReplacedForExistingSubscriptionId()
        {
        PagedTopic service = serviceWithChangingCacheId();

        long start = System.nanoTime();
        assertThrows(RequestPolicyException.class,
                () -> service.ensureSubscription("topic", 7L, null, true));
        assertTrue("removed topic must fail promptly", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
    }

    @Test
    public void shouldFailPromptlyWhenTopicIsReplacedForNewSubscriptionGroup()
        {
        PagedTopic service = serviceWithChangingCacheId();

        long start = System.nanoTime();
        assertThrows(RequestPolicyException.class,
                () -> service.ensureSubscription("topic", SubscriberGroupId.withName("group"), null, null, null));
        assertTrue("removed topic must fail promptly", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
    }

    @Test
    public void shouldRejectChannelGrowthWhenTopicHasNoContentCacheId()
        {
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(0).when(service).getChannelCountFromConfigMap("topic");
        doReturn(0L).when(service).getCacheId("topic", PagedTopicCaches.Names.CONTENT);

        assertThrows(RequestPolicyException.class, () -> service.ensureChannelCount("topic", 2, 2));

        verify(service, org.mockito.Mockito.never()).instantiateMessage("SetChannelCountRequest");
        }

    @Test
    public void shouldFailWhenExistingSubscriptionHasNoContentCacheId()
        {
        PagedTopic service = serviceWithMissingCacheId();

        assertThrows(RequestPolicyException.class,
                () -> service.ensureSubscription("topic", 7L, null, true));
        }

    @Test
    public void shouldFailWhenNewSubscriptionGroupHasNoContentCacheId()
        {
        PagedTopic service = serviceWithMissingCacheId();

        assertThrows(RequestPolicyException.class,
                () -> service.ensureSubscription("topic", SubscriberGroupId.withName("group"), null, null, null));
        }

    @Test
    public void shouldHonorRequestDeadlineForExistingSubscriptionId()
        {
        PagedTopic service = serviceWithTimeoutDependencies();
        doReturn(null).when(service).getSubscription(7L);
        doReturn(7L).when(service).poll(any(PagedTopic.SubscriberIdRequest.class));
        doReturn(false).when(service).confirmSubscriber("topic", 7L, null);

        long start = System.nanoTime();
        assertThrows(RequestTimeoutException.class,
                () -> service.ensureSubscription("topic", 7L, null, true));
        assertTrue("request deadline should bound confirmation retry", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
        verify(service, atMost(4)).confirmSubscriber("topic", 7L, null);
        }

    @Test
    public void shouldHonorRequestDeadlineForNewSubscriptionGroup()
        {
        PagedTopic service = serviceWithTimeoutDependencies();
        doReturn(null).when(service).getSubscription("topic", SubscriberGroupId.withName("group"));
        doReturn(7L).when(service).getSubscriptionId("topic", SubscriberGroupId.withName("group"));
        doReturn(7L).when(service).poll(any(PagedTopic.SubscriberIdRequest.class));
        doReturn(false).when(service).confirmSubscriber("topic", 7L, null);

        long start = System.nanoTime();
        assertThrows(RequestTimeoutException.class,
                () -> service.ensureSubscription("topic", SubscriberGroupId.withName("group"), null, null, null));
        assertTrue("request deadline should bound confirmation retry", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
        verify(service, atMost(4)).confirmSubscriber("topic", 7L, null);
        }

    @Test
    public void shouldAllowSubscriptionWhenTopicCacheIdIsUnchanged()
        {
        PagedTopic service = serviceWithStableCacheId();
        SubscriberGroupId groupId = SubscriberGroupId.withName("group");
        doReturn(null).when(service).getSubscription("topic", groupId);
        doReturn(7L).when(service).getSubscriptionId("topic", groupId);
        doReturn(7L).when(service).poll(any(PagedTopic.SubscriberIdRequest.class));
        doReturn(true).when(service).confirmSubscriber("topic", 7L, null);

        long result = service.ensureSubscription("topic", groupId, null, null, null);

        assertTrue(result == 7L);
        }

    private static PagedTopic serviceWithChangingCacheId()
        {
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(23L, 24L).when(service).getCacheId("topic", PagedTopicCaches.Names.CONTENT);
        doReturn(null).when(service).getSubscription(7L);
        doReturn(null).when(service).getSubscription("topic", SubscriberGroupId.withName("group"));
        stubRequestPlumbing(service);
        return service;
        }

    private static PagedTopic serviceWithMissingCacheId()
        {
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(0L).when(service).getCacheId("topic", PagedTopicCaches.Names.CONTENT);
        doReturn(null).when(service).getSubscription(7L);
        doReturn(null).when(service).getSubscription("topic", SubscriberGroupId.withName("group"));
        stubRequestPlumbing(service);
        return service;
        }

    private static PagedTopic serviceWithTimeoutDependencies()
        {
        PagedTopic service = serviceWithStableCacheId();
        ServiceDependencies dependencies = mock(ServiceDependencies.class);
        doReturn(100L).when(dependencies).getRequestTimeoutMillis();
        doReturn(dependencies).when(service).getDependencies();
        return service;
        }

    private static void stubRequestPlumbing(PagedTopic service)
        {
        doReturn(mock(PagedTopic.SubscriberIdRequest.class))
                .when(service).instantiateMessage("SubscriberIdRequest");
        }

    private static PagedTopic serviceWithStableCacheId()
        {
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(23L).when(service).getCacheId("topic", PagedTopicCaches.Names.CONTENT);
        stubRequestPlumbing(service);
        return service;
        }
    }
