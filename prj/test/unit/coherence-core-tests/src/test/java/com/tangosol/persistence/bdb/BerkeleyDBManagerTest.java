/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.bdb;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;

import com.tangosol.persistence.AbstractPersistenceManagerTest;
import com.tangosol.persistence.AbstractPersistenceManager;

import com.sleepycat.je.Environment;

import java.io.File;
import java.io.IOException;

import java.nio.file.DirectoryStream;
import java.nio.file.Path;

import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import static org.junit.Assume.assumeTrue;

import static org.junit.Assert.*;

/**
 * Unit test of the BerkeleyDBManager.
 *
 * @author jh  2012.10.15
 */
public class BerkeleyDBManagerTest
        extends AbstractPersistenceManagerTest
    {

    // ----- test lifecycle -------------------------------------------------

    @Override
    protected AbstractPersistenceManager createPersistenceManager()
            throws IOException
        {
        BerkeleyDBManager manager = new BerkeleyDBManager(m_fileData, m_fileTrash, null);
        manager.setDaemonPool(m_pool);
        return manager;
        }

    @Override
    protected void corruptPersistentStore(String sId)
            throws IOException
        {
        m_manager.release();

        // attempt to corrupt the journal file
        File file = new File(m_fileStore, "00000000.jdb");
        if (file.exists())
            {
            if (file.delete())
                {
                file.createNewFile();
                }
            }

        m_manager = createPersistenceManager();
        }

    // ----- test methods ---------------------------------------------------

    @Test
    public void testGetPersistentStoreMap()
        {
        BerkeleyDBManager managerImpl = (BerkeleyDBManager) m_manager;
        synchronized (managerImpl)
            {
            Map<String, BerkeleyDBManager.BerkeleyDBStore> map = managerImpl.getPersistentStoreMap();
            assertTrue(map.isEmpty());

            managerImpl.open(TEST_STORE_ID, null);
            assertEquals(1, map.size());

            managerImpl.close(TEST_STORE_ID);
            assertEquals(0, map.size());

            managerImpl.open(TEST_STORE_ID, null);
            assertEquals(1, map.size());

            managerImpl.delete(TEST_STORE_ID, false);
            assertEquals(0, map.size());
            }
        }

    @Test
    public void testCopyFailsWhenSourceDirectoryCannotBeListed()
            throws Exception
        {
        PersistentStore<ReadBuffer> storeFrom = m_manager.open(TEST_STORE_ID, null);
        assumeTrue(Files.getFileStore(m_fileStore.toPath()).supportsFileAttributeView("posix"));
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(m_fileStore.toPath());
        Set<PosixFilePermission> denied   = new HashSet<>(original);
        denied.remove(PosixFilePermission.OWNER_READ);
        denied.remove(PosixFilePermission.GROUP_READ);
        denied.remove(PosixFilePermission.OTHERS_READ);
        try
            {
            Files.setPosixFilePermissions(m_fileStore.toPath(), denied);
            assumeTrue("process can bypass directory permissions", m_fileStore.listFiles() == null);
            try
                {
                m_manager.open(TEST_FROM_STORE_ID, storeFrom);
                fail("expected PersistenceException when the source directory cannot be listed");
                }
            catch (PersistenceException e)
                {
                assertTrue(e.getCause() instanceof IOException);
                assertFalse(new File(m_fileData, TEST_FROM_STORE_ID).exists());
                }
            }
        finally
            {
            Files.setPosixFilePermissions(m_fileStore.toPath(), original);
            }
        }

    @Test
    public void testCopyLogFilesClosesStreamWhenVerificationCannotStart()
            throws Exception
        {
        Environment env   = openEnvironment();
        File        stray = new File(env.getHome(), "not-a-log");
        assertTrue(stray.createNewFile());

        File dest = Files.createTempDirectory("copyLogFiles").toFile();
        try
            {
            try
                {
                BerkeleyDBManager.copyLogFiles(env, new String[] {"not-a-log"}, dest);
                fail("expected a name that is not a log number to be rejected");
                }
            catch (StringIndexOutOfBoundsException e)
                {
                assertStreamClosed(stray);
                }
            }
        finally
            {
            stray.delete();
            FileHelper.deleteDir(dest);
            }
        }

    @Test
    public void testCopyLogFilesCopiesRealLog()
            throws Exception
        {
        Environment env  = openEnvironment();
        String      sLog = null;
        File[]      aFile = env.getHome().listFiles();
        assertNotNull(aFile);
        for (File file : aFile)
            {
            if (file.getName().endsWith(".jdb"))
                {
                sLog = file.getName();
                break;
                }
            }
        assertNotNull(sLog);

        File dest = Files.createTempDirectory("copyLogFiles-ok").toFile();
        try
            {
            BerkeleyDBManager.copyLogFiles(env, new String[] {sLog}, dest);
            File fileCopied = new File(dest, sLog);
            assertTrue(fileCopied.isFile());
            assertTrue(fileCopied.length() > 0L);
            }
        finally
            {
            FileHelper.deleteDir(dest);
            }
        }

    private Environment openEnvironment()
        {
        BerkeleyDBManager manager = (BerkeleyDBManager) m_manager;
        synchronized (manager)
            {
            manager.open(TEST_STORE_ID, null);
            BerkeleyDBManager.BerkeleyDBStore store =
                    manager.getPersistentStoreMap().get(TEST_STORE_ID);
            assertNotNull(store);
            assertNotNull(store.m_env);
            return store.m_env;
            }
        }

    private static void assertStreamClosed(File file)
            throws IOException
        {
        Path proc = Path.of("/proc/self/fd");
        if (Files.isDirectory(proc))
            {
            assertFalse(referencedByProc(proc, file));
            }
        else
            {
            // Windows keeps an open FileInputStream from being deleted.
            assertTrue(file.delete());
            }
        }

    private static boolean referencedByProc(Path proc, File file)
            throws IOException
        {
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
