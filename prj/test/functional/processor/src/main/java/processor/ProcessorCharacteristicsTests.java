/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.AbstractRollingRestartTest;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.PartitionSet;

import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;
import com.tangosol.util.filter.PartitionedFilter;
import com.tangosol.util.processor.StreamingAsynchronousProcessor;

import org.hamcrest.CoreMatchers;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.tangosol.util.InvocableMap.EntryProcessor.*;
import static com.tangosol.util.Processors.*;
import static org.junit.Assert.*;

/**
 * Storage-side batching for key and filter invocations.
 *
 * @author Aleks Seovic  2027.01.01
 * @since 27.01
 */
public class ProcessorCharacteristicsTests extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldRespectPolicyAcrossOwners() throws Exception
        {
        String server = "batch-" + UUID.randomUUID();
        try
            {
            var properties = new java.util.Properties();
            properties.setProperty("coherence.distributed.threads", "4");
            properties.setProperty("coherence.distributed.tasksplitthreshold", "1");
            startCacheServer(server, "processor", "coherence-cache-config.xml", properties);
            for (String prefix : PREFIXES)
                {
                NamedCache<Integer, Integer> cache = getNamedCache(prefix + "owners");
                DistributedCacheService svc = (DistributedCacheService) cache.getCacheService();
                Eventually.assertDeferred(() -> svc.getOwnershipEnabledMembers().size(), CoreMatchers.is(2));
                AbstractRollingRestartTest.waitForNodeSafe(svc);

                // Two keys per partition. Put two partitions on the remote
                // member so that partial responses cross the wire.
                List<Set<Integer>> groups = groups(cache, false, 2);
                groups.addAll(groups(cache, true, 1));
                Set<Integer> keys = populate(cache, groups);
                Filter<?> filter = filter(cache, keys);
                Map<Integer, Integer> partition = expected(groups);
                Set<Integer> remote = new HashSet<>(groups.get(0));
                remote.addAll(groups.get(1));
                Map<Integer, Integer> member = expected(List.of(remote, groups.get(2)));
                assertEquals(3, new HashSet<>(partition.values()).size());
                assertEquals(2, new HashSet<>(member.values()).size());

                for (boolean async : BOOLEANS)
                    {
                    for (boolean filtered : BOOLEANS)
                        {
                        Filter<?> selection = filtered ? filter : null;
                        for (boolean read : BOOLEANS)
                            {
                            EntryProcessor<Integer, Integer, Integer> agent = new Batch(0);
                            if (read)
                                {
                                agent = readOnly(agent);
                                }
                            assertEquals(partition, invoke(cache, keys, selection, byPartition(agent), async));
                            assertEquals(member, invoke(cache, keys, selection, byMember(agent), async));
                            boolean automaticSplit = !async && !filtered && prefix.startsWith("dist-pool");
                            assertEquals(prefix + " filter=" + filtered + " async=" + async + " read=" + read,
                                    automaticSplit ? partition : member, invoke(cache, keys, selection, agent, async));
                            }
                        assertEquals(partition, invoke(cache, keys, selection, new Batch(BY_PARTITION), async));
                        }
                    }
                }
            }
        finally
            {
            stopCacheServer(server);
            }
        }

    @Test
    public void shouldOverrideAutomaticThreshold() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-batch-threshold");
        PartitionedCache service = service(cache);
        List<Set<Integer>> groups = groups(cache, true, 2);
        Set<Integer> keys = populate(cache, groups);
        int previous = service.getTaskSplitThreshold();
        try
            {
            service.setTaskSplitThreshold(1);
            assertTrue(service.isTaskSplitWorthy(keys.size()));
            assertEquals(expected(groups), cache.invokeAll(keys, new Batch(0)));
            assertEquals(expected(List.of(keys)), cache.invokeAll(keys, byMember(new Batch(0))));
            assertEquals(expected(List.of(keys)), invoke(cache, keys, null, new Batch(0), true));
            assertThrows(IllegalArgumentException.class, () -> cache.invokeAll(keys, new Batch(BY_PARTITION | BY_MEMBER)));
            assertThrows(IllegalArgumentException.class, () -> cache.invokeAll(Filters.always(), new Batch(BY_PARTITION | BY_MEMBER)));
            }
        finally
            {
            service.setTaskSplitThreshold(previous);
            }
        }

    @Test
    public void shouldLimitLocksAndPermitIndependentCompletion() throws Exception
        {
        for (String prefix : PREFIXES)
            {
            NamedCache<Integer, Integer> cache = getNamedCache(prefix + "locks");
            PartitionedCache service = service(cache);
            boolean single = prefix.startsWith("batch-single");
            assertEquals(single, service.getDaemonPool().getDaemonCount() == 1);
            var storage = service.getStorage(cache.getCacheName());
            List<Set<Integer>> groups = groups(cache, true, 2);
            Set<Integer> keys = populate(cache, groups);
            for (boolean filtered : BOOLEANS)
                {
                Filter<?> selection = filtered ? filter(cache, keys) : null;
                Blocking.reset(1);
                var future = CompletableFuture.supplyAsync(() -> selection == null
                        ? cache.invokeAll(keys, byPartition(new Blocking()))
                        : cache.invokeAll(selection, byPartition(new Blocking())));
                try
                    {
                    assertTrue(Blocking.entered.await(15, TimeUnit.SECONDS));
                    if (single)
                        {
                        for (int key : keys)
                            {
                            Binary binary = (Binary) service.getBackingMapContext().getKeyToInternalConverter().convert(key);
                            assertEquals(Blocking.paused.contains(key), storage.getEntryStatusMap().containsKey(binary));
                            }
                        }
                    else
                        {
                        assertTrue(Blocking.other.await(15, TimeUnit.SECONDS));
                        int key = keys.stream().filter(k -> !Blocking.paused.contains(k)).findFirst().orElseThrow();
                        Eventually.assertDeferred(() -> cache.get(key), CoreMatchers.is(key + 1));
                        }
                    }
                finally
                    {
                    Blocking.release.countDown();
                    }
                assertEquals(keys, future.get(20, TimeUnit.SECONDS).keySet());
                keys.forEach(k -> cache.put(k, k));
                }
            }
        }

    @Test
    public void shouldStreamOrderedBatchesBeforeLastCompletion() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("batch-single-stream");
        Set<Integer> keys = populate(cache, groups(cache, true, 2));
        for (boolean filtered : BOOLEANS)
            {
            Blocking.reset(2);
            var first = new CountDownLatch(2);
            List<Integer> results = new ArrayList<>();
            var agent = new StreamingAsynchronousProcessor<>(byPartition(new Blocking()), entry ->
                {
                results.add(entry.getKey());
                first.countDown();
                });
            try
                {
                if (filtered)
                    {
                    cache.invokeAll(filter(cache, keys), agent);
                    }
                else
                    {
                    cache.invokeAll(keys, agent);
                    }
                assertTrue(Blocking.entered.await(15, TimeUnit.SECONDS));
                assertTrue(first.await(15, TimeUnit.SECONDS));
                assertFalse(agent.getCompletableFuture().isDone());
                assertEquals(2, results.size());
                assertTrue(java.util.Collections.disjoint(results, Blocking.paused));
                }
            finally
                {
                Blocking.release.countDown();
                }
            agent.getCompletableFuture().get(15, TimeUnit.SECONDS);
            assertEquals(keys.size(), results.size());
            assertEquals(keys, new HashSet<>(results));
            }
        }

    @Test
    public void shouldOrderOverlappingAsyncRequestsAndCompleteEmptySelections() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-batch-order");
        Set<Integer> keys = populate(cache, groups(cache, true, 3));
        var async = cache.async();
        EntryProcessor<Integer, Integer, Integer> increment = byPartition(e ->
            {
            int before = e.getValue();
            e.setValue(before + 1);
            return before;
            });
        var first  = async.invokeAll(keys, increment);
        var second = async.invokeAll(filter(cache, keys), increment);
        var third  = async.invokeAll(keys, increment);
        for (int k : keys)
            {
            assertEquals(Integer.valueOf(k), first.get(20, TimeUnit.SECONDS).get(k));
            assertEquals(Integer.valueOf(k + 1), second.get(20, TimeUnit.SECONDS).get(k));
            assertEquals(Integer.valueOf(k + 2), third.get(20, TimeUnit.SECONDS).get(k));
            }
        assertTrue(async.invokeAll(Filters.never(), increment).get(20, TimeUnit.SECONDS).isEmpty());
        }

    @Test
    public void shouldDeliverPartitionFailureAndCompleteTheOtherBatch() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-batch-exception");
        List<Set<Integer>> groups = groups(cache, true, 2);
        for (boolean filtered : BOOLEANS)
            {
            Set<Integer> keys = populate(cache, groups);
            int fail = groups.get(0).iterator().next();
            EntryProcessor<Integer, Integer, Integer> agent = byPartition(e ->
                {
                if (e.getKey() == fail)
                    {
                    throw new IllegalStateException("async partition failure");
                    }
                return e.setValue(-1);
                });
            var result = filtered ? cache.async().invokeAll(filter(cache, keys), agent) : cache.async().invokeAll(keys, agent);
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> result.get(20, TimeUnit.SECONDS));
            assertTrue(com.tangosol.util.Base.getDeepMessage(failure, " ").contains("async partition failure"));
            for (int key : keys)
                {
                assertEquals(Integer.valueOf(groups.get(0).contains(key) ? key : -1), cache.get(key));
                }
            }
        }

    @Test
    public void shouldRollBackAssociatedWritesAndAllowRetry()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-batch-fail");
        NamedCache<Integer, Integer> other = getNamedCache(OTHER);
        List<Set<Integer>> groups = groups(cache, true, 2);
        for (boolean filtered : BOOLEANS)
            {
            Set<Integer> keys = populate(cache, groups);
            other.clear();
            int fail = groups.get(0).iterator().next();
            EntryProcessor<Integer, Integer, Integer> agent = byPartition(entry ->
                {
                int key = entry.getKey();
                entry.setValue(-1);
                entry.asBinaryEntry().getAssociatedEntry(OTHER, key).setValue(-1);
                if (key == fail)
                    {
                    throw new IllegalStateException("partition failure");
                    }
                return key;
                });
            assertThrows(RuntimeException.class, () ->
                {
                if (filtered)
                    {
                    cache.invokeAll(filter(cache, keys), agent);
                    }
                else
                    {
                    cache.invokeAll(keys, agent);
                    }
                });
            for (int k : groups.get(0))
                {
                assertEquals(Integer.valueOf(k), cache.get(k));
                assertNull(other.get(k));
                }
            for (int k : groups.get(1))
                {
                assertEquals(Integer.valueOf(-1), cache.get(k));
                assertEquals(Integer.valueOf(-1), other.get(k));
                }
            cache.invokeAll(groups.get(0), byPartition(entry ->
                {
                entry.asBinaryEntry().getAssociatedEntry(OTHER, entry.getKey()).setValue(-1);
                entry.setValue(-1);
                return entry.getKey();
                }));
            for (int k : keys)
                {
                assertEquals(Integer.valueOf(-1), cache.get(k));
                assertEquals(Integer.valueOf(-1), other.get(k));
                }
            }
        }

    @Test
    public void shouldEnforceReadOnlyForBothPolicies()
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dist-pool-test-batch-denied");
        NamedCache<Integer, Integer> other = getNamedCache(OTHER);
        cache.put(1, 1);
        other.put(1, 2);
        for (boolean split : BOOLEANS)
            {
            EntryProcessor<Integer, Integer, Integer> write = entry -> entry.setValue(9);
            EntryProcessor<Integer, Integer, Integer> enlist = entry ->
                {
                entry.asBinaryEntry().getAssociatedEntry(OTHER, entry.getKey(), false);
                return 1;
                };
            for (var proc : List.of(write, enlist))
                {
                var restricted = split ? readOnly(byPartition(proc)) : byMember(readOnly(proc));
                assertThrows(RuntimeException.class, () -> cache.invoke(1, restricted));
                assertThrows(RuntimeException.class, () -> cache.invokeAll(Set.of(1), restricted));
                assertThrows(RuntimeException.class, () -> cache.invokeAll(filter(cache, Set.of(1)), restricted));
                assertEquals(Integer.valueOf(1), cache.get(1));
                assertEquals(Integer.valueOf(2), other.get(1));
                }
            }
        }

    private static Map<Integer, Integer> invoke(NamedCache<Integer, Integer> cache, Set<Integer> keys,
            Filter<?> filter, EntryProcessor<Integer, Integer, Integer> agent, boolean async) throws Exception
        {
        if (async)
            {
            return (filter == null ? cache.async().invokeAll(keys, agent) : cache.async().invokeAll(filter, agent))
                    .get(30, TimeUnit.SECONDS);
            }
        return filter == null ? cache.invokeAll(keys, agent) : cache.invokeAll(filter, agent);
        }

    private static PartitionedCache service(NamedCache<?, ?> cache)
        {
        return (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        }

    private static List<Set<Integer>> groups(NamedCache<?, ?> cache, boolean local, int count)
        {
        var svc = (DistributedCacheService) cache.getCacheService();
        var self = CacheFactory.getCluster().getLocalMember();
        Map<Integer, Set<Integer>> groups = new HashMap<>();
        for (int k = 1; k <= 100000; k++)
            {
            if (local == self.equals(svc.getKeyOwner(k)))
                {
                int part = svc.getKeyPartitioningStrategy().getKeyPartition(k);
                if (groups.size() < count || groups.containsKey(part))
                    {
                    var group = groups.computeIfAbsent(part, ignored -> new HashSet<>());
                    if (group.size() < 2)
                        {
                        group.add(k);
                        }
                    if (groups.size() == count && groups.values().stream().allMatch(g -> g.size() == 2))
                        {
                        return new ArrayList<>(groups.values());
                        }
                    }
                }
            }
        throw new AssertionError("could not select partitions");
        }

    private static Filter<?> filter(NamedCache<?, ?> cache, Set<Integer> keys)
        {
        var svc = (DistributedCacheService) cache.getCacheService();
        PartitionSet parts = new PartitionSet(svc.getPartitionCount());
        keys.forEach(k -> parts.add(svc.getKeyPartitioningStrategy().getKeyPartition(k)));
        return new PartitionedFilter<>(Filters.always(), parts);
        }

    private static Set<Integer> populate(NamedCache<Integer, Integer> cache, List<Set<Integer>> groups)
        {
        Set<Integer> keys = new HashSet<>();
        groups.forEach(keys::addAll);
        keys.forEach(k -> cache.put(k, k));
        return keys;
        }

    private static Map<Integer, Integer> expected(List<Set<Integer>> groups)
        {
        Map<Integer, Integer> map = new HashMap<>();
        groups.forEach(group -> group.forEach(k -> map.put(k, java.util.Collections.min(group))));
        return map;
        }

    public static class Batch implements EntryProcessor<Integer, Integer, Integer>
        {
        public Batch(int flags)
            {
            m_flags = flags;
            }

        @Override
        public int characteristics()
            {
            return m_flags;
            }

        @Override
        public Integer process(Entry<Integer, Integer> entry)
            {
            throw new AssertionError("custom processAll must be called");
            }

        @Override
        public Map<Integer, Integer> processAll(Set<? extends Entry<Integer, Integer>> entries)
            {
            Set<Integer> keys = new HashSet<>();
            entries.forEach(entry ->
                {
                assertEquals(entry.getKey(), entry.getValue());
                keys.add(entry.getKey());
                });
            return expected(List.of(keys));
            }

        private int m_flags;
        }

    public static class Blocking implements EntryProcessor<Integer, Integer, Integer>
        {
        static void reset(int target)
            {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
            other   = new CountDownLatch(1);
            pauseAt = target;
            calls.set(0);
            }

        @Override
        public Integer process(Entry<Integer, Integer> entry)
            {
            entry.setValue(entry.getValue() + 1);
            return entry.getValue();
            }

        @Override
        public Map<Integer, Integer> processAll(Set<? extends Entry<Integer, Integer>> entries)
            {
            if (calls.incrementAndGet() == pauseAt)
                {
                paused = new HashSet<>();
                entries.forEach(e -> paused.add(e.getKey()));
                entered.countDown();
                try
                    {
                    assertTrue(release.await(45, TimeUnit.SECONDS));
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                    }
                }
            else
                {
                other.countDown();
                }
            return EntryProcessor.super.processAll(entries);
            }

        static volatile CountDownLatch entered;
        static volatile CountDownLatch release;
        static volatile CountDownLatch other;
        static volatile Set<Integer> paused;
        static volatile int pauseAt;
        static final AtomicInteger calls = new AtomicInteger();
        }

    private static final String OTHER = "dist-pool-test-batch-associated";
    private static final List<String> PREFIXES = List.of("batch-single-", "dist-pool-test-batch-");
    private static final List<Boolean> BOOLEANS = List.of(false, true);
    }
