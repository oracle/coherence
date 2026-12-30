/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.JournalRecovery;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.util.Binary;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;

import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Offline export of a stopped Unified Persistence Journal manager to fresh
 * version zero stores. Run once for each active and backup service directory.
 * Keep the service stopped until all directories have been converted.
 * Use an earlier build with the journal recovery guard, and configure
 * recover-quorum to require the complete set of restored storage members.
 * Dynamic recovery can select a stale local store before the current owner
 * joins. A full quorum alone cannot protect against conflicting copies
 * on releases that lack the recovery guard.
 * The source stores and archived snapshots remain in their original format.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public final class JournalDowngrade
    {
    private JournalDowngrade()
        {
        }

    /**
     * Convert one service directory, preserving store IDs, control extents,
     * keys, logical values and all decorations including absolute expiry.
     *
     * @param args  source directory and new destination directory
     * @throws IOException if the source or the output cannot be verified
     */
    public static void main(String[] args) throws IOException
        {
        if (args.length != 2)
            {
            throw new IllegalArgumentException("Usage: JournalDowngrade <stopped-service-directory> <new-directory>");
            }
        int count = rewrite(Path.of(args[0]), Path.of(args[1]));
        System.out.println("Verified " + count + " legacy journal stores in " + args[1]);
        System.out.println("Use a target build with the journal recovery guard. Stock CE 26.10 can recover stale data."
                + " Set recover-quorum to the full restored storage member count before startup."
                + " Start only with the complete set of converted active and backup directories.");
        }

    /**
     * Build and verify the entire target outside the source recovery inventory.
     * Publish it with a single directory rename only after every store passes.
     *
     * @param source       stopped manager's data directory
     * @param destination  new directory in an existing parent
     * @return the number of exported stores
     * @throws IOException if a store is in use, incompatible or invalid
     */
    public static int rewrite(Path source, Path destination) throws IOException
        {
        Path input  = source.toRealPath();
        Path output = destination.toFile().getCanonicalFile().toPath();
        if (output.startsWith(input) || Files.exists(destination, NOFOLLOW_LINKS)
                || Boolean.getBoolean("coherence.persistence.journal.recovery.ignore.checkpoint"))
            {
            throw new IOException("Use a new destination outside the source and enable journal checkpoints");
            }

        if (!Files.isDirectory(input.resolve(CachePersistenceHelper.DEFAULT_LOCK_DIR), NOFOLLOW_LINKS))
            {
            throw new IOException("Expected a stopped journal service directory: " + input);
            }
        try (Closeable ignored = JournalDirectoryLock.acquire(input, true))
            {
            return export(input, output);
            }
        }

    private static int export(Path input, Path output) throws IOException
        {
        List<String> ids = inventory(input);
        Path stage = Files.createTempDirectory(output.getParent(), ".journal-downgrade-");
        Path data  = stage.resolve("data");
        try
            {
            JournalPersistenceManager manager = new JournalPersistenceManager(data.toFile(), null, null);
            try
                {
                for (String id : ids)
                    {
                    rewriteStore(input, data, id, manager);
                    }
                }
            finally
                {
                manager.release();
                }
            if (!inventory(input).equals(ids) || !inventory(data).equals(ids) || Files.exists(output, NOFOLLOW_LINKS))
                {
                throw new IOException("Journal inventory or destination changed during downgrade");
                }
            Files.move(data, output, ATOMIC_MOVE);
            return ids.size();
            }
        finally
            {
            FileHelper.deleteDirSilent(stage.toFile());
            }
        }

    private static List<String> inventory(Path directory) throws IOException
        {
        if (!Files.isDirectory(directory.resolve(CachePersistenceHelper.DEFAULT_LOCK_DIR), NOFOLLOW_LINKS))
            {
            throw new IOException("Expected a stopped journal service directory: " + directory);
            }
        try (var paths = Files.list(directory))
            {
            var ids = new TreeSet<String>();
            for (Path path : paths.toList())
                {
                String name = path.getFileName().toString();
                if (CachePersistenceHelper.DEFAULT_LOCK_DIR.equals(name)
                        || ".journal-promotion.lock".equals(name) && Files.isRegularFile(path, NOFOLLOW_LINKS))
                    {
                    continue;
                    }
                if (!GUIDHelper.validateGUID(name) || !Files.isDirectory(path, NOFOLLOW_LINKS))
                    {
                    throw new IOException("Unexpected journal store " + path);
                    }
                ids.add(name);
                }
            return List.copyOf(ids);
            }
        }

    private static void rewriteStore(Path input, Path data, String id, JournalPersistenceManager manager)
            throws IOException
        {
        Path source = input.resolve(id);
        Path lock   = input.resolve(CachePersistenceHelper.DEFAULT_LOCK_DIR).resolve(id + ".lck");
        try (FileChannel channel = FileChannel.open(lock, WRITE, NOFOLLOW_LINKS);
             var held = channel.tryLock())
            {
            if (held == null)
                {
                throw new IOException("Journal is in use: " + source);
                }
            if (!Files.isRegularFile(source.resolve(CachePersistenceHelper.META_FILENAME), NOFOLLOW_LINKS))
                {
                throw new IOException("Missing journal metadata in " + source);
                }
            var metadata = CachePersistenceHelper.readMetadata(source.toFile());
            if (!manager.isMetadataCompatible(metadata))
                {
                throw new IOException("Incompatible journal metadata in " + source);
                }
            boolean framed = JournalPersistenceManager.checkReaderRequirements(metadata);
            Set<Long> ids  = extents(source, framed);
            var store = manager.open(id, null);
            try
                {
                for (long extent : ids)
                    {
                    store.ensureExtent(extent);
                    visit(source, extent, framed, (key, value) ->
                        {
                        store.store(extent, key, value, null);
                        return true;
                        });
                    }
                }
            finally
                {
                manager.close(id);
                }

            // Reopen from disk and compare the complete logical image, including control records.
            Path target = data.resolve(id);
            if (!ids.equals(extents(target, false)) || !"0".equals(CachePersistenceHelper.readMetadata(
                    target.toFile()).getProperty(CachePersistenceHelper.META_IMPL_VERSION)))
                {
                throw new IOException("Incorrect legacy journal metadata in " + target);
                }
            PersistentStore<ReadBuffer> copy = manager.open(id, null);
            try
                {
                for (long extent : ids)
                    {
                    long[] count = {0};
                    visit(source, extent, framed, (key, value) ->
                        {
                        if (!value.equals(copy.load(extent, key)))
                            {
                            throw new IllegalStateException("Journal value mismatch in extent " + extent);
                            }
                        ++count[0];
                        return true;
                        });
                    visit(target, extent, false, (key, value) ->
                        {
                        --count[0];
                        return true;
                        });
                    if (count[0] != 0)
                        {
                        throw new IOException("Journal entry count mismatch in extent " + extent + " of " + id);
                        }
                    }
                }
            finally
                {
                manager.close(id);
                }
            }
        catch (OverlappingFileLockException e)
            {
            throw new IOException("Journal is in use: " + source, e);
            }
        catch (RuntimeException e)
            {
            throw new IOException("Unable to export journal store " + source, e);
            }
        }

    private static Set<Long> extents(Path store, boolean framed) throws IOException
        {
        Path manifest = store.resolve("extents.coh");
        // an unused version zero store may contain only the generic metadata
        if (!framed && Files.notExists(manifest, NOFOLLOW_LINKS))
            {
            try (var files = Files.list(store))
                {
                if (files.allMatch(file -> file.getFileName().toString().equals(CachePersistenceHelper.META_FILENAME)))
                    {
                    return Set.of();
                    }
                }
            }
        var ids = new TreeSet<Long>();
        try (var in = new DataInputStream(Files.newInputStream(manifest, NOFOLLOW_LINKS)))
            {
            int count = in.readInt();
            if (count < 0 || Files.size(manifest) != Integer.BYTES + (long) count * Long.BYTES)
                {
                throw new IOException("Invalid extent count in " + manifest);
                }
            for (int i = 0; i < count; ++i)
                {
                if (!ids.add(in.readLong()))
                    {
                    throw new IOException("Duplicate extent in " + manifest);
                    }
                }
            }
        Path root = store.resolve("extents");
        if (!ids.isEmpty() || Files.exists(root, NOFOLLOW_LINKS))
            {
            if (!Files.isDirectory(root, NOFOLLOW_LINKS))
                {
                throw new IOException("Missing extent directory in " + store);
                }
            var expected = new TreeSet<Path>();
            for (long id : ids)
                {
                expected.add(JournalPersistenceManager.extentDirectory(store.toFile(), id).toPath());
                }
            try (var paths = Files.list(root))
                {
                for (Path path : paths.toList())
                    {
                    if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !expected.remove(path))
                        {
                        throw new IOException("Undeclared journal extent " + path);
                        }
                    }
                }
            if (!expected.isEmpty())
                {
                throw new IOException("Missing declared journal extents " + expected);
                }
            }
        return ids;
        }

    private static void visit(Path store, long extent, boolean framed, JournalRecovery.RecoveredEntryVisitor visitor)
            throws IOException
        {
        File dir = JournalPersistenceManager.extentDirectory(store.toFile(), extent);
        JournalRecovery.validateRecords(dir).iterate(dir, new JournalRecovery.RecoveredEntryVisitor()
            {
            public boolean visit(Binary key, Binary value)
                {
                return visitor.visit(key, value);
                }

            public boolean visitStored(Binary key, StoredValue value)
                {
                if (value.isCompressed() && (!framed || extent <= 0))
                    {
                    throw new IllegalStateException("Unexpected compressed record in " + dir);
                    }
                return visitor.visit(key, value.logical());
                }
            });
        }
    }
