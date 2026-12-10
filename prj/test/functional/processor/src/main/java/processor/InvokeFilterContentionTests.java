/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.net.NamedCache;

import com.tangosol.util.ConcurrentMap;
import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.SegmentedConcurrentMap;
import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.filter.AlwaysFilter;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static java.util.concurrent.TimeUnit.SECONDS;

import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Regression tests for overlapping filter-based invocations (GitHub issue 166).
 */
public class InvokeFilterContentionTests
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "2");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldIncrementTheValueCommittedWhileWaitingForTheLock()
            throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-invoke-contention");
        cache.put(KEY, 0);

        assertEquals(Map.of(KEY, 2), invokeConcurrently(cache, AlwaysFilter.INSTANCE(), /* fRemove */ false));
        assertEquals(Integer.valueOf(2), cache.get(KEY));
        }

    @Test
    public void shouldIncrementTheCurrentValueWhenUsingAnIndex()
            throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-invoke-contention-indexed");
        // a key index lets the filter use an index while the processor still reads the backing value
        ValueExtractor<Integer, String> extractor = new KeyExtractor<>();
        cache.addIndex(extractor, false, null);
        cache.put(KEY, 0);

        assertEquals(Map.of(KEY, 2), invokeConcurrently(cache, Filters.equal(extractor, KEY), /* fRemove */ false));
        assertEquals(Integer.valueOf(2), cache.get(KEY));
        }

    @Test
    public void shouldSkipAnEntryThatStopsMatchingTheIndexedFilterWhileWaitingForTheLock()
            throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-invoke-contention-no-longer-matches");
        IdentityExtractor<Integer>  extractor = IdentityExtractor.INSTANCE();
        cache.addIndex(extractor, false, null);
        cache.put(KEY, 0);

        assertTrue(invokeConcurrently(cache, Filters.equal(extractor, 0), /* fRemove */ false).isEmpty());
        assertEquals(Integer.valueOf(1), cache.get(KEY));
        }

    @Test
    public void shouldSkipAnEntryRemovedWhileWaitingForTheLock()
            throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-invoke-contention-removed");
        cache.put(KEY, 0);

        assertTrue(invokeConcurrently(cache, AlwaysFilter.INSTANCE(), /* fRemove */ true).isEmpty());
        assertFalse(cache.containsKey(KEY));
        }

    private Map<String, Integer> invokeConcurrently(NamedCache<String, Integer> cache, Filter<Integer> filter,
                                                   boolean fRemove)
            throws Exception
        {
        PartitionedCache    service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        ConcurrentMap<?, ?> locks   = service.getStorage(cache.getCacheName()).getResourceControlMap();
        Collection<?>       waiters = service.getResourceCoordinator().getContentionMap().values();

        InvocationGate  gate     = new InvocationGate(new CountDownLatch(1), new CountDownLatch(1));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        s_gate = gate;
        try
            {
            Future<Map<String, Integer>> first = executor.submit(
                    () -> cache.invokeAll(filter, new BlockingProcessor(fRemove)));
            assertTrue("first invocation did not start processing", gate.f_entered.await(30, SECONDS));

            Future<Map<String, Integer>> second = executor.submit(
                    () -> cache.invokeAll(filter, new IncrementProcessor()));

            // the second invocation has selected the key and is waiting for the first to commit
            Eventually.assertDeferred(() -> waiters.stream()
                    .filter(SegmentedConcurrentMap.LockableEntry.class::isInstance)
                    .map(SegmentedConcurrentMap.LockableEntry.class::cast)
                    .anyMatch(entry -> entry.getSource() == locks && entry.isContended()),
                    is(true), Eventually.within(20, SECONDS));

            gate.f_proceed.countDown();
            first.get(30, SECONDS);
            return second.get(30, SECONDS);
            }
        finally
            {
            gate.f_proceed.countDown();
            executor.shutdownNow();
            s_gate = null;
            }
        }

    public static class BlockingProcessor
            extends IncrementProcessor
        {
        BlockingProcessor(boolean fRemove)
            {
            f_fRemove = fRemove;
            }

        @Override
        public Integer process(Entry<String, Integer> entry)
            {
            InvocationGate gate = s_gate;
            gate.f_entered.countDown();
            try
                {
                assertTrue("first invocation was not released", gate.f_proceed.await(60, SECONDS));
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
                }

            if (f_fRemove)
                {
                entry.remove(false);
                return null;
                }
            return super.process(entry);
            }

        private final boolean f_fRemove;
        }

    public static class IncrementProcessor
            implements EntryProcessor<String, Integer, Integer>
        {
        @Override
        public Integer process(Entry<String, Integer> entry)
            {
            int nValue = entry.getValue(0) + 1;
            entry.setValue(nValue);
            return nValue;
            }
        }

    private static class InvocationGate
        {
        private InvocationGate(CountDownLatch entered, CountDownLatch proceed)
            {
            f_entered = entered;
            f_proceed = proceed;
            }

        private final CountDownLatch f_entered;
        private final CountDownLatch f_proceed;
        }

    private static final String KEY = "key";

    private static volatile InvocationGate s_gate;
    }
