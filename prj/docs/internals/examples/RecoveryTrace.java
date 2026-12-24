/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.net.Coherence;
import com.tangosol.net.NamedMap;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Restart the only storage member and check ownership, data and a new write. */
public class RecoveryTrace
    {
    private static final int WITHHELD = 1;

    public static void main(String[] args) throws Exception
        {
        if (args.length != 0)
            {
            if (System.getProperty("test.sparse.active") == null)
                {
                throw new IllegalArgumentException("Run RecoveryTrace without arguments");
                }
            runMember(args[0]);
            return;
            }

        var cluster = "recovery-trace-" + UUID.randomUUID();
        int port;
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
            port = socket.getLocalPort();
            }

        var root = Files.createTempDirectory("recovery-trace-");
        try
            {
            launch(root, cluster, port, "seed");
            System.out.println("Writer exited. No cluster member is running.");

            // Only move a store we just created, while all members are down.
            // Leave partition 0 in place so recovery can read the last ownership.
            Path store;
            try (var paths = Files.walk(root.resolve("active")))
                {
                store = paths.filter(Files::isDirectory).filter(path ->
                    {
                    String id = path.getFileName().toString();
                    return GUIDHelper.validateGUID(id) && GUIDHelper.getPartition(id) == WITHHELD;
                    }).findFirst().orElseThrow();
                }

            var hidden = Files.move(store, root.resolve("withheld"));
            launch(root, cluster, port, "missing");
            Files.move(hidden, store);
            launch(root, cluster, port, "recover");
            }
        finally
            {
            FileHelper.deleteDir(root.toFile());
            }
        }

    private static void launch(Path root, String cluster, int port, String phase) throws Exception
        {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                "-Dcoherence.cluster=" + cluster, "-Dcoherence.clusterport=" + port,
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                "-Dcoherence.log=" + (phase.equals("missing") ? root.resolve("missing.log") : "stderr"),
                "-Dcoherence.log.level=2", "-Dcoherence.management=none",
                "-Dcoherence.override=journal-sparse-recovery-override.xml",
                "-Dcoherence.cacheconfig=journal-sparse-recovery-cache-config.xml",
                "-Dtest.sparse.active=" + root.resolve("active"),
                "-Dtest.sparse.backup=" + root.resolve("backup"),
                "-Dtest.sparse.snapshot=" + root.resolve("snapshot"),
                "-Dtest.sparse.trash=" + root.resolve("trash"),
                "-Dtrace.suid=" + root.resolve("suid"),
                RecoveryTrace.class.getName(), phase).inheritIO().start();
        try
            {
            if (!process.waitFor(90, TimeUnit.SECONDS) || process.exitValue() != 0)
                {
                throw new AssertionError("Member failed or timed out during " + phase);
                }
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly().waitFor();
                }
            }
        }

    private static void runMember(String phase) throws Exception
        {
        try (var member = Coherence.clusterMember())
            {
            member.startAndWait();
            var safe    = (SafeService) member.getCluster().getService("OrdersService");
            var service = (PartitionedCache) safe.getRunningService();
            var local   = member.getCluster().getLocalMember();
            int count   = service.getPartitionCount();

            if (phase.equals("missing"))
                {
                // Opening the map here can wait in BinaryMap.confirmCache.
                var log = Path.of(System.getProperty("coherence.log"));
                long start = System.nanoTime();
                while (!Files.exists(log) || !Files.readString(log).contains("Unreachable PartitionSet{" + WITHHELD + "}"))
                    {
                    if (System.nanoTime() - start > Duration.ofSeconds(30).toNanos())
                        {
                        throw new AssertionError("Expected recovery denial for partition " + WITHHELD + ". Log follows.\n"
                                + (Files.exists(log) ? Files.readString(log) : "No log created"));
                        }
                    Thread.sleep(100);
                    }
                if (!service.getOwnedPartitions(local).isEmpty() || service.isRecoveryInProgress())
                    {
                    throw new AssertionError("Expected recovery to wait for the missing store");
                    }
                System.out.printf("Startup completed. Partition %d unreachable, no primaries assigned.%n", WITHHELD);
                return;
                }

            // In this one-member cluster the same member coordinates and performs recovery.
            long start = System.nanoTime();
            while (service.isRecoveryInProgress() || service.getOwnedPartitions(local).cardinality() != count)
                {
                if (System.nanoTime() - start > Duration.ofSeconds(45).toNanos())
                    {
                    throw new AssertionError("Ownership did not settle: " + service.getOwnedPartitions(local));
                    }
                Thread.sleep(50);
                }

            var saved = Path.of(System.getProperty("trace.suid"));
            if (phase.equals("recover"))
                {
                long suid = Long.parseLong(Files.readString(saved));
                var results = service.getPendingResultInfo(suid);
                synchronized (results)
                    {
                    if (results.get(suid) != null)
                        {
                        throw new AssertionError("Found a result for the pre-restart SUID");
                        }
                    }
                System.out.println("No saved result after restart for " + suid);
                }
            NamedMap<SimplePartitionKey, String> orders = member.getSession().getMap("orders");
            if (phase.equals("seed"))
                {
                for (int p = 0; p < count; p++)
                    {
                    orders.put(SimplePartitionKey.getPartitionKey(p), p == WITHHELD ? "before" : "order-" + p);
                    }
                String previous = orders.put(SimplePartitionKey.getPartitionKey(WITHHELD), "order-" + WITHHELD);
                if (!"before".equals(previous))
                    {
                    throw new AssertionError("Unexpected previous value " + previous);
                    }
                long suid = findResult(service, previous);
                Files.writeString(saved, Long.toString(suid));
                System.out.println("Saved result before shutdown for " + suid);
                System.out.printf("Wrote one entry in each of %d partitions%n", count);
                return;
                }

            var control = service.getPersistenceControl();
            System.out.printf("Owned %d, recovered %d from %s, failed %d%n", count,
                    control.getLastRecoveryRecoveredPartitions(), control.getLastRecoverySource(),
                    control.getLastRecoveryFailedPartitions());
            if (!"active".equals(control.getLastRecoverySource())
                    || control.getLastRecoveryRecoveredPartitions() != count
                    || control.getLastRecoveryFailedPartitions() != 0)
                {
                throw new AssertionError("Expected one complete active recovery");
                }

            for (int p = 0; p < count; p++)
                {
                if (!("order-" + p).equals(orders.get(SimplePartitionKey.getPartitionKey(p))))
                    {
                    throw new AssertionError("Missing or incorrect value in partition " + p);
                    }
                }
            if (!local.equals(service.getPartitionOwner(WITHHELD)))
                {
                throw new AssertionError("No local primary for restored partition " + WITHHELD);
                }
            var key = SimplePartitionKey.getPartitionKey(WITHHELD);
            if (!("order-" + WITHHELD).equals(orders.put(key, "updated")) || !"updated".equals(orders.get(key)))
                {
                throw new AssertionError("Could not update the recovered entry");
                }
            System.out.printf("Verified %d values and updated restored partition %d%n", count, WITHHELD);
            }
        }

    // only the final put returns a non-null value in this partition
    private static long findResult(PartitionedCache service, String previous)
        {
        for (var results : service.getPendingResultInfo())
            {
            synchronized (results)
                {
                for (var item : results)
                    {
                    var info = (PartitionedCache.ResultInfo) item;
                    var values = info.extractResults(WITHHELD);
                    if (values != null && values.size() == 1
                            && values.values().iterator().next() instanceof Binary result
                            && previous.equals(ExternalizableHelper.fromBinary(result, service.getSerializer())))
                        {
                        return info.getSUID();
                        }
                    }
                }
            }
        throw new AssertionError("Expected a saved result for the final put");
        }
    }
