/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.common.base.Logger;
import com.oracle.coherence.common.util.DaemonThreadFactory;

import java.io.Closeable;
import java.io.IOException;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * One bounded close queue per backup manager. A blocked device must not
 * consume the common pool used by checkpoint and compaction tasks.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
class JournalFileCloser
        implements AutoCloseable
    {
    JournalFileCloser(int cQueue)
        {
        this(cQueue, new DaemonThreadFactory("JournalFileCloser-"));
        }

    JournalFileCloser(int cQueue, ThreadFactory factory)
        {
        f_executor = new ThreadPoolExecutor(1, 1, 1, TimeUnit.MINUTES,
                new ArrayBlockingQueue<>(cQueue), factory);
        f_executor.allowCoreThreadTimeOut(true);
        }

    /**
     * Take ownership of a sealed append handle. If the queue is full or
     * shutting down, close inline with the original IOException semantics.
     * A failure handler must post to the service without waiting for it.
     */
    CompletableFuture<Void> close(Closeable file, Consumer<IOException> onFailure)
            throws IOException
        {
        CompletableFuture<Void> result = new CompletableFuture<>();
        AtomicBoolean claimed = new AtomicBoolean();
        f_cPending.incrementAndGet();
        Runnable task = () ->
            {
            if (!claimed.compareAndSet(false, true))
                {
                return;
                }
            try
                {
                file.close();
                result.complete(null);
                }
            catch (Throwable t)
                {
                IOException failure = t instanceof IOException e ? e : new IOException(t);
                try
                    {
                    reportFailure(failure, onFailure);
                    }
                finally
                    {
                    result.completeExceptionally(failure);
                    }
                }
            finally
                {
                completeClose();
                }
            };

        RuntimeException rejected = null;
        // prevent another submission from queuing behind a worker that fails to start
        synchronized (f_executor)
            {
            try
                {
                f_executor.execute(task);
                }
            catch (RuntimeException e)
                {
                f_executor.remove(task);
                rejected = e;
                }
            }
        if (rejected != null && claimed.compareAndSet(false, true))
            {
            try
                {
                file.close();
                result.complete(null);
                }
            catch (Throwable t)
                {
                IOException failure = t instanceof IOException e ? e : new IOException(t);
                try
                    {
                    reportFailure(failure, onFailure);
                    }
                finally
                    {
                    result.completeExceptionally(failure);
                    }
                throw failure;
                }
            finally
                {
                completeClose();
                }
            }
        return result;
        }

    private void reportFailure(IOException failure, Consumer<IOException> onFailure)
        {
        try
            {
            onFailure.accept(failure);
            }
        catch (Throwable e)
            {
            if (e != failure)
                {
                failure.addSuppressed(e);
                }
            Logger.err("Failed to deliver journal close failure", failure);
            }
        }

    boolean hasPendingCloses()
        {
        return f_cPending.get() != 0;
        }

    @Override
    public void close()
        {
        f_executor.shutdown();
        boolean fInterrupted = false;
        while (!f_executor.isTerminated())
            {
            try
                {
                f_executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                }
            catch (InterruptedException e)
                {
                fInterrupted = true;
                }
            }
        // rejected tasks may still be closing inline after the worker terminates
        synchronized (f_cPending)
            {
            while (hasPendingCloses())
                {
                try
                    {
                    f_cPending.wait();
                    }
                catch (InterruptedException e)
                    {
                    fInterrupted = true;
                    }
                }
            }
        if (fInterrupted)
            {
            Thread.currentThread().interrupt();
            }
        }

    private void completeClose()
        {
        synchronized (f_cPending)
            {
            if (f_cPending.decrementAndGet() == 0)
                {
                f_cPending.notifyAll();
                }
            }
        }

    private final ThreadPoolExecutor f_executor;
    private final AtomicInteger      f_cPending = new AtomicInteger();
    }
