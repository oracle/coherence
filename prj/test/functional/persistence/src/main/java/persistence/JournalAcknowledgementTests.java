/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.persistence.AbstractPersistenceManager;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;
import com.tangosol.persistence.journal.JournalPersistenceManager;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Crash after client acknowledgement, without waiting for a checkpoint or backup.
 * Also crash after ownership force but before recovery completion.
 *
 * @author Aleksandar Seovic 2026.12.30
 * @since 27.01
 */
public class JournalAcknowledgementTests
    {
    @Test
    public void shouldRecoverWithBackupFirst() throws Exception
        {
        restart(true);
        }

    @Test
    public void shouldRecoverWithPrimaryFirst() throws Exception
        {
        restart(false);
        }

    @Test
    public void shouldRecoverDensePartitionsWithPrimaryFirst() throws Exception
        {
        scenario("dense-primary");
        }

    @Test
    public void shouldRecoverDensePartitionsWithBackupFirst() throws Exception
        {
        scenario("dense-backup");
        }

    @Test
    public void shouldRecoverAfterForceBeforeCompletionWithPrimaryFirst() throws Exception
        {
        scenario("crash-primary");
        }

    @Test
    public void shouldRecoverAfterForceBeforeCompletionWithBackupFirst() throws Exception
        {
        scenario("crash-backup");
        }

    @Test
    public void shouldAllowSynchronousWritesWithoutAnAvailableBackup() throws Exception
        {
        scenario("single");
        }

    @Test
    public void shouldWaitForBackupSync() throws Exception
        {
        scenario("gate");
        }

    private void restart(boolean backupFirst) throws Exception
        {
        scenario(backupFirst ? "backup" : "primary");
        }

    private void scenario(String order) throws Exception
        {
        Path root = Files.createTempDirectory(Path.of(System.getProperty("test.ack.output", "target")), "journal-ack-");
        String cluster = "journal-ack-" + UUID.randomUUID();
        try
            {
            generation(root, cluster, order, 1);
            if (!order.equals("gate") && !order.equals("single"))
                {
                generation(root, cluster, order, 2);
                generation(root, cluster, order, 3);
                }
            }
        catch (Throwable t)
            {
            try (var files = Files.list(root))
                {
                for (Path file : files.filter(p -> p.toString().endsWith(".log")).toList())
                    {
                    System.err.println(file);
                    System.err.println(Files.readString(file));
                    }
                }
            catch (Throwable diagnostics)
                {
                t.addSuppressed(diagnostics);
                }
            throw t;
            }
        finally
            {
            System.out.println("Journal acknowledgement evidence " + root);
            }
        }

    private void generation(Path root, String cluster, String order, int generation) throws Exception
        {
        if (order.startsWith("crash-") && generation == 2)
            {
            Files.createFile(root.resolve("recovery-force.arm"));
            }
        Process client = start(root, cluster, port(), "client", order, generation);
        try
            {
            assertTrue("client did not exit", client.waitFor(105, TimeUnit.SECONDS));
            if (order.startsWith("crash-") && generation == 2)
                {
                assertNotEquals("forced recovery crash did not stop the client", 0, client.exitValue());
                assertTrue("crash must be after force and before completion", Files.exists(root.resolve("recovery-force.crashed")));
                }
            else
                {
                assertEquals("client failed in generation " + generation, 0, client.exitValue());
                }
            }
        finally
            {
            if (client.isAlive())
                {
                client.descendants().forEach(ProcessHandle::destroyForcibly);
                client.destroyForcibly().waitFor(20, TimeUnit.SECONDS);
                }
            }
        }

    private static int port() throws IOException
        {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        for (int i = 0; i < 100; i++)
            {
            int port = ThreadLocalRandom.current().nextInt(10000, 30000);
            try (ServerSocket tcp = new ServerSocket(port, 1, loopback);
                 DatagramSocket udp = new DatagramSocket(port, loopback))
                {
                return port;
                }
            catch (BindException busy) {}
            }
        throw new IOException("No free TCP and UDP port");
        }

    private static Process start(Path root, String cluster, int port, String name, String order, int generation)
            throws IOException
        {
        String cp = System.getProperty("java.class.path") + File.pathSeparator + System.getProperty("jdk.module.path", "");
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-XX:ActiveProcessorCount=2", "-Djava.net.preferIPv4Stack=true", "-cp", cp,
                "-Dcoherence.override=journal-ack-override.xml", "-Dcoherence.cacheconfig=journal-ack-cache-config.xml",
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.ttl=0",
                "-Dcoherence.cluster=" + cluster, "-Dcoherence.clusterport=" + port, "-Dcoherence.member=" + name,
                "-Dcoherence.management=none", "-Dcoherence.log.level=4",
                "-Dcoherence.distributed.localstorage=" + !name.equals("client"),
                "-Dtest.ack.root=" + root, "-Dtest.ack.active=" + root.resolve(name + "/active"),
                "-Dtest.ack.backup=" + root.resolve(name + "/backup"),
                "-Dtest.ack.snapshot=" + root.resolve(name + "/snapshot"),
                "-Dtest.ack.trash=" + root.resolve(name + "/trash"),
                JournalAcknowledgementTests.class.getName(), name, order, String.valueOf(generation))
                .redirectErrorStream(true).redirectOutput(root.resolve(name + generation + ".log").toFile()).start();
        }

    public static void main(String[] args) throws Exception
        {
        NamedCache<String, String> cache = CacheFactory.getCache("writes");
        if (!args[0].equals("client"))
            {
            System.in.read();
            CacheFactory.shutdown();
            return;
            }
        Path root = Path.of(System.getProperty("test.ack.root"));
        int generation = Integer.parseInt(args[2]);
        String cluster = System.getProperty("coherence.cluster");
        int port = Integer.getInteger("coherence.clusterport");
        String first = generation == 1 ? "A" : Files.readString(root.resolve("first"));
        List<Process> members = new ArrayList<>();
        Throwable failure = null;
        try
            {
            members.add(start(root, cluster, port, first, args[1], generation));
            PartitionedService service = (PartitionedService) cache.getCacheService();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (service.getOwnershipEnabledMembers().isEmpty())
                {
                check(members, deadline);
                }
            if (generation > 1)
                {
                // give the first member an opportunity to attempt recovery alone
                Thread.sleep(2000);
                }
            boolean single = args[1].equals("single");
            if (!single)
                {
                members.add(start(root, cluster, port, first.equals("A") ? "B" : "A", args[1], generation));
                }
            while (service.getOwnershipEnabledMembers().size() != (single ? 1 : 2)
                    || !assignedPartitions(service, !single))
                {
                check(members, deadline);
                }
            String primary = service.getKeyOwner("one").getMemberName();
            String backup = primary.equals("A") ? "B" : "A";
            Files.writeString(root.resolve("first"), args[1].endsWith("backup") ? backup : primary);
            System.out.println("generation=" + generation + " first=" + first + " primary=" + primary);
            assertEquals(generation == 1 ? null : "value-" +
                    (args[1].startsWith("crash-") ? 1 : generation - 1), cache.get("one"));
            boolean dense = args[1].startsWith("dense-");
            NamedCache<Object, String> allPartitions = (NamedCache) cache;
            if (dense && generation > 1)
                {
                for (int part = 0; part < service.getPartitionCount(); part++)
                    {
                    assertEquals("acknowledged partition " + part, "dense-" + (generation - 1),
                            allPartitions.get(com.tangosol.net.partition.SimplePartitionKey.getPartitionKey(part)));
                    }
                }
            if (args[1].equals("gate"))
                {
                assertSync(root, cache, false);
                assertSync(root, cache, true);
                }
            else if (generation == 1)
                {
                cache.put("one", "value-1");
                assertEquals("value-1", cache.get("one"));
                }
            else if (generation == 2)
                {
                cache.putAll(Map.of("one", "value-2", "two", "other"));
                }
            else if (!args[1].startsWith("crash-"))
                {
                assertEquals("other", cache.get("two"));
                }
            if (dense && generation < 3)
                {
                Map<Object, String> writes = new java.util.HashMap<>();
                for (int part = 0; part < service.getPartitionCount(); part++)
                    {
                    writes.put(com.tangosol.net.partition.SimplePartitionKey.getPartitionKey(part), "dense-" + generation);
                    }
                allPartitions.putAll(writes);
                }
            }
        catch (Throwable t)
            {
            failure = t;
            throw t;
            }
        finally
            {
            try
                {
                members.forEach(Process::destroyForcibly);
                for (Process member : members)
                    {
                    assertTrue("storage member did not exit", member.waitFor(20, TimeUnit.SECONDS));
                    }
                CacheFactory.shutdown();
                }
            catch (Throwable cleanup)
                {
                if (failure == null)
                    {
                    throw cleanup;
                    }
                failure.addSuppressed(cleanup);
                }
            }
        }

    private static boolean assignedPartitions(PartitionedService service, boolean requireBackup)
        {
        for (int part = 0; part < service.getPartitionCount(); part++)
            {
            var primary = service.getPartitionOwner(part);
            var backup  = service.getBackupOwner(part, 1);
            if (primary == null || requireBackup && (backup == null || primary.equals(backup)))
                {
                return false;
                }
            }
        return true;
        }

    private static void check(List<Process> members, long deadline) throws InterruptedException
        {
        assertTrue("storage member exited", members.stream().allMatch(Process::isAlive));
        assertTrue("partitions did not recover", System.nanoTime() < deadline);
        Thread.sleep(20);
        }

    private static void assertSync(Path root, NamedCache<String, String> cache, boolean bulk) throws Exception
        {
        String id = bulk ? "bulk" : "single";
        Files.writeString(root.resolve("arm"), id);
        var result = CompletableFuture.runAsync(() ->
            {
            if (bulk)
                {
                cache.putAll(Map.of("one", id, "two", id));
                }
            else
                {
                cache.put("one", id);
                }
            });
        try
            {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!Files.exists(root.resolve(id + ".entered")))
                {
                assertTrue("backup did not reach sync", System.nanoTime() < deadline);
                Thread.sleep(20);
                }
            assertThrows("acknowledged before backup sync", TimeoutException.class,
                    () -> result.get(1, TimeUnit.SECONDS));
            }
        finally
            {
            Files.createFile(root.resolve(id + ".release"));
            }
        result.get(20, TimeUnit.SECONDS);
        assertTrue("backup sync must finish before acknowledgement", Files.exists(root.resolve(id + ".synced")));
        }

    public static class Environment extends JournalPersistenceEnvironment
        {
        public Environment(File active, File backup, File snapshots, File trash) throws IOException
            {
            super(active, backup, null, snapshots, trash);
            setJournalConfig(new PartitionJournalConfig().setWriteSynchronous(true).validate());
            }

        @Override
        protected AbstractPersistenceManager openActiveInternal()
            {
            try
                {
                return new JournalPersistenceManager(getPersistenceActiveDirectory(), getPersistenceTrashDirectory(), null)
                    {
                    @Override
                    public void sync(com.oracle.coherence.persistence.PersistentStore<com.tangosol.io.ReadBuffer> store)
                        {
                        super.sync(store);
                        Path root = Path.of(System.getProperty("test.ack.root"));
                        Path arm = root.resolve("recovery-force.arm");
                        if (store.getId().startsWith("0-") && Files.exists(arm)
                                && StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                                        frame.getMethodName().equals("forceRecoveryStore"))))
                            {
                            try
                                {
                                Files.move(arm, root.resolve("recovery-force.crashed"));
                                }
                            catch (java.nio.file.NoSuchFileException alreadyClaimed)
                                {
                                return;
                                }
                            catch (IOException e)
                                {
                                throw new UncheckedIOException(e);
                                }
                            Runtime.getRuntime().halt(37);
                            }
                        }
                    }.setJournalConfig(new PartitionJournalConfig().setWriteSynchronous(true).validate());
                }
            catch (IOException e)
                {
                throw new UncheckedIOException(e);
                }
            }

        @Override
        protected AbstractPersistenceManager openBackupInternal()
            {
            try
                {
                return new JournalPersistenceManager(getPersistenceBackupDirectory(), getPersistenceTrashDirectory(), null)
                    {
                    @Override
                    protected void syncJournal(PartitionJournal journal) throws IOException
                        {
                        Path root = Path.of(System.getProperty("test.ack.root"));
                        Path arm = root.resolve("arm");
                        if (Long.parseLong(journal.getDirectory().getName()) <= 0 || !Files.isRegularFile(arm))
                            {
                            super.syncJournal(journal);
                            return;
                            }
                        Path claimed = root.resolve("claim-" + UUID.randomUUID());
                        try
                            {
                            Files.move(arm, claimed);
                            }
                        catch (java.nio.file.NoSuchFileException alreadyHeld)
                            {
                            super.syncJournal(journal);
                            return;
                            }
                        String id = Files.readString(claimed);
                        Files.createFile(root.resolve(id + ".entered"));
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                        try
                            {
                            while (!Files.exists(root.resolve(id + ".release")))
                                {
                                if (System.nanoTime() >= deadline)
                                    {
                                    throw new IOException("sync gate timed out");
                                    }
                                Thread.sleep(10);
                                }
                            }
                        catch (InterruptedException e)
                            {
                            Thread.currentThread().interrupt();
                            throw new IOException(e);
                            }
                        super.syncJournal(journal);
                        Files.createFile(root.resolve(id + ".synced"));
                        }
                    }.setJournalConfig(new PartitionJournalConfig().setWriteSynchronous(true).validate());
                }
            catch (IOException e)
                {
                throw new UncheckedIOException(e);
                }
            }
        }
    }
