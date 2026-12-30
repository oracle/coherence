/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.ReadBuffer;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.util.ExternalizableHelper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * A failed journal owner rejoins using its original directories, then all owners restart.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class JournalRejoinRecoveryTests
    {
    @Test(timeout = 240_000)
    public void shouldRecoverAfterFailedMemberRejoinsWithOldDirectories() throws Exception
        {
        exercise(false, false);
        }

    @Test(timeout = 240_000)
    public void shouldRecoverAfterRejoinWithJournalConfirmations() throws Exception
        {
        exercise(true, false);
        }

    @Test(timeout = 240_000)
    public void shouldRecoverCompressedValuesAfterOldDirectoryRejoin() throws Exception
        {
        exercise(false, true);
        }

    @Test(timeout = 240_000)
    public void shouldRecoverCompressedValuesAfterConfirmedRejoin() throws Exception
        {
        exercise(true, true);
        }

    private void exercise(boolean confirm, boolean compress) throws Exception
        {
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-rejoin"));
        Path root = Files.createTempDirectory(output, (compress ? "compressed-" : "raw-") + (confirm ? "confirmed-" : "ordinary-")).toAbsolutePath();
        String cluster = "JournalRejoin-" + UUID.randomUUID();
        List<Child> children = new ArrayList<>();
        try
            {
            int port = port();
            Child first = start(children, root, cluster, port, "A", "seed", confirm, compress);
            first.expect("joined");
            Child second = start(children, root, cluster, port, "B", "seed", confirm, compress);
            second.expect("joined");
            Child failed = start(children, root, cluster, port, "C", "seed", confirm, compress);
            failed.expect("joined");
            ready(children, 3);
            first.command("seed");
            verify(children, 0);

            failed.halt();
            children.remove(failed);
            ready(children, 2);
            first.command("verify 0");

            // Deliberately reuse every directory, including the failed member's old backups.
            Child rejoined = start(children, root, cluster, port, "C", "rejoined", confirm, compress);
            rejoined.expect("joined");
            ready(children, 3);
            verify(children, 0);
            second.command("update");
            verify(children, 1);
            stop(children);

            // Start all owners before waiting for recovery so the complete inventory is available.
            port = port();
            for (String member : List.of("C", "B", "A"))
                start(children, root, cluster, port, member, "cold", confirm, compress);
            for (Child child : children)
                child.expect("joined");
            ready(children, 3);
            verify(children, 1);
            children.get(0).command("write-after-recovery");
            verify(children, 2);
            }
        finally
            {
            stop(children);
            System.out.println("Journal rejoin evidence: " + root);
            }
        }

    private static void ready(List<Child> children, int count) throws Exception
        {
        for (Child child : children)
            child.command("ready " + count);
        }

    private static void verify(List<Child> children, int phase) throws Exception
        {
        for (Child child : children)
            {
            child.command("verify " + phase);
            // With two backups, every member holds one durable copy of every partition.
            child.command("durable " + phase);
            }
        }

    private static Child start(List<Child> children, Path root, String cluster, int port,
                               String member, String phase, boolean confirm, boolean compress) throws Exception
        {
        Path memberRoot = root.resolve(member);
        Path log = root.resolve(phase + '-' + member + ".log");
        String cp = System.getProperty("java.class.path") + File.pathSeparator
                + System.getProperty("jdk.module.path", "");
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Xms64m", "-Xmx384m", "-XX:ActiveProcessorCount=2", "-Djava.net.preferIPv4Stack=true",
                "-cp", cp, "-Dcoherence.cluster=" + cluster, "-Dcoherence.machine=rejoin-" + member,
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.clusterport=" + port,
                "-Dcoherence.management=none", "-Dcoherence.log.level=7",
                "-Dcoherence.distributed.localstorage=true", "-Dcoherence.distributed.requireJournalBackup=" + confirm,
                "-Dtest.rejoin.compress=" + compress,
                "-Dtest.rejoin.recovery.quorum=" + (phase.equals("cold") ? 3 : 0),
                "-Dcoherence.override=journal-sparse-recovery-override.xml",
                "-Dcoherence.cacheconfig=journal-rejoin-cache-config.xml",
                "-Dtest.sparse.active=" + memberRoot.resolve("active"), "-Dtest.sparse.backup=" + memberRoot.resolve("backup"),
                "-Dtest.sparse.snapshot=" + memberRoot.resolve("snapshot"), "-Dtest.sparse.trash=" + memberRoot.resolve("trash"),
                MemberProcess.class.getName()).redirectErrorStream(true).start();
        Child child = new Child(process, log);
        children.add(child);
        return child;
        }

    private static void stop(List<Child> children) throws Exception
        {
        // A full cluster stop must not let graceful redistribution repair the test input.
        for (Child child : children)
            if (child.process.isAlive()) child.process.destroyForcibly();
        for (Child child : children)
            {
            assertTrue("member did not stop: " + child.log, child.process.waitFor(15, TimeUnit.SECONDS));
            }
        children.clear();
        }

    private static int port() throws Exception
        {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        for (int attempt = 0; attempt < 100; attempt++)
            {
            try (ServerSocket tcp = new ServerSocket(0, 1, loopback);
                 DatagramSocket udp = new DatagramSocket(tcp.getLocalPort(), loopback))
                {
                return tcp.getLocalPort();
                }
            catch (BindException ignored)
                {
                // A free TCP port may already be in use by UDP; select another pair.
                }
            }
        throw new IllegalStateException("no private TCP/UDP port available");
        }

    private static Map<Integer, String> expected(int phase)
        {
        Map<Integer, String> values = new HashMap<>();
        for (int key = 0; key < (phase == 0 ? 128 : 192); key++)
            if (phase == 0 || key >= 128 || key % 3 != 0)
                values.put(key, (phase == 0 ? "initial-" : "updated-") + key
                        + (Boolean.getBoolean("test.rejoin.compress") ? "-payload".repeat(512) : ""));
        if (phase == 2) values.put(1000, "after-recovery");
        return values;
        }

    private static void await(String description, BooleanSupplier condition) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean())
            {
            assertTrue(description, System.nanoTime() < deadline);
            Thread.sleep(25);
            }
        }

    private static class Child
        {
        Child(Process process, Path log)
            {
            this.process = process;
            this.log = log;
            input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));
            Thread reader = new Thread(() ->
                {
                try (var source = new BufferedReader(new InputStreamReader(process.getInputStream()));
                     var output = Files.newBufferedWriter(log))
                    {
                    String line;
                    while ((line = source.readLine()) != null)
                        {
                        output.write(line);
                        output.newLine();
                        output.flush();
                        if (line.startsWith("REJOIN ")) replies.add(line.substring(7));
                        if (line.contains("Journal recovery refused: conflicting")) replies.add(line);
                        }
                    }
                catch (Exception e)
                    {
                    replies.add("reader failed: " + e);
                    }
                finally
                    {
                    replies.add("exited");
                    }
                }, "journal-rejoin-log");
            reader.setDaemon(true);
            reader.start();
            }

        void send(String command) throws Exception
            {
            input.write(command);
            input.newLine();
            input.flush();
            }

        void command(String command) throws Exception
            {
            send(command);
            expect(command);
            }

        void expect(String message) throws Exception
            {
            assertEquals("member response; see " + log, message, replies.poll(70, TimeUnit.SECONDS));
            }

        void halt() throws Exception
            {
            send("halt");
            assertTrue("halt failed: " + log, process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            }

        final Process process;
        final Path log;
        final BufferedWriter input;
        final LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
        }

    public static class MemberProcess
        {
        public static void main(String[] args) throws Exception
            {
            NamedCache<Integer, String> cache = CacheFactory.getCache("data");
            PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
            System.out.println("REJOIN joined");
            try (var input = new BufferedReader(new InputStreamReader(System.in)))
                {
                String line;
                while ((line = input.readLine()) != null)
                    {
                    String[] command = line.split(" ");
                    switch (command[0])
                        {
                        case "ready":
                            int members = Integer.parseInt(command[1]);
                            await("ownership did not stabilize", () -> ready(service, members));
                            break;
                        case "seed":
                            cache.putAll(expected(0));
                            break;
                        case "update":
                            cache.putAll(expected(1));
                            for (int key = 0; key < 128; key += 3) cache.remove(key);
                            break;
                        case "verify":
                            Map<Integer, String> values = expected(Integer.parseInt(command[1]));
                            assertEquals(values.size(), cache.size());
                            assertEquals(values, cache.getAll(values.keySet()));
                            break;
                        case "durable":
                            Map<Integer, String> durable = expected(Integer.parseInt(command[1]));
                            await("current persistent copies differ", () -> durable.equals(durable(service)));
                            break;
                        case "write-after-recovery":
                            cache.put(1000, "after-recovery");
                            break;
                        case "halt":
                            Runtime.getRuntime().halt(0);
                            return;
                        default:
                            throw new IllegalArgumentException(line);
                        }
                    System.out.println("REJOIN " + line);
                    }
                }
            finally
                {
                CacheFactory.shutdown();
                }
            }

        private static boolean ready(PartitionedCache service, int members)
            {
            if (service.getOwnershipEnabledMembers().size() != members || service.isDistributionInProgress()
                    || service.getOwnershipInProgress() != 0) return false;
            for (int partition = 0; partition < service.getPartitionCount(); partition++)
                {
                if (service.getPartitionOwner(partition) == null) return false;
                for (int backup = 1; backup < members; backup++)
                    if (service.getBackupOwner(partition, backup) == null) return false;
                }
            return !Boolean.getBoolean("test.rejoin.compress")
                    || service.getJournalActivation().canWrite(service.getStorage("data").getCacheId());
            }

        private static Map<Integer, String> durable(PartitionedCache service)
            {
            Map<Integer, String> result = new HashMap<>();
            long cacheId = service.getStorage("data").getCacheId();
            for (int partition = 0; partition < service.getPartitionCount(); partition++)
                {
                PersistentStore<ReadBuffer> store = service.isPrimaryOwner(partition)
                        ? service.getPersistentStore(partition) : service.getBackupPersistentStore(partition);
                if (store == null || !store.isOpen()) return Map.of();
                store.iterate(new PersistentStore.Visitor<>()
                    {
                    public boolean visitExtent(long extent) {return extent == cacheId;}
                    public boolean visit(long extent, ReadBuffer key, ReadBuffer value)
                        {
                        Integer logicalKey = ExternalizableHelper.fromBinary(key.toBinary());
                        String logicalValue = ExternalizableHelper.fromBinary(value.toBinary());
                        assertNull("duplicate durable key " + logicalKey, result.put(logicalKey, logicalValue));
                        return true;
                        }
                    });
                }
            return result;
            }
        }
    }
