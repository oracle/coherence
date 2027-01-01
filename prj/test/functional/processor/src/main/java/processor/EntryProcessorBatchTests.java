/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.NamedCache;
import com.tangosol.net.RequestIncompleteException;
import com.tangosol.net.events.EventDispatcher;
import com.tangosol.net.events.EventInterceptor;
import com.tangosol.net.events.partition.cache.EntryEvent;
import com.tangosol.net.events.partition.cache.EntryProcessorEvent;
import com.tangosol.net.partition.KeyPartitioningStrategy;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Base;
import com.tangosol.util.CompositeKey;
import com.tangosol.util.Filters;
import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;
import com.tangosol.util.Processors;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.filter.PartitionedFilter;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.*;

/**
 * Completion, rollback and execution events for one storage-side batch.
 *
 * @since 27.01
 */
public class EntryProcessorBatchTests extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldCommitKeyBatch() throws Exception
        {
        exercise(false, Outcome.SUCCESS);
        }

    @Test
    public void shouldCommitFilteredBatch() throws Exception
        {
        exercise(true, Outcome.SUCCESS);
        }

    @Test
    public void shouldRollBackKeyBatchOnProcessingFailure() throws Exception
        {
        exercise(false, Outcome.PROCESSING);
        }

    @Test
    public void shouldRollBackFilteredBatchOnProcessingFailure() throws Exception
        {
        exercise(true, Outcome.PROCESSING);
        }

    @Test
    public void shouldRollBackKeyBatchOnResultConversionFailure() throws Exception
        {
        exercise(false, Outcome.CONVERSION);
        }

    @Test
    public void shouldRollBackFilteredBatchOnResultConversionFailure() throws Exception
        {
        exercise(true, Outcome.CONVERSION);
        }

    @Test
    public void shouldReportReadOnlyInputsOnSuccess() throws Exception
        {
        exercise(false, Outcome.READ_ONLY);
        }

    @Test
    public void shouldReportOnlyExplicitProgressOnFailure() throws Exception
        {
        exercise(false, Outcome.PARTIAL);
        }

    private void exercise(boolean filtered, Outcome outcome) throws Exception
        {
        NamedCache<Integer, Set<Integer>> primary = getNamedCache("dist-pool-test-batch");
        NamedCache<CompositeKey<Integer, Integer>, Integer> associated = getNamedCache(ASSOCIATED);
        primary.clear();
        associated.clear();

        PartitionedCache service = (PartitionedCache) ((SafeService) primary.getCacheService()).getRunningService();
        KeyPartitioningStrategy strategy = service.getKeyPartitioningStrategy();
        int partition = strategy.getKeyPartition(0);
        Map<Integer, Set<Integer>> initial = new HashMap<>();
        for (int key = 0; initial.size() < 3; key++)
            {
            if (strategy.getKeyPartition(key) == partition)
                {
                initial.put(key, Set.of(1));
                }
            }
        primary.putAll(initial);
        ValueExtractor<Set<Integer>, Set<Integer>> extractor = ValueExtractor.identity();
        PartitionedFilter<Set<Integer>> filter = new PartitionedFilter<>(Filters.containsAny(extractor, 1),
                new PartitionSet(service.getPartitionCount(), partition));
        if (filtered)
            {
            primary.addIndex(extractor, false, null);
            assertEquals(initial.keySet(), primary.keySet(filter));
            }

        CompletableFuture<Set<Integer>> executed = new CompletableFuture<>();
        EventInterceptor<EntryProcessorEvent> observer = event ->
            {
            Set<Integer> keys = new HashSet<>();
            event.getEntrySet().forEach(entry -> keys.add((Integer) entry.getKey()));
            executed.complete(keys);
            };
        AtomicInteger inserts = new AtomicInteger();
        EventInterceptor<EntryEvent<?, ?>> inserting = event -> inserts.incrementAndGet();
        EventDispatcher dispatcher = service.getStorage(primary.getCacheName()).getEventDispatcher();
        EventDispatcher other = service.getStorage(ASSOCIATED).getEventDispatcher();
        dispatcher.addEventInterceptor("batch-executed", observer, Set.of(EntryProcessorEvent.Type.EXECUTED), false);
        other.addEventInterceptor("batch-inserting", inserting, Set.of(EntryEvent.Type.INSERTING), false);
        try
            {
            EntryProcessor<Integer, Set<Integer>, Object> processor = switch (outcome)
                {
                case READ_ONLY -> Processors.readOnly(entry -> entry.getKey());
                case PARTIAL   -> new PartialProcessor();
                default        -> new BatchProcessor(outcome);
                };
            Supplier<Map<Integer, Object>> invoke = () -> filtered
                    ? primary.invokeAll(filter, processor) : primary.invokeAll(initial.keySet(), processor);
            boolean success = outcome == Outcome.SUCCESS || outcome == Outcome.READ_ONLY;
            RuntimeException failure = null;
            if (success)
                {
                Map<Integer, Object> results = invoke.get();
                assertEquals(initial.keySet(), results.keySet());
                results.forEach((key, result) -> assertEquals(key, result));
                }
            else
                {
                failure = assertThrows(RuntimeException.class, invoke::get);
                String message = outcome == Outcome.CONVERSION ? "result conversion failed" : "second entry failed";
                String details = Base.getDeepMessage(failure, "\n");
                assertTrue(details, details.contains(message));
                }

            Set<Integer> completed = executed.get(10, TimeUnit.SECONDS);
            Map<Integer, Set<Integer>> expected = new HashMap<>(initial);
            Map<CompositeKey<Integer, Integer>, Integer> pairs = new HashMap<>();
            if (outcome == Outcome.PARTIAL)
                {
                assertEquals(1, completed.size());
                assertTrue(initial.keySet().containsAll(completed));
                expected.put(completed.iterator().next(), Set.of(2));
                }
            else if (outcome == Outcome.SUCCESS)
                {
                initial.keySet().forEach(key ->
                    {
                    expected.put(key, Set.of(2));
                    pairs.put(new CompositeKey<>(key, 1), key);
                    });
                }
            assertEquals(pairs.size(), associated.size());
            assertEquals(pairs, associated.getAll(pairs.keySet()));
            assertEquals(expected, primary.getAll(initial.keySet()));
            if (outcome != Outcome.PARTIAL)
                {
                assertEquals(success ? initial.keySet() : Set.of(), completed);
                assertEquals(pairs.size(), inserts.get());
                }
            if (!success && !filtered)
                {
                Set<Integer> failed = new HashSet<>(initial.keySet());
                failed.removeAll(completed);
                assertEquals(failed, ((RequestIncompleteException) failure).getPartialResult());
                }
            }
        finally
            {
            dispatcher.removeEventInterceptor("batch-executed");
            other.removeEventInterceptor("batch-inserting");
            if (filtered)
                {
                primary.removeIndex(extractor);
                }
            }
        }

    private enum Outcome { SUCCESS, PROCESSING, CONVERSION, READ_ONLY, PARTIAL }

    private static class BatchProcessor implements EntryProcessor<Integer, Set<Integer>, Object>
        {
        BatchProcessor(Outcome outcome)
            {
            f_outcome = outcome;
            }

        @Override
        public Object process(Entry<Integer, Set<Integer>> entry)
            {
            Integer key = entry.getKey();
            entry.setValue(Set.of(2));
            entry.asBinaryEntry().getAssociatedEntry(ASSOCIATED, new CompositeKey<>(key, 1)).setValue(key);
            if (++m_count == 2 && (f_outcome == Outcome.PROCESSING || f_outcome == Outcome.PARTIAL))
                {
                throw new IllegalStateException("second entry failed");
                }
            return f_outcome == Outcome.CONVERSION ? new FailingResult() : key;
            }

        private final Outcome f_outcome;
        private int m_count;
        }

    private static class PartialProcessor extends BatchProcessor
        {
        PartialProcessor()
            {
            super(Outcome.PARTIAL);
            }

        @Override
        public Map<Integer, Object> processAll(Set<? extends Entry<Integer, Set<Integer>>> entries)
            {
            for (var iterator = entries.iterator(); iterator.hasNext(); )
                {
                process(iterator.next());
                iterator.remove();
                }
            return Map.of();
            }
        }

    private static class FailingResult implements Serializable
        {
        private void writeObject(ObjectOutputStream out) throws IOException
            {
            throw new IOException("result conversion failed");
            }
        }

    private static final String ASSOCIATED = "dist-pool-test-batch-associated";
    }
