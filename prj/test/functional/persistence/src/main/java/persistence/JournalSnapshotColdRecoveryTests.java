/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.dslquery.internal.PersistenceToolsHelper;
import com.tangosol.io.FileHelper;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.NamedCache;
import com.tangosol.net.NamedMap;
import com.tangosol.net.PartitionedService;
import com.tangosol.persistence.journal.JournalRecoveryReadiness;
import com.tangosol.util.UID;
import com.tangosol.util.extractor.IdentityExtractor;

import java.io.File;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import javax.management.Notification;
import javax.management.NotificationListener;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Snapshot cutover followed by role changes and full process cold recovery.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class JournalSnapshotColdRecoveryTests
    {
    @Test(timeout = 240_000)
    public void shouldRecoverSnapshotAfterRoleExchange() throws Exception
        {
        exercise(true);
        }

    @Test(timeout = 240_000)
    public void shouldRecoverSnapshotAfterImmediateAbruptStop() throws Exception
        {
        exercise(false);
        }

    @Test(timeout = 180_000)
    public void shouldValidateLiveEmptyPartitionsAndColdRestart() throws Exception
        {
        exerciseEmpty(false);
        }

    @Test(timeout = 180_000)
    public void shouldValidateLiveSparsePartitionsAndColdRestart() throws Exception
        {
        exerciseEmpty(true);
        }

    private void exerciseEmpty(boolean sparse) throws Exception
        {
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-snapshot-cold"));
        Path root = Files.createTempDirectory(output, sparse ? "sparse-" : "empty-").toAbsolutePath();
        String cluster = "JournalReadiness-" + UUID.randomUUID();
        List<Process> children = new ArrayList<>();
        try
            {
            for (String phase : List.of("initial", "cold"))
                {
                int port = port();
                start(children, root, cluster, port, "1", "server", phase);
                start(children, root, cluster, port, "2", "server", phase);
                String role = (sparse ? "sparse" : "empty") + (phase.equals("cold") ? "-cold" : "");
                Process client = start(children, root, cluster, port, "client", role, phase);
                completed(client, root.resolve(phase + "-client.log"));
                stop(children);
                }
            }
        finally
            {
            stop(children);
            }
        }

    @Test(timeout = 240_000)
    public void shouldImportAttestedLegacyImageAndColdRestart() throws Exception
        {
        exercise(false, true);
        }

    @Test(timeout = 240_000)
    public void shouldImportAttestedLegacyImageAfterRoleExchange() throws Exception
        {
        exercise(true, true);
        }

    @Test
    public void shouldWaitForRestoredOwnerPayload() throws Exception
        {
        Path root = Files.createTempDirectory("snapshot-marker-");
        Path marker = root.resolve("restored");
        try
            {
            assertNull(readRestoredOwner(marker));
            Files.createFile(marker);
            assertTrue(Files.exists(marker));
            assertNull("an empty marker must not select the second member", readRestoredOwner(marker));
            Files.writeString(marker, "1");
            assertEquals("1", awaitRestoredOwner(marker));
            }
        finally
            {
            FileHelper.deleteDir(root.toFile());
            }
        }

    @Test
    public void shouldReadEitherRestoredOwner() throws Exception
        {
        Path marker = Files.createTempFile("snapshot-marker-", ".txt");
        try
            {
            for (String owner : List.of("1", "2"))
                {
                Files.writeString(marker, owner);
                assertEquals(owner, awaitRestoredOwner(marker));
                }
            }
        finally
            {
            Files.delete(marker);
            }
        }

    @Test
    public void shouldRejectUnexpectedRestoredOwner() throws Exception
        {
        Path marker = Files.createTempFile("snapshot-marker-", ".txt");
        try
            {
            for (String owner : List.of("3", " 1", "1\n"))
                {
                Files.writeString(marker, owner);
                assertThrows(IOException.class, () -> awaitRestoredOwner(marker));
                }
            }
        finally
            {
            Files.delete(marker);
            }
        }

    @Test
    public void shouldPropagateRestoredOwnerReadFailure() throws Exception
        {
        Path directory = Files.createTempDirectory("snapshot-marker-");
        try
            {
            assertThrows(IOException.class, () -> awaitRestoredOwner(directory));
            }
        finally
            {
            Files.delete(directory);
            }
        }

    private void exercise(boolean roll) throws Exception
        {
        exercise(roll, false);
        }

    private void exercise(boolean roll, boolean imported) throws Exception
        {
        Path output = Files.createDirectories(Path.of("target", "test-output", "journal-snapshot-cold"));
        Path root = Files.createTempDirectory(output, roll ? "rolling-" : "immediate-").toAbsolutePath();
        Path source = Files.createDirectory(root.resolve("source"));
        Path target = Files.createDirectory(root.resolve("target"));
        String oldCluster = "JournalSnapshotSource-" + UUID.randomUUID();
        String newCluster = "JournalSnapshotTarget-" + UUID.randomUUID();
        List<Process> children = new ArrayList<>();
        Map<String, String> original = null;
        Map<String, String> legacyOriginal = null;
        try
            {
            int port = port();
            start(children, source, oldCluster, port, "1", "server", "seed");
            start(children, source, oldCluster, port, "2", "server", "seed");
            Process client = start(children, source, oldCluster, port, "client", "seed", "seed");
            completed(client, source.resolve("seed-client.log"));
            stop(children);
            original = hashes(source);

            if (imported)
                legacyOriginal = importLegacyFixture(root, source, oldCluster, target, newCluster);
            else for (String member : List.of("1", "2"))
                {
                Path snapshot = source.resolve(member).resolve("snapshot").resolve(oldCluster)
                        .resolve(SERVICE).resolve(SNAPSHOT);
                assertTrue("missing completed snapshot", Files.isDirectory(snapshot));
                Path destination = target.resolve(member).resolve("snapshot").resolve(newCluster)
                        .resolve(SERVICE).resolve(SNAPSHOT);
                FileHelper.copyDir(snapshot.toFile(), destination.toFile());
                }

            port = port();
            Process first = start(children, target, newCluster, port, "1", "server", "restore");
            Process second = start(children, target, newCluster, port, "2", "server", "restore");
            client = start(children, target, newCluster, port, "client", roll ? "restore-roll" : "restore", "restore");
            if (roll)
                {
                String owner = awaitRestoredOwner(target.resolve("restored"));
                Process previous = owner.equals("1") ? first : second;
                previous.destroyForcibly();
                assertTrue(previous.waitFor(15, TimeUnit.SECONDS));
                children.remove(previous);
                await("the former backup did not become primary", () -> Files.exists(target.resolve("promoted")), 30);
                start(children, target, newCluster, port, owner, "server", "rolled");
                Files.createFile(target.resolve("roll-complete"));
                }
            completed(client, target.resolve("restore-client.log"));
            stop(children);

            port = port();
            start(children, target, newCluster, port, "2", "server", "cold");
            start(children, target, newCluster, port, "1", "server", "cold");
            client = start(children, target, newCluster, port, "client", "cold", "cold");
            completed(client, target.resolve("cold-client.log"));
            stop(children);
            assertEquals("source snapshot changed during cutover", original, hashes(source));
            if (legacyOriginal != null)
                assertEquals("attested sources changed during restore", legacyOriginal, treeHashes(root.resolve("legacy")));
            }
        finally
            {
            stop(children);
            if (original != null)
                assertEquals("source changed during failed or successful cutover", original, hashes(source));
            }
        }

    /** Construct a declared synthetic no-quorum image; actual legacy-binary images are qualified separately. */
    private static Map<String, String> importLegacyFixture(Path root, Path source, String oldCluster,
                                                          Path target, String newCluster) throws Exception
        {
        Path legacy = Files.createDirectory(root.resolve("legacy"));
        Path primary = Files.createDirectory(legacy.resolve("primary"));
        Path backup = Files.createDirectory(legacy.resolve("backup"));
        for (String member : List.of("1", "2"))
            {
            Path snapshot = source.resolve(member).resolve("snapshot").resolve(oldCluster).resolve(SERVICE).resolve(SNAPSHOT);
            try (var children = Files.list(snapshot))
                {
                for (Path store : children.filter(Files::isDirectory).toList())
                    {
                    String guid = store.getFileName().toString();
                    if (!com.tangosol.persistence.GUIDHelper.validateGUID(guid)) continue;
                    FileHelper.copyDir(store.toFile(), primary.resolve(guid).toFile());
                    }
                }
            }
        var manager = new com.tangosol.persistence.journal.JournalPersistenceManager(primary.toFile(), null, null);
        try
            {
            for (var info : manager.listStoreInfo())
                {
                String guid = info.getId();
                var store = manager.open(guid, null);
                store.erase(com.tangosol.persistence.CachePersistenceHelper.META_EXTENT,
                        new com.tangosol.util.Binary("QUORUM".getBytes(java.nio.charset.StandardCharsets.US_ASCII)), null);
                manager.close(guid);
                }
            }
        finally { manager.release(); }
        try (var children = Files.list(primary))
            {
            for (Path store : children.filter(path -> com.tangosol.persistence.GUIDHelper.validateGUID(path.getFileName().toString())).toList())
                FileHelper.copyDir(store.toFile(), backup.resolve(store.getFileName()).toFile());
            }
        var before = treeHashes(legacy);
        Files.writeString(root.resolve("legacy-source-hashes.txt"), before.entrySet().stream()
                .map(entry -> entry.getKey() + "\t" + entry.getValue() + "\n").collect(java.util.stream.Collectors.joining()));
        byte[] config;
        try (var in = JournalSnapshotColdRecoveryTests.class.getClassLoader().getResourceAsStream("journal-snapshot-cold-cache-config.xml"))
            { config = in.readAllBytes(); }
        Path jar = Path.of(com.tangosol.persistence.journal.JournalLegacyImporter.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        String configDigest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(config));
        String jarDigest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        var plan = com.tangosol.persistence.journal.JournalLegacyImporter.prepare("synthetic no-quorum " + oldCluster + "/" + SERVICE,
                2, "sha256:" + configDigest, "sha256:" + jarDigest, List.of(
                        new com.tangosol.persistence.journal.JournalLegacyImporter.Source(primary, false),
                        new com.tangosol.persistence.journal.JournalLegacyImporter.Source(backup, true)));
        Files.writeString(root.resolve("import-plan.txt"), plan.text());
        var attestation = new com.tangosol.persistence.journal.JournalLegacyImporter.Attestation(plan.digest(),
                "complete synthetic fixture owner", com.tangosol.persistence.journal.JournalLegacyImporter.ATTESTATION);
        Path staging = Files.createDirectory(root.resolve("private-staging"));
        Path bundle = Files.createDirectory(root.resolve("private-bundles")).resolve("complete");
        com.tangosol.persistence.journal.JournalLegacyImporter.publish(plan, attestation, bundle, staging);
        for (String member : List.of("1", "2"))
            {
            Path parent = Files.createDirectories(target.resolve(member).resolve("snapshot").resolve(newCluster).resolve(SERVICE));
            com.tangosol.persistence.journal.JournalLegacyImporter.install(plan, attestation, bundle, parent.resolve(SNAPSHOT), staging);
            }
        assertEquals(before, treeHashes(legacy));
        return before;
        }

    private static Process start(List<Process> children, Path root, String cluster, int port,
                                 String member, String role, String phase) throws Exception
        {
        Path memberRoot = Files.createDirectories(root.resolve(member));
        String cp = System.getProperty("java.class.path") + File.pathSeparator + System.getProperty("jdk.module.path", "");
        String runtime = System.getProperty("test.snapshot.runtime.jar");
        if (runtime != null)
            cp = runtime + File.pathSeparator + cp;
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Xms64m", "-Xmx384m", "-XX:ActiveProcessorCount=2", "-Djava.net.preferIPv4Stack=true",
                "-cp", cp, "-Dcoherence.cluster=" + cluster, "-Dcoherence.machine=snapshot-" + member,
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.clusterport=" + port,
                "-Dcoherence.management=all", "-Dcoherence.log.level=5", "-Dcoherence.distributed.localstorage=" + role.equals("server"),
                "-Dcoherence.override=journal-sparse-recovery-override.xml",
                "-Dcoherence.cacheconfig=journal-snapshot-cold-cache-config.xml",
                "-Dtest.sparse.active=" + memberRoot.resolve("active"), "-Dtest.sparse.backup=" + memberRoot.resolve("backup"),
                "-Dtest.sparse.snapshot=" + memberRoot.resolve("snapshot"), "-Dtest.sparse.trash=" + memberRoot.resolve("trash"),
                MemberProcess.class.getName(), role, root.toString(), phase)
                .redirectErrorStream(true).redirectOutput(root.resolve(phase + '-' + member + ".log").toFile()).start();
        children.add(process);
        return process;
        }

    private static void completed(Process process, Path log) throws Exception
        {
        assertTrue("client timed out; see " + log, process.waitFor(80, TimeUnit.SECONDS));
        assertEquals("client failed; see " + log, 0, process.exitValue());
        assertTrue("operation did not finish; see " + log, Files.readString(log).contains("QUALIFICATION_COMPLETE"));
        }

    private static void stop(List<Process> children) throws Exception
        {
        children.forEach(Process::destroyForcibly);
        for (Process process : children)
            assertTrue("isolated child failed to exit", process.waitFor(15, TimeUnit.SECONDS));
        children.clear();
        }

    private static int port() throws Exception
        {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        for (int attempt = 0; attempt < 50; attempt++)
            {
            int port = java.util.concurrent.ThreadLocalRandom.current().nextInt(20000, 30000);
            try (ServerSocket tcp = new ServerSocket(port, 1, loopback);
                 DatagramSocket udp = new DatagramSocket(port, loopback))
                {
                return port;
                }
            catch (java.net.BindException ignored) {}
            }
        throw new IllegalStateException("no private TCP/UDP port available");
        }

    private static Map<String, String> hashes(Path root) throws Exception
        {
        Map<String, String> result = new TreeMap<>();
        for (String member : List.of("1", "2"))
            try (var files = Files.walk(root.resolve(member)))
                {
                for (Path file : files.filter(Files::isRegularFile).toList())
                    result.put(root.relativize(file).toString(), HexFormat.of().formatHex(
                            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
                }
        return result;
        }

    private static Map<String, String> treeHashes(Path root) throws Exception
        {
        Map<String, String> result = new TreeMap<>();
        try (var files = Files.walk(root))
            {
            for (Path file : files.filter(Files::isRegularFile).toList())
                result.put(root.relativize(file).toString(), HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
            }
        return result;
        }

    private static String awaitRestoredOwner(Path marker) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        String owner;
        while ((owner = readRestoredOwner(marker)) == null)
            {
            assertTrue("snapshot restore did not finish", System.nanoTime() < deadline);
            Thread.sleep(25);
            }
        return owner;
        }

    private static String readRestoredOwner(Path marker) throws IOException
        {
        String owner;
        try
            {
            owner = Files.readString(marker);
            }
        catch (NoSuchFileException e)
            {
            return null;
            }
        // file creation can be observed before the writer publishes its payload
        if (owner.isEmpty())
            return null;
        if (!owner.equals("1") && !owner.equals("2"))
            throw new IOException("Unexpected restored owner in " + marker + ": " + owner);
        return owner;
        }

    private static void await(String description, BooleanSupplier condition, int seconds) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean())
            {
            assertTrue(description, System.nanoTime() < deadline);
            Thread.sleep(25);
            }
        }

    public static class MemberProcess
        {
        public static void main(String[] args) throws Exception
            {
            String role = args[0];
            Path root = Path.of(args[1]);
            String phase = args[2];
            try (Coherence coherence = Coherence.clusterMember())
                {
                coherence.start().get(30, TimeUnit.SECONDS);
                PartitionedService api = (PartitionedService) coherence.getSession().getService(SERVICE);
                if (role.equals("server"))
                    {
                    SafeService safe = (SafeService) api;
                    PartitionedCache service = (PartitionedCache) safe.getRunningService();
                    await("index verification was not requested", () -> Files.exists(root.resolve(phase + "-index")), 150);
                    await("index registration did not reach storage", () ->
                        {
                        var storage = service.getStorage(service.getCacheId("definitions"));
                        return storage != null && storage.getIndexExtractorMap().containsKey(IdentityExtractor.INSTANCE);
                        }, 30);
                    Files.writeString(root.resolve(phase + "-index-" + CacheFactory.getCluster().getLocalMember().getMachineName()), "verified");
                    Thread.sleep(TimeUnit.MINUTES.toMillis(3));
                    return;
                    }

                await("primary and backup ownership missing", () -> api.getOwnershipEnabledMembers().size() == 2
                        && api.getPartitionOwner(0) != null && api.getPartitionOwner(1) != null
                        && api.getBackupOwner(0, 1) != null && api.getBackupOwner(1, 1) != null, 45);
                NamedMap<Integer, String> orders = coherence.getSession().getMap("orders");
                if (role.startsWith("empty") || role.startsWith("sparse"))
                    {
                    int key = 0;
                    while (api.getKeyPartitioningStrategy().getKeyPartition(key) != 0) key++;
                    if (role.equals("sparse")) orders.put(key, "sparse");
                    assertEquals(role.startsWith("sparse") ? 1 : 0, orders.size());
                    if (role.startsWith("sparse")) assertEquals("sparse", orders.get(key));
                    ready(api, root);
                    System.out.println("QUALIFICATION_COMPLETE");
                    return;
                    }
                NamedCache<Integer, Integer> definitions = coherence.getSession().getCache("definitions");
                List<Integer> keys = new ArrayList<>();
                for (int key = 0; keys.size() < 10; key++)
                    if (api.getKeyPartitioningStrategy().getKeyPartition(key) == 1)
                        keys.add(key);

                if (role.equals("seed"))
                    {
                    for (int key = 0; key < 200; key++) orders.put(key, "value-" + key);
                    for (int key = 0; key < 20; key++) orders.remove(key);
                    for (int key : keys) definitions.put(key, key);
                    for (int key : keys.subList(0, 5)) definitions.remove(key);
                    definitions.addIndex(IdentityExtractor.INSTANCE, false, null);
                    }
                else if (role.startsWith("restore"))
                    {
                    snapshot(api, false);
                    }
                verify(orders, definitions, keys);
                Files.createFile(root.resolve(phase + "-index"));
                await("storage index check missing", () -> Files.exists(root.resolve(phase + "-index-snapshot-1"))
                        && Files.exists(root.resolve(phase + "-index-snapshot-2")), 30);

                if (role.equals("restore-roll"))
                    {
                    UID previous = api.getPartitionOwner(0).getUid();
                    String previousMachine = api.getPartitionOwner(0).getMachineName();
                    String previousBackupMachine = api.getBackupOwner(0, 1).getMachineName();
                    UID previousBackup = api.getBackupOwner(0, 1).getUid();
                    Files.writeString(root.resolve("restored"), api.getPartitionOwner(0).getMachineName().substring("snapshot-".length()));
                    await("the old backup did not become global primary", () ->
                            api.getPartitionOwner(0) != null && api.getPartitionOwner(0).getUid().equals(previousBackup)
                            && api.getOwnershipEnabledMembers().stream().noneMatch(member -> member.getUid().equals(previous)), 30);
                    System.out.println("GLOBAL_ROLES_EXCHANGED " + previousMachine + " -> " + previousBackupMachine);
                    Files.createFile(root.resolve("promoted"));
                    await("global owner was not replaced", () -> Files.exists(root.resolve("roll-complete"))
                            && api.getOwnershipEnabledMembers().size() == 2
                            && api.getOwnershipEnabledMembers().stream().noneMatch(member -> member.getUid().equals(previous)), 45);
                    verify(orders, definitions, keys);
                    Files.createFile(root.resolve("rolled-index"));
                    await("replacement index check missing", () -> Files.exists(root.resolve("rolled-index-" + previousMachine)), 30);
                    }
                if (!role.equals("restore")) ready(api, root);
                if (role.equals("seed")) snapshot(api, true);
                if (role.equals("cold"))
                    {
                    CacheFactory.getCluster().resumeService(SERVICE);
                    orders.put(200, "after-cold");
                    assertEquals("after-cold", orders.get(200));
                    }
                System.out.println("QUALIFICATION_COMPLETE");
                }
            }

        private static void verify(NamedMap<Integer, String> orders, NamedCache<Integer, Integer> definitions,
                                   List<Integer> keys)
            {
            assertEquals(180, orders.size());
            for (int key = 0; key < 200; key++) assertEquals(key < 20 ? null : "value-" + key, orders.get(key));
            assertEquals(5, definitions.size());
            for (int index = 0; index < keys.size(); index++)
                assertEquals(index < 5 ? null : keys.get(index), definitions.get(keys.get(index)));
            }

        private static void ready(PartitionedService service, Path root) throws Exception
            {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            for (;;)
                {
                Map<UID, JournalRecoveryReadiness.Roots> sources = new HashMap<>();
                for (var member : service.getOwnershipEnabledMembers())
                    {
                    Path node = root.resolve(member.getMachineName().substring("snapshot-".length()));
                    String cluster = CacheFactory.getCluster().getClusterName();
                    sources.put(member.getUid(), new JournalRecoveryReadiness.Roots(
                            node.resolve("active").resolve(cluster).resolve(SERVICE),
                            node.resolve("backup").resolve(cluster).resolve(SERVICE)));
                    }
                try
                    {
                    JournalRecoveryReadiness.check(service, sources);
                    return;
                    }
                catch (java.io.IOException | IllegalStateException failure)
                    {
                    if (System.nanoTime() >= deadline) throw failure;
                    CacheFactory.getCluster().resumeService(SERVICE);
                    Thread.sleep(100);
                    }
                }
            }

        private static void snapshot(PartitionedService service, boolean create) throws Exception
            {
            PersistenceToolsHelper helper = new PersistenceToolsHelper();
            CompletableFuture<Notification> outcome = new CompletableFuture<>();
            String type = create ? "create.snapshot.end" : "recover.snapshot.end";
            NotificationListener listener = (notification, handback) ->
                {
                if (notification.getType().equals(type) && notification.getMessage().contains('"' + SNAPSHOT + '"'))
                    outcome.complete(notification);
                };
            String bean = helper.getPersistenceMBean(SERVICE);
            var proxy = CacheFactory.getCluster().getManagement().getMBeanServerProxy();
            await("persistence coordinator MBean", () -> proxy.isMBeanRegistered(bean), 30);
            proxy.addNotificationListener(bean, listener, null, null);
            try
                {
                helper.invokeOperationWithWait(create ? "createSnapshot" : "recoverSnapshot", SNAPSHOT, SERVICE);
                Notification result = outcome.get(30, TimeUnit.SECONDS);
                assertTrue(result.getMessage(), result.getMessage().startsWith("Successfully "));
                assertTrue(result.getUserData() == null || result.getUserData().equals(""));
                }
            finally
                {
                proxy.removeNotificationListener(bean, listener);
                }
            }
        }

    private static final String SERVICE = "SnapshotColdService";
    private static final String SNAPSHOT = "verified-cutover";
    }
