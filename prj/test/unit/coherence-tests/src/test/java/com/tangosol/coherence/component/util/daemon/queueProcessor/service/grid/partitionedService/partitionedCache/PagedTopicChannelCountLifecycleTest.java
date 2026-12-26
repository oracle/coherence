/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.internal.net.topic.impl.paged.PagedTopicCaches;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.ServiceConfig;
import org.junit.Test;

import java.util.concurrent.locks.ReentrantLock;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Regression coverage for channel-count work queued against a topic cache incarnation. */
public class PagedTopicChannelCountLifecycleTest
    {
    @Test
    public void shouldIgnoreQueuedChannelCountTaskWhenTopicCacheWasReplaced()
        {
        String topicName = "topic";
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(2).when(service).getChannelCountFromConfigMap(topicName);
        doReturn(23L).when(service).getCacheId(topicName, PagedTopicCaches.Names.CONTENT);

        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName(topicName);
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(22L); // cache incarnation captured when the request was queued

        service.onChannelCount(task);

        // The stale task must return before it locks, suspends, or writes service configuration.
        verify(service, never()).getTopicStoreLock();
    }

    @Test
    public void shouldRecheckTopicCacheIdAfterAcquiringLock()
        {
        String topicName = "topic";
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(0).when(service).getChannelCountFromConfigMap(topicName);
        doReturn(2).when(service).getChannelCount(topicName);
        doReturn(23L, 24L).when(service).getCacheId(topicName, PagedTopicCaches.Names.CONTENT);
        doReturn(new ReentrantLock()).when(service).getTopicStoreLock();

        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName(topicName);
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(23L);

        service.onChannelCount(task);

        // The content cache was replaced while the task waited for the topic lock.
        verify(service, never()).isSuspendedFully();
        }

    @Test
    public void shouldIgnoreQueuedTaskWithoutCapturedContentCacheId()
        {
        String topicName = "topic";
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(2).when(service).getChannelCountFromConfigMap(topicName);
        doReturn(23L).when(service).getCacheId(topicName, PagedTopicCaches.Names.CONTENT);

        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName(topicName);
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(0L); // task was queued while the topic did not exist

        service.onChannelCount(task);

        verify(service, never()).getTopicStoreLock();
        }

    @Test
    public void shouldIgnoreMissingContentConfigurationAfterTopicRemoval()
        {
        String topicName = "topic";
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(0).when(service).getChannelCountFromConfigMap(topicName);
        doReturn(23L).when(service).getCacheId(topicName, PagedTopicCaches.Names.CONTENT);
        doReturn(2).when(service).getChannelCount(topicName);
        doReturn(new ReentrantLock()).when(service).getTopicStoreLock();
        doReturn(true).when(service).isSuspendedFully();
        doReturn(mock(ServiceConfig.Map.class)).when(service).getServiceConfigMap();

        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName(topicName);
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(23L);

        service.onChannelCount(task);
        }
    }
