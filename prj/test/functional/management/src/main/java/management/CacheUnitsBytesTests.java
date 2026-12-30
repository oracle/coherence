/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package management;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.util.HttpTestAuth;

import com.tangosol.coherence.management.internal.MapProvider;
import com.tangosol.discovery.NSLookup;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.cache.SimpleMemoryCalculator;
import com.tangosol.net.management.MBeanHelper;
import com.tangosol.net.management.Registry;
import com.tangosol.util.ObservableHashMap;

import javax.ws.rs.client.Client;
import javax.ws.rs.client.ClientBuilder;
import javax.ws.rs.core.Response;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.junit.BeforeClass;
import org.junit.Test;

import static com.oracle.bedrock.deferred.DeferredHelper.invoking;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * Verify local and remote Cache MBean capacity through JMX and HTTP management.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class CacheUnitsBytesTests
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        setupProps();
        }

    @Test
    public void shouldReportConsistentLocalAndRemoteCapacity() throws Exception
        {
        String clusterName = "units-bytes-" + UUID.randomUUID();
        Properties props = new Properties();
        props.setProperty("coherence.cluster", clusterName);
        props.setProperty("coherence.management", "all");
        props.setProperty("coherence.management.remote", "true");
        props.setProperty("coherence.management.refresh.expiry", "1ms");
        props.setProperty("coherence.management.http", "all");
        props.setProperty("coherence.management.http.address", "127.0.0.1");
        props.setProperty("coherence.management.http.override-port", "0");
        props.setProperty("java.security.auth.login.config", HttpTestAuth.loginConfig());
        props.setProperty("coherence.management.http.auth", "basic");
        props.setProperty("com.sun.management.jmxremote.port", Integer.toString(nextJmxPort()));

        try (CoherenceClusterMember manager = startCacheServer("units-manager", "management", null, props, true))
            {
            props.setProperty("coherence.management.http", "none");
            props.setProperty("com.sun.management.jmxremote.port", Integer.toString(nextJmxPort()));
            Client client = ClientBuilder.newBuilder().register(HttpTestAuth.RequestFilter.class)
                    .register(MapProvider.class).build();
            try (AutoCloseable closeClient = client::close;
                 CoherenceClusterMember owner = startCacheServer("units-owner", "management", null, props, true))
                {
                Eventually.assertDeferred(() -> manager.getClusterSize(), is(2));
                Map<String, long[]> expected = owner.invoke(new RegisterMaps());
                assertEquals(expected.keySet(), manager.invoke(new RegisterMaps()).keySet());
                int ownerId   = owner.getLocalMemberId();
                int managerId = manager.getLocalMemberId();
                URI uri = URI.create(manager.invoke(new ManagementUri()));

                for (int id : new int[]{managerId, ownerId})
                    {
                    for (Map.Entry<String, long[]> entry : expected.entrySet())
                        {
                        String name = entry.getKey();
                        long[] values = entry.getValue();
                        Eventually.assertDeferred(() -> manager.invoke(new ReadCapacity(name, id)) != null, is(true));
                        assertArrayEquals(name + " JMX node " + id, values, manager.invoke(new ReadCapacity(name, id)));
                        try (Response response = client.target(uri).path("caches/" + name + "/members/" + id)
                                .request().get())
                            {
                            assertEquals(200, response.getStatus());
                            List<?> items = (List<?>) response.readEntity(Map.class).get("items");
                            assertEquals(1, items.size());
                            Map<?, ?> item = (Map<?, ?>) items.get(0);
                            String[] fields = {"size", "units", "unitFactor", "unitsBytes"};
                            for (int i = 0; i < fields.length; i++)
                                {
                                assertEquals(name + " HTTP node " + id + " " + fields[i], values[i],
                                        ((Number) item.get(fields[i])).longValue());
                                }
                            }
                        }
                    }
                }
            }
        }

    private static int nextJmxPort() throws IOException
        {
        try (ServerSocket socket = new ServerSocket(0))
            {
            return socket.getLocalPort();
            }
        }

    public static class RegisterMaps implements RemoteCallable<Map<String, long[]>>
        {
        @Override
        public Map<String, long[]> call() throws Exception
            {
            Map<String, long[]> expected = new LinkedHashMap<>();
            add("PlainEmpty", new ObservableHashMap(), -1, -1, -1L, expected);
            ObservableHashMap plain = new ObservableHashMap();
            plain.put("key", "value");
            add("Plain", plain, -1, -1, -1L, expected);

            LocalCache fixed = new LocalCache();
            add("FixedEmpty", fixed, 0, 1, 0L, expected);
            LocalCache populated = new LocalCache();
            populated.put("key", "value");
            add("Fixed", populated, 1, 1, 1L, expected);

            LocalCache memory = new LocalCache();
            memory.setUnitFactor(1024);
            memory.setUnitCalculator(new SimpleMemoryCalculator());
            memory.put("key", new byte[8192]);
            add("Memory", memory, memory.getUnits(), 1024, (long) memory.getUnits() * 1024, expected);
            return expected;
            }

        private void add(String name, Map map, int units, int factor, long bytes,
                Map<String, long[]> expected) throws Exception
            {
            MAPS.put(name, map);
            Registry registry = CacheFactory.ensureCluster().getManagement();
            registry.register(registry.ensureGlobalName(Registry.CACHE_TYPE + ",service=Capacity,name=" + name)
                    + ",tier=back", map);
            long[] values = new long[]{map.size(), units, factor, bytes};
            assertArrayEquals(name + " owner-local", values,
                    new ReadCapacity(name, CacheFactory.getCluster().getLocalMember().getId()).call());
            expected.put(name, values);
            }
        }

    public static class ReadCapacity implements RemoteCallable<long[]>
        {
        public ReadCapacity(String name, int id)
            {
            m_name = name;
            m_id = id;
            }

        @Override
        public long[] call() throws Exception
            {
            Registry registry = CacheFactory.ensureCluster().getManagement();
            MBeanServer server = MBeanHelper.findMBeanServer();
            ObjectName name = new ObjectName(registry.getDomainName() + ":type=Cache,service=Capacity,name="
                    + m_name + ",nodeId=" + m_id + ",tier=back");
            if (!server.isRegistered(name))
                {
                return null;
                }
            String[] attributes = {"Size", "Units", "UnitFactor", "UnitsBytes"};
            long[] result = new long[attributes.length];
            for (int i = 0; i < attributes.length; i++)
                {
                result[i] = ((Number) server.getAttribute(name, attributes[i])).longValue();
                }
            return result;
            }

        private final String m_name;
        private final int m_id;
        }

    public static class ManagementUri implements RemoteCallable<String>
        {
        @Override
        public String call() throws Exception
            {
            return NSLookup.lookupHTTPManagementURL(CacheFactory.getCluster().getClusterName(),
                    new InetSocketAddress("127.0.0.1", CacheFactory.getCluster().getLocalMember().getPort()))
                    .iterator().next().toString();
            }
        }

    private static final Map<String, Map> MAPS = new HashMap<>();
    }
