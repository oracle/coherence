/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.coherence.persistence.PersistentStore;
import com.oracle.coherence.persistence.PersistentStoreInfo;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.JournalRecoveryGuard;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.Member;
import com.tangosol.net.NamedMap;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.SimpleAssignmentStrategy;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.persistence.SafePersistenceWrappers;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Cold clustered recovery with a readable remote backup and a failed active store open.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
public class JournalRecoveryCleanupTests
    {
    @Test
    public void shouldWaitForLatePrimaryBeforeColdRecovery() throws Exception
        {
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-cleanup"));
        Path dir = Files.createTempDirectory(output, "late-primary-").toAbsolutePath();
        String cluster = "JournalLatePrimary-" + UUID.randomUUID();
        List<Process> members = new ArrayList<>();
        try (AutoCloseable shutdown = () -> stop(members))
            {
            int port = findPort();
            start(members, dir, "first", cluster, port, "seed");
            awaitLog(dir, "seed-first", "MEMBER_READY");
            start(members, dir, "second", cluster, port, "peer");
            awaitLog(dir, "seed-first", "SEED_READY");
            awaitLog(dir, "peer-second", "PEER_READY");
            awaitSeededQuorum(dir, cluster, false);
            stop(members);

            Path primary = Stream.of("first", "second")
                    .flatMap(name -> stores(dir, name, "active", cluster, 0).stream())
                    .findFirst().orElseThrow();
            String primaryMember = primary.getName(dir.getNameCount()).toString();
            String backupMember = primaryMember.equals("first") ? "second" : "first";
            assertEquals(1, stores(dir, backupMember, "backup", cluster, 0).size());
            assertEquals(1, stores(dir, backupMember, "active", cluster, 1).size());

            // retain the seeded image, then model a legacy backup that did not persist
            // the last stable ownership record
            Path backup = stores(dir, backupMember, "backup", cluster, 0).getFirst();
            FileHelper.copyDir(backup.toFile(), dir.resolve("seeded-global-backup").toFile());
            var manager = new com.tangosol.persistence.journal.JournalPersistenceManager(
                    backup.getParent().toFile(), dir.resolve("legacy-trash").toFile(), "legacy-backup");
            try
                {
                PersistentStore<ReadBuffer> store = manager.open(backup.getFileName().toString(), null);
                store.erase(CachePersistenceHelper.META_EXTENT,
                        new Binary("QUORUM".getBytes(java.nio.charset.StandardCharsets.UTF_8)), null);
                }
            finally
                {
                manager.release();
                }

            // this member has a complete physical inventory, but lacks the primary's
            // ownership evidence. It must wait before creating a new generation.
            port = findPort();
            start(members, dir, "anchor", cluster, port, "anchor");
            awaitLog(dir, "anchor-anchor", "MEMBER_READY");
            start(members, dir, backupMember, cluster, port, "backup");
            String backupLog = "backup-" + backupMember;
            assertTrue("cold recovery began before the old primary supplied ownership evidence",
                    awaitEitherLog(dir, backupLog,
                            "missing last known ownership information for a populated journal recovery",
                            "RETRY_RECOVERED"));
            assertTrue(stores(dir, backupMember, "active", cluster, 0).isEmpty());

            start(members, dir, primaryMember, cluster, port, "active");
            awaitLog(dir, backupLog, "RETRY_RECOVERED");
            stop(members);

            // halt after the acknowledged updates and recover them in another process
            port = findPort();
            start(members, dir, "anchor", cluster, port, "anchor");
            awaitLog(dir, "anchor-anchor", "MEMBER_READY");
            start(members, dir, primaryMember, cluster, port, "active");
            awaitLog(dir, "active-" + primaryMember, "MEMBER_READY");
            start(members, dir, backupMember, cluster, port, "verify");
            awaitLog(dir, "verify-" + backupMember, "LATE_PRIMARY_RECOVERED");
            }
        }

    @Test
    public void shouldRecoverAfterEarlyCleanShutdown() throws Exception
        {
        assertRecoveryAfterEarlyStop(true);
        }

    @Test
    public void shouldRecoverAfterEarlyAbruptStop() throws Exception
        {
        assertRecoveryAfterEarlyStop(false);
        }

    private void assertRecoveryAfterEarlyStop(boolean clean) throws Exception
        {
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-cleanup"));
        Path seed = Files.createTempDirectory(output, clean ? "early-clean-" : "early-abrupt-").toAbsolutePath();
        String cluster = "JournalEarlyStop-" + UUID.randomUUID();
        List<Process> members = new ArrayList<>();
        try (AutoCloseable shutdown = () -> stop(members))
            {
            int port = findPort();
            start(members, seed, "first", cluster, port, "seed");
            awaitLog(seed, "seed-first", "MEMBER_READY");
            start(members, seed, "second", cluster, port, "peer");
            awaitLog(seed, "seed-first", "SEED_READY");
            awaitLog(seed, "peer-second", "PEER_READY");

            // stop after the acknowledged data and its replicas, without waiting for
            // ownership stability or for a particular quorum record
            if (clean)
                {
                for (Process member : members)
                    {
                    member.outputWriter().write("close\n");
                    member.outputWriter().flush();
                    }
                for (Process member : members)
                    {
                    boolean exited = member.waitFor(30, TimeUnit.SECONDS);
                    if (!exited)
                        {
                        captureThreadDumps(members, seed);
                        }
                    assertTrue("clean member shutdown timed out", exited);
                    assertEquals("clean member shutdown failed", 0, member.exitValue());
                    }
                members.clear();
                }
            else
                {
                stop(members);
                }

            Path restart = Files.createDirectory(seed.resolve("restart"));
            for (String member : List.of("first", "second"))
                {
                FileHelper.copyDir(seed.resolve(member).toFile(), restart.resolve(member).toFile());
                }
            restart(members, restart, cluster, "first", "second");
            awaitLog(restart, "backup-second", "RETRY_RECOVERED");
            }
        }

    @Test
    public void shouldRetryFromRemoteBackupAfterMixedRecovery() throws Exception
        {
        assertRetryFromRemoteBackup(false);
        }

    @Test
    public void shouldRetryFromRemoteBackupAfterInterruptedStoreCreation() throws Exception
        {
        assertRetryFromRemoteBackup(true);
        }

    private void assertRetryFromRemoteBackup(boolean fInterruptedCreation) throws Exception
        {
        int nFailedPartition = fInterruptedCreation ? 0 : 1;
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-cleanup"));
        Path seed = Files.createTempDirectory(output, "seed-").toAbsolutePath();
        String sCluster = "JournalRecoveryCleanupTests-" + UUID.randomUUID();
        List<Process> members = new ArrayList<>();
        try (AutoCloseable shutdown = () -> stop(members))
            {
            int nPort = findPort();
            start(members, seed, "first", sCluster, nPort, "seed");
            awaitLog(seed, "seed-first", "MEMBER_READY");
            start(members, seed, "second", sCluster, nPort, "peer");
            awaitLog(seed, "seed-first", "SEED_READY");
            awaitLog(seed, "peer-second", "PEER_READY");
            awaitSeededQuorum(seed, sCluster, true);
            stop(members);

            // Windows can retain file handles after process exit. Prepare the damaged stores
            // on private copies and keep the original images and logs for diagnosis.
            Path dir = Files.createDirectory(seed.resolve("retry"));
            for (String member : List.of("first", "second"))
                {
                FileHelper.copyDir(seed.resolve(member).toFile(), dir.resolve(member).toFile());
                }

            Path failedActive = Stream.of("first", "second")
                    .flatMap(name -> stores(dir, name, "active", sCluster, nFailedPartition).stream())
                    .findFirst().orElseThrow();
            Path backup = Stream.of("first", "second")
                    .flatMap(name -> stores(dir, name, "backup", sCluster, nFailedPartition).stream())
                    .findFirst().orElseThrow();
            String sActiveMember = failedActive.getName(dir.getNameCount()).toString();
            String sBackupMember = backup.getName(dir.getNameCount()).toString();
            assertFalse(sActiveMember.equals(sBackupMember));
            assertEquals(1, stores(dir, sBackupMember, "active", sCluster, 1 - nFailedPartition).size());
            for (Path other : stores(dir, sActiveMember, "backup", sCluster, 1 - nFailedPartition))
                {
                FileHelper.deleteDir(other.toFile());
                }

            String sGood = backup.getFileName().toString();
            // use the same backup bytes with an older, unreadable active store as a control
            Path control = Files.createDirectory(dir.resolve("control"));
            FileHelper.copyDir(dir.resolve(sActiveMember).toFile(), control.resolve(sActiveMember).toFile());
            FileHelper.copyDir(dir.resolve(sBackupMember).toFile(), control.resolve(sBackupMember).toFile());
            Files.write(control.resolve(dir.relativize(failedActive)).resolve("extents.coh"), new byte[] {0});
            restart(members, control, sCluster, sActiveMember, sBackupMember);
            awaitLog(control, "backup-" + sBackupMember, "RETRY_RECOVERED");
            System.out.println("CONTROL_RECOVERED backup=" + sGood);
            stop(members);

            // model an interrupted promotion with the same GUID on both members
            Path damaged = failedActive.resolveSibling(sGood);
            FileHelper.deleteDir(failedActive.toFile());
            if (fInterruptedCreation)
                {
                Files.createDirectory(damaged);
                Files.copy(backup.resolve("meta.properties"), damaged.resolve("meta.properties123.tmp"));
                }
            else
                {
                FileHelper.copyDir(backup.toFile(), damaged.toFile());
                // a truncated extent table is advertised as populated but fails in the journal open
                Files.write(damaged.resolve("extents.coh"), new byte[] {0});
                }
            System.out.printf("RECOVERY_INPUT oldActive=%s selected=%s backup=%s%n",
                    failedActive.getFileName(), damaged, backup);

            restart(members, dir, sCluster, sActiveMember, sBackupMember);
            String activeLog = "active-" + sActiveMember;
            String backupLog = "backup-" + sBackupMember;
            awaitLog(dir, activeLog, "Failed to recover partition " + nFailedPartition
                    + " from the persistent storage (GUID=" + sGood);
            awaitLog(dir, activeLog, fInterruptedCreation
                    ? "missing journal store file: meta.properties" : "java.io.EOFException");
            awaitLog(dir, activeLog, "parts-recovered=1, parts-failed=1");
            String removal = "Removed old partition (" + sGood + ") from backup persistent directory store";
            boolean fRecovered = awaitEitherLog(dir, backupLog, "RETRY_RECOVERED", "RETRY_VALUE_MISSING");
            boolean fDeleted = Files.readString(dir.resolve(backupLog + ".log")).contains(removal);
            assertTrue("partition " + nFailedPartition + " lost its seeded value on retry, backup=" + sGood
                    + ", cleanup logged removal=" + fDeleted, fRecovered);
            System.out.printf("BODY_VERIFIED partition=%d backup=%s%n", nFailedPartition, sGood);
            }
        catch (AssertionError | Exception failure)
            {
            try (Stream<Path> paths = Files.walk(seed, 3))
                {
                for (Path log : paths.filter(path -> path.toString().endsWith(".log")).sorted().toList())
                    {
                    System.out.println(log.getFileName() + "\n" + Files.readString(log));
                    }
                }
            catch (IOException | RuntimeException diagnostic)
                {
                failure.addSuppressed(diagnostic);
                }
            throw failure;
            }
        }

    /**
     * Wait for the tested service's ownership record before interrupting its stores.
     * Seeded entries and another service's stability log do not establish this state.
     */
    private static void awaitSeededQuorum(Path dir, String cluster, boolean includeBackup)
            throws InterruptedException
        {
        await("seed stores did not retain their current ownership record", () ->
            {
            try
                {
                List<Path> primaries = new ArrayList<>();
                for (int part = 0; part < 2; part++)
                    {
                    int partition = part;
                    List<Path> candidates = Stream.of("first", "second")
                            .flatMap(name -> stores(dir, name, "active", cluster, partition).stream()).toList();
                    if (candidates.size() != 1)
                        return false;
                    primaries.add(candidates.getFirst());
                    }
                List<Path> globals = new ArrayList<>(List.of(primaries.getFirst()));
                if (includeBackup)
                    {
                    List<Path> backups = Stream.of("first", "second")
                            .flatMap(name -> stores(dir, name, "backup", cluster, 0).stream()).toList();
                    if (backups.size() != 1)
                        return false;
                    globals.add(backups.getFirst());
                    }
                Binary expected = null;
                for (Path global : globals)
                    {
                    Binary raw = JournalRecoveryGuard.readQuorum(global, 2);
                    if (raw == null || expected != null && !expected.equals(raw))
                        return false;
                    var quorum = CachePersistenceHelper.readQuorum(raw);
                    if (quorum.getMembers().size() != 2)
                        return false;
                    for (int part = 0; part < 2; part++)
                        {
                        String guid = primaries.get(part).getFileName().toString();
                        if (quorum.getVersions()[part] != GUIDHelper.getVersion(guid)
                                || quorum.getOwners()[part] != GUIDHelper.getMemberId(guid))
                            return false;
                        }
                    expected = raw;
                    }
                return true;
                }
            catch (IOException | RuntimeException e)
                {
                // a live metadata append or store retirement can race the read-only probe
                return false;
                }
            });
        }

    private static List<Path> stores(Path dir, String sMember, String sRole, String sCluster, int nPartition)
        {
        Path path = dir.resolve(sMember).resolve(sRole).resolve(sCluster).resolve(SERVICE);
        if (!Files.isDirectory(path))
            {
            return List.of();
            }
        try (Stream<Path> paths = Files.list(path))
            {
            return paths.filter(Files::isDirectory)
                    .filter(store -> store.getFileName().toString().startsWith(nPartition + "-"))
                    .toList();
            }
        catch (IOException e)
            {
            throw new UncheckedIOException(e);
            }
        }

    private static int findPort() throws Exception
        {
        InetAddress address = InetAddress.getByName("127.0.0.1");
        for (int attempt = 0; attempt < 50; ++attempt)
            {
            int port = java.util.concurrent.ThreadLocalRandom.current().nextInt(20000, 30000);
            try (ServerSocket socket = new ServerSocket(port, 1, address);
                 DatagramSocket datagram = new DatagramSocket(socket.getLocalPort(), address))
                {
                return socket.getLocalPort();
                }
            catch (BindException e)
                {
                // the WKA port must be available for both TCP and UDP
                }
            }
        throw new IOException("Unable to allocate a loopback TCP/UDP port");
        }

    private static void restart(List<Process> members, Path dir, String sCluster,
                                String sActiveMember, String sBackupMember) throws Exception
        {
        int nPort = findPort();
        start(members, dir, "anchor", sCluster, nPort, "anchor");
        awaitLog(dir, "anchor-anchor", "MEMBER_READY");
        start(members, dir, sActiveMember, sCluster, nPort, "active");
        awaitLog(dir, "active-" + sActiveMember, "MEMBER_READY");
        start(members, dir, sBackupMember, sCluster, nPort, "backup");
        }

    private static void start(List<Process> members, Path dir, String sMember, String sCluster,
                              int nPort, String sPhase) throws Exception
        {
        String sClassPath = System.getProperty("java.class.path") + File.pathSeparator
                + System.getProperty("jdk.module.path", "");
        Path memberDir = dir.resolve(sMember);
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Djava.net.preferIPv4Stack=true", "-cp", sClassPath,
                "-Dcoherence.cluster=" + sCluster, "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                "-Dcoherence.clusterport=" + nPort, "-Dcoherence.management=none", "-Dcoherence.log.level=7",
                "-Dcoherence.override=journal-recovery-cleanup-override.xml",
                "-Dcoherence.cacheconfig=recovery-cleanup-cache-config.xml",
                "-Dcoherence.persistence.recovery.timing=true",
                "-Dtest.sparse.active=" + memberDir.resolve("active"),
                "-Dtest.sparse.backup=" + memberDir.resolve("backup"),
                "-Dtest.sparse.snapshot=" + memberDir.resolve("snapshot"),
                "-Dtest.sparse.trash=" + memberDir.resolve("trash"),
                RecoveryMember.class.getName(), sPhase, dir.toString())
                .redirectErrorStream(true).redirectOutput(dir.resolve(sPhase + '-' + sMember + ".log").toFile())
                .start();
        members.add(process);
        }

    /**
     * Collect the surviving children before forced cleanup, without changing the
     * shutdown result. All attach commands share one ten-second diagnostic budget.
     */
    private static void captureThreadDumps(List<Process> members, Path dir)
        {
        Map<Process, Process> commands = new LinkedHashMap<>();
        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Path output = dir.resolve("shutdown-thread-dumps");
        try
            {
            Files.createDirectories(output);
            System.err.println("Shutdown timed out; collecting child thread dumps in " + output);
            try (PrintWriter report = new PrintWriter(Files.newBufferedWriter(output.resolve("collection.txt"))))
                {
                report.println("started=" + Instant.now());
                String tool = Path.of(System.getProperty("java.home"), "bin",
                        File.separatorChar == '\\' ? "jcmd.exe" : "jcmd").toString();
                for (Process member : members)
                    {
                    report.printf("pid=%d alive=%s info=%s%n", member.pid(), member.isAlive(), member.info());
                    report.flush();
                    if (member.isAlive())
                        {
                        try
                            {
                            Process command = new ProcessBuilder(tool, Long.toString(member.pid()), "Thread.print", "-l")
                                    .redirectErrorStream(true)
                                    .redirectOutput(output.resolve("jvm-" + member.pid() + ".txt").toFile())
                                    .start();
                            commands.put(member, command);
                            }
                        catch (IOException | RuntimeException e)
                            {
                            report.printf("pid=%d attach failed: %s%n", member.pid(), e);
                            }
                        }
                    }
                for (Map.Entry<Process, Process> entry : commands.entrySet())
                    {
                    Process command = entry.getValue();
                    long remaining = Math.max(0, deadline - System.nanoTime());
                    boolean finished = command.waitFor(remaining, TimeUnit.NANOSECONDS);
                    report.printf("pid=%d attach=%s childAlive=%s%n", entry.getKey().pid(),
                            finished ? "exit " + command.exitValue() : "timed out", entry.getKey().isAlive());
                    report.flush();
                    }
                report.println("finished=" + Instant.now());
                }
            }
        catch (InterruptedException e)
            {
            interrupted = true;
            System.err.println("Interrupted while collecting shutdown thread dumps: " + e);
            }
        catch (IOException | RuntimeException e)
            {
            // diagnostics must not replace the original timeout assertion
            System.err.println("Could not collect shutdown thread dumps: " + e);
            }
        finally
            {
            commands.values().forEach(Process::destroyForcibly);
            if (interrupted)
                {
                Thread.currentThread().interrupt();
                }
            }
        }

    private static void stop(List<Process> members) throws InterruptedException
        {
        members.forEach(Process::destroyForcibly);
        for (Process member : members)
            {
            assertTrue("isolated member failed to exit", member.waitFor(15, TimeUnit.SECONDS));
            }
        members.clear();
        }

    private static void awaitLog(Path dir, String sMember, String sText) throws Exception
        {
        awaitEitherLog(dir, sMember, sText, sText);
        }

    private static boolean awaitEitherLog(Path dir, String sMember, String first, String second) throws Exception
        {
        Path log = dir.resolve(sMember + ".log");
        long ldtEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
        do
            {
            String contents = Files.readString(log);
            if (contents.contains(first))
                {
                return true;
                }
            if (contents.contains(second))
                {
                return false;
                }
            Thread.sleep(25);
            }
        while (System.nanoTime() < ldtEnd);
        throw new AssertionError(sMember + " did not log " + first + " or " + second);
        }

    private static void await(String description, BooleanSupplier condition) throws InterruptedException
        {
        long ldtEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        // A live store listing can change between reads. Accept the successful
        // observation without sampling it again outside the retry loop.
        while (!condition.getAsBoolean())
            {
            assertTrue(description, System.nanoTime() < ldtEnd);
            Thread.sleep(10);
            }
        }

    /**
     * These tests halt members immediately after acknowledged writes. Configure
     * both journal managers to force the data before completing those writes.
     */
    public static class Environment extends JournalPersistenceEnvironment
        {
        public Environment(File active, File backup, File snapshots, File trash) throws IOException
            {
            super(active, backup, null, snapshots, trash);
            setJournalConfig(new PartitionJournalConfig().setWriteSynchronous(true).validate());
            }
        }

    public static class RecoveryMember
        {
        public static void main(String[] args) throws Exception
            {
            String sPhase = args[0];
            Path dir = Path.of(args[1]);
            if (sPhase.equals("anchor"))
                {
                CacheFactory.ensureCluster();
                System.out.println("MEMBER_READY");
                Thread.sleep(TimeUnit.MINUTES.toMillis(2));
                return;
                }

            try (Coherence coherence = Coherence.clusterMember())
                {
                coherence.start().get(30, TimeUnit.SECONDS);
                SafeService safe = (SafeService) coherence.getSession().getService(SERVICE);
                PartitionedService service = (PartitionedService) safe.getRunningService();
                assertNotNull(service);
                JournalPersistenceManager active = (JournalPersistenceManager)
                        SafePersistenceWrappers.unwrap(service.getPersistenceManager());
                JournalPersistenceManager backup = (JournalPersistenceManager)
                        SafePersistenceWrappers.unwrap(service.getPersistenceControl().getBackupManager());
                assertTrue("crash recovery requires a synchronous active journal", active.isWriteSynchronous());
                assertTrue("crash recovery requires a synchronous backup journal", backup.isWriteSynchronous());
                int nThis = service.getThisMember().getId();
                System.out.printf("MEMBER_READY id=%d join=%d%n", nThis,
                        service.getServiceMemberSet().getServiceJoinTime(nThis));

                if (sPhase.equals("seed") || sPhase.equals("peer"))
                    {
                    await("both partitions must have primary and backup ownership", () ->
                            service.getPartitionOwner(0) != null && service.getPartitionOwner(1) != null
                            && service.getBackupOwner(0, 1) != null && service.getBackupOwner(1, 1) != null
                            && !service.getPartitionOwner(0).equals(service.getPartitionOwner(1)));
                    if (sPhase.equals("seed"))
                        {
                        NamedMap<String, String> map = coherence.getSession().getMap("orders");
                        for (int part = 0; part < 2; part++)
                            {
                            String key = key(service, part);
                            map.put(key, "value-" + part);
                            assertEquals("value-" + part, map.get(key));
                            }
                        Files.createFile(dir.resolve("written"));
                        await("local backup was not sealed with its seeded value", () -> hasSeededBackup(service));
                        printState(service, "SEED_OWNERS");
                        System.out.println("SEED_READY");
                        }
                    else
                        {
                        await("writer did not finish", () -> Files.exists(dir.resolve("written")));
                        await("local backup was not sealed with its seeded value", () -> hasSeededBackup(service));
                        printState(service, "SEED_OWNERS");
                        System.out.println("PEER_READY");
                        }
                    }
                else if (sPhase.equals("verify"))
                    {
                    NamedMap<String, String> map = coherence.getSession().getMap("orders");
                    assertEquals("after-retry-zero", map.get(key(service, 0)));
                    assertEquals("after-retry", map.get(key(service, 1)));
                    printState(service, "LATE_PRIMARY_RECOVERED");
                    }
                else if (sPhase.equals("backup"))
                    {
                    await("both partitions must have primary owners", () ->
                            service.getPartitionConfig(0).getPrimaryOwner() != 0
                            && service.getPartitionConfig(1).getPrimaryOwner() != 0);
                    NamedMap<String, String> map = coherence.getSession().getMap("orders");
                    String key = key(service, 1);
                    String keyZero = key(service, 0);
                    assertEquals("value-0", map.get(keyZero));
                    String value = map.get(key);
                    if (!"value-1".equals(value))
                        {
                        printState(service, "RETRY_VALUE_MISSING value=" + value);
                        return;
                        }
                    if (Boolean.getBoolean("coherence.distributed.requireJournalBackup"))
                        {
                        // recovered primaries can serve reads before new backup assignments finish
                        await("confirmed writes require both recovered backups", () ->
                                service.getBackupOwner(0, 1) != null && service.getBackupOwner(1, 1) != null
                                && service.getOwnershipInProgress() == 0);
                        System.out.println("CONFIRMED_BACKUPS_READY");
                        }
                    assertEquals("value-1", map.put(key, "after-retry"));
                    assertEquals("after-retry", map.get(key));
                    assertEquals("value-0", map.put(keyZero, "after-retry-zero"));
                    assertEquals("after-retry-zero", map.get(keyZero));
                    printState(service, "RETRY_RECOVERED");
                    }
                String command = new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine();
                assertEquals("close", command);
                }
            }

        private static void printState(PartitionedService service, String label)
            {
            PersistentStoreInfo[] active = service.getPersistenceManager().listStoreInfo();
            PersistentStoreInfo[] backup = service.getPersistenceControl().getBackupManager().listStoreInfo();
            System.out.printf("%s p0=%s p1=%s active=%s backups=%s%n", label,
                    service.getPartitionConfig(0), service.getPartitionConfig(1),
                    Arrays.toString(active), Arrays.toString(backup));
            }

        private static boolean hasSeededBackup(PartitionedService service)
            {
            PartitionedCache         cacheService = (PartitionedCache) service;
            BackingMapManagerContext context      = cacheService.getBackingMapManager().getContext();
            long                     extent       = cacheService.getCacheId("orders");
            boolean                  found        = false;
            for (int part = 0; part < 2; part++)
                {
                if (service.getThisMember().equals(service.getBackupOwner(part, 1)))
                    {
                    found = true;
                    PersistentStore<ReadBuffer> store = cacheService.getBackupPersistentStore(part);
                    // a nonempty directory can precede the asynchronous metadata and data writes
                    if (store == null || !store.isOpen() || extent == 0
                            || !store.containsExtent(CachePersistenceHelper.META_EXTENT)
                            || !store.containsExtent(extent) || !CachePersistenceHelper.isSealed(store))
                        {
                        return false;
                        }
                    Binary key = (Binary) context.getKeyToInternalConverter().convert(key(service, part));
                    ReadBuffer value = store.load(extent, key);
                    if (value == null || !("value-" + part).equals(
                            context.getValueFromInternalConverter().convert(value.toBinary())))
                        {
                        return false;
                        }
                    }
                }
            return found;
            }

        private static String key(PartitionedService service, int part)
            {
            for (int i = 0; i < 100; i++)
                {
                String key = "order-" + i;
                if (service.getKeyPartitioningStrategy().getKeyPartition(key) == part)
                    {
                    return key;
                    }
                }
            throw new AssertionError("no key found for partition " + part);
            }
        }

    /** Log the production resolver's constraints and delegate the assignment unchanged. */
    public static class ObservedAssignmentStrategy extends SimpleAssignmentStrategy
        {
        @Override
        public void analyzeOrphans(Map<Member, PartitionSet> constraints)
            {
            constraints.entrySet().stream().sorted(Map.Entry.comparingByKey(java.util.Comparator.comparingInt(Member::getId)))
                    .forEach(entry -> System.out.printf("RECOVERY_ELIGIBLE id=%d parts=%s%n",
                            entry.getKey().getId(), entry.getValue()));
            super.analyzeOrphans(constraints);
            }
        }

    private static final String SERVICE = "CleanupRecoveryService";
    }
