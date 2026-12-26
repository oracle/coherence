/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.io.journal2.JournalEntry;
import com.tangosol.util.Binary;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Regression tests for bounded close ownership and journal lifecycle.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class JournalFileCloserTest
    {
    @Test
    public void shouldCloseInlineOnSaturationAndAfterShutdown() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        try
            {
            CompletableFuture<Void> first = closer.close(() ->
                { entered.countDown(); await(release); count.incrementAndGet(); }, e -> fail(e.toString()));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            CompletableFuture<Void> second = closer.close(count::incrementAndGet, e -> fail(e.toString()));
            Thread caller = Thread.currentThread();
            closer.close(() -> { assertSame(caller, Thread.currentThread()); count.incrementAndGet(); },
                    e -> fail(e.toString())).get(10, TimeUnit.SECONDS);
            assertEquals(1, count.get());
            assertFalse(first.isDone());
            assertFalse(second.isDone());
            assertTrue(closer.hasPendingCloses());
            // overload retains synchronous failure propagation
            AtomicReference<IOException> inline = new AtomicReference<>();
            IOException failure = assertThrows(IOException.class, () ->
                    closer.close(() -> {throw new IOException("inline");}, inline::set));
            assertSame(failure, inline.get());
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            }
        finally
            {
            release.countDown();
            closer.close();
            }
        assertFalse(closer.hasPendingCloses());
        closer.close(count::incrementAndGet, e -> fail(e.toString()));
        assertEquals(4, count.get());
        }

    @Test
    public void shouldWaitForSaturatedCallerDuringShutdownAndRestoreInterrupt() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1);
        CountDownLatch workerEntered = new CountDownLatch(1), releaseWorker = new CountDownLatch(1);
        CountDownLatch callerEntered = new CountDownLatch(1), releaseCaller = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            closer.close(() -> {workerEntered.countDown(); await(releaseWorker);}, e -> fail(e.toString()));
            assertTrue(workerEntered.await(10, TimeUnit.SECONDS));
            CompletableFuture<Void> queued = closer.close(() -> {}, e -> fail(e.toString()));
            Future<?> caller = executor.submit(() ->
                closer.close(() -> {callerEntered.countDown(); await(releaseCaller);}, e -> fail(e.toString())));
            assertTrue(callerEntered.await(10, TimeUnit.SECONDS));
            CountDownLatch stopping = new CountDownLatch(1);
            Future<Boolean> shutdown = executor.submit(() ->
                {
                stopping.countDown();
                Thread.currentThread().interrupt();
                closer.close();
                return Thread.currentThread().isInterrupted();
                });
            assertTrue(stopping.await(10, TimeUnit.SECONDS));
            releaseWorker.countDown();
            queued.get(10, TimeUnit.SECONDS);
            assertThrows(TimeoutException.class, () -> shutdown.get(100, TimeUnit.MILLISECONDS));
            releaseCaller.countDown();
            caller.get(10, TimeUnit.SECONDS);
            assertTrue(shutdown.get(10, TimeUnit.SECONDS));
            assertFalse(closer.hasPendingCloses());
            }
        finally
            {
            releaseWorker.countDown();
            releaseCaller.countDown();
            closer.close();
            executor.shutdownNow();
            }
        }

    @Test
    public void shouldFinishFailedTaskEvenIfFailureHandlerThrows() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1);
        try
            {
            CompletableFuture<Void> failed = closer.close(() -> {throw new IOException("close");},
                    e -> {throw new IllegalStateException("handler");});
            ExecutionException error = assertThrows(ExecutionException.class, () -> failed.get(10, TimeUnit.SECONDS));
            assertEquals("close", error.getCause().getMessage());
            assertEquals("handler", error.getCause().getSuppressed()[0].getMessage());
            AtomicBoolean closed = new AtomicBoolean();
            closer.close(() -> closed.set(true), e -> fail(e.toString())).get(10, TimeUnit.SECONDS);
            assertTrue(closed.get());
            }
        finally {closer.close();}
        assertFalse(closer.hasPendingCloses());
        }

    @Test
    public void shouldReportFailureWithoutAnotherWrite() throws Exception
        {
        JournalFileCloser closer = new JournalFileCloser(1);
        AtomicReference<IOException> error = new AtomicReference<>();
        try
            {
            CompletableFuture<Void> result = closer.close(() -> {throw new IOException("async");}, error::set);
            assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
            assertEquals("async", error.get().getMessage());
            // a rejected or failed task must not strand shutdown
            }
        finally { closer.close(); }
        assertFalse(closer.hasPendingCloses());
        }

    @Test
    public void shouldKeepSealedFilesReadableAndUnreclaimableUntilClosed() throws Exception
        {
        for (boolean exact : new boolean[] {false, true})
            {
            File dir = FileHelper.createTempDir();
            JournalFileCloser closer = new JournalFileCloser(4);
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            PartitionJournal journal = new PartitionJournal(dir, config(exact ? 64 : 80),
                    file -> closer.close(() -> {entered.countDown(); await(release); file.close();}, e -> fail(e.toString())));
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try
                {
                journal.open();
                Binary key = new Binary(new byte[] {1}), value = new Binary(new byte[40]);
                long ticket = journal.append(JournalEntry.TYPE_STORE, key, value);
                if (!exact) journal.forceRotate();
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertEquals(value, journal.read(ticket));
                assertEquals(PartitionJournal.FileState.CLOSING, journal.getFileInfo(1).getState());
                journal.release(ticket);
                assertTrue(journal.getCompactionCandidates(1.0).isEmpty());
                assertThrows(IllegalStateException.class, () -> journal.markEvacuating(1));
                CountDownLatch closing = new CountDownLatch(1);
                Future<?> close = executor.submit(() -> {closing.countDown(); journal.closeForMove();});
                assertTrue(closing.await(10, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> close.get(100, TimeUnit.MILLISECONDS));
                release.countDown();
                close.get(10, TimeUnit.SECONDS);
                journal.reopenAfterMove(dir);
                assertEquals(PartitionJournal.FileState.FULL, journal.getFileInfo(1).getState());
                assertEquals(value, journal.read(ticket));
                }
            finally
                {
                release.countDown();
                journal.close();
                closer.close();
                executor.shutdownNow();
                FileHelper.deleteDirSilent(dir);
                }
            }
        }

    @Test
    public void shouldRetainFailedSegmentAndReportFailureToSync() throws Exception
        {
        File dir = FileHelper.createTempDir();
        CompletableFuture<Void> failure = CompletableFuture.failedFuture(new IOException("close"));
        PartitionJournal journal = new PartitionJournal(dir, config(64), file ->
            {file.close(); return failure;});
        try
            {
            journal.open();
            journal.append(JournalEntry.TYPE_STORE, new Binary(new byte[] {1}), new Binary(new byte[40]));
            assertEquals(PartitionJournal.FileState.CLOSE_FAILED, journal.getFileInfo(1).getState());
            assertThrows(IOException.class, journal::sync);
            assertThrows(IOException.class, journal::awaitPendingCloses);
            assertTrue(journal.getCompactionCandidates(1.0).isEmpty());
            }
        finally {journal.close(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldPreserveSynchronousPolicy() throws Exception
        {
        File dir = FileHelper.createTempDir();
        PartitionJournal journal = new PartitionJournal(dir, config(64).setWriteSynchronous(true),
                file -> {throw new AssertionError("synchronous journal cannot offload close");});
        try
            {
            journal.open();
            long ticket = journal.append(JournalEntry.TYPE_STORE, new Binary(new byte[] {1}), new Binary(new byte[40]));
            journal.sync();
            assertEquals(PartitionJournal.FileState.FULL, journal.getFileInfo(1).getState());
            assertEquals(40, journal.read(ticket).length());
            }
        finally {journal.close(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldWaitForManagerReleaseAndRecoverValues() throws Exception
        {
        File dir = FileHelper.createTempDir();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test")
            {
            protected void closeJournalFile(Closeable file) throws IOException
                {entered.countDown(); await(release); file.close();}
            };
        manager.setJournalConfig(config(256));
        manager.enableAsyncClose(e -> fail(e.toString()), 16);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
            {
            var store = manager.open("1-1-1-1", null);
            store.ensureExtent(1);
            for (int i = 0; i < 12; i++)
                store.store(1, new Binary(new byte[] {(byte) i}), new Binary(new byte[80]), null);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertTrue(manager.hasPendingCloses());
            CountDownLatch stopping = new CountDownLatch(1);
            Future<?> closing = executor.submit(() -> {stopping.countDown(); manager.release();});
            assertTrue(stopping.await(10, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> closing.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            closing.get(10, TimeUnit.SECONDS);
            assertFalse(manager.hasPendingCloses());
            JournalPersistenceManager reopened = new JournalPersistenceManager(dir, null, "reopen");
            try
                {
                var recovered = reopened.open("1-1-1-1", null);
                for (int i = 0; i < 12; i++)
                    assertEquals(new Binary(new byte[80]), recovered.load(1, new Binary(new byte[] {(byte)i})).toBinary());
                }
            finally {reopened.release();}
            }
        finally {release.countDown(); manager.release(); executor.shutdownNow(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldReclaimObsoleteFilesOnlyAfterCloseCompletes() throws Exception
        {
        File dir = FileHelper.createTempDir();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test")
            {
            protected void closeJournalFile(Closeable file) throws IOException
                {entered.countDown(); await(release); file.close();}
            };
        manager.setJournalConfig(config(256));
        manager.enableAsyncClose(e -> fail(e.toString()), 16);
        try
            {
            var store = (JournalPersistenceManager.JournalPersistentStore) manager.open("1-1-1-1", null);
            store.ensureExtent(1);
            Binary key = new Binary(new byte[] {1}), value = new Binary(new byte[80]);
            for (int i = 0; i < 8; i++) store.store(1, key, value, null);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            PartitionJournal journal = store.getJournal();
            File sealed = new File(journal.getDirectory(), "journal-000001.coh");

            // complete the checkpoint synchronously so its reclamation has run
            var extent = store.getClass().getDeclaredMethod("getOnlyExtentState");
            extent.setAccessible(true);
            Object state = extent.invoke(store);
            var checkpoint = state.getClass().getDeclaredMethod("writeCheckpoint", String.class);
            checkpoint.setAccessible(true);
            checkpoint.invoke(state, "snapshot");
            assertTrue(store.getCheckpointFileNo() > 1);
            assertTrue(sealed.exists());
            assertEquals(PartitionJournal.FileState.CLOSING, journal.getFileInfo(1).getState());

            release.countDown();
            journal.awaitPendingCloses();
            checkpoint.invoke(state, "snapshot");
            assertFalse(sealed.exists());
            assertTrue(journal.getFiles().stream().noneMatch(info -> info.getFileId() == 1));
            assertEquals(value, store.load(1, key).toBinary());
            }
        finally {release.countDown(); manager.release(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldRetainMetadataWhenFileDeletionFails() throws Exception
        {
        File dir = FileHelper.createTempDir();
        PartitionJournal journal = new PartitionJournal(dir, config(80));
        try
            {
            journal.open();
            long ticket = journal.append(JournalEntry.TYPE_STORE, new Binary(new byte[] {1}), new Binary(new byte[40]));
            journal.forceRotate();
            journal.release(ticket);
            File sealed = new File(dir, "journal-000001.coh");
            File saved = new File(dir, "saved.coh");
            java.nio.file.Files.move(sealed.toPath(), saved.toPath());
            assertTrue(sealed.mkdir());
            File obstruction = new File(sealed, "child");
            assertTrue(obstruction.createNewFile());
            journal.markEvacuating(1);
            journal.markGarbage(1);
            assertThrows(java.io.UncheckedIOException.class, () -> journal.discard(1));
            assertEquals(PartitionJournal.FileState.FULL, journal.getFileInfo(1).getState());
            assertTrue(obstruction.delete());
            assertTrue(sealed.delete());
            java.nio.file.Files.move(saved.toPath(), sealed.toPath());
            journal.markEvacuating(1);
            journal.markGarbage(1);
            journal.discard(1);
            assertFalse(sealed.exists());
            assertTrue(journal.getFiles().stream().noneMatch(info -> info.getFileId() == 1));
            }
        finally {journal.close(); FileHelper.deleteDirSilent(dir);}
        }

    @Test
    public void shouldWaitForSnapshotRotationAndRecoverSnapshot() throws Exception
        {
        File dir = FileHelper.createTempDir(), snapshot = FileHelper.createTempDir();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test")
            {
            protected void closeJournalFile(Closeable file) throws IOException
                {entered.countDown(); await(release); file.close();}
            };
        manager.setJournalConfig(config(1024));
        manager.enableAsyncClose(e -> fail(e.toString()));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Binary key = new Binary(new byte[] {1}), value = new Binary(new byte[40]);
        try
            {
            var store = manager.open("1-1-1-1", null);
            store.ensureExtent(1);
            store.store(1, key, value, null);
            Future<?> copying = executor.submit(() -> manager.createSnapshot(snapshot));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> copying.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            copying.get(10, TimeUnit.SECONDS);
            JournalPersistenceManager recovered = new JournalPersistenceManager(snapshot, null, "snapshot");
            try
                {
                assertEquals(value, recovered.open("1-1-1-1", null).load(1, key).toBinary());
                }
            finally {recovered.release();}
            }
        finally
            {
            release.countDown();
            manager.release();
            executor.shutdownNow();
            FileHelper.deleteDirSilent(dir);
            FileHelper.deleteDirSilent(snapshot);
            }
        }

    @Test
    public void shouldLatchManagerFailureWithStoreIdentity() throws Exception
        {
        File dir = FileHelper.createTempDir();
        AtomicReference<com.oracle.coherence.persistence.PersistenceException> error = new AtomicReference<>();
        CountDownLatch failed = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        JournalPersistenceManager manager = new JournalPersistenceManager(dir, null, "test")
            {
            protected void closeJournalFile(Closeable file) throws IOException
                {await(release); file.close(); throw new IOException("delayed failure");}
            };
        manager.setJournalConfig(config(64));
        manager.enableAsyncClose(e -> {notifications.incrementAndGet(); error.set(e); failed.countDown();});
        try
            {
            var store = manager.open("1-1-1-1", null);
            store.ensureExtent(1);
            for (int i = 0; i < 3; i++)
                store.store(1, new Binary(new byte[] {(byte) i}), new Binary(new byte[40]), null);
            release.countDown();
            assertTrue(failed.await(10, TimeUnit.SECONDS));
            assertSame(store, error.get().getPersistentStore());
            assertTrue(manager.hasPendingCloses());
            assertThrows(com.oracle.coherence.persistence.PersistenceException.class,
                    () -> store.store(1, new Binary(new byte[] {2}), new Binary(new byte[40]), null));
            }
        finally {release.countDown(); manager.release(); FileHelper.deleteDirSilent(dir);}
        assertEquals(1, notifications.get());
        }

    private static PartitionJournalConfig config(int size)
        {
        return new PartitionJournalConfig().setMaximumFileSize(size).setBlockSize(16)
                .setCheckpointBytesThreshold(0);
        }

    private static void await(CountDownLatch latch) throws IOException
        {
        try
            {
            if (!latch.await(30, TimeUnit.SECONDS)) throw new IOException("close gate timed out");
            }
        catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new IOException(e);}
        }
    }
