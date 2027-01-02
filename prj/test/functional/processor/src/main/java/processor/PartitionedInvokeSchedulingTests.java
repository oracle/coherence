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
import com.tangosol.coherence.component.util.DaemonPool;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.Filters;
import com.tangosol.util.processor.AsynchronousProcessor;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.*;

/**
 * Queue bounds and independent progress, measured with gates rather than latency.
 *
 * @author Aleks Seovic  2027.01.02
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class PartitionedInvokeSchedulingTests extends AbstractFunctionalTest
    {
    public PartitionedInvokeSchedulingTests(String serializer)
        {
        super("partitioned-invoke-scheduling-cache-config.xml");
        this.serializer = serializer;
        }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> serializers()
        {
        return Arrays.asList(new Object[][]{{"java"}, {"pof"}});
        }

    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        AbstractFunctionalTest._startup();
        }

    @Test public void shouldBoundFilteredDispatch() throws Exception { progress(true, false, 0, false); }
    @Test public void shouldBoundKeyDispatch() throws Exception { progress(false, false, 0, false); }
    @Test public void shouldBoundReadOnlyFilteredDispatch() throws Exception { progress(true, true, 0, false); }
    @Test public void shouldBoundReadOnlyKeyDispatch() throws Exception { progress(false, true, 0, false); }
    @Test public void shouldDrainFilteredWorkWithoutHelpers() throws Exception { progress(true, false, 3, false); }
    @Test public void shouldDrainKeyWorkWithoutHelpers() throws Exception { progress(false, false, 3, false); }
    @Test public void shouldUseOneWorkerForFilteredWork() throws Exception { progress(true, false, 0, true); }
    @Test public void shouldUseOneWorkerForKeyWork() throws Exception { progress(false, false, 0, true); }

    private void progress(boolean filtered, boolean readOnly, int busy, boolean single) throws Exception
        {
        String prefix = (single ? "single-" : "dispatch-") + serializer + "-";
        NamedCache<Integer, Integer> cache = getNamedCache(prefix + UUID.randomUUID());
        NamedCache<Integer, Integer> control = getNamedCache(prefix + UUID.randomUUID());
        PartitionedCache service = service(cache);
        DaemonPool pool = service.getDaemonPool();
        assertEquals(1, ((DistributedCacheService) cache.getCacheService()).getOwnershipEnabledMembers().size());
        Eventually.assertDeferred(() -> service.getOwnedPartitions(service.getThisMember()).cardinality(), is(257));
        assertEquals(single ? 1 : 4, pool.getDaemonCount());
        Map<Integer, Integer> data = data(cache);
        int controlKey = key(cache, 256);
        int lanes = single || busy > 0 ? 1 : 3;
        Gate gate = new Gate(lanes);
        gates.put(gate.id, gate);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch parked = new CountDownLatch(busy);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch unparked = new CountDownLatch(busy);
        try
            {
            cache.putAll(data);
            control.put(controlKey, 42);
            for (int i = 0; i < busy; ++i)
                {
                pool.add(() ->
                    {
                    parked.countDown();
                    try { assertTrue(resume.await(30, SECONDS)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                    finally { unparked.countDown(); }
                    });
                }
            assertTrue(parked.await(15, SECONDS));
            Future<Map<Integer, Integer>> invocation = executor.submit(() -> invoke(cache, data, filtered, new Work(gate.id, readOnly)));
            assertTrue("partition workers did not enter", gate.entered.await(20, SECONDS));
            assertEquals("unclaimed partitions must not be queued", 0, pool.getBacklog());
            assertEquals(lanes, gate.started.get());
            assertEquals(lanes, gate.threads.size());
            assertEquals(0, gate.finished.get());
            Future<Integer> read = executor.submit(() -> control.get(controlKey));
            if (!single)
                {
                resume.countDown();
                assertEquals("unrelated read progresses while all invocation lanes are gated", Integer.valueOf(42), read.get(15, SECONDS));
                assertEquals(0, gate.finished.get());
                }
            gate.release.countDown();
            assertEquals(Integer.valueOf(42), read.get(20, SECONDS));
            assertEquals(expected(data, readOnly), invocation.get(30, SECONDS));
            assertEquals(expected(data, readOnly), cache.getAll(data.keySet()));
            assertEquals(256, gate.started.get());
            assertEquals(256, gate.finished.get());
            assertEquals(data.keySet(), gate.keys);
            }
        finally
            {
            gate.release.countDown();
            resume.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(35, SECONDS));
            assertTrue(unparked.await(10, SECONDS));
            gates.remove(gate.id);
            cache.destroy();
            control.destroy();
            }
        }

    @Test
    public void shouldShareLanesBetweenConcurrentInvocations() throws Exception
        {
        NamedCache<Integer, Integer> first = getNamedCache("dispatch-" + serializer + "-" + UUID.randomUUID());
        NamedCache<Integer, Integer> second = getNamedCache("dispatch-" + serializer + "-" + UUID.randomUUID());
        Map<Integer, Integer> data = data(first);
        Gate a = new Gate(3);
        Gate b = new Gate(1);
        gates.put(a.id, a);
        gates.put(b.id, b);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            first.putAll(data);
            second.putAll(data);
            Future<Map<Integer, Integer>> one = executor.submit(() -> invoke(first, data, true, new Work(a.id, false)));
            assertTrue(a.entered.await(20, SECONDS));
            Future<Map<Integer, Integer>> two = executor.submit(() -> invoke(second, data, false, new Work(b.id, false)));
            assertTrue(b.entered.await(20, SECONDS));
            assertEquals(0, service(first).getDaemonPool().getBacklog());
            assertEquals(3, a.started.get());
            assertEquals(1, b.started.get());
            a.release.countDown();
            assertEquals(expected(data, false), one.get(30, SECONDS));
            assertFalse(two.isDone());
            b.release.countDown();
            assertEquals(expected(data, false), two.get(30, SECONDS));
            assertEquals(256, a.finished.get());
            assertEquals(256, b.finished.get());
            assertEquals(data.keySet(), a.keys);
            assertEquals(data.keySet(), b.keys);
            }
        finally
            {
            a.release.countDown();
            b.release.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(35, SECONDS));
            gates.remove(a.id);
            gates.remove(b.id);
            first.destroy();
            second.destroy();
            }
        }

    @Test
    public void shouldKeepOrderedAsyncWorkBehindTheWholeInvocation() throws Exception
        {
        for (boolean filtered : new boolean[]{false, true})
            {
            NamedCache<Integer, Integer> cache = getNamedCache("dispatch-" + serializer + "-" + UUID.randomUUID());
            Map<Integer, Integer> data = data(cache);
            Gate gate = new Gate(1);
            gates.put(gate.id, gate);
            AsynchronousProcessor<Integer, Integer, Integer> first = new AsynchronousProcessor<>(new Work(gate.id, false), 53187);
            AsynchronousProcessor<Integer, Integer, Integer> second = new AsynchronousProcessor<>(new Work("ungated", false), 53187);
            try
                {
                cache.putAll(data);
                if (filtered) { cache.invokeAll(Filters.always(), first); }
                else { cache.invokeAll(data.keySet(), first); }
                assertTrue(gate.entered.await(20, SECONDS));
                assertEquals(0, service(cache).getDaemonPool().getBacklog());
                cache.invokeAll(data.keySet(), second);
                assertFalse(second.getCompletableFuture().isDone());
                assertEquals(1, gate.started.get());
                gate.release.countDown();
                assertEquals(expected(data, false), first.getCompletableFuture().get(30, SECONDS));
                Map<Integer, Integer> twice = expected(expected(data, false), false);
                assertEquals(twice, second.getCompletableFuture().get(30, SECONDS));
                assertEquals(twice, cache.getAll(data.keySet()));
                assertEquals(256, gate.finished.get());
                }
            finally
                {
                gate.release.countDown();
                first.getCompletableFuture().get(30, SECONDS);
                second.getCompletableFuture().get(30, SECONDS);
                gates.remove(gate.id);
                cache.destroy();
                }
            }
        }

    @Test
    public void shouldRetainResultsWhenOwnershipChanges() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("dispatch-" + serializer + "-" + UUID.randomUUID());
        Map<Integer, Integer> data = data(cache);
        Gate gate = new Gate(3);
        gates.put(gate.id, gate);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        String server = "dispatch-transfer-" + UUID.randomUUID();
        try
            {
            cache.putAll(data);
            Future<Map<Integer, Integer>> result = executor.submit(() -> invoke(cache, data, true, new Work(gate.id, false)));
            assertTrue(gate.entered.await(20, SECONDS));
            startCacheServer(server, "processor", "partitioned-invoke-scheduling-cache-config.xml", new Properties());
            DistributedCacheService service = (DistributedCacheService) cache.getCacheService();
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(2));
            gate.release.countDown();
            assertEquals(expected(data, false), result.get(40, SECONDS));
            Eventually.assertDeferred(() -> service.getOwnedPartitions(service.getCluster().getLocalMember()).cardinality() < 257, is(true));
            assertEquals(expected(data, false), cache.getAll(data.keySet()));
            assertEquals(2, service.getOwnershipEnabledMembers().size());
            }
        finally
            {
            gate.release.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(45, SECONDS));
            stopCacheServer(server);
            gates.remove(gate.id);
            cache.destroy();
            }
        }

    private static PartitionedCache service(NamedCache<?, ?> cache)
        {
        return (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
        }

    private static int key(NamedCache<?, ?> cache, int part)
        {
        var strategy = ((com.tangosol.net.PartitionedService) cache.getCacheService()).getKeyPartitioningStrategy();
        for (int key = 0; ; ++key) { if (strategy.getKeyPartition(key) == part) { return key; } }
        }

    private static Map<Integer, Integer> data(NamedCache<?, ?> cache)
        {
        Map<Integer, Integer> data = new HashMap<>();
        for (int part = 0; part < 256; ++part) { data.put(key(cache, part), 1); }
        return data;
        }

    private static Map<Integer, Integer> expected(Map<Integer, Integer> before, boolean readOnly)
        {
        Map<Integer, Integer> result = new HashMap<>();
        before.forEach((key, value) -> result.put(key, value + (readOnly ? 0 : 1)));
        return result;
        }

    private static Map<Integer, Integer> invoke(NamedCache<Integer, Integer> cache,
            Map<Integer, Integer> data, boolean filtered, Work work)
        {
        return filtered ? cache.invokeAll(Filters.always(), work) : cache.invokeAll(data.keySet(), work);
        }

    public static class Work implements InvocableMap.EntryProcessor<Integer, Integer, Integer>, PortableObject
        {
        public Work() {}
        Work(String id, boolean readOnly) { this.id = id; this.readOnly = readOnly; }
        @Override public int characteristics() { return BY_PARTITION | (readOnly ? READ_ONLY : 0); }
        @Override public Integer process(InvocableMap.Entry<Integer, Integer> entry)
            {
            Gate gate = gates.get(id);
            if (gate != null)
                {
                assertTrue("duplicate partition execution", gate.keys.add(entry.getKey()));
                gate.threads.add(Thread.currentThread().threadId());
                gate.started.incrementAndGet();
                gate.entered.countDown();
                try { assertTrue("test did not release invocation", gate.release.await(45, SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                }
            int result = entry.getValue() + (readOnly ? 0 : 1);
            if (!readOnly) { entry.setValue(result); }
            if (gate != null) { gate.finished.incrementAndGet(); }
            return result;
            }
        @Override public Map<Integer, Integer> processAll(Set<? extends InvocableMap.Entry<Integer, Integer>> entries)
            {
            assertTrue("each batch contains only one populated partition", entries.size() <= 1);
            return InvocableMap.EntryProcessor.super.processAll(entries);
            }
        @Override public void readExternal(PofReader in) throws IOException { id = in.readString(0); readOnly = in.readBoolean(1); }
        @Override public void writeExternal(PofWriter out) throws IOException { out.writeString(0, id); out.writeBoolean(1, readOnly); }
        private String id;
        private boolean readOnly;
        }

    private static class Gate
        {
        Gate(int lanes) { entered = new CountDownLatch(lanes); }
        final String id = UUID.randomUUID().toString();
        final CountDownLatch entered;
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger started = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        final Set<Integer> keys = ConcurrentHashMap.newKeySet();
        final Set<Long> threads = ConcurrentHashMap.newKeySet();
        }

    private final String serializer;
    private static final Map<String, Gate> gates = new ConcurrentHashMap<>();
    }
