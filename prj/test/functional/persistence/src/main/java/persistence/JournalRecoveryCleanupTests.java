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
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.Member;
import com.tangosol.net.NamedMap;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.SimpleAssignmentStrategy;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Binary;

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
import java.util.Arrays;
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
            try (ServerSocket socket = new ServerSocket(0, 1, address);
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
                "-cp", sClassPath,
                "-Dcoherence.cluster=" + sCluster, "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                "-Dcoherence.clusterport=" + nPort, "-Dcoherence.management=none", "-Dcoherence.log.level=7",
                "-Dcoherence.override=journal-sparse-recovery-override.xml",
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
                    assertEquals("value-1", map.put(key, "after-retry"));
                    assertEquals("after-retry", map.get(key));
                    assertEquals("value-0", map.put(keyZero, "after-retry-zero"));
                    assertEquals("after-retry-zero", map.get(keyZero));
                    printState(service, "RETRY_RECOVERED");
                    }
                Thread.sleep(TimeUnit.MINUTES.toMillis(2));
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
