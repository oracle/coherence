/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package internals;

import com.tangosol.coherence.component.net.PacketBundle;
import com.tangosol.coherence.component.net.Poll;
import com.tangosol.coherence.component.net.message.RequestMessage;
import com.tangosol.coherence.component.net.packet.messagePacket.Directed;
import com.tangosol.coherence.component.net.packet.messagePacket.Sequel;
import com.tangosol.coherence.component.net.socket.udpSocket.UnicastUdpSocket;
import com.tangosol.coherence.component.util.SafeCluster;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Drop one outgoing TCMP sequel in a disposable two-member cluster. */
public class LiveMultipartTrace
    {
    public static void main(String[] args) throws Exception
        {
        boolean storage = args.length == 3 && args[0].equals("storage");
        if (args.length != 0 && !storage)
            {
            throw new IllegalArgumentException("Run LiveMultipartTrace without arguments");
            }
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.transport.reliable", "datagram");
        System.setProperty("coherence.distributed.transport.reliable", "datagram");
        System.setProperty("coherence.distributed.localstorage", Boolean.toString(storage));
        System.setProperty("coherence.distributed.partitions", "17");
        System.setProperty("coherence.distributed.request.timeout", "30s");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "2");
        String name = storage ? args[1] : "multipart-" + UUID.randomUUID();
        String port = storage ? args[2] : freePort();
        System.setProperty("coherence.cluster", name);
        System.setProperty("coherence.clusterport", port);
        Process child = null;
        try
            {
            if (!storage)
                {
                child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", System.getProperty("java.class.path"), LiveMultipartTrace.class.getName(), "storage", name, port)
                        .inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start();
                }
            NamedCache<String, byte[]> cache = CacheFactory.getCache("multipart");
            if (storage)
                {
                System.in.read();
                }
            else
                {
                var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (((PartitionedService) cache.getCacheService()).getOwnershipEnabledMembers().isEmpty())
                    {
                    if (!child.isAlive() || System.nanoTime() >= end)
                        {
                        throw new IllegalStateException("Storage did not start");
                        }
                    Thread.sleep(50);
                    }
                trace(cache);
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

    private static String freePort() throws Exception
        {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
            return Integer.toString(socket.getLocalPort());
            }
        }

    private static void trace(NamedCache<String, byte[]> cache) throws InterruptedException
        {
        cache.put("key", new byte[0]);
        var publisher = ((SafeCluster) CacheFactory.getCluster()).getCluster().getPublisher();
        var original = publisher.getUdpSocketUnicast();
        var trace = new UnicastUdpSocket()
            {
            volatile long message = -1;
            volatile int attempts;
            volatile Sequel dropped;
            volatile Poll poll;
            volatile boolean openOnDrop;

            @Override
            public synchronized void send(PacketBundle bundle)
                {
                // never discard another packet that happens to share the datagram
                if (bundle.getPacketCount() == 1)
                    {
                    var packet = bundle.getPacket(0);
                    // match PartitionedCache.PutRequest by type 72 on this branch
                    if (packet instanceof Directed head && head.getMessageType() == 72
                            && head.getMessagePartCount() >= 3 && message == -1)
                        {
                        message = head.getFromMessageId();
                        System.out.printf("Directed message=%d parts=%d%n", message, head.getMessagePartCount());
                        }
                    if (message != -1 && packet instanceof Sequel part && part.getFromMessageId() == message
                            && part.getMessagePartIndex() == 1)
                        {
                        System.out.printf("Sequel message=%d index=1 attempt=%d%n", message, ++attempts);
                        if (attempts == 1)
                            {
                            dropped = part;
                            if (publisher.getMessageOutgoing().get(message) instanceof RequestMessage request)
                                {
                                poll = request.getRequestPoll();
                                openOnDrop = poll != null && !poll.isClosed();
                                }
                            return;
                            }
                        }
                    }
                original.send(bundle);
                }
            };
        var data = new byte[256 * 1024];
        new Random(1).nextBytes(data);
        publisher.setUdpSocketUnicast(trace);
        try
            {
            byte[] old = cache.put("key", data);
            if (trace.attempts < 2 || old == null || old.length != 0 || !Arrays.equals(cache.get("key"), data))
                {
                throw new AssertionError("Missing resend or incorrect data, attempts=" + trace.attempts);
                }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (trace.dropped.isResendNecessary() && System.nanoTime() < end)
                {
                Thread.sleep(10);
                }
            if (trace.dropped.isResendNecessary() || !trace.openOnDrop || !trace.poll.isClosed())
                {
                throw new AssertionError("Expected the part to clear and the open put poll to close");
                }
            System.out.printf("Poll %d open at drop, now closed. Part cleared. Read-back matched.%n",
                    trace.poll.getPollId());
            }
        finally
            {
            publisher.setUdpSocketUnicast(original);
            }
        }
    }
