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
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.Set;
import static org.junit.Assume.assumeTrue;

import com.tangosol.persistence.AbstractPersistenceManager;
import com.tangosol.persistence.AbstractPersistenceManagerTest;

import com.tangosol.persistence.bdb.BerkeleyDBManager.BerkeleyDBStore;

import java.io.File;
import java.io.IOException;

import java.util.Map;

import org.junit.Test;

import static com.tangosol.io.bdb.DirectoryLockTest.assertStreamClosed;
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
            Map<String, BerkeleyDBStore> map = managerImpl.getPersistentStoreMap();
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
        BerkeleyDBManager.BerkeleyDBStore store = openLogStore();
        File stray = new File(store.m_env.getHome(), "not-a-log");
        assertTrue(stray.createNewFile());

        File dest = Files.createTempDirectory("copyLogFiles").toFile();
        try
            {
            try
                {
                BerkeleyDBManager.copyLogFiles(store.m_env, new String[] {"not-a-log"}, dest);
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
        BerkeleyDBManager.BerkeleyDBStore store = openLogStore();
        String sLog  = null;
        File[] aFile = store.m_env.getHome().listFiles();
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
            BerkeleyDBManager.copyLogFiles(store.m_env, new String[] {sLog}, dest);
            File fileCopied = new File(dest, sLog);
            assertTrue(fileCopied.isFile());
            assertTrue(fileCopied.length() > 0L);
            }
        finally
            {
            FileHelper.deleteDir(dest);
            }
        }

    private BerkeleyDBManager.BerkeleyDBStore openLogStore()
        {
        BerkeleyDBManager manager = (BerkeleyDBManager) m_manager;
        synchronized (manager)
            {
            manager.open(TEST_STORE_ID, null);
            BerkeleyDBManager.BerkeleyDBStore store =
                    manager.getPersistentStoreMap().get(TEST_STORE_ID);
            assertNotNull(store);
            assertNotNull(store.m_env);
            return store;
            }
        }
    }
