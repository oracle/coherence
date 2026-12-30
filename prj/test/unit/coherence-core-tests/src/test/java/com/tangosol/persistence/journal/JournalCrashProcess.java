/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistentStore;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.CheckpointFile;
import com.tangosol.io.journal2.JournalCompactor;
import com.tangosol.io.journal2.JournalEntry;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.util.Binary;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

/**
 * Dedicated JVM used by {@link JournalCrashTest}; every injected stop bypasses
 * shutdown hooks, store close, checkpoints and transaction completion.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class JournalCrashProcess
    {
    public static void main(String[] args) throws Exception
        {
        Path root = Path.of(args[0]);
        String operation = args[1];
        String point = args[2];
        String cut = args[3];
        boolean checkpoint = Boolean.parseBoolean(args[4]);
        var config = new PartitionJournalConfig().setBufferedAppendThreshold(operation.endsWith("stream") ? 0 : 65536);
        if (operation.equals("rotated"))
            {
            config.setMaximumFileSize(12000);
            }
        var manager = new JournalPersistenceManager(root.resolve("active").toFile(), null, null).setJournalConfig(config);
        PersistentStore<ReadBuffer> store = manager.open(STORE, null);
        store.ensureExtent(1);
        var frame = ValueCompression.ENABLED.store(VALUE);
        if (!frame.isCompressed())
            {
            throw new AssertionError("fixture must compress");
            }
        store.store(1, KEEP, operation.startsWith("first") ? OLD : JournalPersistenceManager.forStore(store, frame), null);
        store.store(1, CHANGE, OLD, null);
        store.store(1, ERASED, OLD, null);
        store.erase(1, ERASED, null);
        manager.close(STORE);
        Path data = data(root.resolve("active"));
        if (!checkpoint)
            {
            Files.deleteIfExists(data.resolve("checkpoint.coh"));
            }
        copy(root.resolve("active"), root.resolve("backup"));
        store = manager.open(STORE, null);
        var live = (JournalPersistenceManager.JournalPersistentStore) store;
        var journal = live.getJournal();
        if (operation.equals("compact"))
            {
            journal.forceRotate();
            }
        if (operation.equals("checkpoint"))
            {
            store.store(1, CHANGE, JournalPersistenceManager.forStore(store, frame), null);
            }
        long payloadEnd = JournalEntry.computeValueOffset(CHANGE.length()) + frame.binary().length();
        long recordLength = (payloadEnd + Integer.BYTES + 15) & ~15L;
        long bytes = switch (cut)
            {
            case "length" -> 1;
            case "header" -> 13;
            case "value" -> payloadEnd - frame.binary().length() / 2;
            case "crc" -> payloadEnd + 2;
            case "padding" -> recordLength - 1;
            case "complete" -> recordLength;
            case "batch" -> recordLength + 13;
            default -> 0;
            };
        Files.writeString(root.resolve("shape"), frame.binary().length() + " " + recordLength + "\n");
        JournalCrashAgent.arm(point, bytes, root.resolve("hit"));
        if (operation.equals("first-force-failure"))
            {
            for (int attempt = 0; attempt < 2; attempt++)
                {
                try
                    {
                    store.store(1, CHANGE, JournalPersistenceManager.forStore(store, frame), null);
                    throw new AssertionError("metadata force failure was ignored");
                    }
                catch (com.oracle.coherence.persistence.PersistenceException expected)
                    {
                    if (!expected.toString().contains("Could not publish journal reader requirements"))
                        throw expected;
                    }
                if (!OLD.equals(store.load(1, CHANGE)))
                    throw new AssertionError("failed activation appended a compressed record");
                }
            JournalCrashAgent.arm("", 0, root.resolve("hit"));
            store.store(1, CHANGE, JournalPersistenceManager.forStore(store, frame), null);
            manager.close(STORE);
            store = manager.open(STORE, null);
            if (!VALUE.equals(store.load(1, CHANGE)))
                throw new AssertionError("successful retry did not survive restart");
            manager.release();
            return;
            }
        switch (operation)
            {
            case "compact" -> new JournalCompactor(journal, live.getTree()).evacuateFile(1, 0);
            case "rotate" -> journal.forceRotate();
            case "checkpoint" -> CheckpointFile.write(data.resolve("checkpoint.coh").toFile(),
                    journal.getCurrentFileId(), journal.getCurrentOffset(), live.getTree());
            case "batch" ->
                {
                Object token = store.begin();
                for (Binary key : new Binary[]{CHANGE, EXTRA, ERASED})
                    {
                    store.store(1, key, JournalPersistenceManager.forStore(store, frame), token);
                    }
                store.commit(token);
                }
            default -> store.store(1, CHANGE, JournalPersistenceManager.forStore(store, frame), null);
            }
        throw new AssertionError("fault point was not reached: " + operation + " / " + point);
        }

    public static Path data(Path directory)
        {
        return directory.resolve(STORE).resolve("extents/0000000000000001");
        }

    public static void copy(Path from, Path to) throws Exception
        {
        try (var files = Files.walk(from))
            {
            for (Path file : files.toList())
                {
                Path target = to.resolve(from.relativize(file));
                if (Files.isDirectory(file))
                    {
                    Files.createDirectories(target);
                    }
                else
                    {
                    Files.copy(file, target);
                    }
                }
            }
        }

    private static Binary value()
        {
        byte[] bytes = new byte[16384];
        new Random(211).nextBytes(bytes);
        Arrays.fill(bytes, 8192, bytes.length, (byte) 42);
        return new Binary(bytes);
        }

    public static final String STORE = "0-1-1-1";
    public static final Binary KEEP = new Binary(new byte[]{1});
    public static final Binary CHANGE = new Binary(new byte[]{2});
    public static final Binary ERASED = new Binary(new byte[]{3});
    public static final Binary EXTRA = new Binary(new byte[]{4});
    public static final Binary OLD = new Binary(new byte[]{5, 6, 7});
    public static final Binary VALUE = value();
    }
