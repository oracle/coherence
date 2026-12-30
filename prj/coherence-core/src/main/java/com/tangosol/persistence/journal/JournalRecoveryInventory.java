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
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * Strict physical inventory validation used by the live-service readiness preflight.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
final class JournalRecoveryInventory
    {
    public static Map<String, String> manifest(Collection<JournalRecoveryReadiness.Roots> roots) throws IOException
        {
        var result = new TreeMap<String, String>();
        for (var pair : roots)
            for (Path root : List.of(pair.active(), pair.backup()))
                {
                if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("missing declared root " + root);
                try (var paths = Files.walk(root))
                    {
                    for (Path path : paths.sorted().toList())
                        {
                        if (Files.isSymbolicLink(path))
                            throw new IOException("symbolic link in inventory " + path);
                        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                            result.put(path.toString() + "/", "");
                        else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                            {
                            try
                                {
                                var digest = java.security.MessageDigest.getInstance("SHA-256");
                                try (var in = Files.newInputStream(path))
                                    {
                                    byte[] buf = new byte[65536];
                                    for (int n; (n = in.read(buf)) >= 0;)
                                        digest.update(buf, 0, n);
                                    }
                                result.put(path.toString(), HexFormat.of().formatHex(digest.digest()));
                                } catch (java.security.NoSuchAlgorithmException e)
                                {
                                throw new AssertionError(e);
                                }
                            } else
                            throw new IOException("unsupported inventory entry " + path);
                        }
                    }
                }
        return result;
        }

    public static Map<Integer, Set<Path>> validate(Collection<JournalRecoveryReadiness.Roots> roots, int[] versions)
            throws IOException
        {
        int count = versions.length;
        var inventories = new TreeMap<Integer, List<JournalRecoveryGuard.Candidate>>();
        Map<Integer, Set<Path>> populated = new TreeMap<>();
        int member = 0;
        for (var pair : roots)
            {
            var candidates = new ArrayList<JournalRecoveryGuard.Candidate>();
            inventories.put(++member, candidates);
            for (boolean backup : new boolean[] { false, true })
                {
                Path root = backup ? pair.backup() : pair.active();
                if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("missing declared root " + root);
                try (var paths = Files.list(root))
                    {
                    for (Path store : paths.sorted().toList())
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
                        if (part < 0 || part >= count)
                            throw new IOException("out-of-range partition " + store);
                        if (GUIDHelper.getVersion(guid) > (long) versions[part] + (backup ? 1 : 0))
                            throw new IOException("store generation is newer than live ownership: " + store);
                        if (emptyPlaceholder(store))
                            continue;
                        populated.computeIfAbsent(part, ignored -> new HashSet<>()).add(store);
                        JournalRecoveryGuard.validateRecoverySource(store, () ->
                            {
                            });
                        JournalRecoveryGuard.readQuorum(store, count);
                        var fingerprint = JournalRecoveryGuard.fingerprints(store, () ->
                            {
                            });
                        candidates.add(new JournalRecoveryGuard.Candidate(guid, backup, fingerprint.replicated(),
                                fingerprint.registrations()));
                        }
                    }
                }
            }
        var parts = new PartitionSet(count);
        parts.fill();
        String refusal = JournalRecoveryGuard.refusal(inventories,
                inventories.keySet().stream().mapToInt(Integer::intValue).toArray(), parts);
        if (refusal != null)
            throw new IOException(refusal);
        return populated;
        }

    /**
     * Prove the exact seal-only shape produced for a recovered empty primary.
     * The caller has already validated this source and must bind it to current
     * live primary ownership. This does not classify retained copies as empty.
     */
    static boolean sealedEmptyPrimary(Path store, int count) throws IOException
        {
        try (var table = new DataInputStream(Files.newInputStream(store.resolve("extents.coh"))))
            {
            if (table.readInt() != 1 || table.readLong() != 0 || table.read() != -1)
                return false;
            }
        Map<Binary, Binary> actual = new TreeMap<>();
        JournalRecovery.iterateRecoveredEntries(store.resolve("extents/0000000000000000").toFile(), 0,
                (key, value) ->
                    {
                    actual.put(key, value);
                    return true;
                    });
        Binary seal = new Binary("SEAL".getBytes(StandardCharsets.US_ASCII));
        return actual.equals(Map.of(seal, seal,
                new Binary("PARTITION_COUNT".getBytes(StandardCharsets.US_ASCII)),
                ExternalizableHelper.toBinary(count),
                new Binary("SERVICE_VERSION".getBytes(StandardCharsets.US_ASCII)),
                ExternalizableHelper.toBinary(String.valueOf(CachePersistenceHelper.PERSISTENCE_VERSION))));
        }

    static void validateLocks(Path root) throws IOException
        {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("unsupported lock entry " + root);
        try (var paths = Files.list(root))
            {
            for (Path file : paths.toList())
                {
                String name = file.getFileName().toString();
                boolean known = JournalDirectoryLock.FILE_NAME.equals(name)
                        || name.endsWith(".lck") && GUIDHelper.validateGUID(name.substring(0, name.length() - 4));
                if (!known || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != 0)
                    throw new IOException("unsupported lock file " + file);
                }
            }
        }

    static boolean emptyPlaceholder(Path store) throws IOException
        {
        return emptyPlaceholder(store, true);
        }

    static boolean emptyPlaceholder(Path store, boolean allowFramed) throws IOException
        {
        // construction creates a bare GUID directory before the store is opened
        try (var children = Files.list(store))
            {
            if (children.findAny().isEmpty())
                return true;
            }
        if (!Files.isRegularFile(store.resolve("meta.properties"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("nonempty store lacks metadata " + store);
        try (var paths = Files.walk(store))
            {
            for (Path path : paths.toList())
                {
                if (path.equals(store))
                    continue;
                String relative = store.relativize(path).toString().replace('\\', '/');
                if (Files.isSymbolicLink(path))
                    throw new IOException("symbolic link in store " + path);
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    {
                    if (!relative.matches("extents(?:/-?[0-9]+)?"))
                        throw new IOException("unsupported store directory " + path);
                    } else if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !relative.matches(
                            "meta\\.properties|extents\\.coh|extents/-?[0-9]+/(?:checkpoint\\.coh|journal-[0-9]+\\.coh)"))
                    throw new IOException("unsupported store file " + path);
                }
            }
        Properties props = new Properties();
        try (var in = Files.newInputStream(store.resolve("meta.properties")))
            {
            props.load(in);
            }
        Properties expected = new Properties();
        expected.setProperty("storage.format", "JOURNAL");
        expected.setProperty("storage.version", "0");
        expected.setProperty("implementation.version", "0");
        boolean framed = allowFramed && JournalFormat.requiresCodec(props);
        if (framed)
            JournalFormat.setReaderRequirements(expected);
        if (!props.equals(expected))
            throw new IOException("unsupported store metadata " + store);
        Path table = store.resolve("extents.coh");
        Set<Long> referenced = new HashSet<>();
        if (Files.exists(table))
            {
            try (var in = new DataInputStream(Files.newInputStream(table)))
                {
                int count = in.readInt();
                if (count < 0 || count > 1000000)
                    throw new IOException("invalid extent count " + store);
                for (int i = 0; i < count; i++)
                    if (!referenced.add(in.readLong()))
                        throw new IOException("duplicate extent " + store);
                if (in.read() != -1)
                    throw new IOException("trailing extent table " + store);
                }
            }
        Path extents = store.resolve("extents");
        if (Files.exists(extents))
            try (var paths = Files.list(extents))
                {
                for (Path extent : paths.toList())
                    {
                    String name = extent.getFileName().toString();
                    long id;
                    try
                        {
                        id = Long.parseLong(name);
                        } catch (NumberFormatException e)
                        {
                        throw new IOException("invalid extent directory " + extent, e);
                        }
                    if (!name.equals(String.format("%016d", id)) || !referenced.contains(id))
                        throw new IOException("unreferenced extent contents " + extent);
                    }
                }
        if (framed)
            {
            JournalPersistenceManager.checkReaderRequirements(props);
            if (referenced.isEmpty())
                throw new IOException("missing extents in compressed journal " + store);
            }
        return referenced.isEmpty();
        }
    }
