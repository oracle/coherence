/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service;

import com.oracle.coherence.common.base.Associated;
import com.oracle.coherence.common.base.Disposable;
import com.oracle.coherence.testing.SystemPropertyResource;

import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest;
import com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.partialRequest.FilterRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.ReadBuffer.BufferInput;

import com.tangosol.net.PriorityTask;
import com.tangosol.net.internal.PartitionVersions;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.cache.KeyAssociation;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filters;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertThrows;

/**
 * Unit tests for worker-side request deserialization.
 */
public class GridDeserializationOffloadTest
    {
    @Test
    public void shouldDefaultToEightKiBAndAllowOptOut()
        {
        String sProperty = "coherence.service.deserialization.threshold";
        try (SystemPropertyResource ignored = new SystemPropertyResource(sProperty, "0"))
            {
            Grid disabled = new PartitionedCache();
            assertThat(disabled.getDeserializationThreshold(), is(0));

            System.clearProperty(sProperty);
            Grid service = new PartitionedCache();
            assertThat(service.getDeserializationThreshold(), is(8192));
            }
        }

    @Test
    public void shouldOffloadOnlyEligibleMessagesAtOrAboveThreshold()
        {
        TestGrid service = new TestGrid();
        service.setThreshold(16);

        assertThat(service.shouldOffload(incoming(service, 15, true, null)), is(false));
        assertThat(service.shouldOffload(incoming(service, 16, true, null)), is(true));
        assertThat(service.shouldOffload(incoming(service, 17, true, null)), is(true));
        assertThat(service.shouldOffload(incomingKeyRequest(service, 32)), is(false));
        assertThat(service.shouldOffload(incoming(service, 32, false, null)), is(false));

        Message msgDecoded = incoming(service, 32, true, null);
        msgDecoded.setDeserializationRequired(false);
        assertThat(service.shouldOffload(msgDecoded), is(false));

        service.setThreshold(0);
        assertThat(service.shouldOffload(incoming(service, 32, true, null)), is(false));

        service.setThreshold(16);
        service.getTestDaemonPool().setRunning(false);
        assertThat(service.shouldOffload(incoming(service, 32, true, null)), is(false));
        }

    @Test
    public void shouldReadOrderIdBeforeDecidingWhetherToTransferInput()
            throws Exception
        {
        checkOrderId(PartitionedCache.InvokeFilterRequest::new);
        checkOrderId(PartitionedCache.ReadOnlyInvokeFilterRequest::new);
        }

    private void checkOrderId(Supplier<PartitionedCache.InvokeFilterRequest> factory)
            throws Exception
        {
        for (long lOrderId : new long[] {0, 4321})
            {
            TestGrid service = new TestGrid();
            service.setThreshold(1);
            service.m_fReadBody = true;

            var sent = factory.get();
            sent.setService(service);
            sent.setFromPollId(1);
            sent.setCacheId(7);
            sent.setOrderId(lOrderId);
            sent.setFilter(Filters.always());
            sent.setProcessorBinary(new Binary(new byte[] {4, 2}));

            PartitionSet parts = new PartitionSet(17);
            parts.add(5);
            sent.setRequestMask(parts);
            sent.setOwnershipVersions(new PartitionVersions(parts, new int[] {23}));

            var buffer = new ByteArrayWriteBuffer(256);
            var out    = buffer.getBufferOutput();
            out.writeShort(1);
            out.writeShort(sent.getMessageType());
            sent.writeInternal(out);
            sent.write(out);

            var received   = factory.get();
            var controller = new CountingDisposable();
            received.setService(service);
            received.setReadBuffer(buffer.getReadBuffer());
            received.setBufferController(controller);
            received.setDeserializationRequired(true);

            assertThat(service.deserializeMessage(received), is(lOrderId != 0));
            assertThat(received.getOrderId(), is(lOrderId));
            assertThat(received.getRequestMask(), is(parts));
            List<Runnable> tasks = service.getTestDaemonPool().getTasks();
            if (lOrderId == 0)
                {
                assertThat(tasks.size(), is(1));
                assertThat(controller.getDisposeCount(), is(0));
                assertThat(received.getFilter() == null, is(true));
                tasks.get(0).run();
                assertThat(service.getEnqueuedMessages().get(0), sameInstance(received));
                }
            else
                {
                assertThat(tasks.isEmpty(), is(true));
                assertThat(received.getOwnershipVersions().getVersion(5), is(23));
                }

            assertThat(received.getFilter(), is(sent.getFilter()));
            assertThat(received.getProcessorBinary(), is(sent.getProcessorBinary()));
            assertThat(controller.getDisposeCount(), is(1));
            }
        }

    @Test
    public void shouldDeserializeUnassociatedAndReenterReceivePath()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        service.setThreshold(16);
        service.offload(msg);

        Runnable task = service.getTestDaemonPool().getTasks().get(0);
        assertThat(task, instanceOf(PriorityTask.class));
        assertThat(task, not(instanceOf(Associated.class)));
        assertThat(task, not(instanceOf(KeyAssociation.class)));

        PriorityTask priorityTask = (PriorityTask) task;
        assertThat(priorityTask.getSchedulingPriority(), is(PriorityTask.SCHEDULE_STANDARD));
        assertThat(priorityTask.getExecutionTimeoutMillis(), is(PriorityTask.TIMEOUT_DEFAULT));
        assertThat(priorityTask.getRequestTimeoutMillis(), is(PriorityTask.TIMEOUT_DEFAULT));

        task.run();

        assertThat(service.getDeserializeCount(), is(1));
        assertThat(service.getEnqueuedMessages().size(), is(1));
        assertThat(service.getEnqueuedMessages().get(0), sameInstance(msg));
        assertThat(msg.isDeserializationRequired(), is(false));
        assertThat(controller.getDisposeCount(), is(1));

        priorityTask.runCanceled(false);
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldReleaseIncomingBufferWhenCanceledBeforeExecution()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        service.offload(msg);
        Runnable task = service.getTestDaemonPool().getTasks().get(0);

        service.cancelPendingTasks();
        ((PriorityTask) task).runCanceled(false);
        task.run();

        assertThat(service.getDeserializeCount(), is(0));
        assertThat(service.getEnqueuedMessages().isEmpty(), is(true));
        assertThat(msg.isDeserializationRequired(), is(false));
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldReleaseInsteadOfDecodingIfPoolStopsBeforeTaskStarts()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        service.offload(msg);
        service.getTestDaemonPool().setRunning(false);
        service.getTestDaemonPool().getTasks().get(0).run();

        assertThat(service.getDeserializeCount(), is(0));
        assertThat(service.getEnqueuedMessages().isEmpty(), is(true));
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldReleaseIncomingBufferWhenValidationRejectsMessage()
        {
        RejectingGrid      service    = new RejectingGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        assertThat(service.deserializeMessage(msg), is(false));
        assertThat(msg.isDeserializationRequired(), is(false));
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldNotRequeueMessageWhenWorkerDeserializationRejectsIt()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        service.setDeserializeResult(false);
        service.offload(msg);
        service.getTestDaemonPool().getTasks().get(0).run();

        assertThat(service.getDeserializeCount(), is(1));
        assertThat(service.getEnqueuedMessages().isEmpty(), is(true));
        assertThat(msg.isDeserializationRequired(), is(false));
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldReleaseIncomingBufferWhenSubmissionFails()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();
        Message            msg        = incoming(service, 32, true, controller);

        service.getTestDaemonPool().setFailOnAdd(true);

        assertThrows(IllegalStateException.class, () -> service.offload(msg));
        assertThat(msg.isDeserializationRequired(), is(false));
        assertThat(controller.getDisposeCount(), is(1));
        }

    @Test
    public void shouldOptInOnlyAuditedFilterTypes()
        {
        TestGrid service = new TestGrid();
        service.setThreshold(1);

        for (Message msg : List.of(new PartitionedCache.QueryRequest(),
                                   new PartitionedCache.PartitionedQueryRequest(),
                                   new PartitionedCache.InvokeFilterRequest(),
                                   new PartitionedCache.ReadOnlyInvokeFilterRequest(),
                                   new PartitionedCache.AggregateFilterRequest()))
            {
            prepare(msg, service, 32, new CountingDisposable());
            assertThat(service.shouldOffload(msg), is(true));
            msg.setBufferController(null);
            assertThat(service.shouldOffload(msg), is(false));
            }

        for (Message msg : List.of(new PartitionedCache.InvokeRequest(),
                                   new PartitionedCache.InvokeAllRequest(),
                                   new PartitionedCache.ReadOnlyInvokeRequest(),
                                   new PartitionedCache.ReadOnlyInvokeAllRequest(),
                                   new PartitionedCache.ReadOnlyInvokeFilterRequest() {},
                                   new PartitionedCache.PutRequest(),
                                   new PartitionedCache.PutAllRequest(),
                                   new PartitionedCache.ClearRequest(),
                                   new PartitionedCache.StorageConfirmRequest(),
                                   new PartitionedCache.IndexRequest(),
                                   new PartitionedCache.QueryRequest() {}))
            {
            prepare(msg, service, 32, new CountingDisposable());
            assertThat(service.shouldOffload(msg), is(false));
            }
        }

    @Test
    public void shouldDiscardLateCompletionWithoutReleasingDuringDecode()
        {
        for (boolean fAbandoned : new boolean[] {false, true})
            {
            TestGrid           service    = new TestGrid();
            CountingDisposable controller = new CountingDisposable();
            Message            msg        = incoming(service, 32, true, controller);

            service.offload(msg);
            Runnable task = service.getTestDaemonPool().getTasks().get(0);
            service.m_onDecode = () ->
                {
                if (fAbandoned)
                    {
                    ((PriorityTask) task).runCanceled(true);
                    }
                else
                    {
                    service.cancelPendingTasks();
                    }
                assertThat(controller.getDisposeCount(), is(0));
                };

            task.run();
            assertThat(service.getEnqueuedMessages().isEmpty(), is(true));
            assertThat(controller.getDisposeCount(), is(1));
            }
        }

    @Test
    public void shouldRejectSubmissionAfterShutdown()
        {
        TestGrid           service    = new TestGrid();
        CountingDisposable controller = new CountingDisposable();

        service.cancelPendingTasks();
        service.offload(incoming(service, 32, true, controller));

        assertThat(service.getTestDaemonPool().getTasks().isEmpty(), is(true));
        assertThat(controller.getDisposeCount(), is(1));
        }

    private static Message incoming(Grid service, int cb, boolean fEligible, Disposable controller)
        {
        Message msg = fEligible
                ? new PartitionedCache.QueryRequest(null, service, false)
                : new Message(null, service, false);

        return prepare(msg, service, cb, controller == null ? new CountingDisposable() : controller);
        }

    private static Message prepare(Message msg, Grid service, int cb, Disposable controller)
        {

        msg.setService(service);
        msg.setReadBuffer(new Binary(new byte[cb]));
        msg.setBufferController(controller);
        msg.setDeserializationRequired(true);
        return msg;
        }

    private static Message incomingKeyRequest(Grid service, int cb)
        {
        return prepare(new DistributedCacheKeyRequest(null, service, false), service, cb, new CountingDisposable());
        }

    // ----- test helpers -------------------------------------------------

    /** Test service exposing the worker-side deserialization seams. */
    public static class TestGrid
            extends PartitionedCache
        {
        public TestGrid()
            {
            super(null, null, false);
            setSerializer(ExternalizableHelper.ensureSerializer(null));
            }

        @Override
        public TestDaemonPool getDaemonPool()
            {
            return f_pool;
            }

        @Override
        protected boolean deserializeFilterBody(FilterRequest msg, BufferInput input)
            {
            m_cDeserialize++;
            if (m_onDecode != null)
                {
                m_onDecode.run();
                }
            return m_fReadBody ? super.deserializeFilterBody(msg, input) : m_fDeserializeResult;
            }

        @Override
        protected void enqueueDeserializedMessage(Message msg)
            {
            m_listEnqueued.add(msg);
            }

        public void cancelPendingTasks()
            {
            cancelPendingDeserializationTasks();
            }

        public int getDeserializeCount()
            {
            return m_cDeserialize;
            }

        public List<Message> getEnqueuedMessages()
            {
            return m_listEnqueued;
            }

        public TestDaemonPool getTestDaemonPool()
            {
            return f_pool;
            }

        public void offload(Message msg)
            {
            offloadDeserialization(new DeserializeMessageTask(this, (FilterRequest) msg,
                    msg.getReadBuffer().getBufferInput()));
            }

        public void setThreshold(int cb)
            {
            setDeserializationThreshold(cb);
            }

        public void setDeserializeResult(boolean fResult)
            {
            m_fDeserializeResult = fResult;
            }

        public boolean shouldOffload(Message msg)
            {
            return shouldOffloadDeserialization(msg);
            }

        private final TestDaemonPool f_pool = new TestDaemonPool();

        private final List<Message> m_listEnqueued = new ArrayList<>();

        private boolean m_fReadBody;
        private Runnable m_onDecode;
        private int m_cDeserialize;

        private boolean m_fDeserializeResult = true;
        }

    /** Grid whose validation policy rejects every incoming message. */
    public static class RejectingGrid
            extends PartitionedCache
        {
        public RejectingGrid()
            {
            super(null, null, false);
            }

        @Override
        protected boolean validateMessage(Message msg)
            {
            return false;
            }
        }

    /** DaemonPool stub that captures submitted tasks. */
    public static class TestDaemonPool
            extends PartitionedCache.DaemonPool
        {
        public TestDaemonPool()
            {
            super(null, null, false);
            }

        @Override
        public boolean isStarted()
            {
            return m_fRunning;
            }

        @Override
        public void add(Runnable task)
            {
            m_listTasks.add(task);
            if (m_fFailOnAdd)
                {
                throw new IllegalStateException("simulated submission failure");
                }
            }

        public List<Runnable> getTasks()
            {
            return m_listTasks;
            }

        public void setFailOnAdd(boolean fFailOnAdd)
            {
            m_fFailOnAdd = fFailOnAdd;
            }

        public void setRunning(boolean fRunning)
            {
            m_fRunning = fRunning;
            }

        private final List<Runnable> m_listTasks = new ArrayList<>();

        private boolean m_fFailOnAdd;

        private boolean m_fRunning = true;
        }

    /** Disposable that records exactly-once buffer release. */
    public static class CountingDisposable
            implements Disposable
        {
        @Override
        public void dispose()
            {
            m_cDispose++;
            }

        public int getDisposeCount()
            {
            return m_cDispose;
            }

        private int m_cDispose;
        }
    }
