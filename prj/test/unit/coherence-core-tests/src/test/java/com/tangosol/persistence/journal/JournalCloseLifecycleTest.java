/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistenceException;
import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.JournalCompactor;
import com.tangosol.io.journal2.JournalEntry;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.util.Binary;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Failure transitions must retain close ownership and release lifecycle waiters.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class JournalCloseLifecycleTest
    {
    @Test
    public void shouldReportSaturatedInlineFailure() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<IOException> reported = new AtomicReference<>();
        try
            {
            closer.close(() -> {entered.countDown(); await(release);}, reported::set);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            closer.close(() -> {}, reported::set);
            IOException failure = new IOException("saturated close");
            assertSame(failure, assertThrows(IOException.class, () ->
                    closer.close(() -> {throw failure;}, reported::set)));
            assertSame("background callers also need failure notification", failure, reported.get());
            }
        finally {release.countDown(); closer.close();}
        }

    @Test
    public void shouldRetainFailedInlineSegment() throws Exception
        {
        File dir = FileHelper.createTempDir();
        PartitionJournal journal = new PartitionJournal(dir,
                new PartitionJournalConfig().setMaximumFileSize(64).setBlockSize(16),
                file -> {file.close(); throw new IOException("inline close");});
        try
            {
            journal.open();
            assertThrows(IOException.class, () -> journal.append(JournalEntry.TYPE_STORE,
                    new Binary(new byte[] {1}), new Binary(new byte[40])));
            assertEquals(PartitionJournal.FileState.CLOSE_FAILED, journal.getFileInfo(1).getState());
            assertThrows(IOException.class, journal::awaitPendingCloses);
            assertThrows(IllegalStateException.class, () -> journal.markEvacuating(1));
            }
        finally {journal.close(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldObserveFailureWhenLastCloseCompletesDuringDrainProbe() throws Exception
        {
        File dir = FileHelper.createTempDir();
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test");
        JournalFileCloser closer = mock(JournalFileCloser.class);
        try
            {
            AtomicReference<PersistenceException> failure =
                    (AtomicReference<PersistenceException>) field(manager, "f_closeFailure").get(manager);
            field(manager, "m_closer").set(manager, closer);
            when(closer.hasPendingCloses()).thenAnswer(invocation ->
                {
                // the worker publishes its failure before decrementing the last pending close
                failure.set(new PersistenceException("delayed close"));
                return false;
                });
            assertTrue("a last-close transition must not report a successful drain", manager.hasPendingCloses());
            }
        finally {manager.release(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldReleaseCompactionReservationAfterUncheckedFailure() throws Exception
        {
        File dir = FileHelper.createTempDir();
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test");
        Object state = null;
        Object lock = null;
        try
            {
            var store = (JournalPersistenceManager.JournalPersistentStore) manager.open("1-1-1-1", null);
            store.ensureExtent(1);
            store.store(1, new Binary(new byte[] {1}), new Binary(new byte[40]), null);
            var getState = store.getClass().getDeclaredMethod("getOnlyExtentState");
            getState.setAccessible(true);
            state = getState.invoke(store);
            lock = field(state, "f_compactionLock").get(state);
            JournalCompactor compactor = mock(JournalCompactor.class);
            when(compactor.compact(anyInt(), anyDouble(), anyInt()))
                    .thenThrow(new UncheckedIOException(new IOException("delete failed")));
            field(state, "m_compactor").set(state, compactor);
            field(state, "m_nCheckpointFileNo").setInt(state, 1);
            synchronized (lock) {field(state, "m_fCompactionInProgress").setBoolean(state, true);}
            var run = state.getClass().getDeclaredMethod("runAsyncCompaction");
            run.setAccessible(true);
            try {run.invoke(state);}
            catch (InvocationTargetException e)
                {
                if (!(e.getCause() instanceof UncheckedIOException)) throw e;
                }
            synchronized (lock)
                {
                assertFalse("release must not wait forever after failed reclamation",
                        field(state, "m_fCompactionInProgress").getBoolean(state));
                }
            }
        finally
            {
            // allow cleanup even when this regression is run against the broken implementation
            if (state != null && lock != null)
                synchronized (lock)
                    {
                    field(state, "m_fCompactionInProgress").setBoolean(state, false);
                    lock.notifyAll();
                    }
            manager.release();
            FileHelper.deleteDirSilent(dir);
            }
        }

    @Test
    public void shouldCloseInlineIfWorkerCannotStart() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1,
                runnable -> {throw new SecurityException("thread creation denied");});
        java.util.concurrent.atomic.AtomicInteger closed = new java.util.concurrent.atomic.AtomicInteger();
        try
            {
            closer.close(closed::incrementAndGet, failure -> fail(failure.toString()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(1, closed.get());
            assertFalse(closer.hasPendingCloses());
            }
        finally {closer.close();}
        }

    @Test
    public void shouldNotStrandConcurrentSubmissionWhenWorkerStartFails() throws Exception
        {
        CountDownLatch starting = new CountDownLatch(1), release = new CountDownLatch(1);
        JournalFileCloser closer = new JournalFileCloser(1, runnable ->
            {
            starting.countDown();
            try {await(release);}
            catch (IOException e) {throw new UncheckedIOException(e);}
            throw new SecurityException("thread creation denied");
            });
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.atomic.AtomicInteger closed = new java.util.concurrent.atomic.AtomicInteger();
        try
            {
            var first = executor.submit(() -> closer.close(closed::incrementAndGet, failure -> fail(failure.toString())));
            assertTrue(starting.await(10, TimeUnit.SECONDS));
            CountDownLatch submitting = new CountDownLatch(1);
            var second = executor.submit(() ->
                {
                submitting.countDown();
                return closer.close(closed::incrementAndGet, failure -> fail(failure.toString()));
                });
            assertTrue(submitting.await(10, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> second.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            first.get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS);
            assertEquals(2, closed.get());
            assertFalse(closer.hasPendingCloses());
            }
        finally {release.countDown(); closer.close(); executor.shutdownNow();}
        }

    @Test
    public void shouldFenceExtentTruncateDeleteAndMove() throws Exception
        {
        for (String operation : java.util.List.of("truncate", "delete", "move"))
            {
            File dir = FileHelper.createTempDir();
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test")
                {
                protected void closeJournalFile(java.io.Closeable file) throws IOException
                    {entered.countDown(); await(release); file.close();}
                };
            manager.setJournalConfig(new PartitionJournalConfig().setMaximumFileSize(64).setBlockSize(16)
                    .setCheckpointBytesThreshold(0));
            manager.enableAsyncClose(failure -> fail(failure.toString()));
            var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
            try
                {
                var store = (JournalPersistenceManager.JournalPersistentStore) manager.open("1-1-1-1", null);
                store.ensureExtent(1);
                Binary key = new Binary(new byte[] {1}), value = new Binary(new byte[40]);
                store.store(1, key, value, null);
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                File sealed = new File(store.getJournal().getDirectory(), "journal-000001.coh");
                CountDownLatch changing = new CountDownLatch(1);
                var change = executor.submit(() ->
                    {
                    changing.countDown();
                    switch (operation)
                        {
                        case "truncate" -> store.truncateExtent(1);
                        case "delete" -> store.deleteExtent(1);
                        case "move" -> store.moveExtent(1, 2);
                        }
                    });
                assertTrue(changing.await(10, TimeUnit.SECONDS));
                assertThrows(operation, java.util.concurrent.TimeoutException.class,
                        () -> change.get(100, TimeUnit.MILLISECONDS));
                assertTrue(sealed.exists());
                release.countDown();
                change.get(10, TimeUnit.SECONDS);
                if ("move".equals(operation))
                    {
                    assertFalse(store.containsExtent(1));
                    assertEquals(value, store.load(2, key).toBinary());
                    }
                else
                    {
                    if ("delete".equals(operation)) store.ensureExtent(1);
                    assertNull(store.load(1, key));
                    store.store(1, key, value, null);
                    assertEquals(value, store.load(1, key).toBinary());
                    }
                }
            finally {release.countDown(); manager.release(); executor.shutdownNow(); FileHelper.deleteDirSilent(dir);}
            }
        }

    private static Field field(Object target, String name) throws Exception
        {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
        }

    private static void await(CountDownLatch latch) throws IOException
        {
        try
            {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new IOException("close gate timed out");
            }
        catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new IOException(e);}
        }
    }
