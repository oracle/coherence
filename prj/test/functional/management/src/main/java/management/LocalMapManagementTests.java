/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package management;

import com.oracle.coherence.testing.SystemPropertyResource;
import com.oracle.coherence.testing.util.HttpTestAuth;

import com.tangosol.coherence.management.internal.MapProvider;
import com.tangosol.discovery.NSLookup;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.management.Registry;
import com.tangosol.util.Binary;

import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Response;

import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.management.Attribute;
import javax.management.ObjectName;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Register a real LocalMap directly, independent of scheme and Storage integration.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapManagementTests
    {
    @Test
    public void cacheMetricsThroughJmxAndRest() throws Exception
        {
        try (var name = new SystemPropertyResource("coherence.cluster", "local-map-metrics-" + System.nanoTime());
             var host = new SystemPropertyResource("coherence.management.http.address", "127.0.0.1");
             var http = new SystemPropertyResource("coherence.management.http", "all");
             var port = new SystemPropertyResource("coherence.management.http.override-port", "0");
             var login = new SystemPropertyResource("java.security.auth.login.config", HttpTestAuth.loginConfig());
             var member = Coherence.clusterMember();
             var client = ClientBuilder.newBuilder().register(HttpTestAuth.RequestFilter.class)
                     .register(MapProvider.class).build())
            {
            member.start().get(2, TimeUnit.MINUTES);
            var cluster  = member.getCluster();
            var registry = cluster.getManagement();
            var map      = new LocalMap();
            var key      = new Binary(new byte[]{1});
            var value    = new Binary(new byte[]{2});
            var bean     = registry.ensureGlobalName(Registry.CACHE_TYPE + ",service=MapTest,name=Metrics") + ",tier=back";
            registry.register(bean, map);
            try
                {
                map.put(key, value);
                assertEquals(value, map.get(key));
                assertNull(map.get(value));

                var server = ManagementFactory.getPlatformMBeanServer();
                var object = new ObjectName(registry.getDomainName() + ":" + bean);
                for (var method : com.tangosol.net.cache.CacheStatistics.class.getMethods())
                    {
                    if (method.getName().startsWith("get"))
                        {
                        String attribute = method.getName().substring(3);
                        assertEquals(attribute, -1.0,
                                ((Number) server.getAttribute(object, attribute)).doubleValue(), 0.0);
                        }
                    }
                assertEquals(1, server.getAttribute(object, "Size"));
                assertEquals(1L, server.getAttribute(object, "UnitsBytes"));
                server.setAttribute(object, new Attribute("HighUnits", 50));
                assertEquals(-1, server.getAttribute(object, "HighUnits"));

                var address = new InetSocketAddress("127.0.0.1", cluster.getDependencies().getLocalPort());
                var uri     = NSLookup.lookupHTTPManagementURL(address).iterator().next().toURI();
                var target  = client.target(uri).path("caches/Metrics/members/" + cluster.getLocalMember().getId());
                try (Response response = target.request().get())
                    {
                    assertEquals(200, response.getStatus());
                    List<?> items = (List<?>) response.readEntity(Map.class).get("items");
                    assertEquals(1, items.size());
                    var item = (Map<?, ?>) items.get(0);
                    for (String field : List.of("size", "units", "unitFactor", "unitsBytes"))
                        {
                        assertEquals(field, 1, ((Number) item.get(field)).longValue());
                        }
                    for (var method : com.tangosol.net.cache.CacheStatistics.class.getMethods())
                        {
                        if (method.getName().startsWith("get"))
                            {
                            String field = Character.toLowerCase(method.getName().charAt(3)) + method.getName().substring(4);
                            assertEquals(field, -1.0, ((Number) item.get(field)).doubleValue(), 0.0);
                            }
                        }
                    assertEquals(false, item.get("memoryUnits"));
                    }
                try (Response response = client.target(uri).path("caches/Metrics").request().get())
                    {
                    assertEquals(200, response.getStatus());
                    var aggregate = response.readEntity(Map.class);
                    assertEquals(1L, ((Number) aggregate.get("size")).longValue());
                    assertEquals(1L, ((Number) aggregate.get("units")).longValue());
                    for (var method : com.tangosol.net.cache.CacheStatistics.class.getMethods())
                        {
                        if (method.getName().startsWith("get"))
                            {
                            String field = Character.toLowerCase(method.getName().charAt(3)) + method.getName().substring(4);
                            assertFalse(field, aggregate.containsKey(field));
                            }
                        }
                    }
                try (Response response = target.request().post(Entity.json("{\"highUnits\":20}")))
                    {
                    assertEquals(200, response.getStatus());
                    assertEquals(-1, server.getAttribute(object, "HighUnits"));
                    }
                try (Response response = target.path("resetStatistics").request().post(null))
                    {
                    assertEquals(200, response.getStatus());
                    }
                assertEquals(-1L, server.getAttribute(object, "TotalGets"));
                assertEquals(-1L, server.getAttribute(object, "TotalPuts"));
                assertEquals(1, map.size());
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
    }
