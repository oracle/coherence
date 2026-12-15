/*
 * Copyright (c) 2000, 2022, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.bdb;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.io.ReadBuffer;

import com.tangosol.persistence.AbstractPersistenceManagerTest;
import com.tangosol.persistence.AbstractPersistenceManager;

import java.io.File;
import java.io.IOException;

import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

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
        denyDirectoryList(m_fileStore);
        try
            {
            try
                {
                m_manager.open(TEST_FROM_STORE_ID, storeFrom);
                fail("expected PersistenceException when the source directory cannot be listed");
                }
            catch (PersistenceException e)
                {
                assertFalse(new File(m_fileData, TEST_FROM_STORE_ID).exists());
                }
            }
        finally
            {
            allowDirectoryList(m_fileStore);
            }
        }

    private static void denyDirectoryList(File fileDir)
            throws Exception
        {
        if (fileDir.toPath().getFileSystem().supportedFileAttributeViews().contains("posix"))
            {
            Set<PosixFilePermission> setPerm = Files.getPosixFilePermissions(fileDir.toPath());
            setPerm.remove(PosixFilePermission.OWNER_READ);
            setPerm.remove(PosixFilePermission.GROUP_READ);
            setPerm.remove(PosixFilePermission.OTHERS_READ);
            Files.setPosixFilePermissions(fileDir.toPath(), setPerm);
            }
        else
            {
            runAcl("icacls", fileDir.getAbsolutePath(), "/deny", System.getProperty("user.name") + ":(R)");
            }
        }

    private static void allowDirectoryList(File fileDir)
            throws Exception
        {
        if (fileDir.toPath().getFileSystem().supportedFileAttributeViews().contains("posix"))
            {
            Set<PosixFilePermission> setPerm = EnumSet.allOf(PosixFilePermission.class);
            setPerm.remove(PosixFilePermission.OTHERS_WRITE);
            setPerm.remove(PosixFilePermission.GROUP_WRITE);
            Files.setPosixFilePermissions(fileDir.toPath(), setPerm);
            }
        else
            {
            runAcl("icacls", fileDir.getAbsolutePath(), "/remove:d", System.getProperty("user.name"));
            }
        }

    private static void runAcl(String... asCmd)
            throws Exception
        {
        Process process = new ProcessBuilder(asCmd).redirectErrorStream(true).start();
        byte[]  abOut   = process.getInputStream().readAllBytes();
        if (process.waitFor() != 0)
            {
            throw new IOException(new String(abOut));
            }
        }
    }
