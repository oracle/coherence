/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;
import com.tangosol.io.FileHelper;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Exercise Windows file-level retirement on every host, and actual
 * delete-sharing handles when run on Windows.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
public class JournalFileRetirementTests
    {
    @Test
    public void shouldRetireUnopenedStoreWithoutMetadata() throws Exception
        {
        File root = FileHelper.createTempDir();
        GateManager manager = new GateManager(root, "none");
        var executor = Executors.newSingleThreadExecutor();
        try
            {
            PersistentStore<ReadBuffer> old = manager.createStore(ID);
            File directory = new File(root, ID);
            assertFalse(old.isOpen());
            assertTrue(directory.isDirectory());
            assertEquals(0, directory.list().length);
            assertTrue(executor.submit(() -> manager.delete(ID, false)).get(5, TimeUnit.SECONDS));
            assertFalse(directory.exists());
            assertEquals(0, manager.listStoreInfo().length);

            var replacement = manager.open(ID, null);
            assertNotSame(old, replacement);
            replacement.ensureExtent(1);
            replacement.store(1, KEY, NEW, null);
            manager.releaseGate.countDown();
            executor.submit(manager::release).get(10, TimeUnit.SECONDS);
            assertNull(manager.failure.get());
            assertFalse(manager.work.exists());

            JournalPersistenceManager recovered = new JournalPersistenceManager(root, null, "recovered");
            try {assertEquals(NEW, recovered.open(ID, null).load(1, KEY).toBinary());}
            finally {recovered.release();}
            }
        finally
            {
            manager.releaseGate.countDown();
            manager.release();
            executor.shutdownNow();
            FileHelper.deleteDirSilent(root);
            }
        }

    @Test
    public void shouldRejectNonemptyStoreWithoutMetadata() throws Exception
        {
        File root = FileHelper.createTempDir();
        GateManager manager = new GateManager(root, "none");
        try
            {
            manager.createStore(ID);
            File payload = new File(new File(root, ID), "unrecognized-payload");
            Files.write(payload.toPath(), new byte[] {1, 2, 3});
            assertThrows(PersistenceException.class, () -> manager.delete(ID, false));
            assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(payload.toPath()));
            assertFalse(new File(payload.getParentFile(), CachePersistenceHelper.META_FILENAME).exists());
            }
        finally
            {
            manager.releaseGate.countDown();
            manager.release();
            FileHelper.deleteDirSilent(root);
            }
        }

    @Test
    public void shouldReuseStoreIdWhileAllOldHandlesRemainOpen() throws Exception
        {
        File root = FileHelper.createTempDir();
        GateManager manager = new GateManager(root, "none");
        var executor = Executors.newSingleThreadExecutor();
        try
            {
            var old = manager.open(ID, null);
            old.ensureExtent(1);
            old.store(1, KEY, OLD, null);
            assertTrue(manager.entered.await(10, TimeUnit.SECONDS));
            // retain a read handle too, in addition to the queued append handle
            assertEquals(OLD, old.load(1, KEY).toBinary());
            assertTrue(executor.submit(() -> manager.delete(ID, false)).get(5, TimeUnit.SECONDS));
            assertFalse(old.isOpen());
            assertEquals(0, manager.listStoreInfo().length);
            assertFalse(new File(root, ID).exists());
            assertTrue(manager.hasPendingCloses());

            JournalPersistenceManager observer = new JournalPersistenceManager(root, null, "observer");
            try
                {
                assertEquals(0, observer.listStoreInfo().length);
                assertTrue(manager.work.exists());
                }
            finally {observer.release();}

            var replacement = manager.open(ID, null);
            replacement.ensureExtent(1);
            assertNull(replacement.load(1, KEY));
            replacement.store(1, KEY, NEW, null);
            manager.releaseGate.countDown();
            executor.submit(manager::release).get(10, TimeUnit.SECONDS);
            assertNull(manager.failure.get());
            assertFalse(manager.work.exists());

            JournalPersistenceManager recovered = new JournalPersistenceManager(root, null, "recovered");
            try {assertEquals(NEW, recovered.open(ID, null).load(1, KEY).toBinary());}
            finally {recovered.release();}
            }
        finally
            {
            manager.releaseGate.countDown();
            manager.release();
            executor.shutdownNow();
            FileHelper.deleteDirSilent(root);
            }
        }

    @Test
    public void shouldFenceEveryPartialRetirementFailure() throws Exception
        {
        for (String phase : List.of("marked", "first-file", "files-detached", "directory-detached"))
            {
            File root = FileHelper.createTempDir();
            GateManager manager = new GateManager(root, phase);
            var executor = Executors.newSingleThreadExecutor();
            try
                {
                var old = manager.open(ID, null);
                old.ensureExtent(1);
                old.ensureExtent(2);
                old.store(1, KEY, OLD, null);
                old.store(2, KEY, OLD, null);
                assertTrue(manager.entered.await(10, TimeUnit.SECONDS));
                assertEquals(OLD, old.load(1, KEY).toBinary());
                executor.submit(() ->
                    assertThrows(PersistenceException.class, () -> manager.delete(ID, false)))
                        .get(5, TimeUnit.SECONDS);
                assertFalse(phase, old.isOpen());
                assertEquals(phase, 0, manager.listStoreInfo().length);
                assertThrows(PersistenceException.class, () -> old.load(1, KEY));
                executor.submit(() ->
                    assertThrows(PersistenceException.class, () -> manager.open(ID, null)))
                        .get(5, TimeUnit.SECONDS);
                File store = new File(root, ID);
                if (store.exists())
                    {
                    assertEquals("JOURNAL-RETIRED", CachePersistenceHelper.readMetadata(store)
                            .getProperty(CachePersistenceHelper.META_STORAGE_FORMAT));
                    }
                manager.releaseGate.countDown();
                executor.submit(manager::release).get(10, TimeUnit.SECONDS);

                JournalPersistenceManager recovered = new JournalPersistenceManager(root, null, "recovered");
                try
                    {
                    assertEquals(0, recovered.listStoreInfo().length);
                    var replacement = recovered.open(ID, null);
                    assertEquals(0, replacement.extents().length);
                    replacement.ensureExtent(1);
                    assertNull(replacement.load(1, KEY));
                    replacement.store(1, KEY, NEW, null);
                    recovered.close(ID);
                    assertEquals(NEW, recovered.open(ID, null).load(1, KEY).toBinary());
                    }
                finally {recovered.release();}
                }
            finally
                {
                manager.releaseGate.countDown();
                manager.release();
                executor.shutdownNow();
                FileHelper.deleteDirSilent(root);
                }
            }
        }

    private static class GateManager extends JournalPersistenceManager
        {
        GateManager(File root, String phase) throws IOException
            {
            super(root, null, "windows-retirement");
            this.phase = phase;
            setJournalConfig(new PartitionJournalConfig().setMaximumFileSize(64)
                    .setBlockSize(16).setCheckpointBytesThreshold(0));
            enableAsyncClose(failure::set);
            }

        @Override
        protected boolean isFileLevelRetirement() {return true;}

        @Override
        protected File createPromotionDirectory(String id) throws IOException
            {
            return work = super.createPromotionDirectory(id);
            }

        @Override
        protected void closeJournalFile(Closeable file) throws IOException
            {
            entered.countDown();
            try
                {
                if (!releaseGate.await(30, TimeUnit.SECONDS)) throw new IOException("close gate timed out");
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new IOException(e);
                }
            file.close();
            }

        @Override
        protected void moveRetiredPath(File from, File to) throws IOException
            {
            boolean directory = from.equals(new File(getDataDirectory(), ID));
            if ("marked".equals(phase) || directory && "files-detached".equals(phase))
                {
                throw new IOException("injected " + phase);
                }
            super.moveRetiredPath(from, to);
            if (!directory && "first-file".equals(phase) || directory && "directory-detached".equals(phase))
                {
                throw new IOException("injected " + phase);
                }
            }

        final String phase;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch releaseGate = new CountDownLatch(1);
        final AtomicReference<PersistenceException> failure = new AtomicReference<>();
        File work;
        }

    private static final String ID = "1-1-1-1";
    private static final Binary KEY = new Binary(new byte[] {1});
    private static final Binary OLD = new Binary(new byte[40]);
    private static final Binary NEW = new Binary(new byte[] {9});
    }
