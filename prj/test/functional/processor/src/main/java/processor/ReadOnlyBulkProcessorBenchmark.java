/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.net.NamedCache;
import com.tangosol.net.events.EventDispatcher;
import com.tangosol.net.events.partition.cache.EntryProcessorEvent;
import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Opt-in owner-local measurement, not a CI performance assertion.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
public class ReadOnlyBulkProcessorBenchmark extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void compare()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-roep-benchmark");
        PartitionedCache service = ReadOnlyBulkProcessorTests.service(cache);
        int threshold = service.getTaskSplitThreshold();
        int size = Integer.getInteger("roep.bulk.size", 4096);
        int hits = size / 4;
        cache.putAll(ReadOnlyBulkProcessorTests.data(size));
        ValueExtractor<Integer, Integer> value = IdentityExtractor.INSTANCE();
        Filter<Integer> selected = Filters.less(value, hits);
        Filter<Integer> residual = Filters.less(new ReflectionExtractor<Integer, Integer>("intValue"), hits);
        try
            {
            service.setTaskSplitThreshold(1);
            compare(cache, "keys-split", null, hits);
            service.setTaskSplitThreshold(Integer.MAX_VALUE);
            compare(cache, "keys-unsplit", null, hits);
            service.setTaskSplitThreshold(1);
            compare(cache, "unindexed", selected, hits);
            compare(cache, "always", Filters.always(), size);
            cache.addIndex(value, false, null);
            try
                {
                compare(cache, "indexed", selected, hits);
                compare(cache, "partial", Filters.less(value, 2 * hits).and(residual), hits);
                }
            finally
                {
                cache.removeIndex(value);
                }
            }
        finally
            {
            service.setTaskSplitThreshold(threshold);
            }
        }

    private void compare(NamedCache<Integer, Integer> cache, String path, Filter<Integer> filter, int count)
        {
        Storage storage = ReadOnlyBulkProcessorTests.service(cache).getStorage(cache.getCacheName());
        EventDispatcher dispatcher = storage.getEventDispatcher();
        Set<Integer> keys = ReadOnlyBulkProcessorTests.data(count).keySet();
        int calls = Integer.getInteger("roep.bulk.calls", 80);
        int rounds = Integer.getInteger("roep.bulk.rounds", 8);
        String[] modes = {"plain", "direct", "lock", "coordinated"};
        for (int round = -2; round < rounds; ++round)
            {
            for (int j = 0; j < modes.length; ++j)
                {
                int mode = ((round < rounds / 2 ? j : 3 - j) + round + 4) % 4;
                InvocableMap.EntryProcessor<Integer, Integer, Integer> agent =
                        mode == 0 ? new Plain() : new Read(mode == 2);
                if (mode == 3)
                    {
                    dispatcher.addEventInterceptor("roep-force-lock", (EntryProcessorEvent event) -> {},
                            Set.of(EntryProcessorEvent.Type.EXECUTING), false);
                    }
                try
                    {
                    assertEquals(mode == 3, storage.hasExecutingInterceptor());
                    long[] times = new long[calls];
                    long sum = 0;
                    long start = System.nanoTime();
                    for (int i = 0; i < calls; ++i)
                        {
                        long before = System.nanoTime();
                        Map<Integer, Integer> results = filter == null
                                ? cache.invokeAll(keys, agent) : cache.invokeAll(filter, agent);
                        assertEquals(count, results.size());
                        for (Integer result : results.values())
                            {
                            sum += result;
                            }
                        times[i] = System.nanoTime() - before;
                        }
                    long duration = System.nanoTime() - start;
                    assertEquals((long) calls * count * (count - 1) / 2, sum);
                    if (round >= 0)
                        {
                        Arrays.sort(times);
                        System.out.printf("BULK %s %d %d %s %d %d %d %d%n", path, count, round, modes[mode],
                                1000000000L * count * calls / duration, times[calls / 2],
                                times[calls * 95 / 100], times[calls * 99 / 100]);
                        }
                    }
                finally
                    {
                    if (mode == 3)
                        {
                        dispatcher.removeEventInterceptor("roep-force-lock");
                        }
                    }
                }
            }
        }

    public static class Plain implements InvocableMap.EntryProcessor<Integer, Integer, Integer>
        {
        public Integer process(InvocableMap.Entry<Integer, Integer> entry)
            {
            return entry.getValue();
            }
        }

    public static class Read implements InvocableMap.EntryProcessor<Integer, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        public Read(boolean lock)
            {
            f_lock = lock;
            }

        public Integer process(InvocableMap.Entry<Integer, Integer> entry)
            {
            return entry.getValue();
            }

        public Map<Integer, Integer> processAll(Set<? extends InvocableMap.Entry<Integer, Integer>> entries)
            {
            if (!f_lock || entries.isEmpty())
                {
                return InvocableMap.EntryProcessor.super.processAll(entries);
                }

            // No writers or competing callers. Hold all real coordinator
            // locks over processAll, in the existing batch iteration order.
            Storage storage = ((Storage.BinaryEntry) entries.iterator().next()).getStorage();
            PartitionedCache service = storage.getService();
            Binary[] keys = new Binary[entries.size()];
            int locked = 0;
            try
                {
                for (InvocableMap.Entry<Integer, Integer> entry : entries)
                    {
                    Binary key = entry.asBinaryEntry().getBinaryKey();
                    if (!service.lockKey(storage, key, false))
                        {
                        throw new IllegalStateException("Lost ownership under pin");
                        }
                    keys[locked++] = key;
                    }
                return InvocableMap.EntryProcessor.super.processAll(entries);
                }
            finally
                {
                while (locked > 0)
                    {
                    service.unlockKey(storage, keys[--locked], false);
                    }
                }
            }

        private final boolean f_lock;
        }
    }
