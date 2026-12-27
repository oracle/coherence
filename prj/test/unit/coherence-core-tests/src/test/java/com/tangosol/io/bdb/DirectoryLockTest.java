/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.bdb;

import com.tangosol.io.bdb.DatabaseFactory.EnvironmentHolder.DirectoryLock;

import java.io.File;
import java.io.IOException;

import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests directory locks used while opening a Berkeley DB environment.
 *
 * @author Sebastien Tardif  2026.12.27
 * @since 27.01
 */
public class DirectoryLockTest
    {
    @Test
    public void testOverlappingLockClosesStream()
            throws Exception
        {
        File          dir      = Files.createTempDirectory("DirectoryLockTest").toFile();
        DirectoryLock lockHeld = new DirectoryLock(dir, "held");
        assertTrue(lockHeld.tryLock());
        try
            {
            DirectoryLock lockOverlap = new DirectoryLock(dir, "overlap");
            try
                {
                lockOverlap.tryLock();
                fail("expected OverlappingFileLockException");
                }
            catch (OverlappingFileLockException e)
                {
                assertTrue(lockHeld.tryUnlock());
                assertStreamClosed(new File(dir, DirectoryLock.LOCK_FILE_NAME));
                }
            }
        finally
            {
            try
                {
                lockHeld.tryUnlock();
                }
            catch (IOException e)
                {
                // ignore
                }
            new File(dir, DirectoryLock.LOCK_FILE_NAME).delete();
            dir.delete();
            }
        }

    /**
     * Check the descriptor table on Linux, or verify that the file can be
     * deleted on Windows. The lock holder may already have removed the file.
     *
     * @param file  the file that should no longer be open
     */
    public static void assertStreamClosed(File file)
            throws IOException
        {
        Path proc = new File("/proc/self/fd").toPath();
        if (!Files.isDirectory(proc))
            {
            assertTrue(!file.exists() || file.delete());
            return;
            }

        String sPath = file.getCanonicalPath();
        try (DirectoryStream<Path> fds = Files.newDirectoryStream(proc))
            {
            for (Path fd : fds)
                {
                String sTarget;
                try
                    {
                    sTarget = Files.readSymbolicLink(fd).toString();
                    }
                catch (java.nio.file.NoSuchFileException e)
                    {
                    // the descriptor was closed while we traversed the directory
                    continue;
                    }

                assertFalse(sTarget, sTarget.equals(sPath) || sTarget.equals(sPath + " (deleted)"));
                }
            }
        }
    }
