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
                assertFalse(stillOpen(new File(dir, DirectoryLock.LOCK_FILE_NAME)));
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
     * @return true when {@code file} is still open, after the holding lock has been released
     */
    private static boolean stillOpen(File file)
            throws IOException
        {
        Path proc = Path.of("/proc/self/fd");
        if (!Files.isDirectory(proc))
            {
            // Windows keeps an open file from being deleted. tryUnlock already tried.
            return file.exists();
            }

        String sPath = file.getAbsolutePath();
        try (DirectoryStream<Path> fds = Files.newDirectoryStream(proc))
            {
            for (Path fd : fds)
                {
                String sTarget;
                try
                    {
                    sTarget = Files.readSymbolicLink(fd).toString();
                    }
                catch (IOException e)
                    {
                    continue;
                    }
                if (sTarget.equals(sPath) || sTarget.startsWith(sPath + " (deleted)"))
                    {
                    return true;
                    }
                }
            }
        return false;
        }
    }
