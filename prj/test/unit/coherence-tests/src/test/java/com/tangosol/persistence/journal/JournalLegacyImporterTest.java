/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import com.tangosol.io.FileHelper;
import com.tangosol.net.PartitionedService;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.SparseArray;

import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Exact-plan authority, strict inventory and whole-result publication tests.
 * All fault mutations apply only to synthetic private fixtures.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class JournalLegacyImporterTest
    {
    @Test
    public void shouldPublishInstallAndRetryWithoutChangingSources() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var before = f.sourceBytes();
            var plan = f.plan();
            Path file = f.root.resolve("plan.txt");
            Files.writeString(file, plan.text());
            assertEquals(plan.digest(), JournalLegacyImporter.Plan.read(file).digest());
            var attestation = f.attest(plan);
            JournalLegacyImporter.publish(plan, attestation, f.bundle, f.staging);
            var published = JournalLegacyImporter.inventory(f.bundle);
            JournalLegacyImporter.publish(plan, attestation, f.bundle, f.staging);
            assertEquals(published, JournalLegacyImporter.inventory(f.bundle));
            JournalLegacyImporter.install(plan, attestation, f.bundle, f.snapshot, f.staging);
            JournalLegacyImporter.install(plan, attestation, f.bundle, f.snapshot, f.staging);
            assertEquals(JournalLegacyImporter.inventory(f.bundle.resolve("snapshot")),
                    JournalLegacyImporter.inventory(f.snapshot));
            assertEquals(before, f.sourceBytes());
            assertTrue(Files.readString(f.snapshot.resolve("meta.properties")).contains("snapshot.sparse=false"));
            }
        }

    @Test
    public void shouldRejectCliPlanOutputInsideSourcesOrAliases() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var before = f.sourceBytes();
            for (Path output : List.of(f.primary.resolve("plan.txt"), f.primary.resolve("0-2-a-1/plan.txt")))
                {
                refused(() -> JournalLegacyImporter.main(new String[] {"prepare", output.toString(), "test", "2", SHA, SHA,
                        "primary:" + f.primary, "backup:" + f.backup}), "overlapping");
                assertFalse(Files.exists(output));
                }
            Path alias = Files.createSymbolicLink(f.root.resolve("alias"), f.primary);
            refused(() -> f.plan().write(alias.resolve("plan.txt")), "aliased");
            assertEquals(before, f.sourceBytes());
            }
        }

    @Test
    public void shouldBindExplicitlyUnavailableProvenanceWithoutInventingDigests() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            String observed = "unavailable:observed test build; exact producer artifact was not retained";
            var plan = JournalLegacyImporter.prepare("service", 2, observed, observed, f.sources);
            assertTrue(plan.text().contains("binary.provenance\t" + observed));
            assertTrue(plan.text().contains("configuration.provenance\t" + observed));
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            var changed = JournalLegacyImporter.prepare("service", 2, observed, SHA, f.sources);
            refused(() -> JournalLegacyImporter.publish(changed, f.attest(changed), f.bundle, f.staging), "inventory mismatch");
            }
        }

    @Test
    public void shouldRejectUntaggedOrEmptyProvenance() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            for (String value : List.of("a".repeat(64), "sha256:unknown", "unavailable:", "unavailable: "))
                {
                refused(() -> JournalLegacyImporter.prepare("service", 2, value, SHA, f.sources), "expected sha256");
                refused(() -> JournalLegacyImporter.prepare("service", 2, SHA, value, f.sources), "expected sha256");
                }
            }
        }

    @Test
    public void shouldRefusePriorProvenanceSchema() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            Path file = f.root.resolve("old-plan.txt");
            Files.writeString(file, f.plan().text().replace("binary.provenance", "binary.sha256")
                    .replace("configuration.provenance", "configuration.sha256"));
            var old = JournalLegacyImporter.Plan.read(file);
            refused(() -> JournalLegacyImporter.publish(old, f.attest(old), f.bundle, f.staging), "missing plan field");
            assertFalse(Files.exists(f.bundle));
            }
        }

    @Test
    public void shouldRequireExactPlanAttestation() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            for (var attestation : List.of(new JournalLegacyImporter.Attestation("0".repeat(64), "operator", JournalLegacyImporter.ATTESTATION),
                    new JournalLegacyImporter.Attestation(plan.digest(), "", JournalLegacyImporter.ATTESTATION),
                    new JournalLegacyImporter.Attestation(plan.digest(), "operator", "I accept data loss")))
                refused(() -> JournalLegacyImporter.publish(plan, attestation, f.bundle, f.staging),
                        attestation.operator().isEmpty() ? "operator identity" : "attestation");
            assertFalse(Files.exists(f.bundle));
            }
        }

    @Test
    public void shouldRejectChangedSourceOnRetry() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            f.write(f.primary, "0-2-a-1", 42, false);
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging), "conflicting");
            }
        }

    @Test
    public void shouldRejectChangedPlanEvenWhenCopiesAgree() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            f.write(f.primary, "0-2-a-1", 42, false);
            f.write(f.backup, "0-3-b-2", 42, false);
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging), "source plan changed");
            assertFalse(Files.exists(f.bundle));
            }
        }

    @Test
    public void shouldRejectMissingRootAndPrimaryCoverage() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            Files.move(f.primary, f.root.resolve("offline-primary"));
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging), "missing");
            refused(() -> JournalLegacyImporter.prepare("service", 2, SHA, SHA,
                    List.of(new JournalLegacyImporter.Source(f.backup, true))), "primary coverage");
            }
        }

    @Test
    public void shouldRejectEveryCorruptRetainedStore() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            Path old = f.primary.resolve("0-1-c-3");
            FileHelper.copyDir(f.primary.resolve("0-2-a-1").toFile(), old.toFile());
            Files.write(old.resolve("extents.coh"), new byte[] {0});
            refused(f::plan, "EOFException");
            }
        }

    @Test
    public void shouldRejectForkWithoutPruningCopies() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            f.write(f.primary, "0-2-c-3", 42, false);
            refused(f::plan, "conflicting");
            }
        }

    @Test
    public void shouldRejectUnknownAndUnreferencedFiles() throws Exception
        {
        for (String relative : List.of("unexpected", "0-2-a-1/extra", "0-2-a-1/extents/0000000000000099"))
            try (Fixture f = new Fixture())
                {
                Path path = f.primary.resolve(relative);
                if (relative.contains("0099")) Files.createDirectory(path);
                else Files.writeString(path, "unknown");
                refused(f::plan, relative.contains("0099") ? "unreferenced" : "unsupported");
                }
        }

    @Test
    public void shouldRejectAliasesAndOverlappingRoots() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            refused(() -> JournalLegacyImporter.prepare("service", 2, SHA, SHA,
                    List.of(new JournalLegacyImporter.Source(f.primary, false),
                            new JournalLegacyImporter.Source(f.primary, true))), "overlapping");
            Path alias = Files.createSymbolicLink(f.root.resolve("alias"), f.primary);
            refused(() -> JournalLegacyImporter.prepare("service", 2, SHA, SHA,
                    List.of(new JournalLegacyImporter.Source(alias, false))), "aliased");
            Files.createSymbolicLink(f.primary.resolve("link"), f.backup);
            refused(f::plan, "symbolic link");
            }
        }

    @Test
    public void shouldRejectUnresolvedEmptyAndNewerPlaceholders() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            Files.createDirectory(f.primary.resolve("0-9-c-3"));
            refused(f::plan, "empty or incomplete");
            }
        try (Fixture f = new Fixture())
            {
            f.write(f.primary, "0-9-c-3", 0, true);
            refused(f::plan, "unresolved empty");
            }
        }

    @Test
    public void shouldRejectHistoricalQuorumAndUnsupportedMetadata() throws Exception
        {
        for (String key : List.of("QUORUM", "UNKNOWN", "SERVICE_VERSION", "PARTITION_COUNT"))
            try (Fixture f = new Fixture())
                {
                f.metadata(key);
                refused(f::plan, switch (key)
                    {
                    case "QUORUM" -> "historical ownership";
                    case "PARTITION_COUNT" -> "incompatible";
                    default -> "unsupported source metadata";
                    });
                }
        }

    @Test
    public void shouldRejectStoresRequiringACompressionReader() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            JournalFormat.enable(f.primary.resolve("0-2-a-1").toFile());
            refused(f::plan, "unsupported store metadata");
            }
        }

    @Test
    public void shouldRejectMalformedPlans() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            Path path = f.root.resolve("plan.txt");
            Files.writeString(path, plan.text() + "unknown\tvalue\n");
            var changed = JournalLegacyImporter.Plan.read(path);
            refused(() -> JournalLegacyImporter.publish(changed, f.attest(changed), f.bundle, f.staging), "source plan changed");
            Files.writeString(path, plan.text() + plan.text());
            refused(() -> JournalLegacyImporter.Plan.read(path), "duplicate");
            }
        }

    @Test
    public void shouldRejectChangedPublishedBundleAndInstallation() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            Files.writeString(f.bundle.resolve("manifest.txt"), "changed");
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging), "inventory mismatch");
            refused(() -> JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot, f.staging), "inventory mismatch");
            }
        }

    @Test
    public void shouldNeverOverwriteExistingDestination() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            Files.createDirectory(f.bundle);
            Files.writeString(f.bundle.resolve("sentinel"), "preserve");
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging), "inventory mismatch");
            assertEquals("preserve", Files.readString(f.bundle.resolve("sentinel")));
            }
        }

    @Test
    public void shouldFailClosedOnForceAndUnsupportedAtomicMove() throws Exception
        {
        for (String mode : List.of("publish", "install"))
            for (String fault : List.of("file-force", "directory-force", "atomic-move", "first-parent-force", "second-parent-force"))
                try (Fixture f = new Fixture())
                    {
                    var plan = f.plan();
                    var original = f.sourceBytes();
                    if (mode.equals("install")) JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
                    var operations = new JournalLegacyImporter.FileOperations()
                        {
                        boolean moved;
                        int parents;
                        @Override void force(Path path) throws IOException
                            {
                            if (moved) parents++;
                            if (fault.equals("file-force") && Files.isRegularFile(path)
                                    || fault.equals("directory-force") && Files.isDirectory(path)
                                    || fault.equals("first-parent-force") && moved && parents == 1
                                    || fault.equals("second-parent-force") && moved && parents == 2)
                                throw new IOException(fault);
                            super.force(path);
                            }
                        @Override void forceDirectories(List<Path> paths) throws IOException
                            {
                            if (fault.equals("directory-force")) throw new IOException(fault);
                            super.forceDirectories(paths);
                            }
                        @Override void move(Path from, Path to) throws IOException
                            {
                            if (fault.equals("atomic-move"))
                                throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), fault);
                            super.move(from, to);
                            moved = true;
                            }
                        };
                    refused(() -> {
                        if (mode.equals("publish")) JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging, operations);
                        else JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot, f.staging, operations);
                        }, fault);
                    Path destination = mode.equals("publish") ? f.bundle : f.snapshot;
                    assertEquals(fault.contains("parent-force"), Files.exists(destination));
                    var forced = new java.util.HashSet<Path>();
                    var retry = new JournalLegacyImporter.FileOperations()
                        {
                        @Override void force(Path path) throws IOException { forced.add(path); super.force(path); }
                        };
                    if (mode.equals("publish")) JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging, retry);
                    else JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot, f.staging, retry);
                    assertTrue(forced.contains(destination.getParent()));
                    assertTrue(forced.contains(f.staging));
                    assertEquals(original, f.sourceBytes());
                    System.out.println("IO_FAILURE_RETRY_PASS " + mode + " " + fault);
                    }
        }

    @Test
    public void shouldRejectNoncanonicalSnapshotName() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            // Leading whitespace is a valid Windows path but a noncanonical snapshot name.
            Path invalid = f.snapshot.resolveSibling(" imported");
            refused(() -> JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, invalid, f.staging), "noncanonical");
            assertFalse(Files.exists(invalid));
            }
        }

    @Test
    public void shouldBindInstalledSnapshotToExactAttestedPlan() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot, f.staging);
            var different = JournalLegacyImporter.prepare("different identity", 2, SHA, SHA, f.sources);
            Path second = f.bundle.resolveSibling("second");
            JournalLegacyImporter.publish(different, f.attest(different), second, f.staging);
            refused(() -> JournalLegacyImporter.install(different, f.attest(different), second, f.snapshot, f.staging), "inventory mismatch");
            }
        }

    @Test
    public void shouldRejectNewerRegistrationOnlyPrimary() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            f.write(f.primary, "0-9-c-3", 0, true);
            var manager = new JournalPersistenceManager(f.primary.toFile(), null, null);
            try
                {
                var store = manager.open("0-9-c-3", null);
                var names = new SparseArray<String>();
                names.set(1L, "orders");
                CachePersistenceHelper.storeCacheNames(store, names);
                CachePersistenceHelper.registerIndex(store, 1L, new Binary(new byte[] {1}), new Binary(new byte[] {2}), null);
                manager.close(store.getId());
                }
            finally { manager.release(); }
            refused(f::plan, "unresolved empty source");
            }
        }

    @Test
    public void shouldRejectSourceChangeDuringCopy() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            var operations = new JournalLegacyImporter.FileOperations()
                {
                boolean changed;
                @Override void step(String name, Path path) throws IOException
                    {
                    if (!changed && name.equals("file-copied"))
                        {
                        changed = true;
                        Files.writeString(f.backup.resolve("unexpected"), "changed");
                        }
                    }
                };
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging, operations), "unsupported");
            assertFalse(Files.exists(f.bundle));
            }
        }

    @Test
    public void shouldRejectStagingInsideVisibleSnapshotParent() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
            refused(() -> JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot,
                    f.snapshot.getParent()), "overlapping");
            }
        }

    @Test
    public void shouldSurviveAbruptPublicationAndInstallationInterruptions() throws Exception
        {
        for (String mode : List.of("publish", "install"))
            for (String point : crashPoints(mode))
                try (Fixture f = new Fixture())
                    {
                    var plan = f.plan();
                    var original = f.sourceBytes();
                    Path planFile = f.root.resolve("plan.txt");
                    Files.writeString(planFile, plan.text());
                    if (mode.equals("install")) JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
                    String cp = System.getProperty("java.class.path") + File.pathSeparator + System.getProperty("jdk.module.path", "");
                    Path log = f.root.resolve("child.log");
                    Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-Xmx128m", "-XX:ActiveProcessorCount=2", "--enable-native-access=ALL-UNNAMED", "-cp", cp, JournalLegacyImporterTest.class.getName(),
                            mode, planFile.toString(), f.bundle.toString(), f.snapshot.toString(), f.staging.toString(), point)
                            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
                    try
                        {
                        assertTrue("child timed out " + log, child.waitFor(45, TimeUnit.SECONDS));
                        assertEquals(Files.readString(log), 97, child.exitValue());
                        assertTrue(Files.readString(log), Files.readString(log).contains("HALT " + point));
                        }
                    finally { child.destroyForcibly(); child.waitFor(10, TimeUnit.SECONDS); }
                    Path destination = mode.equals("publish") ? f.bundle : f.snapshot;
                    assertEquals(point, point.equals("after-publish") || point.equals("publication-parent-forced") || point.equals("parents-forced"), Files.exists(destination));
                    if (mode.equals("publish"))
                        JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging);
                    else
                        JournalLegacyImporter.install(plan, f.attest(plan), f.bundle, f.snapshot, f.staging);
                    assertEquals(original, f.sourceBytes());
                    Path evidence = Files.createTempDirectory(Files.createDirectories(Path.of("target", "test-output", "journal-import-interruption")), mode + "-" + point.replace(':', '-') + "-");
                    Files.copy(log, evidence.resolve("child.log"));
                    Files.writeString(evidence.resolve("result.txt"), "plan=" + plan.digest() + "\nexit=97\npoint=" + point
                            + "\nmode=" + mode + "\nretry=PASS\nsourceUnchanged=true\n");
                    System.out.println("INTERRUPTION_RETRY_PASS " + mode + " " + point + " " + evidence);
                    }
        }

    @Test
    public void shouldLeaveDestinationHiddenWhenDirectoryForceFails() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            var original = f.sourceBytes();
            var operations = new JournalLegacyImporter.FileOperations()
                {
                @Override void forceDirectories(List<Path> paths) throws IOException
                    {
                    throw new IOException("directory force unavailable");
                    }
                };
            for (int attempt = 0; attempt < 2; attempt++)
                {
                refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging, operations),
                        "directory force unavailable");
                assertFalse(Files.exists(f.bundle));
                assertFalse(Files.exists(f.snapshot));
                assertEquals(original, f.sourceBytes());
                }
            }
        }

    @Test
    public void shouldRefuseBeforeStagingWhenVolumeAccessFails() throws Exception
        {
        try (Fixture f = new Fixture())
            {
            var plan = f.plan();
            var original = f.sourceBytes();
            var operations = new JournalLegacyImporter.FileOperations()
                {
                @Override void preflight(Path parent, Path staging) throws IOException
                    {
                    throw new IOException("volume access denied");
                    }
                };
            refused(() -> JournalLegacyImporter.publish(plan, f.attest(plan), f.bundle, f.staging, operations),
                    "volume access denied");
            assertFalse(Files.exists(f.bundle));
            try (var paths = Files.list(f.staging)) { assertEquals(0, paths.count()); }
            try (var paths = Files.list(f.bundle.getParent())) { assertEquals(0, paths.count()); }
            assertEquals(original, f.sourceBytes());
            }
        }

    @Test
    public void shouldPropagateNativeWindowsOpenFailure() throws Exception
        {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var access = WindowsJournalDurability.access();
        IOException failure = assertThrows(IOException.class, () -> access.open(
                "\\\\?\\Volume{00000000-0000-0000-0000-000000000000}"));
        assertTrue(failure.toString(), failure.getMessage().contains("CreateFileW"));
        assertTrue(failure.toString(), failure.getMessage().contains("Windows error"));
        }

    private static List<String> crashPoints(String mode)
        {
        var points = new java.util.ArrayList<>(List.of("stage-created", "file-copied", "validated", "file-forced", "directory-forced",
                "forced", "before-publish", "after-publish", "publication-parent-forced", "parents-forced"));
        if (mode.equals("publish"))
            for (String file : List.of("meta.properties", "import.receipt", "plan.txt", "attestation.txt", "manifest.txt"))
                for (String step : List.of("metadata-created:", "metadata-partial:", "metadata-written:"))
                    points.add(step + file);
        return points;
        }

    public static void main(String[] args) throws Exception
        {
        var plan = JournalLegacyImporter.Plan.read(Path.of(args[1]));
        var attestation = new JournalLegacyImporter.Attestation(plan.digest(), "test operator", JournalLegacyImporter.ATTESTATION);
        var operations = new JournalLegacyImporter.FileOperations()
            {
            @Override void step(String name, Path path)
                {
                if (name.equals(args[5]))
                    {
                    System.out.println("HALT " + name);
                    System.out.flush();
                    Runtime.getRuntime().halt(97);
                    }
                }
            };
        if (args[0].equals("publish"))
            JournalLegacyImporter.publish(plan, attestation, Path.of(args[2]), Path.of(args[4]), operations);
        else
            JournalLegacyImporter.install(plan, attestation, Path.of(args[2]), Path.of(args[3]), Path.of(args[4]), operations);
        throw new AssertionError("fault point was not reached");
        }

    private static void refused(Checked action, String expected) throws Exception
        {
        try { action.run(); fail("expected refusal: " + expected); }
        catch (IOException e)
            {
            assertTrue("expected " + expected + " but got " + e, e.toString().contains(expected));
            }
        }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static final class Fixture implements AutoCloseable
        {
        final Path root = Files.createTempDirectory("journal-attested-import-test-").toRealPath();
        final Path primary = Files.createDirectory(root.resolve("primary"));
        final Path backup = Files.createDirectory(root.resolve("backup"));
        final Path staging = Files.createDirectory(root.resolve("staging"));
        final Path bundle = Files.createDirectory(root.resolve("bundles")).resolve("complete");
        final Path snapshot = Files.createDirectory(root.resolve("snapshots")).resolve("imported");
        final List<JournalLegacyImporter.Source> sources = List.of(new JournalLegacyImporter.Source(primary, false),
                new JournalLegacyImporter.Source(backup, true));

        Fixture() throws Exception
            {
            for (int part = 0; part < 2; part++)
                {
                write(primary, part + "-2-a-1", 7, false);
                write(backup, part + "-3-b-2", 7, false);
                }
            }

        void write(Path root, String guid, int value, boolean empty) throws Exception
            {
            PartitionedService service = mock(PartitionedService.class);
            when(service.getPartitionCount()).thenReturn(2);
            var manager = new JournalPersistenceManager(root.toFile(), null, null);
            try
                {
                var store = manager.open(guid, null);
                CachePersistenceHelper.seal(store, service, null);
                if (!empty)
                    {
                    SparseArray<String> names = new SparseArray<>();
                    names.set(1L, "orders");
                    CachePersistenceHelper.storeCacheNames(store, names);
                    store.ensureExtent(1L);
                    store.store(1L, new Binary(new byte[] {1}), new Binary(new byte[] {(byte) value}), null);
                    }
                manager.close(guid);
                }
            finally { manager.release(); }
            }

        void metadata(String key) throws Exception
            {
            var manager = new JournalPersistenceManager(primary.toFile(), null, null);
            try
                {
                var store = manager.open("0-2-a-1", null);
                store.store(0, new Binary(key.getBytes(java.nio.charset.StandardCharsets.US_ASCII)), new Binary(new byte[] {99}), null);
                manager.close(store.getId());
                }
            finally { manager.release(); }
            }

        JournalLegacyImporter.Plan plan() throws IOException
            {
            return JournalLegacyImporter.prepare("synthetic cluster/service", 2, SHA, SHA, sources);
            }

        JournalLegacyImporter.Attestation attest(JournalLegacyImporter.Plan plan)
            {
            return new JournalLegacyImporter.Attestation(plan.digest(), "test operator", JournalLegacyImporter.ATTESTATION);
            }

        Map<String, Map<String, String>> sourceBytes() throws IOException
            {
            return Map.of("primary", JournalLegacyImporter.inventory(primary), "backup", JournalLegacyImporter.inventory(backup));
            }

        @Override public void close() throws IOException { FileHelper.deleteDir(root.toFile()); }
        }

    private static final String SHA = "sha256:" + "a".repeat(64);
    }
