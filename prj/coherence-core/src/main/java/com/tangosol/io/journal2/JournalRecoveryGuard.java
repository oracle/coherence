/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.journal2;

import com.oracle.coherence.persistence.PersistentStoreInfo;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.WriteBuffer;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * Read-only evidence for detecting ambiguous journal recovery generations.
 * Equality is evidence of agreement, not proof that a copy is the newest.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class JournalRecoveryGuard
    {
    /**
     * Collect every populated local candidate before ordinary inventory pruning.
     * No persistent store is opened, rewritten, or deleted.
     *
     * @param root       manager data directory
     * @param stores     unpruned inventory
     * @param parts      requested orphaned partitions
     * @param backup     whether this is a backup inventory
     * @param heartbeat  guardian heartbeat during potentially lengthy reads
     * @return the candidate evidence, including unverifiable candidates
     */
    public static List<Candidate> collect(File root, PersistentStoreInfo[] stores,
            PartitionSet parts, boolean backup, Runnable heartbeat)
        {
        return collect(root, stores, parts, backup, heartbeat, null);
        }

    /**
     * Collect evidence for an explicitly negotiated stored-value comparison.
     * Disagreement requires a fresh logical round before deciding whether
     * representations differ or the values really conflict.
     *
     * @param root       manager data directory
     * @param stores     unpruned inventory
     * @param parts      requested orphaned partitions
     * @param backup     whether this is a backup inventory
     * @param heartbeat  guardian heartbeat
     * @param logical    partitions requiring logical comparison, or null for all
     * @return unpruned evidence including unverifiable candidates
     */
    public static List<Candidate> collect(File root, PersistentStoreInfo[] stores,
            PartitionSet parts, boolean backup, Runnable heartbeat, PartitionSet logical)
        {
        List<Candidate> result = new ArrayList<>();
        for (PersistentStoreInfo store : stores)
            {
            String guid = store.getId();
            if (!store.isEmpty() && parts.contains(GUIDHelper.getPartition(guid)))
                {
                Binary fingerprint = null;
                Binary registrations = null;
                try
                    {
                    Path path = root.toPath().resolve(guid);
                    if (hasUnreadableExtentTable(path))
                        {
                        // The normal open must fail before exposing data. Keep its ordinary
                        // inventory entry so failure/retry can select a healthy remote copy.
                        heartbeat.run();
                        continue;
                        }
                    boolean stored = logical != null && !logical.contains(GUIDHelper.getPartition(guid));
                    Fingerprints contents = fingerprints(path, heartbeat, stored);
                    fingerprint = contents.replicated();
                    registrations = contents.registrations();
                    }
                catch (InvalidRecoverySourceException e)
                    {
                    // worker-side preflight rejects this source before mutable open
                    heartbeat.run();
                    continue;
                    }
                catch (IOException | RuntimeException e)
                    {
                    // keep the candidate: inability to verify is not evidence of equality
                    }
                result.add(new Candidate(guid, backup, fingerprint, registrations));
                heartbeat.run();
                }
            }
        return result;
        }

    /**
     * Compare the newest populated primary and backup generations independently.
     * Backup GUID versions are not interchangeable with primary versions. This
     * also detects divergence when a missing member hides an equal-version tie.
     * Lower generations within each role retain ordinary recovery ordering;
     * empty placeholders remain subject to quorum policy.
     *
     * @param inventories  evidence by responding storage member id
     * @param members      current storage member ids
     * @param parts        requested orphaned partitions
     * @return a diagnostic on refusal, or null
     */
    public static String refusal(Map<Integer, List<Candidate>> inventories, int[] members, PartitionSet parts)
        {
        return refusal(inventories, members, parts, null);
        }

    /**
     * Identify only replicated-data disagreements for a fresh logical poll.
     * Missing evidence and conflicting authoritative registrations cannot
     * be resolved by expanding a different representation.
     *
     * @param inventories  evidence by responding storage member
     * @param members      current storage members
     * @param parts        requested orphan partitions
     * @return partitions requiring logical comparison
     */
    public static PartitionSet logicalComparisons(Map<Integer, List<Candidate>> inventories, int[] members,
            PartitionSet parts)
        {
        PartitionSet logical = new PartitionSet(parts.getPartitionCount());
        refusal(inventories, members, parts, logical);
        return logical;
        }

    private static String refusal(Map<Integer, List<Candidate>> inventories, int[] members,
            PartitionSet parts, PartitionSet logical)
        {
        Map<Integer, List<Candidate>> newest = new TreeMap<>();
        for (int member : members)
            {
            List<Candidate> inventory = inventories.get(member);
            if (inventory == null)
                return "missing unpruned journal evidence from member " + member;
            for (Candidate candidate : inventory)
                {
                int part = GUIDHelper.getPartition(candidate.guid());
                if (part >= parts.getPartitionCount() || !parts.contains(part))
                    continue;
                int generation = part * 2 + (candidate.backup() ? 1 : 0);
                List<Candidate> current = newest.computeIfAbsent(generation, ignored -> new ArrayList<>());
                long version = GUIDHelper.getVersion(candidate.guid());
                if (!current.isEmpty() && version > GUIDHelper.getVersion(current.getFirst().guid()))
                    current.clear();
                if (current.isEmpty() || version == GUIDHelper.getVersion(current.getFirst().guid()))
                    current.add(candidate);
                }
            }
        Map<Integer, List<Candidate>> byPartition = new TreeMap<>();
        newest.forEach((generation, copies) -> byPartition.computeIfAbsent(generation / 2,
                ignored -> new ArrayList<>()).addAll(copies));
        Map<Integer, List<String>> conflicts = new TreeMap<>();
        for (var entry : byPartition.entrySet())
            {
            List<Candidate> copies = entry.getValue();
            if (copies.size() < 2)
                continue;
            Binary first = copies.getFirst().fingerprint();
            if (first == null || copies.stream().anyMatch(c -> !first.equals(c.fingerprint())))
                {
                if (logical != null && copies.stream().allMatch(c -> c.fingerprint() != null))
                    {
                    logical.add(entry.getKey());
                    }
                conflicts.put(entry.getKey(), copies.stream().map(Candidate::guid).toList());
                continue;
                }

            // Global registrations were historically persisted only to primaries.
            // They must agree among primary candidates; backup disagreement cannot
            // override an available primary, including a primary with no registrations.
            List<Candidate> authorities = copies.stream().filter(c -> !c.backup()).toList();
            if (authorities.isEmpty())
                authorities = copies;
            Binary registrations = authorities.getFirst().registrations();
            if (registrations == null || authorities.stream().anyMatch(c ->
                    !registrations.equals(c.registrations())))
                conflicts.put(entry.getKey(), authorities.stream().map(Candidate::guid).toList());
            }
        return conflicts.isEmpty() ? null : "conflicting or unverifiable newest primary/backup copies " + conflicts;
        }

    /**
     * Write a bounded primitive-only evidence trailer.
     *
     * @param output      the message output
     * @param candidates  the evidence
     * @throws IOException on encoding failure
     */
    public static void write(WriteBuffer.BufferOutput output, List<Candidate> candidates) throws IOException
        {
        output.writeInt(MAGIC);
        output.writeByte(1);
        output.writeInt(candidates.size());
        for (Candidate candidate : candidates)
            {
            output.writeUTF(candidate.guid());
            output.writeBoolean(candidate.backup());
            for (Binary fingerprint : new Binary[]{candidate.fingerprint(), candidate.registrations()})
                {
                output.writeBoolean(fingerprint != null);
                if (fingerprint != null)
                    output.write(fingerprint.toByteArray());
                }
            }
        }

    /**
     * Read the optional evidence trailer. Absence is not an empty inventory.
     *
     * @param input  the message input
     * @return evidence, or null for a peer without this extension
     * @throws IOException on malformed evidence
     */
    public static List<Candidate> read(ReadBuffer.BufferInput input) throws IOException
        {
        if (input.available() == 0)
            return null;
        if (input.available() < 9 || input.readInt() != MAGIC || input.readUnsignedByte() != 1)
            throw new IOException("invalid journal recovery evidence header");
        int count = input.readInt();
        if (count < 0 || count > 1000000 || count > input.available() / 4)
            throw new IOException("invalid journal recovery evidence count");
        List<Candidate> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
            {
            String guid = input.readUTF();
            if (!GUIDHelper.validateGUID(guid))
                throw new IOException("invalid journal recovery GUID");
            try
                {
                GUIDHelper.getPartition(guid);
                GUIDHelper.getVersion(guid);
                }
            catch (NumberFormatException e)
                {
                throw new IOException("out-of-range journal recovery GUID", e);
                }
            boolean backup = input.readBoolean();
            Binary[] fingerprints = new Binary[2];
            for (int j = 0; j < fingerprints.length; j++)
                {
                if (input.readBoolean())
                    {
                    byte[] bytes = new byte[32];
                    input.readFully(bytes);
                    fingerprints[j] = new Binary(bytes);
                    }
                }
            result.add(new Candidate(guid, backup, fingerprints[0], fingerprints[1]));
            }
        if (input.available() != 0)
            throw new IOException("trailing journal recovery evidence bytes");
        return result;
        }

    /**
     * Read quorum evidence without opening a mutable journal store.
     *
     * @param store  the store directory
     * @param parts  expected partition count
     * @return quorum bytes, or null
     * @throws IOException on invalid metadata
     */
    public static Binary readQuorum(Path store, int parts) throws IOException
        {
        Map<Binary, Binary> metadata = readExtent(store, 0, () -> {});
        if (!binary("SEAL").equals(metadata.get(binary("SEAL")))
                || !ExternalizableHelper.toBinary(parts).equals(metadata.get(binary("PARTITION_COUNT"))))
            throw new IOException("unsealed or incompatible journal quorum store");
        return metadata.get(binary("QUORUM"));
        }

    /**
     * Produce a canonical content fingerprint without application deserialization.
     * Only one extent's key/digest map is retained at a time.
     *
     * @param store      the stopped orphan store
     * @param heartbeat  guardian heartbeat
     * @return the fingerprint
     * @throws IOException on unsealed or unverifiable data
     */
    public static Binary fingerprint(Path store, Runnable heartbeat) throws IOException
        {
        Fingerprints contents = fingerprints(store, heartbeat);
        MessageDigest digest = digest();
        digest.update(contents.replicated().toByteArray());
        digest.update(contents.registrations().toByteArray());
        return new Binary(digest.digest());
        }

    /**
     * Compare replicated contents separately from primary-authoritative global
     * registrations. Per-partition state remains part of replica agreement;
     * the guard must not assume the recovery worker will discard it.
     *
     * @param store      the store directory
     * @param heartbeat  periodic heartbeat
     * @return canonical fingerprints for both classes of persisted contents
     * @throws IOException on unsupported or invalid contents
     */
    public static Fingerprints fingerprints(Path store, Runnable heartbeat) throws IOException
        {
        return fingerprints(store, heartbeat, false);
        }

    private static Fingerprints fingerprints(Path store, Runnable heartbeat, boolean stored) throws IOException
        {
        Set<Long> extents = readExtents(store);
        Map<Binary, Binary> metadata = readSealedMetadata(store, heartbeat);
        Map<String, Long> caches = new TreeMap<>();
        Binary names = metadata.remove(binary("CACHES"));
        if (names != null)
            {
            var in = names.getBufferInput();
            int count = in.readInt();
            Set<Long> ids = new java.util.HashSet<>();
            if (count < 0 || count > 1000000)
                throw new IOException("invalid cache count");
            for (int i = 0; i < count; i++)
                {
                long id = in.readLong();
                String name = in.readSafeUTF();
                if (id <= 0 || id > Long.MAX_VALUE - CachePersistenceHelper.RESERVED_META_EXTENTS
                        || name == null || !ids.add(id) || caches.put(name, id) != null)
                    throw new IOException("invalid cache names");
                }
            if (in.available() != 0)
                throw new IOException("trailing cache names");
            }
        Set<Long> cacheIds = new java.util.HashSet<>(caches.values());
        metadata.remove(binary("QUORUM"));
        MessageDigest replicated = digest();
        MessageDigest registrations = digest();
        try (var data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), replicated));
             var global = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), registrations)))
            {
            writeMap(data, metadata);
            for (var cache : caches.entrySet())
                {
                long cacheId = cache.getValue();
                Binary name = new Binary(cache.getKey().getBytes(StandardCharsets.UTF_8));
                Map<Binary, Binary> values = Map.of();
                if (extents.remove(cacheId))
                    {
                    values = stored ? storedDigests(store, cacheId, heartbeat)
                                    : readDigests(store, cacheId, heartbeat);
                    }
                // empty named extents and lazily unallocated caches are equivalent
                writeExtent(data, name, -1, values);
                for (int kind = 0; kind < CachePersistenceHelper.RESERVED_META_EXTENTS; kind++)
                    {
                    long id = -cacheId - kind;
                    if (!extents.remove(id))
                        continue;
                    Map<Binary, Binary> entries = readDigests(store, id, heartbeat);
                    if (entries.isEmpty())
                        continue;
                    if (kind > 5)
                        throw new IOException("unsupported auxiliary extent " + id);
                    Map<Binary, Binary> normalized = normalizeMetadata(entries, cacheId, kind, cacheIds);
                    writeExtent(kind >= 2 && kind <= 4 ? global : data, name, kind, normalized);
                    }
                }
            data.writeBoolean(false);
            global.writeBoolean(false);
            extents.remove(0L);
            if (!extents.isEmpty())
                throw new IOException("unnamed journal extents " + extents);
            }
        return new Fingerprints(new Binary(replicated.digest()), new Binary(registrations.digest()));
        }

    private static void writeExtent(DataOutputStream out, Binary name, int kind,
            Map<Binary, Binary> entries) throws IOException
        {
        if (!entries.isEmpty())
            {
            out.writeBoolean(true);
            writeBinary(out, name);
            out.writeInt(kind);
            writeMap(out, entries);
            }
        }

    private static Map<Binary, Binary> normalizeMetadata(Map<Binary, Binary> entries,
            long cacheId, int kind, Set<Long> cacheIds) throws IOException
        {
        Map<Binary, Binary> normalized = new TreeMap<>();
        // listeners prefix the cache id with a member id; locks also include a thread id
        int offset = kind == 0 ? 9 : kind == 1 ? 17 : 1;
        for (var entry : entries.entrySet())
            {
            Binary key = entry.getKey();
            if (key.length() < offset + Long.BYTES || (key.byteAt(0) & 0xff) != kind)
                throw new IOException("invalid auxiliary registration key");
            var input = key.getBufferInput();
            input.setOffset(offset);
            long registeredId = input.readLong();
            if (registeredId != cacheId)
                {
                if (cacheIds.contains(registeredId))
                    throw new IOException("auxiliary registration belongs to another named cache");
                // Recovery moves extents without rewriting registration keys. The
                // visitor ignores old keys whose cache id no longer has a name.
                continue;
                }
            byte[] bytes = key.toByteArray();
            Arrays.fill(bytes, offset, offset + Long.BYTES, (byte) 0);
            if (normalized.put(new Binary(bytes), entry.getValue()) != null)
                throw new IOException("duplicate auxiliary registration");
            }
        return normalized;
        }

    /**
     * Validate an orphan journal recovery source before opening it for mutation.
     * An unsealed store or malformed record must fail recovery, never silently
     * contribute a partial image. This preflight is paired with evidence
     * collection's exclusion of sources that are provably rejected here.
     *
     * @param store      the stopped source store
     * @param heartbeat  guardian heartbeat
     * @throws IOException if the source cannot be recovered safely
     */
    public static void validateRecoverySource(Path store, Runnable heartbeat) throws IOException
        {
        Set<Long> extents = readExtents(store);
        readSealedMetadata(store, heartbeat);
        for (long id : extents)
            if (id > 0)
                JournalRecovery.scanValidated(extentDirectory(store, id), heartbeat, null);
            else if (id < 0)
                validateExtent(store, id, heartbeat);
        }

    private static Set<Long> readExtents(Path store) throws IOException
        {
        validateStoreMetadata(store);
        Properties properties = new Properties();
        try (var in = Files.newInputStream(store.resolve("meta.properties")))
            {
            properties.load(in);
            }
        if (!"JOURNAL".equals(properties.getProperty("storage.format"))
                || !"0".equals(properties.getProperty("storage.version")))
            throw new IOException("unsupported journal format");
        JournalPersistenceManager.checkReaderRequirements(properties);
        Set<Long> extents = new java.util.TreeSet<>();
        try (var in = new DataInputStream(Files.newInputStream(store.resolve("extents.coh"))))
            {
            int count = in.readInt();
            if (count < 0 || count > 1000000)
                throw new IOException("invalid extent count");
            for (int i = 0; i < count; i++)
                if (!extents.add(in.readLong()))
                    throw new IOException("duplicate extent");
            if (in.read() != -1 || !extents.contains(0L))
                throw new IOException("invalid extent table");
            }
        return extents;
        }

    private static Map<Binary, Binary> readSealedMetadata(Path store, Runnable heartbeat) throws IOException
        {
        Map<Binary, Binary> metadata = readExtent(store, 0, heartbeat);
        if (!binary("SEAL").equals(metadata.get(binary("SEAL"))))
            throw new InvalidRecoverySourceException("unsealed journal store");
        if (!metadata.containsKey(binary("PARTITION_COUNT")) || !metadata.containsKey(binary("SERVICE_VERSION")))
            throw new IOException("incomplete journal metadata");
        return metadata;
        }

    /**
     * Detect only extent tables that JournalPersistentStore cannot open: a
     * negative count or a truncated count/identifier list. Missing store
     * metadata is rejected by the worker-side preflight. Missing extent tables,
     * general I/O failures and unsupported metadata remain unknown.
     */
    private static boolean hasUnreadableExtentTable(Path store) throws IOException
        {
        validateStoreMetadata(store);
        Path table = store.resolve("extents.coh");
        long size = Files.size(table);
        if (size < Integer.BYTES)
            return true;
        try (var in = new DataInputStream(Files.newInputStream(table)))
            {
            int count = in.readInt();
            return count < 0 || count > (size - Integer.BYTES) / Long.BYTES;
            }
        }

    /**
     * Reject an incomplete store before either evidence collection or mutable
     * recovery. A temporary metadata file is not a published store. Require
     * positive evidence of absence: inability to check a file is not absence.
     */
    private static void validateStoreMetadata(Path store) throws IOException
        {
        if (Files.notExists(store.resolve("meta.properties")))
            throw new InvalidRecoverySourceException("missing journal store file: meta.properties");
        }

    /**
     * Hash live values while checking every physical record, even obsolete
     * checkpoint records. The borrowed input never escapes the scan. A raw
     * value may contain exactly the same bytes as an encoded frame. Keep the
     * existing 32-byte raw digest and use a distinct length for a typed frame.
     */
    private static Map<Binary, Binary> storedDigests(Path store, long id, Runnable heartbeat) throws IOException
        {
        Map<Binary, Binary> values = new TreeMap<>();
        MessageDigest digest = digest();
        try
            {
            JournalRecovery.scanValidated(extentDirectory(store, id), heartbeat, (entry, bytes, start) ->
                {
                Binary key = entry.getKey();
                switch (entry.getType())
                    {
                    case JournalEntry.TYPE_STORE, JournalEntry.TYPE_STORE_COMPRESSED ->
                        {
                        digest.update(bytes, start + JournalEntry.computeValueOffset(key.length()), entry.getValueLength());
                        byte[] hash = digest.digest();
                        if (entry.getType() == JournalEntry.TYPE_STORE_COMPRESSED)
                            {
                            hash = Arrays.copyOf(hash, hash.length + 1);
                            hash[hash.length - 1] = JournalEntry.TYPE_STORE_COMPRESSED;
                            }
                        values.put(key, new Binary(hash));
                        }
                    case JournalEntry.TYPE_ERASE -> values.remove(key);
                    case JournalEntry.TYPE_ERASE_EXTENT -> values.clear();
                    default -> throw new IOException("unknown journal mutation");
                    }
                });
            return values;
            }
        catch (JournalUtils.InvalidRecordException e)
            {
            throw new InvalidRecoverySourceException(e.getMessage());
            }
        }

    private static Map<Binary, Binary> readDigests(Path store, long id, Runnable heartbeat) throws IOException
        {
        return readExtent(store, id, heartbeat, true);
        }

    private static Map<Binary, Binary> readExtent(Path store, long id, Runnable heartbeat) throws IOException
        {
        return readExtent(store, id, heartbeat, false);
        }

    private static Map<Binary, Binary> readExtent(Path store, long id, Runnable heartbeat, boolean hashed) throws IOException
        {
        File extent = validateExtent(store, id, heartbeat);
        Map<Binary, Binary> values = new TreeMap<>();
        // compare logical bytes even if one copy stored the value without compression
        JournalRecovery.iterateRecoveredEntries(extent, id, false, (key, value) ->
            {
            heartbeat.run();
            values.put(key, hashed ? new Binary(digest().digest(value.toByteArray())) : value);
            return true;
            });
        return values;
        }

    private static File extentDirectory(Path store, long id) throws IOException
        {
        File extent = store.resolve("extents").resolve(String.format("%016d", id)).toFile();
        if (!extent.isDirectory())
            {
            // Promotion can move an extent before retiring the source store.
            // This source is necessarily rejected by the same worker preflight;
            // never reinterpret the missing extent as an empty one.
            if (Files.notExists(extent.toPath()))
                throw new InvalidRecoverySourceException("missing journal extent");
            throw new IOException("unreadable journal extent");
            }
        return extent;
        }

    private static File validateExtent(Path store, long id, Runnable heartbeat) throws IOException
        {
        File extent = extentDirectory(store, id);
        File checkpoint = new File(extent, "checkpoint.coh");
        if (checkpoint.exists())
            CheckpointFile.read(checkpoint, (key, ticket) -> heartbeat.run());
        try
            {
            for (int file : JournalUtils.discoverFileIds(extent))
                {
                JournalUtils.scanFile(JournalUtils.toJournalFile(extent, file), file, 0L, false, true,
                        (fid, offset, entry) ->
                            {
                            heartbeat.run();
                            if (!entry.isValid())
                                throw new UncheckedIOException(new InvalidRecoverySourceException(
                                        "invalid journal record: extent=" + id + ", file=" + fid + ", offset=" + offset));
                            return true;
                            });
                }
            return extent;
            }
        catch (JournalUtils.InvalidRecordException e)
            {
            throw new InvalidRecoverySourceException(e.getMessage());
            }
        catch (UncheckedIOException e)
            {
            throw e.getCause();
            }
        }

    /**
     * A source that the worker-side preflight necessarily rejects before open.
     */
    private static class InvalidRecoverySourceException extends IOException
        {
        InvalidRecoverySourceException(String message)
            {
            super(message);
            }
        }

    private static void writeMap(DataOutputStream out, Map<Binary, Binary> map) throws IOException
        {
        out.writeInt(map.size());
        for (var entry : map.entrySet())
            {
            writeBinary(out, entry.getKey());
            writeBinary(out, entry.getValue());
            }
        }

    private static void writeBinary(DataOutputStream out, Binary value) throws IOException
        {
        out.writeInt(value.length());
        out.write(value.toByteArray());
        }

    private static Binary binary(String text)
        {
        return new Binary(text.getBytes(StandardCharsets.US_ASCII));
        }

    private static MessageDigest digest()
        {
        try
            {
            return MessageDigest.getInstance("SHA-256");
            }
        catch (NoSuchAlgorithmException e)
            {
            throw new IllegalStateException(e);
            }
        }

    /**
     * One populated physical copy. A null fingerprint means unverifiable.
     *
     * @param guid         the persistent store GUID
     * @param backup       whether the physical copy is a backup
     * @param fingerprint    canonical replicated contents, or null
     * @param registrations  canonical global registrations, or null
     */
    public record Candidate(String guid, boolean backup, Binary fingerprint, Binary registrations)
        {
        /** Construct evidence using the same digest for both content classes. */
        public Candidate(String guid, boolean backup, Binary fingerprint)
            {
            this(guid, backup, fingerprint, fingerprint);
            }

        /** Construct primary evidence. */
        public Candidate(String guid, Binary fingerprint)
            {
            this(guid, false, fingerprint);
            }
        }

    /**
     * Canonical contents separated by their replication contract.
     *
     * @param replicated     entry data and replicated metadata
     * @param registrations  global indexes, triggers and continuous definitions
     */
    public record Fingerprints(Binary replicated, Binary registrations) {}

    private static final int MAGIC = 0x4a524731;

    private JournalRecoveryGuard() {}
    }
