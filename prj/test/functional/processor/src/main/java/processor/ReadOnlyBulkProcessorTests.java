/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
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
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.Processors;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Read-only invokeAll, including both owner dispatch paths.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
public class ReadOnlyBulkProcessorTests extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldPreserveSplitAndUnsplitWorkingSets()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-split");
        Map<Integer, Integer> data = data(512);
        cache.putAll(data);
        PartitionedCache service = service(cache);
        int threshold = service.getTaskSplitThreshold();
        try
            {
            for (int limit : new int[] {1, 1000})
                {
                service.setTaskSplitThreshold(limit);
                Projection.calls.set(0);
                assertEquals(data, cache.invokeAll(data.keySet(), new Projection()));
                if (limit == 1)
                    {
                    assertTrue(Projection.calls.get() > 1);
                    }
                else
                    {
                    assertEquals(1, Projection.calls.get());
                    }
                assertEquals(data, cache.getAll(data.keySet()));
                }
            }
        finally
            {
            service.setTaskSplitThreshold(threshold);
            }
        }

    @Test
    public void shouldMatchPlainResultsForAbsentNullAndDuplicateKeys()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-presence");
        cache.put(1, 1);
        cache.put(2, null);
        List<Integer> keys = List.of(1, 2, 3, 1);
        Map<Integer, Integer> plain = cache.invokeAll(keys, e -> e.isPresent() ? e.getValue() : Integer.valueOf(-1));
        Map<Integer, Integer> actual = cache.invokeAll(keys,
                Processors.readOnly(e -> e.isPresent() ? e.getValue() : Integer.valueOf(-1)));
        assertEquals(plain, actual);
        assertTrue(actual.containsKey(2));
        assertNull(actual.get(2));
        assertEquals(Integer.valueOf(-1), actual.get(3));
        assertTrue(cache.invokeAll(Collections.emptySet(), new Projection()).isEmpty());
        assertFalse(cache.containsKey(3));
        }

    @Test
    public void shouldSupportIndexedPartialAndUnindexedFilters()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-filter");
        Map<Integer, Integer> data = data(512);
        cache.putAll(data);
        ValueExtractor<Integer, Integer> value = IdentityExtractor.INSTANCE();
        Filter<Integer> lower = Filters.less(value, 100);
        Filter<Integer> upper = Filters.greater(new ReflectionExtractor<Integer, Integer>("intValue"), 50);
        assertFilter(cache, lower, 100);
        cache.addIndex(value, false, null);
        try
            {
            assertFilter(cache, lower, 100);
            assertFilter(cache, lower.and(upper), 49);
            assertFilter(cache, Filters.always(), 512);
            assertFilter(cache, Filters.less(value, 0), 0);
            }
        finally
            {
            cache.removeIndex(value);
            }
        }

    private void assertFilter(NamedCache<Integer, Integer> cache, Filter<Integer> filter, int size)
        {
        Map<Integer, Integer> plain = cache.invokeAll(filter, e -> e.getValue());
        Projection.calls.set(0);
        assertEquals(size, plain.size());
        assertEquals(plain, cache.invokeAll(filter, new Projection()));
        assertEquals(size == 0 ? 0 : 1, Projection.calls.get());
        }

    @Test
    public void shouldRespectSparseImmutableResultsAndIteratorRemoval()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-sparse");
        cache.putAll(data(16));
        Map<Integer, Integer> expected = new HashMap<>();
        expected.put(1, 1);
        expected.put(2, null);
        assertEquals(expected, cache.invokeAll(data(16).keySet(), new Sparse()));
        assertEquals(expected, cache.invokeAll(Filters.always(), new Sparse()));
        assertEquals(data(16), cache.getAll(data(16).keySet()));
        }

    @Test
    public void shouldReportOnlyUnprocessedKeysAndAllowSubsequentWrites()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-failure");
        cache.putAll(data(4));
        PartitionedCache service = service(cache);
        int threshold = service.getTaskSplitThreshold();
        try
            {
            service.setTaskSplitThreshold(1000);
            RequestIncompleteException failure = assertThrows(RequestIncompleteException.class,
                    () -> cache.invokeAll(data(4).keySet(), new FailAfterOne()));
            Collection<?> failed = (Collection<?>) failure.getPartialResult();
            assertEquals(3, failed.size());
            assertFalse(failed.contains(FailAfterOne.completed));
            assertThrows(RuntimeException.class, () -> cache.invokeAll(Filters.always(), new FailAfterOne()));
            assertEquals(data(4), cache.getAll(data(4).keySet()));
            cache.invokeAll(Filters.always(), entry ->
                {
                entry.setValue(11);
                return null;
                });
            assertEquals(Integer.valueOf(11), cache.get(0));
            }
        finally
            {
            service.setTaskSplitThreshold(threshold);
            }
        }

    @Test
    public void shouldPreserveStoreAndExpiryCoordination()
        {
        NamedCache<String, Integer> cache = getNamedCache("roep-load");
        Set<String> keys = Set.of("one", "two", "three");
        ReadOnlyProcessorTests.Loader.calls.set(0);
        InvocableMap.EntryProcessor<String, Integer, Integer> read = Processors.readOnly(entry ->
            {
            BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
            assertTrue(binary.isReadOnly());
            assertTrue(((PartitionedCache.InvocationContext) binary.getContext()).isReadOnly());
            assertSame(binary, binary.getBackingMapContext().getReadOnlyEntry(binary.getBinaryKey()));
            return entry.getValue();
            });
        Map<String, Integer> loaded = cache.invokeAll(keys, read);
        assertEquals(Map.of("one", 41, "two", 41, "three", 41), loaded);
        assertEquals(loaded, cache.invokeAll(Filters.always(), read));
        assertEquals(3, ReadOnlyProcessorTests.Loader.calls.get());

        NamedCache<String, Integer> sliding = getNamedCache("roep-sliding");
        for (boolean filter : new boolean[] {false, true})
            {
            sliding.put("test", 1, 5000L);
            assertEquals(Map.of("test", 1), filter ? sliding.invokeAll(Filters.always(), read)
                    : sliding.invokeAll(Set.of("test"), read));
            assertTrue(sliding.invoke("test", Processors.readOnly(e -> e.asBinaryEntry().getExpiry())) > 10000L);
            }
        }

    @Test
    public void shouldKeepBulkIntentOnRetry()
        {
        PartitionedCache service = service(getNamedCache("dist-pool-test-roep-retry"));
        PartitionedCache.InvokeAllRequest keys = (PartitionedCache.InvokeAllRequest)
                service.instantiateMessage("ReadOnlyInvokeAllRequest");
        PartitionedCache.InvokeFilterRequest filter = (PartitionedCache.InvokeFilterRequest)
                service.instantiateMessage("ReadOnlyInvokeFilterRequest");
        keys.setOrderId(772L);
        filter.setOrderId(773L);
        PartitionedCache.InvokeAllRequest retryKeys = (PartitionedCache.InvokeAllRequest) keys.cloneMessage();
        PartitionedCache.InvokeFilterRequest retryFilter = (PartitionedCache.InvokeFilterRequest) filter.cloneMessage();
        assertTrue(retryKeys instanceof PartitionedCache.ReadOnlyInvokeAllRequest);
        assertTrue(retryFilter instanceof PartitionedCache.ReadOnlyInvokeFilterRequest);
        assertEquals(772L, retryKeys.getOrderId());
        assertEquals(773L, retryFilter.getOrderId());
        assertFalse(keys.isReadOnly());
        assertFalse(filter.isReadOnly());
        }

    static Map<Integer, Integer> data(int count)
        {
        Map<Integer, Integer> data = new HashMap<>();
        for (int i = 0; i < count; ++i)
            {
            data.put(i, i);
            }
        return data;
        }

    static PartitionedCache service(NamedCache<?, ?> cache)
        {
        return (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        }

    public static class Projection implements InvocableMap.EntryProcessor<Integer, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        public Integer process(InvocableMap.Entry<Integer, Integer> entry)
            {
            throw new AssertionError("processAll must not be replaced by single-key calls");
            }

        public Map<Integer, Integer> processAll(Set<? extends InvocableMap.Entry<Integer, Integer>> entries)
            {
            calls.incrementAndGet();
            Map<Integer, Integer> results = new HashMap<>();
            for (Iterator<? extends InvocableMap.Entry<Integer, Integer>> iter = entries.iterator(); iter.hasNext(); )
                {
                BinaryEntry<Integer, Integer> entry = iter.next().asBinaryEntry();
                assertTrue(entry.isReadOnly());
                assertTrue(((PartitionedCache.InvocationContext) entry.getContext()).getEntryStatuses().isEmpty());
                assertSame(entry, entry.getBackingMapContext().getReadOnlyEntry(entry.getBinaryKey()));
                assertThrows(UnsupportedOperationException.class, () -> entry.setValue(0));
                results.put(entry.getKey(), entry.getValue());
                iter.remove();
                }
            return results;
            }

        static final AtomicInteger calls = new AtomicInteger();
        }

    public static class Sparse extends Projection
        {
        public Map<Integer, Integer> processAll(Set<? extends InvocableMap.Entry<Integer, Integer>> entries)
            {
            Map<Integer, Integer> result = new HashMap<>();
            entries.removeIf(entry ->
                {
                if (entry.getKey() == 1 || entry.getKey() == 2)
                    {
                    result.put(entry.getKey(), entry.getKey() == 1 ? entry.getValue() : null);
                    }
                return true;
                });
            return Collections.unmodifiableMap(result);
            }
        }

    public static class FailAfterOne extends Projection
        {
        public Map<Integer, Integer> processAll(Set<? extends InvocableMap.Entry<Integer, Integer>> entries)
            {
            Iterator<? extends InvocableMap.Entry<Integer, Integer>> iter = entries.iterator();
            completed = iter.next().getKey();
            iter.remove();
            iter.next().setValue(99);
            throw new AssertionError("setValue did not fail");
            }

        static volatile Integer completed;
        }
    }
