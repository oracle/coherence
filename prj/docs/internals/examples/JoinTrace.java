/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.net.Cluster;
import com.tangosol.net.Coherence;
import com.tangosol.net.ServiceInfo;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Observe a normal join and the departure of the first member on loopback. */
public class JoinTrace
    {
    public static void main(String[] args) throws Exception
        {
        boolean first = args.length == 0;
        System.setProperty("coherence.profile", "thin");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.member", first ? "first" : "second");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.proxy.enabled", "false");
        System.setProperty("coherence.topic.enabled", "false");
        System.setProperty("coherence.log.level", "2");
        System.setProperty("coherence.distributed.partitions", "17");
        System.setProperty("coherence.distributed.localstorage", "true");

        if (first)
            {
            System.setProperty("coherence.cluster", "join-trace-" + UUID.randomUUID());
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
                {
                System.setProperty("coherence.clusterport", Integer.toString(socket.getLocalPort()));
                }
            }

        Process child = null;
        try
            {
            try (var member = Coherence.clusterMember())
                {
                member.startAndWait();
                var cluster = member.getCluster();
                var map     = member.getSession().<String, String>getMap("join-trace");
                var service = map.getService().getInfo();
                if (first)
                    {
                    await(cluster, service, 1, "first");
                    child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-cp", System.getProperty("java.class.path"),
                            "-Dcoherence.cluster=" + System.getProperty("coherence.cluster"),
                            "-Dcoherence.clusterport=" + System.getProperty("coherence.clusterport"),
                            JoinTrace.class.getName(), "second").inheritIO().start();
                    await(cluster, service, 2, "first");
                    // wait for the second member to confirm its own view before leaving
                    long start = System.nanoTime();
                    while (!"ready".equals(map.get("second")))
                        {
                        if (!child.isAlive() || System.nanoTime() - start > TIMEOUT)
                            {
                            throw new AssertionError("Second member did not confirm admission");
                            }
                        Thread.sleep(100);
                        }
                    }
                else
                    {
                    await(cluster, service, 2, "first");
                    map.put("second", "ready");
                    await(cluster, service, 1, "second");
                    }
                }
            Coherence.closeAll();
            if (first && (!child.waitFor(90, TimeUnit.SECONDS) || child.exitValue() != 0))
                {
                throw new AssertionError("Survivor did not finish successfully");
                }
            }
        finally
            {
            if (child != null && child.isAlive())
                {
                child.destroyForcibly().waitFor();
                }
            }
        }

    private static void await(Cluster cluster, ServiceInfo service, int count, String senior)
            throws InterruptedException
        {
        long start = System.nanoTime();
        do
            {
            var oldest = cluster.getOldestMember();
            var leader = service.getOldestMember();
            if (cluster.getMemberSet().size() == count && service.getServiceMembers().size() == count
                    && oldest != null && leader != null && senior.equals(oldest.getMemberName())
                    && senior.equals(leader.getMemberName()))
                {
                System.out.printf("%s sees %d in cluster and %s, senior of both is %s%n",
                        cluster.getLocalMember().getMemberName(), count, service.getServiceName(), senior);
                return;
                }
            Thread.sleep(100);
            }
        while (System.nanoTime() - start < TIMEOUT);
        throw new AssertionError("Expected " + count + " members with senior " + senior
                + ", got cluster " + cluster.getMemberSet() + " and service " + service.getServiceMembers());
        }

    private static final long TIMEOUT = Duration.ofMinutes(1).toNanos();
    }
