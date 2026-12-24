/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package internals;

import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus;
import com.oracle.coherence.common.internal.net.socketbus.BufferedSocketBus;

import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.MessagePublisher;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.util.InvocableMap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Compare a bus receipt with a Grid reply while a storage worker is paused. */
public class BusWriteTrace
    {
    private static final CountDownLatch release = new CountDownLatch(1);

    public static class Pause implements InvocableMap.EntryProcessor<String, String, String>
        {
        private final byte[] payload = new byte[256 * 1024];

        public String process(InvocableMap.Entry<String, String> entry)
            {
            System.out.println("Paused " + Thread.currentThread().getName());
            try
                {
                if (!release.await(30, TimeUnit.SECONDS))
                    {
                    throw new IllegalStateException("No release from caller");
                    }
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
                }
            return entry.getValue() + "/" + payload.length;
            }
        }

    public static void main(String[] args) throws Exception
        {
        boolean storage = args.length == 3 && args[0].equals("storage");
        if (!storage && (args.length != 1 || !Set.of("normal", "partial").contains(args[0])))
            {
            throw new IllegalArgumentException("Use normal or partial in a fresh JVM");
            }
        var name = storage ? args[1] : "bus-write-" + UUID.randomUUID();
        String port;
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
            port = storage ? args[2] : String.valueOf(socket.getLocalPort());
            }
        System.setProperty("coherence.cluster", name);
        System.setProperty("coherence.clusterport", port);
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "2");
        System.setProperty("coherence.distributed.localstorage", String.valueOf(storage));
        System.setProperty("coherence.distributed.transport.reliable", "tmb");
        System.setProperty("coherence.distributed.partitions", "17");
        System.setProperty("coherence.distributed.request.timeout", "40s");
        System.setProperty("coherence.serialization.allowed", Pause.class.getName());
        boolean partial = args[0].equals("partial");
        System.setProperty(AbstractSocketBus.class.getName() + ".trackReconnectAttempts", "true");
        if (partial)
            {
            System.setProperty(AbstractSocketBus.class.getName() + ".partialWriteLimitBytes", "98304");
            System.setProperty(AbstractSocketBus.class.getName() + ".partialWrites", "1");
            System.setProperty(AbstractSocketBus.class.getName() + ".zeroWritesAfterPartial", "1");
            System.setProperty(BufferedSocketBus.class.getName() + ".dropWriteWakeupsAfterPartial", "1");
            }

        Process child = null;
        try
            {
            if (!storage)
                {
                child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", System.getProperty("java.class.path"), BusWriteTrace.class.getName(),
                        "storage", name, port).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                }
            NamedCache<String, String> cache = CacheFactory.getCache("bus-write");
            if (storage)
                {
                System.in.read();
                release.countDown();
                System.in.read();
                }
            else
                {
                trace(cache, child, partial);
                }
            }
        finally
            {
            if (child != null)
                {
                child.getOutputStream().close();
                if (!child.waitFor(10, TimeUnit.SECONDS))
                    {
                    child.destroyForcibly().waitFor();
                    }
                }
            CacheFactory.shutdown();
            }
        }

    @SuppressWarnings("unchecked")
    private static void trace(NamedCache<String, String> cache, Process child, boolean partial) throws Exception
        {
        var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (service.getOwnershipEnabledMembers().isEmpty())
            {
            if (!child.isAlive() || System.nanoTime() >= until)
                {
                throw new IllegalStateException("Storage did not start");
                }
            Thread.sleep(20);
            }
        cache.put("sky", "blue");
        var sent = new CompletableFuture<PartitionedCache.InvokeRequest>();
        MessagePublisher<Message, Member> original = service.getMessagePublisher();
        service.setMessagePublisher(new MessagePublisher<Message, Member>()
            {
            public boolean post(Message message)
                {
                if (message instanceof PartitionedCache.InvokeRequest request)
                    {
                    sent.complete(request);
                    }
                return original.post(message);
                }

            public void flush()
                {
                original.flush();
                }

            public long drainOverflow(Set<Member> members, long millis) throws InterruptedException
                {
                return original.drainOverflow(members, millis);
                }
            });
        try
            {
            var paused = CompletableFuture.supplyAsync(() ->
                {
                try
                    {
                    for (String line; (line = child.inputReader().readLine()) != null; )
                        {
                        if (line.startsWith("Paused "))
                            {
                            return line;
                            }
                        }
                    throw new IllegalStateException("Storage exited before processing");
                    }
                catch (IOException e)
                    {
                    throw new UncheckedIOException(e);
                    }
                });
            var answer = CompletableFuture.supplyAsync(() -> cache.invoke("sky", new Pause()));
            var request = sent.get(10, TimeUnit.SECONDS);
            var poll = request.getRequestPoll();
            System.out.println(paused.get(15, TimeUnit.SECONDS));
            until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!request.isDelivered() && !answer.isDone() && System.nanoTime() < until)
                {
                Thread.sleep(5);
                }
            long limited = AbstractSocketBus.getPartialWritesForTesting();
            long zero = AbstractSocketBus.getZeroWritesAfterPartialForTesting();
            long dropped = BufferedSocketBus.getDroppedWriteWakeupsForTesting();
            long queued = BufferedSocketBus.getQueuedBytesAtDroppedWriteWakeupForTesting();
            System.out.printf("partial=%d zero=%d dropped=%d queued=%d delivered=%s buffer=%s poll=%d closed=%s%n",
                    limited, zero, dropped, queued, request.isDelivered(), request.getBufferController() != null,
                    poll.getPollId(), poll.isClosed());
            int expected = partial ? 1 : 0;
            if (limited != expected || zero != expected || dropped != expected || (queued > 0) != partial
                    || (partial && AbstractSocketBus.getBytesWrittenAfterPartialForTesting() == 0)
                    || AbstractSocketBus.getReconnectAttemptCountForTesting() != 0
                    || !request.isDelivered() || request.getBufferController() != null || poll.isClosed() || answer.isDone())
                {
                throw new AssertionError("Expected a receipt with the request poll still open");
                }
            child.getOutputStream().write(1);
            child.getOutputStream().flush();
            if (!"blue/262144".equals(answer.get(15, TimeUnit.SECONDS)) || !poll.isClosed())
                {
                throw new AssertionError("Expected a reply to the original poll");
                }
            System.out.println("Reply received and poll closed");
            }
        finally
            {
            service.setMessagePublisher(original);
            }
        }
    }
