/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import com.tangosol.io.journal2.JournalRecovery;
import com.tangosol.io.journal2.JournalRecoveryGuard;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explicit offline import of a complete, operator-attested legacy inventory.
 * This utility does not participate in automatic recovery or create historical
 * ownership records. The caller must fence every source writer and keep all
 * source bytes immutable throughout planning, import and retry. The caller must
 * exclusively control the destination and staging namespaces: the importer lease
 * coordinates importer callers, not unrelated writers. Software cannot
 * establish that an undisclosed or unavailable source does not exist.
 *
 * <p>The initial format supports journal version zero, persistence version 14,
 * no historical quorum records, and a primary with a persisted cache value for every partition.
 * Empty, incomplete and backup-only partitions are refused. Every physical copy
 * is validated before the unchanged recovery guard selects role generations.
 *
 * <p>Bundles and staging parents must be private and outside all configured
 * persistence directories. Installation requires an offline, isolated target
 * with fresh active/backup roots. Install and verify every member's snapshot
 * before starting any target process. Explicit restore, data/registration
 * verification and an ordinary cold restart are required before client cutover.
 * A successful file publication alone does not certify the restored service.
 *
 * <p>On Windows, publication and installation require JDK 25 or later, native
 * access for Coherence and an elevated operator on local fixed NTFS volumes.
 * Checked whole-volume flushes establish the namespace barriers. The importer
 * never adjusts privileges, writes raw volume data, locks or dismounts a volume.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public final class JournalLegacyImporter
    {
    /** The exact authority statement bound to an import plan. */
    public static final String ATTESTATION = "All source writers are stopped and fenced. "
            + "This named immutable inventory is complete for this service, and no unavailable "
            + "or undisclosed location may contain a newer acknowledged state.";

    /** A declared physical manager directory and its historical role. */
    public record Source(Path root, boolean backup) {}

    /** Explicit operator identity and authority for one exact plan digest. */
    public record Attestation(String planDigest, String operator, String statement) {}

    /** Immutable, deterministic plan; its text lists every source byte and selection. */
    public static final class Plan
        {
        private Plan(Map<String, String> values)
            {
            f_values = Map.copyOf(values);
            }

        /** @return canonical UTF-8 plan text (backslash-escaped, tab-separated fields) */
        public String text()
            {
            return encode(f_values);
            }

        /** @return SHA-256 of the exact canonical plan text */
        public String digest()
            {
            return hash(text().getBytes(StandardCharsets.UTF_8));
            }

        /**
         * Read a previously prepared plan. Import independently reconstructs and
         * validates this entire plan; parsing is not authority or validation.
         * @param path plan file
         * @return the parsed plan
         * @throws IOException on malformed or noncanonical input
         */
        public static Plan read(Path path) throws IOException
            {
            return new Plan(decode(Files.readString(path)));
            }

        /**
         * Write a new plan outside all source roots. The parent must already
         * exist and must not contain symbolic-link aliases.
         * @param path new plan file
         * @throws IOException on overlap, alias, existing file or write failure
         */
        public void write(Path path) throws IOException
            {
            Path normalized = path.toAbsolutePath().normalize();
            Path destination = directory(normalized.getParent()).resolve(normalized.getFileName());
            for (Source source : sources(this))
                disjoint(directory(source.root()), destination);
            Files.writeString(destination, text(), StandardOpenOption.CREATE_NEW);
            }

        private final Map<String, String> f_values;
        }

    /**
     * Prepare a read-only plan. Identity is the operator's cluster/service label;
     * configuration and binary provenance bind the reviewed source environment.
     * Use sha256: followed by the exact captured artifact digest, or unavailable:
     * followed by observed identity/evidence and the explicit uncertainty. These
     * declarations are audit metadata, not authority or compatibility evidence.
     * All physical manager roots, including those with no assigned partitions,
     * must be declared. Directory coverage cannot establish completeness.
     *
     * @param identity cluster/service identity
     * @param partitions configured partition count
     * @param configurationProvenance tagged source configuration provenance
     * @param binaryProvenance tagged source binary provenance
     * @param sources complete declared physical manager roots and roles
     * @return validated immutable plan, still lacking operator authority
     * @throws IOException if any source is unsupported, unverifiable or ambiguous
     */
    public static Plan prepare(String identity, int partitions, String configurationProvenance,
                               String binaryProvenance, List<Source> sources) throws IOException
        {
        requireText(identity, "identity");
        requireProvenance(configurationProvenance);
        requireProvenance(binaryProvenance);
        if (partitions <= 0 || partitions > 1000000 || sources.isEmpty())
            throw new IOException("invalid partition count or empty inventory");
        List<Source> ordered = new ArrayList<>();
        for (Source source : sources)
            ordered.add(new Source(directory(source.root()), source.backup()));
        ordered.sort(Comparator.comparing(source -> source.root().toString()));
        for (int i = 0; i < ordered.size(); i++)
            for (int j = 0; j < i; j++)
                disjoint(ordered.get(i).root(), ordered.get(j).root());

        Map<String, String> values = new TreeMap<>();
        values.put("format", "journal-attested-import-1");
        values.put("identity", identity);
        values.put("partitions", String.valueOf(partitions));
        values.put("configuration.provenance", configurationProvenance);
        values.put("binary.provenance", binaryProvenance);
        values.put("roots", String.valueOf(ordered.size()));
        Map<Integer, List<JournalRecoveryGuard.Candidate>> inventories = new TreeMap<>();
        Map<Integer, Path> selected = new TreeMap<>();
        for (int i = 0; i < ordered.size(); i++)
            {
            Source source = ordered.get(i);
            Path root = source.root();
            String prefix = "root." + i + ".";
            values.put(prefix + "path", root.toString());
            values.put(prefix + "backup", String.valueOf(source.backup()));
            Map<String, String> before = inventory(root);
            List<JournalRecoveryGuard.Candidate> candidates = new ArrayList<>();
            inventories.put(i, candidates);
            try (var children = Files.list(root))
                {
                for (Path store : children.sorted().toList())
                    {
                    String guid = store.getFileName().toString();
                    if (guid.equals(".lock"))
                        {
                        validateLocks(store);
                        continue;
                        }
                    if (guid.equals(".journal-promotion.lock"))
                        {
                        if (!Files.isRegularFile(store, LinkOption.NOFOLLOW_LINKS) || Files.size(store) != 0)
                            throw new IOException("unsupported promotion lock " + store);
                        continue;
                        }
                    if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS) || !GUIDHelper.validateGUID(guid))
                        throw new IOException("unsupported manager entry " + store);
                    int part = GUIDHelper.getPartition(guid);
                    if (part < 0 || part >= partitions || GUIDHelper.getVersion(guid) <= 0)
                        throw new IOException("invalid partition or generation " + store);
                    validateStore(store, partitions);
                    var fingerprint = JournalRecoveryGuard.fingerprints(store, () -> {});
                    candidates.add(new JournalRecoveryGuard.Candidate(guid, source.backup(),
                            fingerprint.replicated(), fingerprint.registrations()));
                    if (!source.backup())
                        {
                        Path previous = selected.get(part);
                        if (previous == null || GUIDHelper.getVersion(guid)
                                > GUIDHelper.getVersion(previous.getFileName().toString()))
                            selected.put(part, store);
                        }
                    }
                }
            if (!before.equals(inventory(root)))
                throw new IOException("source changed during validation " + root);
            putInventory(values, prefix, before);
            }
        PartitionSet parts = new PartitionSet(partitions);
        parts.fill();
        String refusal = JournalRecoveryGuard.refusal(inventories,
                inventories.keySet().stream().mapToInt(Integer::intValue).toArray(), parts);
        if (refusal != null)
            throw new IOException(refusal);
        if (selected.size() != partitions)
            throw new IOException("missing populated primary coverage");
        for (var entry : selected.entrySet())
            values.put("selected." + entry.getKey(), entry.getValue().toString());
        // recheck all roots together, including those read before later sources
        for (int i = 0; i < ordered.size(); i++)
            if (!getInventory(values, "root." + i + ".").equals(inventory(ordered.get(i).root())))
                throw new IOException("source inventory changed");
        return new Plan(values);
        }

    /**
     * Publish a complete private import bundle. The destination's parent and
     * staging parent must exist, be private, and be outside all persistence
     * roots. Failed attempts retain their uniquely named staging directory;
     * they are never snapshot-discoverable. Retry validates the same plan and
     * an existing result exactly, without overwriting it.
     *
     * @param plan previously reviewed plan
     * @param attestation operator authority bound to its exact digest
     * @param destination new private bundle directory
     * @param stagingParent private staging directory on the same filesystem
     * @return the verified published bundle
     * @throws IOException on refusal or uncertain publication; retain both paths
     */
    public static Path publish(Plan plan, Attestation attestation, Path destination, Path stagingParent)
            throws IOException
        {
        return publish(plan, attestation, destination, stagingParent, new FileOperations());
        }

    static Path publish(Plan plan, Attestation attestation, Path destination, Path stagingParent,
                        FileOperations operations) throws IOException
        {
        validateAttestation(plan, attestation);
        revalidate(plan);
        Path normalized = destination.toAbsolutePath().normalize();
        Path parent = directory(normalized.getParent());
        Path staging = directory(stagingParent);
        Path target = parent.resolve(normalized.getFileName());
        for (Source source : sources(plan))
            {
            disjoint(source.root(), target);
            disjoint(source.root(), staging);
            disjoint(source.root(), parent);
            }
        disjoint(target, staging);
        Map<String, String> expected = bundleInventory(plan, attestation);
        return transaction(target, staging, expected, operations, stage ->
            {
            Path snapshot = Files.createDirectory(stage.resolve("snapshot"));
            for (int part = 0; part < count(plan, "partitions"); part++)
                {
                Path source = Path.of(value(plan, "selected." + part));
                copy(source, snapshot.resolve(source.getFileName()), operations);
                operations.step("store-copied", snapshot);
                }
            writeText(snapshot.resolve("meta.properties"), SNAPSHOT_METADATA, operations);
            writeText(snapshot.resolve("import.receipt"), attestationText(attestation), operations);
            writeText(stage.resolve("plan.txt"), plan.text(), operations);
            writeText(stage.resolve("attestation.txt"), attestationText(attestation), operations);
            writeText(stage.resolve("manifest.txt"), encode(snapshotInventory(plan, attestation)), operations);
            validateSnapshot(snapshot, plan, attestation);
            revalidate(plan);
            operations.step("validated", stage);
            }, () -> revalidate(plan));
        }

    /**
     * Atomically install the bundle's complete snapshot into an offline target.
     * The caller must keep the target stopped, use fresh active/backup roots,
     * and fence old processes. No target may start until all installations are
     * verified. Staging must be outside configured persistence directories;
     * it must not be the snapshot parent or any ancestor/descendant of it.
     *
     * @param plan original reviewed source plan
     * @param attestation exact original operator attestation
     * @param bundle previously published private bundle
     * @param snapshot new final snapshot directory (including snapshot name)
     * @param stagingParent private staging directory on the same filesystem
     * @return verified installed snapshot directory
     * @throws IOException on invalid bundle, changed inputs or uncertain publication
     */
    public static Path install(Plan plan, Attestation attestation, Path bundle, Path snapshot, Path stagingParent)
            throws IOException
        {
        return install(plan, attestation, bundle, snapshot, stagingParent, new FileOperations());
        }

    static Path install(Plan plan, Attestation attestation, Path bundle, Path snapshot, Path stagingParent,
                        FileOperations operations) throws IOException
        {
        validateAttestation(plan, attestation);
        revalidate(plan);
        Path artifact = directory(bundle);
        requireInventory(artifact, bundleInventory(plan, attestation));
        Path normalized = snapshot.toAbsolutePath().normalize();
        Path parent = directory(normalized.getParent());
        Path staging = directory(stagingParent);
        Path target = parent.resolve(normalized.getFileName());
        disjoint(parent, staging);
        disjoint(parent, artifact);
        disjoint(staging, artifact);
        for (Source source : sources(plan))
            {
            disjoint(source.root(), parent);
            disjoint(source.root(), staging);
            }
        String name = target.getFileName().toString();
        if (!name.equals(CachePersistenceHelper.validateSnapshotName(name)))
            throw new IOException("noncanonical snapshot name " + name);
        return transaction(target, staging, snapshotInventory(plan, attestation), operations, stage ->
            {
            copyContents(artifact.resolve("snapshot"), stage, operations);
            validateSnapshot(stage, plan, attestation);
            requireInventory(artifact, bundleInventory(plan, attestation));
            operations.step("validated", stage);
            }, () ->
                {
                revalidate(plan);
                requireInventory(artifact, bundleInventory(plan, attestation));
                });
        }

    private static Path transaction(Path target, Path staging, Map<String, String> expected,
                                    FileOperations operations, Action populate, CheckedAction check) throws IOException
        {
        Path parent = target.getParent();
        // verify Windows volume access before creating any lock or staging tree
        operations.preflight(parent, staging);
        Path lock = parent.resolve("." + target.getFileName() + ".import.lock");
        if (Files.exists(lock, LinkOption.NOFOLLOW_LINKS)
                && (!Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS) || Files.size(lock) != 0))
            throw new IOException("unsupported import lock " + lock);
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS); var lease = channel.tryLock())
            {
            if (lease == null)
                throw new IOException("import already in progress " + target);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                {
                requireInventory(target, expected);
                check.run();
                forceTree(target, operations);
                operations.force(parent);
                operations.force(staging);
                requireInventory(target, expected);
                check.run();
                operations.step("retry-verified", target);
                return target;
                }
            Path stage = Files.createTempDirectory(staging, ".journal-import-");
            operations.step("stage-created", stage);
            populate.run(stage);
            requireInventory(stage, expected);
            forceTree(stage, operations);
            operations.force(staging);
            operations.step("forced", stage);
            check.run();
            requireInventory(stage, expected);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("destination appeared during import " + target);
            operations.step("before-publish", stage);
            // no fallback to a visible recursive copy or non-atomic move
            operations.move(stage, target);
            operations.step("after-publish", target);
            operations.force(parent);
            operations.step("publication-parent-forced", target);
            operations.force(staging);
            operations.step("parents-forced", target);
            requireInventory(target, expected);
            check.run();
            return target;
            }
        }

    private static void validateStore(Path store, int partitions) throws IOException
        {
        if (JournalRecoveryInventory.emptyPlaceholder(store))
            throw new IOException("unresolved empty or incomplete source " + store);
        JournalRecoveryGuard.validateRecoverySource(store, () -> {});
        if (JournalRecoveryGuard.readQuorum(store, partitions) != null)
            throw new IOException("historical ownership record requires separate recovery review " + store);
        Set<Binary> allowed = new TreeSet<>();
        for (String key : List.of("SEAL", "PARTITION_COUNT", "SERVICE_VERSION", "CACHES"))
            allowed.add(binary(key));
        Map<Binary, Binary> metadata = new TreeMap<>();
        JournalRecovery.iterateRecoveredEntries(store.resolve("extents/0000000000000000").toFile(), 0,
                (key, value) -> { metadata.put(key, value); return true; });
        if (!allowed.containsAll(metadata.keySet()) || !ExternalizableHelper.toBinary(
                String.valueOf(CachePersistenceHelper.PERSISTENCE_VERSION)).equals(metadata.get(binary("SERVICE_VERSION"))))
            throw new IOException("unsupported source metadata " + store);
        // require a cache value, not auxiliary registration-only state or inferred emptiness
        boolean[] populated = {false};
        try (var in = new DataInputStream(Files.newInputStream(store.resolve("extents.coh"))))
            {
            int count = in.readInt();
            for (int i = 0; i < count; i++)
                {
                long extent = in.readLong();
                if (extent > 0)
                    JournalRecovery.iterateRecoveredEntries(store.resolve("extents")
                            .resolve(String.format("%016d", extent)).toFile(), extent,
                            (key, value) -> { populated[0] = true; return false; });
                }
            }
        if (!populated[0])
            throw new IOException("unresolved empty source " + store);
        }

    private static void validateSnapshot(Path snapshot, Plan plan, Attestation attestation) throws IOException
        {
        for (int part = 0; part < count(plan, "partitions"); part++)
            {
            Path source = Path.of(value(plan, "selected." + part));
            Path store = snapshot.resolve(source.getFileName());
            validateStore(store, count(plan, "partitions"));
            JournalRecoveryGuard.fingerprints(store, () -> {});
            }
        requireInventory(snapshot, snapshotInventory(plan, attestation));
        }

    private static void revalidate(Plan plan) throws IOException
        {
        Plan current = prepare(value(plan, "identity"), count(plan, "partitions"),
                value(plan, "configuration.provenance"), value(plan, "binary.provenance"), sources(plan));
        if (!current.text().equals(plan.text()))
            throw new IOException("source plan changed; prepare and attest a new plan");
        }

    private static List<Source> sources(Plan plan) throws IOException
        {
        List<Source> roots = new ArrayList<>();
        int count = count(plan, "roots");
        if (count <= 0 || count > 1000000)
            throw new IOException("invalid root count");
        for (int i = 0; i < count; i++)
            {
            String role = value(plan, "root." + i + ".backup");
            if (!role.equals("true") && !role.equals("false"))
                throw new IOException("invalid source role");
            roots.add(new Source(Path.of(value(plan, "root." + i + ".path")), Boolean.parseBoolean(role)));
            }
        return roots;
        }

    private static Map<String, String> snapshotInventory(Plan plan, Attestation attestation) throws IOException
        {
        Map<String, String> result = new TreeMap<>();
        result.put("", "D");
        result.put("meta.properties", fileEntry(SNAPSHOT_METADATA));
        result.put("import.receipt", fileEntry(attestationText(attestation)));
        for (int part = 0; part < count(plan, "partitions"); part++)
            {
            Path selected = Path.of(value(plan, "selected." + part));
            boolean found = false;
            for (int i = 0; i < count(plan, "roots"); i++)
                if (selected.getParent().equals(Path.of(value(plan, "root." + i + ".path"))))
                    {
                    String guid = selected.getFileName().toString();
                    for (var entry : getInventory(plan.f_values, "root." + i + ".").entrySet())
                        if (entry.getKey().equals(guid) || entry.getKey().startsWith(guid + "/"))
                            result.put(entry.getKey(), entry.getValue());
                    found = true;
                    break;
                    }
            if (!found)
                throw new IOException("selection is outside declared inventory");
            }
        return result;
        }

    private static Map<String, String> bundleInventory(Plan plan, Attestation attestation) throws IOException
        {
        Map<String, String> result = new TreeMap<>();
        result.put("", "D");
        for (var entry : snapshotInventory(plan, attestation).entrySet())
            result.put(entry.getKey().isEmpty() ? "snapshot" : "snapshot/" + entry.getKey(), entry.getValue());
        result.put("plan.txt", fileEntry(plan.text()));
        result.put("attestation.txt", fileEntry(attestationText(attestation)));
        result.put("manifest.txt", fileEntry(encode(snapshotInventory(plan, attestation))));
        return result;
        }

    static Map<String, String> inventory(Path root) throws IOException
        {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("missing declared directory " + root);
        Map<String, String> result = new TreeMap<>();
        try (var paths = Files.walk(root))
            {
            for (Path path : paths.sorted().toList())
                {
                String name = root.relativize(path).toString().replace('\\', '/');
                if (Files.isSymbolicLink(path))
                    throw new IOException("symbolic link " + path);
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    result.put(name, "D");
                else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    {
                    MessageDigest digest = digest();
                    long size = 0;
                    try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS))
                        {
                        byte[] buffer = new byte[65536];
                        for (int n; (n = in.read(buffer)) >= 0;)
                            {
                            digest.update(buffer, 0, n);
                            size += n;
                            }
                        }
                    result.put(name, "F " + size + " " + HexFormat.of().formatHex(digest.digest()));
                    }
                else
                    throw new IOException("unsupported file type " + path);
                }
            }
        return result;
        }

    private static void requireInventory(Path root, Map<String, String> expected) throws IOException
        {
        if (!expected.equals(inventory(root)))
            throw new IOException("inventory mismatch " + root);
        }

    private static void putInventory(Map<String, String> result, String prefix, Map<String, String> inventory)
        {
        result.put(prefix + "entries", String.valueOf(inventory.size()));
        int i = 0;
        for (var entry : inventory.entrySet())
            {
            result.put(prefix + "entry." + i + ".path", entry.getKey());
            result.put(prefix + "entry." + i++ + ".contents", entry.getValue());
            }
        }

    private static Map<String, String> getInventory(Map<String, String> values, String prefix) throws IOException
        {
        Map<String, String> result = new TreeMap<>();
        int count;
        try { count = Integer.parseInt(values.get(prefix + "entries")); }
        catch (RuntimeException e) { throw new IOException("invalid inventory count", e); }
        if (count < 0 || count > 10000000)
            throw new IOException("invalid inventory count");
        for (int i = 0; i < count; i++)
            {
            String path = values.get(prefix + "entry." + i + ".path");
            String contents = values.get(prefix + "entry." + i + ".contents");
            if (path == null || contents == null || result.put(path, contents) != null)
                throw new IOException("invalid inventory entry");
            }
        return result;
        }

    private static void validateLocks(Path directory) throws IOException
        {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("unsupported lock directory " + directory);
        try (var files = Files.list(directory))
            {
            for (Path file : files.toList())
                {
                String name = file.getFileName().toString();
                if (!name.endsWith(".lck") || !GUIDHelper.validateGUID(name.substring(0, name.length() - 4))
                        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != 0)
                    throw new IOException("unsupported lock file " + file);
                }
            }
        }

    private static void copy(Path source, Path target, FileOperations operations) throws IOException
        {
        Files.createDirectory(target);
        copyContents(source, target, operations);
        }

    private static void copyContents(Path source, Path target, FileOperations operations) throws IOException
        {
        try (var paths = Files.walk(source))
            {
            for (Path path : paths.sorted().toList())
                {
                if (path.equals(source))
                    continue;
                Path destination = target.resolve(source.relativize(path));
                if (Files.isSymbolicLink(path))
                    throw new IOException("symbolic link during copy " + path);
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    Files.createDirectory(destination);
                else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    {
                    Files.copy(path, destination, LinkOption.NOFOLLOW_LINKS);
                    operations.step("file-copied", destination);
                    }
                else
                    throw new IOException("unsupported copy source " + path);
                }
            }
        }

    private static void writeText(Path path, String contents, FileOperations operations) throws IOException
        {
        byte[] bytes = contents.getBytes(StandardCharsets.UTF_8);
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))
            {
            operations.step("metadata-created:" + path.getFileName(), path);
            ByteBuffer first = ByteBuffer.wrap(bytes, 0, bytes.length / 2);
            while (first.hasRemaining()) channel.write(first);
            operations.step("metadata-partial:" + path.getFileName(), path);
            ByteBuffer remaining = ByteBuffer.wrap(bytes, bytes.length / 2, bytes.length - bytes.length / 2);
            while (remaining.hasRemaining()) channel.write(remaining);
            }
        operations.step("metadata-written:" + path.getFileName(), path);
        }

    private static void forceTree(Path root, FileOperations operations) throws IOException
        {
        try (var paths = Files.walk(root))
            {
            List<Path> all = paths.toList();
            for (Path path : all)
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    {
                    operations.force(path);
                    operations.step("file-forced", path);
                    }
            List<Path> directories = all.stream().filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder()).toList();
            operations.forceDirectories(directories);
            for (Path path : directories)
                operations.step("directory-forced", path);
            }
        }

    /** Package-private fault boundaries; production always uses the real operations. */
    static class FileOperations
        {
        void step(String name, Path path) throws IOException {}

        void preflight(Path parent, Path staging) throws IOException
            {
            if (WINDOWS)
                JournalVolumeDurability.force(List.of(parent, staging), WindowsJournalDurability.access());
            }

        void forceDirectories(List<Path> directories) throws IOException
            {
            if (WINDOWS)
                JournalVolumeDurability.force(directories, WindowsJournalDurability.access());
            else
                for (Path directory : directories)
                    force(directory);
            }

        void force(Path path) throws IOException
            {
            if (WINDOWS && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                {
                forceDirectories(List.of(path));
                return;
                }
            try (FileChannel channel = FileChannel.open(path, Files.isDirectory(path)
                    ? StandardOpenOption.READ : StandardOpenOption.WRITE))
                {
                channel.force(true);
                }
            }

        void move(Path from, Path to) throws IOException
            {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
            }

        private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
        }

    @FunctionalInterface
    private interface Action { void run(Path path) throws IOException; }
    @FunctionalInterface
    private interface CheckedAction { void run() throws IOException; }

    private static Path directory(Path path) throws IOException
        {
        Path absolute = path.toAbsolutePath().normalize();
        if (!Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS) || !absolute.equals(absolute.toRealPath()))
            throw new IOException("missing or aliased directory " + path);
        return absolute;
        }

    private static void disjoint(Path first, Path second) throws IOException
        {
        if (first.startsWith(second) || second.startsWith(first))
            throw new IOException("overlapping import paths " + first + " and " + second);
        }

    private static void validateAttestation(Plan plan, Attestation attestation) throws IOException
        {
        if (attestation == null || !plan.digest().equals(attestation.planDigest())
                || !ATTESTATION.equals(attestation.statement()))
            throw new IOException("explicit exact-plan attestation required");
        requireText(attestation.operator(), "operator identity");
        }

    private static String attestationText(Attestation attestation)
        {
        return encode(Map.of("plan.sha256", attestation.planDigest(), "operator", attestation.operator(),
                "statement", attestation.statement()));
        }

    private static void requireText(String value, String name) throws IOException
        {
        if (value == null || value.isBlank() || value.length() > 8192 || value.chars().anyMatch(Character::isISOControl))
            throw new IOException("invalid " + name);
        }

    private static void requireProvenance(String value) throws IOException
        {
        requireText(value, "source provenance");
        if (value.startsWith("sha256:") && value.substring(7).matches("[0-9a-f]{64}"))
            return;
        if (value.startsWith("unavailable:") && !value.substring(12).isBlank())
            return;
        throw new IOException("expected sha256:<digest> or unavailable:<observed identity and uncertainty>");
        }

    private static String value(Plan plan, String key) throws IOException
        {
        String value = plan.f_values.get(key);
        if (value == null)
            throw new IOException("missing plan field " + key);
        return value;
        }

    private static int count(Plan plan, String key) throws IOException
        {
        try { return Integer.parseInt(value(plan, key)); }
        catch (NumberFormatException e) { throw new IOException("invalid plan count " + key, e); }
        }

    private static String fileEntry(String contents)
        {
        byte[] bytes = contents.getBytes(StandardCharsets.UTF_8);
        return "F " + bytes.length + " " + hash(bytes);
        }

    private static Binary binary(String value)
        {
        return new Binary(value.getBytes(StandardCharsets.US_ASCII));
        }

    private static MessageDigest digest()
        {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        }

    private static String hash(byte[] bytes)
        {
        return HexFormat.of().formatHex(digest().digest(bytes));
        }

    private static String encode(Map<String, String> values)
        {
        StringBuilder result = new StringBuilder();
        new TreeMap<>(values).forEach((key, value) -> result.append(escape(key)).append('\t')
                .append(escape(value)).append('\n'));
        return result.toString();
        }

    private static String escape(String value)
        {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
        }

    private static String unescape(String value) throws IOException
        {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < value.length(); i++)
            {
            char ch = value.charAt(i);
            if (ch == '\\')
                {
                if (++i == value.length()) throw new IOException("incomplete escape");
                ch = switch (value.charAt(i))
                    {
                    case '\\' -> '\\'; case 't' -> '\t'; case 'n' -> '\n'; case 'r' -> '\r';
                    default -> throw new IOException("unsupported escape");
                    };
                }
            result.append(ch);
            }
        return result.toString();
        }

    private static Map<String, String> decode(String text) throws IOException
        {
        Map<String, String> result = new HashMap<>();
        for (String line : text.split("\n"))
            {
            String[] fields = line.split("\t", -1);
            if (fields.length != 2 || result.put(unescape(fields[0]), unescape(fields[1])) != null)
                throw new IOException("invalid or duplicate plan field");
            }
        if (!encode(result).equals(text))
            throw new IOException("noncanonical plan");
        return result;
        }

    /**
     * Offline command-line entry point. No command starts a service or infers
     * operator authority. The attestation argument must be the full statement.
     *
     * @param args prepare plan identity count configProvenance binaryProvenance primary:path|backup:path ...;
     *             publish plan digest operator statement bundle staging;
     *             install plan digest operator statement bundle snapshot staging
     * @throws IOException on refusal; a failed publication can have an uncertain outcome
     */
    public static void main(String[] args) throws IOException
        {
        if (args.length >= 7 && args[0].equals("prepare"))
            {
            List<Source> sources = new ArrayList<>();
            for (int i = 6; i < args.length; i++)
                {
                int split = args[i].indexOf(':');
                if (split < 0 || !(args[i].startsWith("primary:") || args[i].startsWith("backup:")))
                    throw new IOException("expected primary:path or backup:path");
                sources.add(new Source(Path.of(args[i].substring(split + 1)), args[i].startsWith("backup:")));
                }
            int parts;
            try { parts = Integer.parseInt(args[3]); }
            catch (NumberFormatException e) { throw new IOException("invalid partition count", e); }
            Plan plan = prepare(args[2], parts, args[4], args[5], sources);
            plan.write(Path.of(args[1]));
            System.out.println("PLAN_REQUIRES_ATTESTATION " + plan.digest());
            }
        else if (args.length == 7 && args[0].equals("publish"))
            {
            Plan plan = Plan.read(Path.of(args[1]));
            Path result = publish(plan, new Attestation(args[2], args[3], args[4]), Path.of(args[5]), Path.of(args[6]));
            System.out.println("BUNDLE_VERIFIED " + result + " " + plan.digest());
            }
        else if (args.length == 8 && args[0].equals("install"))
            {
            Plan plan = Plan.read(Path.of(args[1]));
            Path result = install(plan, new Attestation(args[2], args[3], args[4]),
                    Path.of(args[5]), Path.of(args[6]), Path.of(args[7]));
            System.out.println("SNAPSHOT_INSTALLED_TARGET_MUST_REMAIN_OFFLINE " + result + " " + plan.digest());
            }
        else
            throw new IOException("Usage: prepare plan identity count configProvenance binaryProvenance primary:path|backup:path ...; "
                    + "publish plan digest operator statement bundle staging; "
                    + "install plan digest operator statement bundle snapshot staging");
        }

    private JournalLegacyImporter() {}

    private static final String SNAPSHOT_METADATA = "implementation.version=0\nstorage.format=JOURNAL\n"
            + "storage.version=0\nsnapshot.sparse=false\n";
    }
