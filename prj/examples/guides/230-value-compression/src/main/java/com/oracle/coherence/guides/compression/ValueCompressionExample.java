/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.guides.compression;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.NamedCache;
import com.tangosol.net.Session;
import com.tangosol.net.SessionConfiguration;
import com.tangosol.net.management.MBeanServerProxy;
import com.tangosol.util.Filters;
import com.tangosol.util.Extractors;
import com.tangosol.util.Processors;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A local, single-member example of value compression and its management counters. */
public class ValueCompressionExample
    {
    public static void main(String[] args) throws Exception
        {
        Result result = run();
        System.out.println("Compressed cache: " + result.compressed());
        System.out.println("Raw cache:        " + result.raw());
        System.out.println("After reset:      " + result.afterReset());
        System.out.println("Verified " + result.entries() + " values in each cache before and after reset.");
        }

    public static Result run() throws Exception
        {
        // this demonstration owns an isolated, loopback-only cluster; its configured backup has no second owner
        System.setProperty("coherence.cluster", "value-compression-" + UUID.randomUUID());
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.ttl", "0");
        System.setProperty("java.net.preferIPv4Stack", "true");
        System.setProperty("coherence.management", "all");
        System.setProperty("coherence.management.refresh.policy", "refresh-onquery");
        System.setProperty("coherence.management.refresh.expiry", "1ms");

        // tag::bootstrap[]
        var sessionConfig = SessionConfiguration.builder()
                .named("compression")
                .withConfigUri("compression-cache-config.xml")
                .build();
        var config = CoherenceConfiguration.builder().withSession(sessionConfig).build();
        try (var coherence = Coherence.clusterMember(config))
            {
            coherence.start().get(60, TimeUnit.SECONDS);
            Session session = coherence.getSession("compression");
            return exercise(session);
            }
        finally
            {
            // this standalone process owns the shared system session as well
            Coherence.closeAll();
            }
        // end::bootstrap[]
        }

    private static Result exercise(Session session) throws Exception
        {
        // tag::values[]
        NamedCache<Integer, byte[]> compressed = session.getCache("compressed");
        NamedCache<Integer, byte[]> raw = session.getCache("raw");
        Map<Integer, byte[]> expected = new LinkedHashMap<>();
        for (int key = 0; key < 16; key++)
            {
            byte[] value = new byte[64 * 1024];
            Arrays.fill(value, (byte) key);
            expected.put(key, value);
            }
        byte[] random = new byte[64 * 1024];
        new Random(211).nextBytes(random);
        expected.put(16, random);
        expected.put(17, new byte[128]);

        // individual object puts can use the optional POF streaming-write path
        expected.forEach((key, value) ->
            {
            compressed.put(key, value);
            raw.put(key, value);
            });
        verify(compressed, expected);
        verify(raw, expected);
        // run the same value check on the owner to demonstrate server-side decompression counters
        expected.forEach((key, value) ->
            {
            byte[] serverValue = compressed.invoke(key, Processors.extract(Extractors.<byte[]>identity()));
            if (!Arrays.equals(value, serverValue))
                {
                throw new IllegalStateException("Wrong value returned by the owner for " + key);
                }
            });
        // end::values[]

        // tag::metrics[]
        MBeanServerProxy proxy = compressed.getCacheService().getCluster()
                .getManagement().getMBeanServerProxy();
        String compressedName = storageName(proxy, "compressed");
        String rawName = storageName(proxy, "raw");
        Map<String, Object> compressedMetrics = metrics(proxy, compressedName);
        Map<String, Object> rawMetrics = metrics(proxy, rawName);

        // resetStatistics resets the other StorageManager statistics as well
        proxy.invoke(compressedName, "resetStatistics", new Object[0], new String[0]);
        Map<String, Object> afterReset = metrics(proxy, compressedName);
        // end::metrics[]
        verify(compressed, expected);
        verify(raw, expected);
        return new Result(expected.size(), compressedMetrics, rawMetrics, afterReset);
        }

    private static void verify(NamedCache<Integer, byte[]> cache, Map<Integer, byte[]> expected)
        {
        if (cache.size() != expected.size())
            {
            throw new IllegalStateException("Wrong entry count in " + cache.getCacheName());
            }
        expected.forEach((key, value) ->
            {
            if (!Arrays.equals(value, cache.get(key)))
                {
                throw new IllegalStateException("Wrong value for " + key + " in " + cache.getCacheName());
                }
            });
        }

    private static String storageName(MBeanServerProxy proxy, String cache) throws InterruptedException
        {
        String query = "Coherence:type=StorageManager,service=CompressionExample,cache=" + cache + ",*";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        do
            {
            var names = proxy.queryNames(query, null);
            if (names.size() == 1)
                {
                return names.iterator().next();
                }
            Thread.sleep(10);
            }
        while (System.nanoTime() < deadline);
        throw new IllegalStateException("Expected one local StorageManager MBean: " + query);
        }

    private static Map<String, Object> metrics(MBeanServerProxy proxy, String name)
        {
        Map<String, Object> result = new TreeMap<>(proxy.getAttributes(name, Filters.always()));
        result.keySet().removeIf(key -> !key.startsWith("Compression") && !key.startsWith("Decompression"));
        return Map.copyOf(result);
        }

    public record Result(int entries, Map<String, Object> compressed,
                         Map<String, Object> raw, Map<String, Object> afterReset) {}
    }
