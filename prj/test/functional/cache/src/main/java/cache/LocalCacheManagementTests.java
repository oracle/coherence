/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.testing.SystemPropertyResource;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.management.Registry;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MultiplexingMapListener;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.management.Attribute;
import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.junit.Test;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.*;

/**
 * Real JMX reset and runtime policy changes against LocalCache's live statistics.
 * Remote management and rolling compatibility belong to the service phase.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class LocalCacheManagementTests
    {
    @Test
    public void shouldReconfigureAndResetThroughJmx() throws Exception
        {
        run(false);
        }

    @Test
    public void shouldReconfigureAndResetOptimizedClockThroughJmx() throws Exception
        {
        run(true);
        }

    private void run(boolean optimized) throws Exception
        {
        try (var name = new SystemPropertyResource("coherence.cluster", "localcache-phase4-" + UUID.randomUUID());
             var host = new SystemPropertyResource("coherence.localhost", "127.0.0.1");
             var wka = new SystemPropertyResource("coherence.wka", "127.0.0.1");
             var management = new SystemPropertyResource("coherence.management", "all");
             var http = new SystemPropertyResource("coherence.management.http", "none");
             var member = Coherence.clusterMember())
            {
            member.start().get(2, TimeUnit.MINUTES);
            var registry = member.getCluster().getManagement();
            var cache = new LocalCache();
            cache.setOptimizeGetTime(optimized);
            cache.setUnitFactor(2);
            var statistics = cache.getCacheStatistics();
            List<CacheEvent> deletes = new CopyOnWriteArrayList<>();
            cache.addMapListener(new MultiplexingMapListener()
                {
                protected void onMapEvent(MapEvent event)
                    {
                    if (event.isDelete()) deletes.add((CacheEvent) event);
                    }
                });
            String bean = registry.ensureGlobalName(Registry.CACHE_TYPE + ",service=Phase4,name=LocalCache") + ",tier=back";
            registry.register(bean, cache);
            try
                {
                MBeanServer server = ManagementFactory.getPlatformMBeanServer();
                ObjectName object = new ObjectName(registry.getDomainName() + ":" + bean);
                assertTrue(server.isRegistered(object));
                cache.put("stable", "value");
                cache.get("stable");
                cache.get("missing");
                assertMetric(server, object, "CacheHits", 1);
                assertMetric(server, object, "CacheMisses", 1);
                assertMetric(server, object, "TotalPuts", 1);
                assertMetric(server, object, "UnitFactor", 2);
                assertMetric(server, object, "UnitsBytes", 2);

                server.setAttribute(object, new Attribute("HighUnits", 8));
                server.setAttribute(object, new Attribute("LowUnits", 4));
                server.setAttribute(object, new Attribute("ExpiryDelay", 512));
                assertEquals(8, cache.getHighUnits());
                assertEquals(4, cache.getLowUnits());
                assertEquals(512, cache.getExpiryDelay());
                cache.put("expire", "value");
                Eventually.assertDeferred(() -> cache.peek("expire"), nullValue());
                assertEquals(1, deletes.size());
                assertTrue(deletes.get(0).isExpired());
                assertTrue(deletes.get(0).isSynthetic());
                assertEquals("value", cache.peek("stable"));

                server.setAttribute(object, new Attribute("ExpiryDelay", 0));
                for (int i = 0; i < 64; i++) cache.put(i, i);
                assertTrue(cache.getUnits() <= 8);
                assertTrue(((Number) server.getAttribute(object, "CachePrunes")).longValue() > 0);
                assertTrue(deletes.stream().anyMatch(e -> !e.isExpired() && e.isSynthetic()));
                int size = cache.size();
                server.invoke(object, "resetStatistics", null, null);
                for (String attribute : List.of("CacheHits", "CacheMisses", "TotalGets", "TotalPuts", "CachePrunes"))
                    {
                    assertMetric(server, object, attribute, 0);
                    }
                assertEquals(size, cache.size());
                assertSame(statistics, cache.getCacheStatistics());
                assertMetric(server, object, "Units", cache.getUnits());
                assertMetric(server, object, "UnitsBytes", (long) cache.getUnits() * 2);
                assertMetric(server, object, "HighUnits", 8);
                assertMetric(server, object, "LowUnits", 4);

                server.setAttribute(object, new Attribute("HighUnits", 0));
                verifyConcurrentReset(server, object, cache);
                assertSame(statistics, cache.getCacheStatistics());
                }
            finally
                {
                registry.unregister(bean);
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private void verifyConcurrentReset(MBeanServer server, ObjectName object, LocalCache cache) throws Exception
        {
        cache.clear();
        int workers = 4;
        for (int i = 0; i < workers; i++) cache.put(i, i);
        CountDownLatch started = new CountDownLatch(workers);
        CountDownLatch quiescent = new CountDownLatch(workers);
        CountDownLatch resume = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(workers);
        List<Future<?>> futures = new ArrayList<>();
        try
            {
            for (int i = 0; i < workers; i++)
                {
                int key = i;
                futures.add(executor.submit(() ->
                    {
                    cache.get(key);
                    started.countDown();
                    for (int n = 0; n < 5_000; n++)
                        {
                        assertEquals(key, cache.get(key));
                        assertNull(cache.get(-1));
                        }
                    quiescent.countDown();
                    assertTrue(resume.await(30, TimeUnit.SECONDS));
                    for (int n = 0; n < 1_000; n++)
                        {
                        assertEquals(key, cache.get(key));
                        assertNull(cache.get(-1));
                        }
                    return null;
                    }));
                }
            assertTrue(started.await(30, TimeUnit.SECONDS));
            for (int i = 0; i < 20; i++) server.invoke(object, "resetStatistics", null, null);
            assertTrue(quiescent.await(30, TimeUnit.SECONDS));
            server.invoke(object, "resetStatistics", null, null);
            assertMetric(server, object, "TotalGets", 0);
            resume.countDown();
            for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS);
            assertMetric(server, object, "CacheHits", 4_000);
            assertMetric(server, object, "CacheMisses", 4_000);
            assertMetric(server, object, "TotalGets", 8_000);
            assertMetric(server, object, "TotalPuts", 0);
            assertMetric(server, object, "Size", workers);
            }
        finally
            {
            resume.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
            }
        }

    private void assertMetric(MBeanServer server, ObjectName object, String attribute, long expected) throws Exception
        {
        assertEquals(attribute, expected, ((Number) server.getAttribute(object, attribute)).longValue());
        }
    }
