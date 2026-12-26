/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.internal.net.topic.impl.paged.PagedTopicCaches;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid.ServiceConfig;
import com.tangosol.run.xml.SimpleElement;
import com.tangosol.run.xml.XmlElement;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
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
        ServiceConfig.Map map = mock(ServiceConfig.Map.class, CALLS_REAL_METHODS);
        doReturn(new HashMap<>()).when(map).getMap();
        doReturn(map).when(service).getServiceConfigMap();

        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName(topicName);
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(23L);

        service.onChannelCount(task);
        }

    @Test
    public void shouldSerializeContentRemovalWithChannelCountUpdate() throws Exception
        {
        String cacheName = PagedTopicCaches.Names.CONTENT.cacheNameForTopicName("topic");
        CountDownLatch latchRead = new CountDownLatch(1);
        CountDownLatch latchResume = new CountDownLatch(1);
        CountDownLatch latchRemoveAttempt = new CountDownLatch(1);
        BlockingMap mapBacking = new BlockingMap(cacheName, latchRead, latchResume);
        XmlElement xmlCache = cacheInfo(23L);
        mapBacking.put(cacheName, xmlCache);
        ServiceConfig.Map map = configMap(mapBacking);

        PagedTopic service = channelCountService(map);
        PagedTopic.EnsureChannelCountTask task = channelCountTask(23L);

        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread updater = new Thread(() ->
            {
            try
                {
                service.onChannelCount(task);
                }
            catch (Throwable t)
                {
                error.compareAndSet(null, t);
                }
            }, "channel-count-updater");
        Thread remover = new Thread(() ->
            {
            try
                {
                if (!latchRead.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("channel update did not read cache configuration");
                    }
                latchRemoveAttempt.countDown();
                synchronized (mapBacking)
                    {
                    mapBacking.remove(cacheName);
                    }
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                error.compareAndSet(null, e);
                }
            catch (Throwable t)
                {
                error.compareAndSet(null, t);
                }
            }, "content-config-remover");
        updater.start();
        remover.start();
        try
            {
            if (!latchRead.await(5, TimeUnit.SECONDS))
                {
                throw new AssertionError("channel update did not reach the cache configuration lookup");
                }
            if (!latchRemoveAttempt.await(5, TimeUnit.SECONDS))
                {
                throw new AssertionError("config removal did not attempt to acquire the backing-map monitor");
                }
            awaitBlockedOrTerminated(remover);
            }
        finally
            {
            latchResume.countDown();
            updater.join(5000L);
            remover.join(5000L);
            }

        if (updater.isAlive() || remover.isAlive())
            {
            throw new AssertionError("channel update and removal did not finish");
            }
        if (error.get() != null)
            {
            throw new AssertionError("channel update or removal failed", error.get());
            }
        org.junit.Assert.assertNull("stale update reinserted removed config", mapBacking.get(cacheName));
        }

    private static void awaitBlockedOrTerminated(Thread thread) throws InterruptedException
        {
        long lDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.BLOCKED && thread.isAlive() && System.nanoTime() < lDeadline)
            {
            Thread.sleep(1L);
            }
        if (thread.isAlive() && thread.getState() != Thread.State.BLOCKED)
            {
            throw new AssertionError("config remover neither acquired nor blocked on the backing-map monitor");
            }
        }

    @Test
    public void shouldGrowCurrentContentConfiguration()
        {
        String cacheName = PagedTopicCaches.Names.CONTENT.cacheNameForTopicName("topic");
        Map<String, Object> mapBacking = new HashMap<>();
        mapBacking.put(cacheName, cacheInfo(23L));
        ServiceConfig.Map map = configMap(mapBacking);

        PagedTopic service = channelCountService(map);
        service.onChannelCount(channelCountTask(23L));

        org.junit.Assert.assertEquals(4, ((XmlElement) mapBacking.get(cacheName)).getSafeAttribute("channels").getInt());
        }

    private static PagedTopic channelCountService(ServiceConfig.Map map)
        {
        PagedTopic.TopicConfig.Map topicMap = mock(PagedTopic.TopicConfig.Map.class, CALLS_REAL_METHODS);
        doReturn(Collections.emptySet()).when(topicMap).keySet();
        PagedTopic service = mock(PagedTopic.class, CALLS_REAL_METHODS);
        doReturn(0).when(service).getChannelCountFromConfigMap("topic");
        doReturn(2).when(service).getChannelCount("topic");
        doReturn(23L).when(service).getCacheId("topic", PagedTopicCaches.Names.CONTENT);
        doReturn(new ReentrantLock()).when(service).getTopicStoreLock();
        doReturn(true).when(service).isSuspendedFully();
        doReturn(map).when(service).getServiceConfigMap();
        doReturn(topicMap).when(service).getTopicConfigMap();
        return service;
        }

    private static PagedTopic.EnsureChannelCountTask channelCountTask(long lCacheId)
        {
        PagedTopic.EnsureChannelCountTask task = new PagedTopic.EnsureChannelCountTask();
        task.setTopicName("topic");
        task.setRequiredChannelCount(4);
        task.setChannelCount(4);
        task.setCacheId(lCacheId);
        return task;
        }

    private static ServiceConfig.Map configMap(Map<String, Object> mapBacking)
        {
        ServiceConfig.Map map = mock(ServiceConfig.Map.class, CALLS_REAL_METHODS);
        doReturn(mapBacking).when(map).getMap();
        doAnswer(invocation -> mapBacking.put(invocation.getArgument(0), invocation.getArgument(1)))
                .when(map).put(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        return map;
        }

    private static XmlElement cacheInfo(long lCacheId)
        {
        XmlElement xml = new SimpleElement("cache");
        xml.addAttribute("id").setLong(lCacheId);
        return xml;
        }

    private static class BlockingMap
            extends HashMap<String, Object>
        {
        private final String         m_sKey;
        private final CountDownLatch m_latchRead;
        private final CountDownLatch m_latchResume;

        private BlockingMap(String sKey, CountDownLatch latchRead, CountDownLatch latchResume)
            {
            m_sKey        = sKey;
            m_latchRead   = latchRead;
            m_latchResume = latchResume;
            }

        @Override
        public Object get(Object oKey)
            {
            Object oValue = super.get(oKey);
            if (m_sKey.equals(oKey) && m_latchRead.getCount() != 0)
                {
                m_latchRead.countDown();
                try
                    {
                    if (!m_latchResume.await(5, TimeUnit.SECONDS))
                        {
                        throw new AssertionError("cache configuration lookup did not resume");
                        }
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                    }
                }
            return oValue;
            }
        }
    }
