/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.util.daemon.queueProcessor.Service;
import com.tangosol.net.DaemonPoolType;
import com.tangosol.net.PriorityTask;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Verify bounded virtual-pool shutdown without losing track of active threads.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
public class VirtualDaemonPoolShutdownTest
    {
    @Test
    public void shouldJoinVirtualTasksAfterStop() throws Exception
        {
        verifyJoin(PriorityTask.SCHEDULE_STANDARD, false);
        }

    @Test
    public void shouldJoinPriorityPlatformTasksAfterStop() throws Exception
        {
        verifyJoin(PriorityTask.SCHEDULE_IMMEDIATE, false);
        }

    @Test
    public void shouldPreserveCallerInterruption() throws Exception
        {
        verifyJoin(PriorityTask.SCHEDULE_STANDARD, true);
        }

    @Test
    public void shouldJoinAnUnstartedPool()
        {
        assertTrue(createPool().join(1L));
        }

    @Test
    public void shouldWaitWithoutTimeoutWhenZeroIsSpecified() throws Exception
        {
        Service.VirtualDaemonPool pool = createPool();
        DelayedExitTask task = new DelayedExitTask(PriorityTask.SCHEDULE_STANDARD);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        CountDownLatch joining = new CountDownLatch(1);
        pool.start();
        try
            {
            pool.add(task);
            assertTrue(task.started.await(5, TimeUnit.SECONDS));
            pool.stop();
            Future<Boolean> result = caller.submit(() ->
                {
                joining.countDown();
                return pool.join(0L);
                });
            assertTrue(joining.await(5, TimeUnit.SECONDS));
            try
                {
                result.get(100, TimeUnit.MILLISECONDS);
                fail("join(0) must wait for the running task");
                }
            catch (TimeoutException expected)
                {
                // the task has not been released yet
                }
            task.release.countDown();
            assertTrue(result.get(5, TimeUnit.SECONDS));
            assertFalse(task.timedOut);
            }
        finally
            {
            task.release.countDown();
            pool.stop();
            caller.shutdownNow();
            assertTrue(caller.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(pool.join(5000L));
            }
        }

    @Test
    public void shouldNotWaitForTheCallingWorker() throws Exception
        {
        Service.VirtualDaemonPool pool = createPool();
        java.util.concurrent.CompletableFuture<Boolean> result = new java.util.concurrent.CompletableFuture<>();
        pool.start();
        try
            {
            pool.add(() -> result.complete(pool.join(0L)));
            assertFalse(result.get(5, TimeUnit.SECONDS));
            }
        finally
            {
            pool.stop();
            assertTrue(pool.join(5000L));
            }
        }

    private void verifyJoin(int priority, boolean interrupt) throws Exception
        {
        Service.VirtualDaemonPool pool = createPool();
        DelayedExitTask task = new DelayedExitTask(priority);
        pool.start();
        try
            {
            pool.add(task);
            assertTrue(task.started.await(5, TimeUnit.SECONDS));
            pool.stop();
            assertFalse(pool.isStarted());
            assertFalse("stop must retain the still-running task", pool.join(25L));
            if (interrupt)
                {
                Thread.currentThread().interrupt();
                assertFalse(pool.join(1000L));
                assertTrue(Thread.interrupted());
                }
            task.release.countDown();
            assertTrue(pool.join(5000L));
            assertEquals(0L, task.finished.getCount());
            assertFalse(task.timedOut);
            }
        finally
            {
            Thread.interrupted();
            task.release.countDown();
            pool.stop();
            assertTrue(pool.join(5000L));
            }
        }

    private Service.VirtualDaemonPool createPool()
        {
        VirtualDaemonPoolComponentTest.TestServiceDependencies deps =
                new VirtualDaemonPoolComponentTest.TestServiceDependencies();
        deps.setThreadPriority(Thread.NORM_PRIORITY);
        deps.setDefaultWorkerThreadCountMin(1);
        deps.setDaemonPoolType(DaemonPoolType.VIRTUAL);
        VirtualDaemonPoolComponentTest.TestService service =
                new VirtualDaemonPoolComponentTest.TestService("VirtualDaemonPoolShutdownTest");
        service.setDependencies(deps);
        Service.VirtualDaemonPool pool = (Service.VirtualDaemonPool) service.getDaemonPool();
        pool.setInternalGuardian(service);
        return pool;
        }

    private static class DelayedExitTask implements Runnable, PriorityTask
        {
        private DelayedExitTask(int priority)
            {
            this.priority = priority;
            }

        public void run()
            {
            started.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try
                {
                while (release.getCount() != 0)
                    {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0)
                        {
                        timedOut = true;
                        break;
                        }
                    try
                        {
                        release.await(remaining, TimeUnit.NANOSECONDS);
                        }
                    catch (InterruptedException ignored)
                        {
                        // deliberately keep running until the test allows completion
                        }
                    }
                }
            finally
                {
                finished.countDown();
                }
            }

        public int getSchedulingPriority() { return priority; }
        public long getExecutionTimeoutMillis() { return TIMEOUT_NONE; }
        public long getRequestTimeoutMillis() { return TIMEOUT_NONE; }
        public void runCanceled(boolean abandoned) {}

        private final int priority;
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private volatile boolean timedOut;
        }
    }
