/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.util.CopyOnWriteMap;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapIndex;
import com.tangosol.util.SimpleMapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.Test;

import static org.junit.Assert.*;

/** Verify initial index registration across a weak queue iterator and worker completion. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PartitionedCacheIndexSchedulingTest
    {
    @Test
    public void shouldMergeIntoQueuedRequest()
        {
        verify(false, false, false, false);
        }

    @Test
    public void shouldMergeAnotherCacheIntoQueuedRequest()
        {
        verify(false, false, false, true);
        }

    @Test
    public void shouldRescheduleConsumedRequestWithAnotherPendingRequest()
        {
        verify(true, true, false, false);
        }

    @Test
    public void shouldRescheduleAnotherCacheAfterRequestWasConsumed()
        {
        verify(true, true, false, true);
        }

    @Test
    public void shouldRescheduleAfterLastPendingRequestCompletes()
        {
        verify(true, false, false, false);
        }

    @Test
    public void shouldRescheduleWhileRequestIsProcessing()
        {
        verify(true, true, true, false);
        }

    @Test
    public void shouldRetainQueuedAllIndexesRequest()
        {
        Service service = new Service();
        PartitionedCache.UpdateIndexRequest request = new PartitionedCache.UpdateIndexRequest();
        request.setPartition(PARTITION);
        service.enqueue(request);
        service.scheduleInitialIndexUpdate(PARTITION, MapEvent.ENTRY_INSERTED, STORAGE, ADDED, INDEX);
        assertNull(service.scheduled);
        assertTrue(service.queue.contains(request));
        assertNull(request.getUpdateMap());
        }

    @Test
    public void shouldRescheduleConsumedAllIndexesRequestWithAnotherPendingRequest()
        {
        verify(true, true, false, false, true);
        }

    @Test
    public void shouldRescheduleConsumedAllIndexesRequestWithoutAnotherPendingRequest()
        {
        verify(true, false, false, false, true);
        }

    private void verify(boolean consume, boolean second, boolean processing, boolean otherCache)
        {
        verify(consume, second, processing, otherCache, false);
        }

    private void verify(boolean consume, boolean second, boolean processing, boolean otherCache, boolean allIndexes)
        {
        Service service = new Service();
        PartitionedCache.UpdateIndexRequest first = request(otherCache ? OTHER : STORAGE, FIRST);
        if (allIndexes)
            {
            first.setUpdateMap(null);
            }
        service.enqueue(first);
        if (second)
            {
            service.enqueue(request(STORAGE, SECOND));
            }
        service.queue.consume = consume;
        service.queue.leaveProcessing = processing;

        service.scheduleInitialIndexUpdate(PARTITION, MapEvent.ENTRY_INSERTED, STORAGE, ADDED, INDEX);

        boolean delivered = includes(service.scheduled) || includes(service.queue.frozen);
        for (PartitionedCache.UpdateIndexRequest queued : service.queue)
            {
            delivered |= includes(queued.getUpdateMap());
            }
        assertTrue("registration must reach a queued request or the worker's frozen input", delivered);
        if (!consume)
            {
            assertNull("a still-queued request should retain batching", service.scheduled);
            assertSame(INDEX, ((Map) first.getUpdateMap().get(STORAGE)).get(ADDED));
            }
        else
            {
            assertNotNull("a consumed request cannot accept a new registration", service.scheduled);
            assertFalse(includes(service.queue.frozen));
            }
        }

    private static boolean includes(Map update)
        {
        Map indexes = update == null ? null : (Map) update.get(STORAGE);
        return indexes != null && indexes.get(ADDED) == INDEX;
        }

    private static PartitionedCache.UpdateIndexRequest request(Storage storage, ValueExtractor extractor)
        {
        Map indexes = new CopyOnWriteMap(HashMap.class);
        indexes.put(extractor, INDEX);
        Map update = new CopyOnWriteMap(HashMap.class);
        update.put(storage, indexes);
        PartitionedCache.UpdateIndexRequest request = new PartitionedCache.UpdateIndexRequest();
        request.setPartition(PARTITION);
        request.setUpdateMap(update);
        return request;
        }

    private static class Service extends PartitionedCache
        {
        Service()
            {
            setIndexPendingPartitions(new ConcurrentHashMap());
            setIndexProcessingPartitions(new ConcurrentHashMap());
            queue.service = this;
            }

        @Override
        public void onInit() {}

        @Override
        public ConcurrentLinkedQueue getPendingIndexUpdate()
            {
            return queue;
            }

        @Override
        public void scheduleIndexUpdate(int partition, int event, Map update)
            {
            assertEquals(PARTITION, partition);
            assertEquals(MapEvent.ENTRY_INSERTED, event);
            scheduled = update;
            }

        void enqueue(PartitionedCache.UpdateIndexRequest request)
            {
            queue.add(request);
            updatePendingIndexPartition(request.getPartition(), true);
            }

        final WorkerQueue queue = new WorkerQueue();
        Map scheduled;
        }

    private static class WorkerQueue extends ConcurrentLinkedQueue<PartitionedCache.UpdateIndexRequest>
        {
        @Override
        public Iterator<PartitionedCache.UpdateIndexRequest> iterator()
            {
            Iterator<PartitionedCache.UpdateIndexRequest> iterator = super.iterator();
            return new Iterator<PartitionedCache.UpdateIndexRequest>()
                {
                public boolean hasNext()
                    {
                    return iterator.hasNext();
                    }

                public PartitionedCache.UpdateIndexRequest next()
                    {
                    PartitionedCache.UpdateIndexRequest request = iterator.next();
                    if (consume)
                        {
                        // a weak iterator can return a request consumed by another thread
                        consume = false;
                        assertTrue(WorkerQueue.this.remove(request));
                        service.updateProcessingIndexPartition(PARTITION, true);
                        frozen = new HashMap();
                        if (request.getUpdateMap() != null)
                            {
                            request.getUpdateMap().forEach((storage, indexes) ->
                                    frozen.put(storage, new HashMap((Map) indexes)));
                            }
                        // An all-index rebuild has already read the old extractor registry;
                        // the new registration has not happened at this interleaving point.
                        if (!leaveProcessing)
                            {
                            // the worker completes A while B keeps this partition pending
                            service.updateProcessingIndexPartition(PARTITION, false);
                            service.updatePendingIndexPartition(PARTITION, false);
                            }
                        }
                    return request;
                    }
                };
            }

        Service service;
        boolean consume;
        boolean leaveProcessing;
        Map frozen;
        }

    private static final int PARTITION = 7;
    private static final ValueExtractor FIRST = new ReflectionExtractor("first");
    private static final ValueExtractor SECOND = new ReflectionExtractor("second");
    private static final ValueExtractor ADDED = new ReflectionExtractor("added");
    private static final Storage STORAGE = new Storage() { @Override public void onInit() {} };
    private static final Storage OTHER = new Storage() { @Override public void onInit() {} };
    private static final MapIndex INDEX = new SimpleMapIndex(ADDED, false, null, null);
    }
