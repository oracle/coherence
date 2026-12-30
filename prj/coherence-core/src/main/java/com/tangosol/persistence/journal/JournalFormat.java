/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.persistence.CachePersistenceHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

import java.util.Properties;

/**
 * Store-wide reader requirements. The cache representation and any future
 * physical record protection have independent compatibility requirements.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
final class JournalFormat
    {
    static boolean supports(Properties metadata)
        {
        String version = metadata.getProperty(CachePersistenceHelper.META_IMPL_VERSION);
        if ("0".equals(version))
            {
            return !metadata.containsKey(CODEC) && !metadata.containsKey(LIMIT) && !metadata.containsKey(PROTECTION);
            }
        return "1".equals(version) && "lz4-v1".equals(metadata.getProperty(CODEC))
                && Integer.toString(ValueCompression.MAX_DECODED_SIZE).equals(metadata.getProperty(LIMIT))
                && "none".equals(metadata.getProperty(PROTECTION));
        }

    static boolean requiresCodec(Properties metadata)
        {
        return "1".equals(metadata.getProperty(CachePersistenceHelper.META_IMPL_VERSION));
        }

    /** The store lock excludes other processes. Publish and force before the first framed append. */
    static void enable(File directory) throws IOException
        {
        Properties metadata = CachePersistenceHelper.readMetadata(directory);
        if (!supports(metadata))
            {
            throw new IOException("Unsupported journal format in " + directory);
            }
        setReaderRequirements(metadata);

        Path dir = directory.toPath();
        if (isWindows())
            {
            appendRequirements(dir.resolve(CachePersistenceHelper.META_FILENAME), metadata);
            return;
            }
        Path tmp = Files.createTempFile(dir, "journal-reader-", ".tmp");
        try
            {
            try (FileOutputStream out = new FileOutputStream(tmp.toFile()))
                {
                metadata.store(out, null);
                out.getFD().sync();
                }
            Files.move(tmp, dir.resolve(CachePersistenceHelper.META_FILENAME),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (FileChannel channel = FileChannel.open(dir, StandardOpenOption.READ))
                {
                channel.force(true);
                }
            }
        finally
            {
            Files.deleteIfExists(tmp);
            }
        }

    /**
     * Windows does not support opening a directory through FileChannel. Append
     * to the existing metadata file instead of replacing its directory entry.
     * SYNC includes file metadata (WRITE_THROUGH on Windows); force is an
     * additional explicit barrier before the first framed journal append.
     *
     * Properties readers use the last occurrence of each key, including older
     * readers which must reject the new implementation version. An interrupted
     * append may leave raw-compatible or incompatible metadata, but cannot
     * precede a compressed record: no caller is admitted until this completes.
     * The store lock excludes concurrent writers. Never create or truncate the
     * file here, and propagate every open, write, force and close failure.
     */
    static void appendRequirements(Path path, Properties metadata) throws IOException
        {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write('\n');
        metadata.store(bytes, null);
        try (FileChannel channel = FileChannel.open(path,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.SYNC))
            {
            OutputStream out = Channels.newOutputStream(channel);
            out.write(bytes.toByteArray());
            channel.force(true);
            }
        }

    private static boolean isWindows()
        {
        return System.getProperty("os.name").startsWith("Windows");
        }

    static void setReaderRequirements(Properties metadata)
        {
        metadata.setProperty(CachePersistenceHelper.META_IMPL_VERSION, "1");
        metadata.setProperty(CODEC, "lz4-v1");
        metadata.setProperty(LIMIT, Integer.toString(ValueCompression.MAX_DECODED_SIZE));
        metadata.setProperty(PROTECTION, "none");
        }

    static final int MAX_READER = 1;
    private static final String CODEC      = "journal.value.codec";
    private static final String LIMIT      = "journal.value.max.decoded";
    private static final String PROTECTION = "journal.record.protection";
    }
