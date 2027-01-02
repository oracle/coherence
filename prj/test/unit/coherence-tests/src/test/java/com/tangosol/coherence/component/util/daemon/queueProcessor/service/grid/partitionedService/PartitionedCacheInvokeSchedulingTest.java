/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest;
import com.tangosol.coherence.component.util.DaemonPool;
import com.tangosol.net.PriorityTask;
import com.tangosol.util.Binary;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Bounded invoke admission, shared reservations and cancellation races.
 *
 * @author Aleks Seovic  2027.01.02
 * @since 27.01
 */
public class PartitionedCacheInvokeSchedulingTest
    {
    @Test
    public void shouldAdmitOneFilteredRequestBeforePartitionExpansion()
        {
        TestService service = new TestService();
        var request = (PartitionedCache.InvokeFilterRequest) service.request(true);
        request.setRequestMask(new com.tangosol.net.partition.PartitionSet(257).fill());
        request.onReceived();
        assertEquals(1, service.tasks.size());
        assertEquals(0, service.prepared);
        }

    @Test
    public void shouldAdmitOneKeyRequestBeforePartitionExpansion()
        {
        TestService service = new TestService();
        var request = (PartitionedCache.InvokeAllRequest) service.request(false);
        Set<Binary> keys = new java.util.HashSet<>();
        for (int part = 0; part < 100; ++part)
            {
            keys.add(com.tangosol.util.ExternalizableHelper.toBinary(part));
            }
        request.setKeySet(keys);
        request.onReceived();
        assertEquals(1, service.tasks.size());
        assertEquals(0, service.prepared);
        }

    @Test
    public void shouldAdmitOnlyOneTaskBeforeReservingHelpers()
        {
        for (boolean filter : new boolean[]{false, true})
            {
            TestService service = new TestService();
            service.submitPartitionedInvoke(service.request(filter));
            assertEquals(1, service.tasks.size());
            assertEquals(0, service.prepared);
            assertEquals(0, service.reserved.get());
            service.tasks.get(0).run();
            assertEquals(3, service.tasks.size());
            assertEquals(257, service.executed.get());
            assertEquals(2, service.reserved.get());
            service.tasks.get(1).run();
            service.tasks.get(2).run();
            service.assertReleased();
            }
        }

    @Test public void shouldDrainOnSingleWorker() { sequential(1, 1); }
    @Test public void shouldDrainWhenOtherWorkersAreOccupied() { sequential(4, 4); }

    private void sequential(int workers, int active)
        {
        TestService service = new TestService();
        when(service.pool.getDaemonCount()).thenReturn(workers);
        when(service.pool.getActiveDaemonCount()).thenReturn(active);
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        assertEquals(1, service.tasks.size());
        assertEquals(257, service.executed.get());
        service.assertReleased();
        }

    @Test
    public void shouldShareTheQueryAndAggregationHelperBudget()
        {
        TestService service = new TestService();
        assertEquals(3, service.reservePartitionedWorkLanes(257));
        service.submitPartitionedInvoke(service.request(false));
        service.tasks.get(0).run();
        assertEquals(1, service.tasks.size());
        assertEquals(257, service.executed.get());
        assertEquals(2, service.reserved.get());
        service.releasePartitionedWorkLanes(2);
        service.assertReleased();
        }

    @Test
    public void shouldRetainOrderedAssociationUntilEveryPartitionFinishes()
        {
        TestService service = new TestService();
        DistributedCacheRequest request = service.request(false);
        request.setOrderId(42);
        service.submitPartitionedInvoke(request);
        DistributedCacheRequest task = (DistributedCacheRequest) service.tasks.get(0);
        assertEquals(Long.valueOf(42), task.getAssociatedKey());
        task.run();
        assertEquals(1, service.tasks.size());
        assertEquals(257, service.executed.get());
        service.assertReleased();
        }

    @Test
    public void shouldPreservePriorityTimeoutsAndReadOnlyClassification()
        {
        TestService service = new TestService();
        DistributedCacheRequest request = new PartitionedCache.ReadOnlyPartitionedInvokeFilterRequest();
        request.setService(service);
        ((PartitionedCache.InvokeFilterRequest) request).setRequestMask(service.instantiatePartitionSet(1));
        deadline(request, Long.MAX_VALUE);
        request.setSchedulingPriority(PriorityTask.SCHEDULE_IMMEDIATE);
        request.setExecutionTimeoutMillis(1234);
        request.setRequestTimeoutMillis(5678);
        service.submitPartitionedInvoke(request);
        service.tasks.get(0).run();
        for (Runnable runnable : service.tasks)
            {
            DistributedCacheRequest task = (DistributedCacheRequest) runnable;
            // Read-through processors retain the original conservative pool classification.
            assertEquals(request.isReadOnly(), task.isReadOnly());
            assertEquals(PriorityTask.SCHEDULE_IMMEDIATE, task.getSchedulingPriority());
            assertEquals(1234, task.getExecutionTimeoutMillis());
            assertEquals(5678, task.getRequestTimeoutMillis());
            task.run();
            }
        service.assertReleased();
        }

    @Test
    public void shouldCancelBeforeAdmissionWithoutReservingOrExecuting()
        {
        TestService service = new TestService();
        service.submitPartitionedInvoke(service.request(true));
        PriorityTask task = (PriorityTask) service.tasks.get(0);
        task.runCanceled(false);
        task.runCanceled(true);
        ((Runnable) task).run();
        assertEquals(0, service.prepared);
        assertEquals(0, service.executed.get());
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldReleaseReservationsWhenHelperSubmissionFails()
        {
        TestService service = new TestService();
        service.rejectAt = 3;
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        service.tasks.forEach(Runnable::run);
        assertEquals(0, service.executed.get());
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldReportInitialSubmissionFailure()
        {
        TestService service = new TestService();
        service.rejectAt = 1;
        service.submitPartitionedInvoke(service.request(true));
        assertEquals(0, service.executed.get());
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldReleaseReservationsWhenPreparingJobsFails()
        {
        TestService service = new TestService();
        service.prepareFailure = true;
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldStopClaimingAfterWorkerFailure()
        {
        TestService service = new TestService();
        service.work = () -> { throw new IllegalStateException("work"); };
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        service.tasks.forEach(Runnable::run);
        assertEquals(1, service.executed.get());
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldReleaseHelpersOnRequestTimeout()
        {
        TestService service = new TestService();
        DistributedCacheRequest request = service.request(true);
        deadline(request, 1);
        service.submitPartitionedInvoke(request);
        service.tasks.get(0).run();
        service.tasks.forEach(Runnable::run);
        assertEquals(0, service.executed.get());
        assertEquals(1, service.failures.size());
        service.assertReleased();
        }

    @Test
    public void shouldNotReleaseARunningHelpersReservationBeforeExit() throws Exception
        {
        TestService service = new TestService();
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        service.work = () ->
            {
            entered.countDown();
            try { assertTrue(release.await(15, SECONDS)); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
            };
        service.submitPartitionedInvoke(service.request(true));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> initial = executor.submit(service.tasks.get(0));
            assertTrue(service.submitted.await(15, SECONDS));
            Future<?> helper = executor.submit(service.tasks.get(1));
            assertTrue(entered.await(15, SECONDS));
            ((PriorityTask) service.tasks.get(1)).runCanceled(true);
            assertEquals("running helper still owns one permit", 1, service.reserved.get());
            service.tasks.get(2).run();
            assertEquals(2, service.executed.get());
            release.countDown();
            initial.get(15, SECONDS);
            helper.get(15, SECONDS);
            assertEquals(1, service.failures.size());
            service.tasks.forEach(Runnable::run);
            assertEquals(2, service.executed.get());
            service.assertReleased();
            }
        finally
            {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(15, SECONDS));
            }
        }

    @Test
    public void shouldDiscardUnusedHelpersWithoutFailingCompletedWork()
        {
        TestService service = new TestService();
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        assertEquals(257, service.executed.get());
        ((PriorityTask) service.tasks.get(1)).runCanceled(false);
        ((PriorityTask) service.tasks.get(2)).runCanceled(true);
        service.tasks.forEach(Runnable::run);
        assertTrue(service.failures.isEmpty());
        service.assertReleased();
        }

    @Test
    public void shouldIgnoreCancellationAfterCompletion()
        {
        TestService service = new TestService();
        when(service.pool.getDaemonCount()).thenReturn(1);
        service.submitPartitionedInvoke(service.request(true));
        service.tasks.get(0).run();
        ((PriorityTask) service.tasks.get(0)).runCanceled(true);
        assertTrue(service.failures.isEmpty());
        service.assertReleased();
        }

    private static void deadline(DistributedCacheRequest request, long deadline)
        {
        if (request instanceof PartitionedCache.InvokeFilterRequest filtered)
            {
            filtered.setRequestTimeout(deadline);
            }
        else
            {
            ((PartitionedCache.InvokeAllRequest) request).setRequestTimeout(deadline);
            }
        }

    private static class TestService extends PartitionedCache
        {
        TestService()
            {
            super("PartitionedCacheInvokeSchedulingTest", null, true);
            setPartitionCount(257);
            setDaemonPool(pool);
            when(pool.isStarted()).thenReturn(true);
            when(pool.getDaemonCount()).thenReturn(4);
            when(pool.getActiveDaemonCount()).thenReturn(1);
            doAnswer(invocation ->
                {
                if (adds.incrementAndGet() == rejectAt) { throw new IllegalStateException("submission"); }
                tasks.add(invocation.getArgument(0));
                if (tasks.size() == 3) { submitted.countDown(); }
                return null;
                }).when(pool).add(any(Runnable.class));
            }

        DistributedCacheRequest request(boolean filter)
            {
            DistributedCacheRequest request;
            if (filter)
                {
                var filtered = new PartitionedInvokeFilterRequest();
                filtered.setRequestMask(instantiatePartitionSet(1));
                request = filtered;
                }
            else
                {
                var keyed = new PartitionedInvokeAllRequest();
                keyed.setKeySet(Set.of(com.tangosol.util.ExternalizableHelper.toBinary(1)));
                request = keyed;
                }
            request.setService(this);
            deadline(request, Long.MAX_VALUE);
            return request;
            }

        @Override
        protected List<Runnable> createPartitionedInvokeJobs(DistributedCacheRequest request)
            {
            ++prepared;
            if (prepareFailure) { throw new IllegalStateException("prepare"); }
            List<Runnable> jobs = new ArrayList<>();
            for (int i = 0; i < 257; ++i)
                {
                jobs.add(() -> { executed.incrementAndGet(); work.run(); });
                }
            return jobs;
            }

        @Override
        protected int reservePartitionedWorkLanes(int count)
            {
            int lanes = super.reservePartitionedWorkLanes(count);
            reserved.addAndGet(lanes - 1);
            return lanes;
            }

        @Override
        protected void releasePartitionedWorkLanes(int count)
            {
            super.releasePartitionedWorkLanes(count);
            assertTrue("released an unowned reservation", reserved.addAndGet(-count) >= 0);
            }

        @Override
        protected void failPartitionedInvoke(DistributedCacheRequest request, Throwable failure)
            {
            failures.add(failure);
            }

        void assertReleased()
            {
            assertEquals(0, reserved.get());
            when(pool.getDaemonCount()).thenReturn(4);
            when(pool.getActiveDaemonCount()).thenReturn(1);
            assertEquals(3, reservePartitionedWorkLanes(257));
            releasePartitionedWorkLanes(2);
            }

        final DaemonPool pool = mock(DaemonPool.class);
        final List<Runnable> tasks = new CopyOnWriteArrayList<>();
        final List<Throwable> failures = new CopyOnWriteArrayList<>();
        final AtomicInteger executed = new AtomicInteger();
        final AtomicInteger reserved = new AtomicInteger();
        final AtomicInteger adds = new AtomicInteger();
        final CountDownLatch submitted = new CountDownLatch(1);
        Runnable work = () -> {};
        int prepared;
        int rejectAt;
        boolean prepareFailure;
        }
    }
