/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.persistence.CachePersistenceHelper;

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Managers share a directory for their lifetime. An offline export must
 * exclude all of them, including another manager in this JVM. The existing
 * store locks protect only open and delete operations.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
final class JournalDirectoryLock
    {
    static final String FILE_NAME = "journal-manager.lck";

    static synchronized Closeable acquire(Path directory, boolean exclusive) throws IOException
        {
        Path dir  = directory.toRealPath().resolve(CachePersistenceHelper.DEFAULT_LOCK_DIR);
        Path file = dir.resolve(FILE_NAME);
        JournalDirectoryLock current = LOCKS.get(file);
        if (current != null)
            {
            if (exclusive || current.f_exclusive)
                {
                throw busy(directory);
                }
            ++current.m_users;
            return current::release;
            }

        Files.createDirectories(dir);
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS))
            {
            throw new IOException("Invalid journal lock directory " + dir);
            }
        FileChannel channel = FileChannel.open(file, CREATE, READ, WRITE, NOFOLLOW_LINKS);
        try
            {
            FileLock lock = channel.tryLock(0L, 1L, !exclusive);
            if (lock == null)
                {
                throw busy(directory);
                }
            JournalDirectoryLock acquired = new JournalDirectoryLock(file, lock, exclusive);
            LOCKS.put(file, acquired);
            return acquired::release;
            }
        catch (IOException | RuntimeException e)
            {
            channel.close();
            if (e instanceof OverlappingFileLockException)
                {
                throw busy(directory);
                }
            throw e;
            }
        }

    private JournalDirectoryLock(Path file, FileLock lock, boolean exclusive)
        {
        f_file      = file;
        f_lock      = lock;
        f_exclusive = exclusive;
        }

    private static IOException busy(Path directory)
        {
        return new IOException("Journal directory is in use: " + directory);
        }

    private void release() throws IOException
        {
        synchronized (JournalDirectoryLock.class)
            {
            if (--m_users == 0)
                {
                LOCKS.remove(f_file);
                f_lock.channel().close();
                }
            }
        }

    private static final Map<Path, JournalDirectoryLock> LOCKS = new HashMap<>();

    private final Path     f_file;
    private final FileLock f_lock;
    private final boolean  f_exclusive;
    private int m_users = 1;
    }
