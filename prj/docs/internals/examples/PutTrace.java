/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;

/**
 * Follow one partition from its first owner to a second owner and back.
 * Run in a fresh JVM with the default cache configuration.
 */
public class PutTrace
    {
    public static void main(String[] args) throws Exception
        {
        boolean storage = args.length != 0;
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.distributed.localstorage", Boolean.toString(storage));
        System.setProperty("coherence.distributed.partitions", "17");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.distributed.request.timeout", "60s");
        System.setProperty("coherence.log.level", "2");

        if (!storage)
            {
            System.setProperty("coherence.cluster", "put-trace-" + UUID.randomUUID());
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
                {
                System.setProperty("coherence.clusterport", Integer.toString(socket.getLocalPort()));
                }
            }

        try
            {
            NamedCache<SimplePartitionKey, String> cache = CacheFactory.getCache("put-trace");
            if (storage)
                {
                // the parent closes this pipe on exit
                System.in.read();
                }
            else
                {
                trace(cache);
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void trace(NamedCache<SimplePartitionKey, String> cache) throws Exception
        {
        var service = (PartitionedService) cache.getCacheService();
        int count   = service.getPartitionCount();
        try (var first = new StorageMember("first"))
            {
            // seed each partition so we can choose a key that actually moved
            awaitPartition(count, p -> owns(service.getPartitionOwner(p), "first"));
            for (int p = 0; p < count; p++)
                {
                expect(null, cache.put(SimplePartitionKey.getPartitionKey(p), "blue"));
                }

            try (var second = new StorageMember("second"))
                {
                // keep writing as ownership changes and check every old value
                int[] writes = new int[count];
                int partition = awaitPartition(count, p ->
                    {
                    int n = writes[p]++;
                    expect(n == 0 ? "blue" : "pass-" + n,
                            cache.put(SimplePartitionKey.getPartitionKey(p), "pass-" + (n + 1)));
                    return owns(service.getPartitionOwner(p), "second")
                            && owns(service.getBackupOwner(p, 1), "first");
                    });
                var key = SimplePartitionKey.getPartitionKey(partition);
                expect("pass-" + writes[partition], cache.put(key, "blue"));
                System.out.printf("Partition %d moved to second, backup on first%n", partition);

                var events = new LinkedBlockingQueue<String>();
                var listener = new SimpleMapListener<SimplePartitionKey, String>()
                        .addUpdateHandler(e -> events.add(e.getOldValue() + " -> " + e.getNewValue()));
                cache.addMapListener(listener, key, false);
                try
                    {
                    expect("blue", cache.put(key, "green"));
                    expect("blue -> green", events.poll(30, TimeUnit.SECONDS));
                    System.out.println("Put returned blue and the listener observed blue -> green");
                    }
                finally
                    {
                    cache.removeMapListener(listener, key);
                    }

                // fail only the primary JVM started by this example
                if (!owns(service.getPartitionOwner(partition), "second"))
                    {
                    throw new AssertionError("Primary changed before failure");
                    }
                second.process.destroyForcibly().waitFor();
                expect("green", cache.put(key, "gold"));
                awaitPartition(count, p -> p == partition && owns(service.getPartitionOwner(p), "first"));
                expect("gold", cache.get(key));
                System.out.println("First promoted, next put returned green and the cache contains gold");
                }
            }
        }

    private static boolean owns(Member member, String name)
        {
        return member != null && name.equals(member.getMemberName());
        }

    private static int awaitPartition(int count, IntPredicate ready) throws InterruptedException
        {
        long start = System.nanoTime();
        while (System.nanoTime() - start < Duration.ofMinutes(1).toNanos())
            {
            var match = IntStream.range(0, count).filter(ready).findFirst();
            if (match.isPresent())
                {
                return match.getAsInt();
                }
            Thread.sleep(100);
            }
        throw new AssertionError("Timed out waiting for partition ownership");
        }

    private static void expect(String expected, String actual)
        {
        if (!Objects.equals(expected, actual))
            {
            throw new AssertionError("Expected " + expected + ", got " + actual);
            }
        }

    private static class StorageMember implements AutoCloseable
        {
        StorageMember(String name) throws IOException
            {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"),
                    "-Dcoherence.cluster=" + System.getProperty("coherence.cluster"),
                    "-Dcoherence.clusterport=" + System.getProperty("coherence.clusterport"),
                    "-Dcoherence.member=" + name, PutTrace.class.getName(), name)
                    .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .start();
            }

        public void close() throws Exception
            {
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.SECONDS))
                {
                process.destroyForcibly().waitFor();
                }
            }

        final Process process;
        }
    }
