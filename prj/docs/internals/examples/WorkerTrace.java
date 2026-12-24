/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.oracle.coherence.common.base.Associated;
import com.tangosol.coherence.component.util.DaemonPool;
import com.tangosol.internal.util.DefaultDaemonPoolDependencies;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Pair a platform worker dump with the work that has no stack yet. */
public class WorkerTrace
    {
    record Task(String key, Runnable action) implements Runnable, Associated<String>
        {
        public String getAssociatedKey()
            {
            return key;
            }

        public void run()
            {
            action.run();
            }
        }

    public static void main(String[] args) throws InterruptedException
        {
        var deps = new DefaultDaemonPoolDependencies();
        deps.setName("WorkerTrace");
        deps.setThreadCountMin(2);
        deps.setThreadCountMax(2);
        deps.setThreadCount(2);
        var pool = new DaemonPool();
        pool.setDependencies(deps);

        var started  = new CountDownLatch(2);
        var releaseA = new CountDownLatch(1);
        var releaseB = new CountDownLatch(1);
        var ranA2    = new CountDownLatch(1);
        var ranC     = new CountDownLatch(1);
        var workers  = new Thread[2];

        pool.start();
        try
            {
            pool.add(new Task("A", () -> hold(workers, 0, started, releaseA)));
            pool.add(new Task("B", () -> hold(workers, 1, started, releaseB)));
            await(started, "both workers");
            pool.add(new Task("A", ranA2::countDown));
            pool.add(new Task("C", ranC::countDown));

            dump(pool, workers, 2, true);
            releaseB.countDown();
            await(ranC, "unrelated C");
            if (ranA2.getCount() == 0)
                {
                throw new AssertionError("A2 ran before A1 returned");
                }
            System.out.println("C ran while A1 still held A");
            dump(pool, workers, 1, false);
            releaseA.countDown();
            await(ranA2, "successor A2");
            System.out.println("A2 ran after A1 returned");
            }
        finally
            {
            releaseA.countDown();
            releaseB.countDown();
            pool.stop();
            pool.join(10000);
            }
        }

    private static void hold(Thread[] workers, int index, CountDownLatch started, CountDownLatch release)
        {
        workers[index] = Thread.currentThread();
        started.countDown();
        try
            {
            release.await();
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            }
        }

    private static void dump(DaemonPool pool, Thread[] workers, int expected, boolean runnable)
        {
        int backlog = pool.getBacklog();
        boolean available = Arrays.stream(pool.getQueues()).anyMatch(queue -> queue.isAvailable());
        System.out.printf("Queued %s, backlog=%d, available=%s%n",
                runnable ? "A2 and C" : "A2", backlog, available);
        if (backlog != expected || available != runnable)
            {
            throw new AssertionError("Unexpected queue state");
            }
        for (Thread worker : workers)
            {
            System.out.println(worker.getName());
            for (var frame : worker.getStackTrace())
                {
                System.out.println("    " + frame);
                }
            }
        }

    private static void await(CountDownLatch latch, String name) throws InterruptedException
        {
        if (!latch.await(15, TimeUnit.SECONDS))
            {
            throw new AssertionError("Timed out waiting for " + name);
            }
        }
    }
