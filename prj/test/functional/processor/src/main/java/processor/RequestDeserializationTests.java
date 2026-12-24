/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.internal.util.VirtualThreads;

import com.tangosol.net.AsyncNamedMap;
import com.tangosol.net.NamedCache;

import com.tangosol.util.Aggregators;
import com.tangosol.util.Filters;
import com.tangosol.util.Processors;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.InFilter;

import java.io.DataInput;
import java.io.IOException;

import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * COH-28113: a small request must not pass a large request in the same
 * asynchronous unit of order. Check execution, not just future completion.
 */
public class RequestDeserializationTests
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void startStorage()
        {
        Properties props = new Properties();
        String sPool = System.getProperty("coherence.test.offload.pool", "fixed");
        if ("fixed".equals(sPool))
            {
            props.setProperty("coherence.distributed.threads", "4");
            }
        else if ("virtual".equals(sPool))
            {
            props.setProperty("coherence.test.daemonpool", "virtual");
            }
        props.setProperty("coherence.serialization.allowed", WorkerFilter.class.getName());
        props.setProperty("coherence.distributed.transport.reliable", "tmb");
        startCacheServer("RequestDeserialization", "processor", "coherence-cache-config.xml", props);
        }

    @Test
    public void shouldDecodeUnorderedFilterOnWorkerByDefault()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-worker");
        cache.put(0, 0);
        assertEquals(Set.of(0), cache.keySet(new WorkerFilter(values())));
        }

    @Test
    public void shouldDecodeReadOnlyFilterOnWorker()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-read-only");
        cache.put(0, 0);
        assertEquals(Map.of(0, 0), cache.invokeAll(new WorkerFilter(values()),
                Processors.readOnly(entry -> entry.asBinaryEntry().isReadOnly() ? entry.getValue() : -1)));
        }

    @Test
    public void shouldPreserveReadOnlyFilterOrderAcrossThreshold()
            throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-read-only-order");
        var async = cache.async(AsyncNamedMap.OrderBy.id(4321));

        cache.put(0, 0);
        var first = async.invokeAll(largeFilter(),
                Processors.readOnly(entry -> entry.asBinaryEntry().isReadOnly() ? entry.getValue() : -1));
        var next  = async.invoke(0, Processors.put(Filters.always(), 1));

        CompletableFuture.allOf(first, next).get(30, TimeUnit.SECONDS);
        assertEquals(Map.of(0, 0), first.get());
        assertEquals(Integer.valueOf(1), cache.get(0));
        }

    @Test
    public void shouldPreserveProcessorAndAggregatorOrder()
            throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-order");
        var async = cache.async(AsyncNamedMap.OrderBy.id(4321));

        cache.put(0, 0);
        var first  = async.invokeAll(largeFilter(), Processors.put(Filters.always(), 1));
        var second = async.aggregate(Filters.equal(new IdentityExtractor<Integer>(), 1), Aggregators.count());

        CompletableFuture.allOf(first, second).get(30, TimeUnit.SECONDS);
        assertEquals(Integer.valueOf(1), second.get());
        }

    @Test
    public void shouldPreserveFilterOrderAcrossThreshold()
            throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-order");
        var async = cache.async(AsyncNamedMap.OrderBy.id(4321));

        // Both predicates match before and after the other processor. If B
        // overtakes A the final value is 1, even if callbacks are ordered.
        var large = largeFilter();
        var small = new InFilter<>(new IdentityExtractor<Integer>(), Set.of(0, 1));

        cache.put(0, 0);
        var first  = async.invokeAll(large, Processors.put(Filters.always(), 1));
        var second = async.invokeAll(small, Processors.put(Filters.always(), 2));

        CompletableFuture.allOf(first, second).get(30, TimeUnit.SECONDS);
        assertEquals(Integer.valueOf(2), cache.get(0));
        }

    @Test
    public void shouldPreserveSingleKeyOrderAcrossThreshold()
            throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-order");
        var async = cache.async(AsyncNamedMap.OrderBy.id(4321));

        // Pad the first processor with a large predicate, not a large key.
        var large = largeFilter();

        for (int i = 0; i < 10; i++)
            {
            cache.put(0, 0);
            var first  = async.invoke(0, Processors.put(large, 1));
            var second = async.invoke(0, Processors.put(Filters.always(), 2));

            CompletableFuture.allOf(first, second).get(30, TimeUnit.SECONDS);
            assertEquals(Integer.valueOf(2), cache.get(0));
            }
        }

    private static InFilter<Integer, Integer> largeFilter()
        {
        return new InFilter<>(new IdentityExtractor<>(), values());
        }

    private static Set<Integer> values()
        {
        Set<Integer> set = new HashSet<>(Set.of(0, 2));
        for (int i = 0; i < 32768; i++)
            {
            set.add(10000000 + i);
            }
        return set;
        }

    /** Make a silent fallback to collector or service decode fail the query. */
    public static class WorkerFilter
            extends InFilter<Integer, Integer>
        {
        public WorkerFilter()
            {
            }

        public WorkerFilter(Set<Integer> set)
            {
            super(new IdentityExtractor<>(), set);
            }

        @Override
        public void readExternal(DataInput in) throws IOException
            {
            Thread thread = Thread.currentThread();
            if (!VirtualThreads.isVirtual(thread) && !"PartitionedWithPool".equals(thread.getThreadGroup().getName()))
                {
                throw new IOException("Unexpected decode thread: " + thread);
                }
            super.readExternal(in);
            }
        }
    }
