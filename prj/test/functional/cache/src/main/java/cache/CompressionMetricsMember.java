/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.coherence.component.util.safeService.SafeCacheService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.net.cache.CompressionStatistics;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.management.MBeanServerProxy;
import com.tangosol.util.processor.ExtractorProcessor;
import com.tangosol.util.extractor.IdentityExtractor;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/** Isolated storage member with management requests controlled over stdin. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressionMetricsMember
    {
    public static void main(String[] args) throws Exception {new CompressionMetricsMember().run();}

    private void run() throws Exception
        {
        try (Recording recording = new Recording())
            {
            recording.enable("coherence.CompressionMetricsPhase");
            recording.enable("jdk.DataLoss");
            recording.enable("jdk.MethodTrace").with("filter",
                    "com.tangosol.internal.net.cache.ValueCompression::encode;"
                    + "com.tangosol.internal.net.cache.ValueCompression::decode;"
                    + "com.tangosol.internal.net.cache.ValueCompression::decodeReadBlock;"
                    + "com.tangosol.internal.net.cache.ValueCompression$StoredValue::logical")
                    .with("threshold", "0 ms").withStackTrace();
            recording.setDestination(Path.of(System.getProperty("metrics.jfr"))); recording.start();
            prefix = System.getProperty("metrics.prefix");
            a = CacheFactory.getCache(prefix + "-a"); b = CacheFactory.getCache(prefix + "-b");
            raw = CacheFactory.getCache("raw-" + prefix);
            service = (PartitionedCache) ((SafeCacheService) a.getCacheService()).getService();
            proxy = CacheFactory.getCluster().getManagement().getMBeanServerProxy();
            reply("ready");
            try (var input = new BufferedReader(new InputStreamReader(System.in)))
                {
                for (String line; (line = input.readLine()) != null; )
                    {
                    String[] words = line.split(" ");
                    switch (words[0])
                        {
                        case "phase" -> {Phase phase = new Phase(); phase.label = words[1]; phase.commit(); reply("ok");}
                        case "state" -> reply(service.getOwnershipEnabledMembers().size() + " " + service.calculateUnbalanced());
                        case "active" -> reply(Boolean.toString(
                                service.getStorage(a.getCacheName()).getCompressionState().equals("Active")
                                && service.getStorage(b.getCacheName()).getCompressionState().equals("Active")));
                        case "seed" -> {seed(a, 60); seed(b, 30); seed(raw, 9); reply("ok");}
                        case "settled" -> reply(Boolean.toString(settled()));
                        case "collect" -> {collect(Integer.parseInt(words[1]), Integer.parseInt(words[2]), Integer.parseInt(words[3])); reply("ok");}
                        case "reset" -> {for (String name : names()) proxy.invoke(name, "resetStatistics", new Object[0], new String[0]); reply("ok");}
                        case "read" -> {read(a, 60); read(b, 30); read(raw, 9); reply("ok");}
                        case "project" -> {project(a, 60); project(b, 30); project(raw, 9); reply("ok");}
                        case "quit" -> {reply("ok"); return;}
                        default -> throw new IllegalArgumentException(line);
                        }
                    }
                }
            finally
                {
                try
                    {
                    // metrics teardown must not initiate graceful partition transfers
                    CacheFactory.getCluster().stop();
                    }
                finally
                    {
                    try {CacheFactory.shutdown();}
                    finally {recording.stop();}
                    }
                }
            }
        }

    private void seed(NamedCache cache, int count)
        {
        Map<Integer, byte[]> values = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {byte[] bytes = new byte[8192]; Arrays.fill(bytes, (byte) i); values.put(i, bytes);}
        cache.putAll(values);
        }

    private void read(NamedCache cache, int count)
        {
        var keys = java.util.stream.IntStream.range(0, count).boxed().toList();
        Map<Integer, byte[]> result = cache.invokeAll(keys, new ExtractorProcessor(IdentityExtractor.INSTANCE));
        require(result.size() == count, "wrong entry count");
        result.forEach((key, bytes) ->
            {
            require(bytes != null && bytes.length == 8192, "missing value " + key);
            for (byte value : bytes) require(value == key.byteValue(), "changed value " + key);
            });
        }

    private boolean settled() throws ReflectiveOperationException
        {
        // every backup must be present before checking that journal I/O has drained
        var context = service.getBackingMapManager().getContext();
        for (var cache : List.of(a, b, raw))
            {
            int count = cache == a ? 60 : cache == b ? 30 : 9;
            var backup = service.getStorage(cache.getCacheName()).getBackupMap();
            for (int key = 0; key < count; key++)
                {
                var binary = (com.tangosol.util.Binary) context.getKeyToInternalConverter().convert(key);
                if (!service.isPrimaryOwner(service.getKeyPartition(binary)) && !backup.containsKey(binary)) return false;
                }
            }
        var field = com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.class
                .getDeclaredField("m_mapPendingBackup");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(service)).isEmpty();
        }

    private void project(NamedCache cache, int count)
        {
        var context = service.getBackingMapManager().getContext();
        var map = service.getStorage(cache.getCacheName()).getBackingInternalCache();
        for (int key = 0; key < count; key++)
            {
            var binaryKey = (com.tangosol.util.Binary) context.getKeyToInternalConverter().convert(key);
            if (!service.isPrimaryOwner(service.getKeyPartition(binaryKey))) continue;
            var binary = (com.tangosol.util.Binary) map.get(binaryKey);
            byte[] bytes = (byte[]) context.getValueFromInternalConverter().convert(binary);
            require(bytes.length == 8192, "wrong projected length");
            for (byte value : bytes) require(value == (byte) key, "wrong projected value");
            }
        }

    private List<String> names()
        {
        return proxy.queryNames("Coherence:type=StorageManager,service=CompressionMetrics,*", null).stream().sorted().toList();
        }

    private Map<String, Map<String, Object>> snapshot()
        {
        Map<String, Map<String, Object>> result = new TreeMap<>();
        for (String name : names())
            {
            Map<String, Object> attributes = new TreeMap<>(proxy.getAttributes(name, com.tangosol.util.filter.AlwaysFilter.INSTANCE));
            attributes.keySet().removeIf(key -> !key.startsWith("Compression") && !key.startsWith("Decompression"));
            result.put(name, attributes);
            }
        return result;
        }

    private void collect(int compressions, int reads, int blocks) throws Exception
        {
        await(() -> names().size() == 9, "management registration");
        await(() -> sums(snapshot(), prefix + "-a", "CompressionCount") == compressions * 60L
                && sums(snapshot(), prefix + "-b", "CompressionCount") == compressions * 30L
                && sums(snapshot(), prefix + "-a", "DecompressionCount") == reads * 60L
                && sums(snapshot(), prefix + "-b", "DecompressionCount") == reads * 30L
                && sums(snapshot(), prefix + "-a", "DecompressionBlockCount") == blocks * 60L
                && sums(snapshot(), prefix + "-b", "DecompressionBlockCount") == blocks * 30L, "management refresh");
        Map<String, Map<String, Object>> baseline = snapshot();
        require(baseline.size() == 9, "missing storage managers");
        for (var entry : baseline.entrySet())
            {
            String name = entry.getKey(); var attributes = entry.getValue();
            require(attributes.size() == CompressionStatistics.Counter.values().length + 2, "missing attributes " + attributes);
            String cache = new javax.management.ObjectName(name).getKeyProperty("cache");
            if (cache.equals("raw-" + prefix))
                {
                require(List.of("NotConfigured", "Disabled").contains(attributes.get("CompressionState")), "raw state " + attributes);
                require(((Number) attributes.get("CompressionCount")).longValue() == 0, "raw codec work");
                }
            else
                {
                require(attributes.get("CompressionState").equals("Active"), "inactive " + attributes);
                if (compressions > 0) require(((Number) attributes.get("CompressionInputBytes")).longValue() > 0, "no primary work " + name);
                require(((Number) attributes.get("CompressionAcceptedCount")).longValue()
                        == ((Number) attributes.get("CompressionCount")).longValue(), "unexpected decision");

                }
            }
        for (int i = 0; i < 12; i++)
            {
            Thread.sleep(25);
            require(baseline.equals(snapshot()), "collection changed metrics");
            }
        // the two mappings share a scheme, but must never share counters
        require(service.getStorage(a.getCacheName()).getCompressionStatistics()
                != service.getStorage(b.getCacheName()).getCompressionStatistics(), "shared cache counters");
        System.out.println("METRICS_SNAPSHOT " + baseline);
        }

    private long sums(Map<String, Map<String, Object>> values, String cache, String attribute)
        {
        return values.entrySet().stream().filter(e -> e.getKey().contains("cache=" + cache + ","))
                .mapToLong(e -> ((Number) e.getValue().get(attribute)).longValue()).sum();
        }

    private void await(BooleanSupplier condition, String label) throws Exception
        {
        long end = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        do {if (condition.getAsBoolean()) return; Thread.sleep(100);} while (System.nanoTime() < end);
        throw new AssertionError(label + " " + snapshot());
        }
    private static void require(boolean value, String message) {if (!value) throw new AssertionError(message);}
    private static void reply(String value) {System.out.println("METRICS " + value); System.out.flush();}

    @Name("coherence.CompressionMetricsPhase") public static class Phase extends Event {public String label;}
    private NamedCache a, b, raw;
    private PartitionedCache service;
    private MBeanServerProxy proxy;
    private String prefix;
    }
