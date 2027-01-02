/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest;
import com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.KeySetRequest;
import com.tangosol.coherence.component.util.DaemonPool;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.internal.PartitionVersions;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryWriteBuffer;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.Assert.*;

/**
 * Vary the worker count between key allocation and dispatch without racing a
 * real pool. Remote and local messages encounter those steps in opposite order.
 *
 * @author Aleks Seovic  2026.12.24
 * @since 27.01
 */
@SuppressWarnings("unchecked")
public class PartitionedCacheBulkLockOrderTest
    {
    @Test
    public void shouldKeepInvokeJobsWhenWorkersLeave() throws IOException
        {
        checkSplit("InvokeAllRequest");
        }

    @Test
    public void shouldKeepRemoveJobsWhenWorkersLeave() throws IOException
        {
        checkSplit("RemoveAllRequest");
        }

    @Test
    public void shouldKeepWholeRequestsWhenWorkersJoin() throws IOException
        {
        for (String name : SPLITTABLE)
            {
            pool.workers = 1;
            KeySetRequest request = decode(keys(name));
            pool.workers = 2;
            assertWhole(request);
            }
        }

    @Test
    public void shouldSortLocalInvokeAfterDispatch()
        {
        checkLocal("InvokeAllRequest");
        }

    @Test
    public void shouldSortLocalRemoveAfterDispatch()
        {
        checkLocal("RemoveAllRequest");
        }

    @Test
    public void shouldNotSplitAnAsyncInvoke() throws IOException
        {
        pool.workers = 2;
        for (String name : List.of("InvokeAllRequest", "ReadOnlyInvokeAllRequest"))
            {
            KeySetRequest request = keys(name);
            request.setOrderId(1L);
            request.setOwnershipVersions(new PartitionVersions(new PartitionSet(17, 0), new int[] {7}));
            assertWhole(request);
            assertWhole(decode(request));
            }
        }

    @Test
    public void shouldHonorMemberPolicyAtDecodeTime() throws IOException
        {
        pool.workers = 2;
        for (String name : List.of("MemberInvokeAllRequest", "ReadOnlyMemberInvokeAllRequest"))
            {
            assertWhole(decode(keys(name)));
            assertWhole(keys(name));
            }
        }

    @Test
    public void shouldCreateOrderedPartitionJobsEvenWithOneWorker() throws IOException
        {
        pool.workers = 1;
        service.setTaskSplitThreshold(Integer.MAX_VALUE);
        for (String name : List.of("PartitionedInvokeAllRequest", "ReadOnlyPartitionedInvokeAllRequest"))
            {
            Runnable task = preparePartitionJob(decode(keys(name)));
            assertOrdered(((PartitionedCache.InvokeAllRequest.InvokeJob) task).getMap().keySet());

            KeySetRequest request = keys(name);
            request.setOrderId(123L);
            request.setOwnershipVersions(new PartitionVersions(new PartitionSet(17, 0), new int[] {7}));
            for (KeySetRequest incoming : List.of(request, decode(request)))
                {
                incoming.setFromPollId(42L);
                KeySetRequest job = (KeySetRequest) preparePartitionJob(incoming);
                assertNotSame(incoming, job);
                assertSame(incoming.getClass(), job.getClass());
                assertSame(incoming.getFromMember(), job.getFromMember());
                assertSame(incoming.getOwnershipVersions(), job.getOwnershipVersions());
                assertEquals(42L, job.getFromPollId());
                assertEquals(123L, job.getAssociatedKey());
                assertOrdered(job.getKeySetSafe());
                }
            }
        }

    @Test
    public void shouldHonorTheConfiguredSplitThreshold() throws IOException
        {
        pool.workers = 2;
        service.setTaskSplitThreshold(ordered.size());
        for (String name : SPLITTABLE)
            {
            assertWhole(decode(keys(name)));
            }
        }

    @Test
    public void shouldDecideIndependentlyForEachRetry() throws IOException
        {
        for (String name : SPLITTABLE)
            {
            pool.workers = 2;
            KeySetRequest initial = decode(keys(name));
            KeySetRequest retry   = (KeySetRequest) initial.cloneMessage();
            retry.setFromMember(service.getThisMember());
            pool.workers = 1;
            assertWhole(retry);
            assertNotSame(initial.getKeySet(), retry.getKeySetSafe());
            }
        }

    @Test
    public void shouldSortOtherConcurrentBulkRequests() throws IOException
        {
        pool.workers = 2;
        for (String name : List.of("GetAllRequest", "KeyListenerAllRequest"))
            {
            KeySetRequest request = keys(name);
            assertOrdered(request.getKeySetSafe());
            assertOrdered(decode(request).getKeySetSafe());
            }

        Map<Binary, Binary> entries = new LinkedHashMap<>();
        ordered.reversed().forEach(key -> entries.put(key, Binary.NO_BINARY));
        var put = (PartitionedCache.PutAllRequest) service.instantiateMessage("PutAllRequest");
        put.setFromMember(service.getThisMember());
        put.setMap(entries);
        assertOrdered(put.getMapSafe().keySet());
        assertOrdered(decode(put).getMapSafe().keySet());
        }

    private Runnable preparePartitionJob(KeySetRequest request)
        {
        pool.tasks.clear();
        service.partitionJobs = null;
        request.onReceived();
        assertEquals(1, pool.tasks.size());
        Runnable task = pool.tasks.get(0);
        assertTrue(task instanceof PartitionedCache.PartitionedInvokeTask);
        assertEquals(request.getAssociatedKey(), ((DistributedCacheRequest) task).getAssociatedKey());
        assertNull("partition jobs must be prepared on the admitted worker", service.partitionJobs);

        task.run();
        assertNotNull(service.partitionJobs);
        assertEquals(1, service.partitionJobs.size());
        assertEquals("a single worker must not queue helpers", 1, pool.tasks.size());
        return service.partitionJobs.get(0);
        }

    private void checkSplit(String name) throws IOException
        {
        pool.workers = 2;
        KeySetRequest request = decode(keys(name));
        pool.workers = 1;
        request.onReceived();
        assertEquals(1, pool.tasks.size());
        Runnable task = pool.tasks.get(0);
        assertNotSame("hash-ordered keys must not run as one whole request", request, task);
        Map<Binary, ?> map = task instanceof PartitionedCache.InvokeAllRequest.InvokeJob job
                ? job.getMap() : ((PartitionedCache.RemoveAllRequest.RemoveJob) task).getMap();
        assertOrdered(map.keySet());
        }

    private void checkLocal(String name)
        {
        pool.workers = 1;
        KeySetRequest request = keys(name);
        request.onReceived();
        assertEquals(1, pool.tasks.size());
        assertTrue(request == pool.tasks.get(0));
        pool.workers = 2;
        Set<Binary> copy = request.getKeySetSafe();
        assertNotSame(request.getKeySet(), copy);
        assertOrdered(copy);
        }

    private void assertWhole(KeySetRequest request)
        {
        pool.tasks.clear();
        request.onReceived();
        assertEquals(1, pool.tasks.size());
        assertTrue("expected the whole request", request == pool.tasks.get(0));
        assertOrdered(request.getKeySetSafe());
        }

    private void assertOrdered(Set<Binary> keys)
        {
        assertEquals("binary lock order", ordered, new ArrayList<>(keys));
        }

    private KeySetRequest keys(String name)
        {
        KeySetRequest request = (KeySetRequest) service.instantiateMessage(name);
        request.setFromMember(service.getThisMember());
        request.setKeySet(new LinkedHashSet<>(ordered.reversed()));
        return request;
        }

    private <T extends Message> T decode(T request) throws IOException
        {
        BinaryWriteBuffer buffer = new BinaryWriteBuffer(256);
        request.write(buffer.getBufferOutput());
        T copy = (T) service.instantiateMessage(request.getMessageType());
        copy.setFromMember(remote);
        copy.read(buffer.getReadBuffer().getBufferInput());
        return copy;
        }

    private static class TestService extends PartitionedCache
        {
        TestService(RecordingPool pool)
            {
            super("BulkLockOrder", null, true);
            setDaemonPool(pool);
            setConcurrent(true);
            setPartitionCount(17);
            setTaskSplitThreshold(1);
            setSerializer(new DefaultSerializer());
            }

        @Override
        public Member getThisMember()
            {
            return local;
            }

        @Override
        public int getKeyPartition(Binary key)
            {
            // one partition, so every key must appear in one ordered job
            return 0;
            }

        @Override
        protected List<Runnable> createPartitionedInvokeJobs(DistributedCacheRequest request)
            {
            // retain the real operations for lock-order assertions without executing storage access
            partitionJobs = super.createPartitionedInvokeJobs(request);
            return List.of();
            }

        private List<Runnable> partitionJobs;
        private final Member local = new Member();
        }

    private static class RecordingPool extends DaemonPool
        {
        @Override
        public int getDaemonCount()
            {
            return workers;
            }

        @Override
        public void add(Runnable task)
            {
            tasks.add(task);
            }

        int workers;
        final List<Runnable> tasks = new ArrayList<>();
        }

    private static final List<String> SPLITTABLE = List.of("InvokeAllRequest", "ReadOnlyInvokeAllRequest", "RemoveAllRequest");

    private final RecordingPool pool = new RecordingPool();
    private final TestService service = new TestService(pool);
    private final Member remote = new Member();
    private final List<Binary> ordered = IntStream.range(0, 32)
            .mapToObj(i -> new Binary(new byte[] {(byte) i})).toList();
    }
