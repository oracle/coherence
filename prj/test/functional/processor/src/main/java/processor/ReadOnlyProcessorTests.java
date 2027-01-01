/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package processor;

import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.repository.AbstractAsyncRepository;
import com.oracle.coherence.repository.AbstractRepository;
import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.AbstractRollingRestartTest;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;

import com.tangosol.internal.util.processor.BinaryProcessors;
import com.tangosol.internal.util.processor.CacheProcessors;
import com.tangosol.io.pof.PofContext;

import com.tangosol.net.AsyncNamedMap;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.NamedMap;
import com.tangosol.net.cache.CacheLoader;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.net.events.EventDispatcher;
import com.tangosol.net.events.EventInterceptor;
import com.tangosol.net.events.partition.cache.EntryProcessorEvent;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ConcurrentMap;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapListener;
import com.tangosol.util.Processors;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.listener.SimpleMapListener;
import com.tangosol.util.processor.ExtractorProcessor;
import com.tangosol.util.processor.PriorityProcessor;
import com.tangosol.util.processor.SingleEntryAsynchronousProcessor;

import org.hamcrest.CoreMatchers;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.Assert.*;

/**
 * Exercise the partitioned-cache paths, including owner-side state.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
public class ReadOnlyProcessorTests
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.distributed.threads", "4");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldPreserveIntentOnNearCacheAndRejectLocalFallback()
        {
        NamedCache<String, Integer> near = getNamedCache("near-pool-test-read-only");
        near.put("key", 42);
        assertEquals(Integer.valueOf(42), near.invoke("key", new CheckRead()));
        assertAsyncReads(near, "key");
        NamedCache<String, Integer> local = getNamedCache("local-test-read-only");
        local.put("key", 42);
        assertThrows(UnsupportedOperationException.class, () -> local.invoke("key", new CheckRead()));
        assertEquals(Integer.valueOf(42), local.get("key"));
        assertEquals(Integer.valueOf(42), local.invoke("key", Processors.extract(IdentityExtractor.INSTANCE)));
        assertEquals(Integer.valueOf(42), local.invoke("key", CacheProcessors.get()));
        }

    @Test
    public void shouldPreserveIntentAndOrderingAcrossRetry()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-retry");
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        PartitionedCache.InvokeRequest request =
                (PartitionedCache.InvokeRequest) service.instantiateMessage("ReadOnlyInvokeRequest");
        request.setKey(new Binary(new byte[] {1}));
        request.setProcessorBinary(new Binary(new byte[] {2}));
        request.setOwnershipVersion(3);
        request.setOrderId(772L);
        PartitionedCache.InvokeRequest retry = (PartitionedCache.InvokeRequest) request.cloneMessage();
        assertTrue(retry instanceof PartitionedCache.ReadOnlyInvokeRequest);
        assertEquals(request.getKey(), retry.getKey());
        assertEquals(request.getAssociatedKey(), retry.getAssociatedKey());
        assertEquals(request.getProcessorBinary(), retry.getProcessorBinary());
        assertEquals(3, retry.getOwnershipVersion());
        assertEquals(772L, retry.getOrderId());
        assertFalse(retry.isReadOnly()); // unchanged scheduling classification
        }

    @Test
    public void shouldObserveWithoutEnlistment()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only");
        cache.put("key", 42);
        assertEquals(Integer.valueOf(42), cache.invoke("key", new CheckRead()));
        assertEquals(Integer.valueOf(42), cache.invoke("key", Processors.readOnly(e -> e.getValue())));
        assertEquals(Integer.valueOf(43), cache.invoke("key", entry ->
            {
            BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
            assertFalse(binary.isReadOnly());
            assertFalse(((PartitionedCache.InvocationContext) binary.getContext()).getEntryStatuses().isEmpty());
            entry.setValue(entry.getValue() + 1);
            return entry.getValue();
            }));
        assertEquals(Integer.valueOf(43), cache.get("key"));
        }

    @Test
    public void shouldDistinguishAbsentAndPresentNull()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-null");
        cache.remove("key");
        InvocableMap.EntryProcessor<String, Integer, Boolean> presence =
                Processors.readOnly(entry ->
                    {
                    BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
                    assertTrue(binary.isReadOnly());
                    assertNull(entry.getValue());
                    assertEquals(entry.isPresent(), binary.getOriginalBinaryValue() != null);
                    assertEquals(binary.getOriginalBinaryValue(), binary.getBinaryValue());
                    return entry.isPresent();
                    });
        assertFalse(cache.invoke("key", presence));
        cache.put("key", null);
        assertTrue(cache.invoke("key", presence));
        }

    @Test
    public void shouldPreserveReadOnlyLambdaWithPof()
        {
        NamedCache<String, Integer> cache = getNamedCache("roep-pof");
        assertTrue(cache.getCacheService().getSerializer() instanceof PofContext);
        cache.put("key", 42);
        assertEquals(Integer.valueOf(42), cache.invoke("key", Processors.extract(IdentityExtractor.INSTANCE)));
        assertEquals(Map.of("key", 42), cache.invokeAll(Set.of("key", "absent"), CacheProcessors.get()));
        InvocableMap.EntryProcessor<String, Integer, Integer> read = Processors.readOnly(entry ->
            {
            assertTrue(entry.asBinaryEntry().isReadOnly());
            return entry.getValue();
            });
        assertEquals(Integer.valueOf(42), cache.invoke("key", read));
        assertEquals(java.util.Map.of("key", 42), cache.invokeAll(Set.of("key"), read));
        assertEquals(java.util.Map.of("key", 42), cache.invokeAll(AlwaysFilter.INSTANCE(), read));
        assertEquals(Integer.valueOf(42), cache.async().invoke("key", read).orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(Map.of("key", 42), cache.async().invokeAll(AlwaysFilter.INSTANCE(), read)
                .orTimeout(10, TimeUnit.SECONDS).join());
        }

    @Test
    public void shouldRejectUnsupportedRoutesAndRecoverAfterFailure()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-failure");
        cache.put("key", 42);
        CheckRead agent = new CheckRead();
        assertEquals(Integer.valueOf(42), cache.invoke("key", new PriorityProcessor<>(agent)));
        assertThrows(UnsupportedOperationException.class,
                () -> cache.invoke("key", new PriorityProcessor<>(agent) {}));
        assertThrows(UnsupportedOperationException.class,
                () -> cache.invoke("key", Processors.conditional(AlwaysFilter.INSTANCE(), agent)));
        assertThrows(UnsupportedOperationException.class, () -> cache.invoke("key", new ConflictingAsyncRead()));
        assertThrows(UnsupportedOperationException.class, () -> cache.invokeAll(Set.of("key"), new ConflictingAsyncRead()));
        assertThrows(UnsupportedOperationException.class,
                () -> cache.invokeAll(AlwaysFilter.INSTANCE(), new ConflictingAsyncRead()));
        assertThrows(RuntimeException.class, () -> cache.invoke("key", Processors.readOnly(entry ->
            {
            entry.setValue(100);
            return null;
            })));
        assertEquals(Integer.valueOf(42), cache.invoke("key", agent));
        cache.put("key", 43);
        assertEquals(Integer.valueOf(43), cache.get("key"));
        }

    @Test
    public void shouldSupportOrderedAsyncReadsAndCancellation() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-async");
        cache.put("key", 42);
        assertAsyncReads(cache, "key");
        var async = cache.async(com.tangosol.net.AsyncNamedMap.OrderBy.id(42));
        var priority = new PriorityProcessor<>(new CheckRead());
        priority.setRequestTimeoutMillis(10000);
        assertEquals(Integer.valueOf(42), async.invoke("key", priority).get(15, TimeUnit.SECONDS));
        assertEquals(Map.of("key", 42), async.invokeAll(Set.of("key"), priority).get(15, TimeUnit.SECONDS));
        assertTrue(async.invokeAll(Set.of(), new CheckRead()).get(10, TimeUnit.SECONDS).isEmpty());

        OrderedRead.entered = new CountDownLatch(1);
        OrderedRead.release = new CountDownLatch(1);
        OrderedRead.calls.set(0);
        CompletableFuture<Integer> first = async.invoke("key", new OrderedRead());
        AtomicInteger terminal = new AtomicInteger();
        first.whenComplete((v, e) -> terminal.incrementAndGet());
        CompletableFuture<Integer> second;
        try
            {
            assertTrue(OrderedRead.entered.await(10, TimeUnit.SECONDS));
            assertTrue(first.cancel(false));
            async.invoke("key", e -> e.setValue(43));
            second = async.invoke("key", new OrderedRead());
            assertFalse(second.isDone());
            }
        finally
            {
            OrderedRead.release.countDown();
            }
        assertEquals(Integer.valueOf(43), second.get(10, TimeUnit.SECONDS));
        assertEquals(2, OrderedRead.calls.get());
        assertEquals(1, terminal.get());
        assertTrue(first.isCancelled());
        }

    @Test
    public void shouldFailAsyncReadsAndStreamsWithoutMutation() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-async-error");
        cache.put("key", 42);
        var async = cache.async();
        InvocableMap.EntryProcessor<String, Integer, Integer> denied =
                Processors.readOnly(e -> e.setValue(0));
        assertThrows(ExecutionException.class, () -> async.invoke("key", denied).get(10, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> async.invokeAll(Set.of("key"), denied).get(10, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> async.invokeAll(AlwaysFilter.INSTANCE(), denied,
                e -> fail("Unexpected result")).get(10, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> async.invokeAll(Set.of("key"), new CheckRead(),
                e -> { throw new IllegalStateException("listener"); }).get(10, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(42), cache.get("key"));
        assertAsyncReads(cache, "key");
        }

    private static void assertAsyncReads(NamedCache<String, Integer> cache, String key)
        {
        var async = cache.async();
        var agent = new CheckRead();
        Map<String, Integer> expected = Map.of(key, 42);
        assertEquals(Integer.valueOf(42), async.invoke(key, agent).orTimeout(15, TimeUnit.SECONDS).join());
        assertEquals(expected, async.invokeAll(Set.of(key), agent).orTimeout(15, TimeUnit.SECONDS).join());
        assertEquals(expected, async.invokeAll(AlwaysFilter.INSTANCE(), agent).orTimeout(15, TimeUnit.SECONDS).join());
        Map<String, Integer> streamed = new ConcurrentHashMap<>();
        async.invokeAll(Set.of(key), agent, e -> streamed.merge(e.getKey(), e.getValue(), Integer::sum))
                .orTimeout(15, TimeUnit.SECONDS).join();
        assertEquals(expected, streamed);
        streamed.clear();
        async.invokeAll(AlwaysFilter.INSTANCE(), agent, (k, v) -> streamed.merge(k, v, Integer::sum))
                .orTimeout(15, TimeUnit.SECONDS).join();
        assertEquals(expected, streamed);
        }

    @Test
    public void shouldCoordinateUnknownStorageWithoutExposingItsStatus()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-coordination");
        cache.put("key", 42);
        LocalCache map = backingMap(cache, "key");
        AtomicInteger loads = new AtomicInteger();
        map.setCacheLoader(key -> { loads.incrementAndGet(); return null; });
        try
            {
            assertEquals(Integer.valueOf(42), cache.invoke("key", Processors.readOnly(entry ->
                {
                BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
                PartitionedCache.InvocationContext ctx = (PartitionedCache.InvocationContext) binary.getContext();
                assertTrue(binary.isReadOnly());
                assertTrue(ctx.isReadOnly());
                assertEquals(1, ctx.getEntryStatuses().size());
                assertSame(binary, binary.getBackingMapContext().getReadOnlyEntry(binary.getBinaryKey()));
                try
                    {
                    entry.setValue(100);
                    fail("coordinated entry is writable");
                    }
                catch (UnsupportedOperationException expected)
                    {
                    // expected
                    }
                return entry.getValue();
                })));
            assertEquals(0, loads.get());
            }
        finally
            {
            map.setCacheLoader(null);
            }
        }

    static LocalCache backingMap(NamedCache<String, Integer> cache, String key)
        {
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        Storage storage = service.getStorage(cache.getCacheName());
        int part = service.getKeyPartition((Binary)
                service.getBackingMapContext().getKeyToInternalConverter().convert(key));
        return (LocalCache) storage.getConfigurableCacheMap(part);
        }

    @Test
    public void shouldPreserveWritableOverridesAndComposition()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-writable-overrides");
        cache.put("key", 41);
        assertEquals(Integer.valueOf(41), cache.invoke("key", new UpdatingProjection()));
        assertEquals(Map.of("key", 42), cache.invokeAll(Set.of("key"), Processors.extract(new UpdatingExtractor())));
        assertEquals(Integer.valueOf(43), cache.get("key"));

        InvocableMap.EntryProcessor<String, Integer, Integer> project = Processors.extract(IdentityExtractor.INSTANCE);
        Object[] results = (Object[]) cache.invoke("key", Processors.composite(
                new InvocableMap.EntryProcessor[]{project, CacheProcessors.remove()}));
        assertArrayEquals(new Object[]{43, 43}, results);
        assertFalse(cache.containsKey("key"));
        }

    public static class UpdatingProjection extends ExtractorProcessor<String, Integer, Integer, Integer>
        {
        @Override
        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            return entry.setValue(entry.getValue() + 1);
            }
        }

    public static class UpdatingExtractor extends IdentityExtractor<Integer>
        {
        @Override
        public Integer extractFromEntry(Map.Entry entry)
            {
            return (Integer) entry.setValue((Integer) entry.getValue() + 1);
            }
        }

    @Test
    public void shouldReadWhileAnotherThreadOwnsTheEntryLock() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-held-lock");
        cache.put("key", 42);
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        Storage storage = service.getStorage(cache.getCacheName());
        Binary key = (Binary) service.getBackingMapContext().getKeyToInternalConverter().convert("key");
        ConcurrentMap locks = storage.getResourceControlMap();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try
            {
            assertTrue(locks.lock(key, 0));
            try
                {
                assertEquals(Integer.valueOf(42), pool.submit(() -> cache.invoke("key", new CheckRead()))
                        .get(10, TimeUnit.SECONDS));
                cache.put("second", 43);
                java.util.Map<String, Integer> expected = java.util.Map.of("key", 42, "second", 43);
                assertEquals(expected, pool.submit(() -> cache.invokeAll(expected.keySet(), new CheckRead()))
                        .get(10, TimeUnit.SECONDS));
                assertEquals(expected, pool.submit(() -> cache.invokeAll(AlwaysFilter.INSTANCE(), new CheckRead()))
                        .get(10, TimeUnit.SECONDS));

                assertRepositoryReads(cache, pool, expected);
                assertEquals("42", pool.submit(() -> cache.invoke("key", Processors.extract("toString")))
                        .get(10, TimeUnit.SECONDS));

                assertEquals(Integer.valueOf(42), pool.submit(() -> cache.invoke("key", CacheProcessors.get()))
                        .get(10, TimeUnit.SECONDS));
                assertEquals(Optional.of(42), pool.submit(() -> cache.invoke("key", CacheProcessors.getOrDefault()))
                        .get(10, TimeUnit.SECONDS));
                assertEquals(expected, pool.submit(() -> cache.invokeAll(expected.keySet(), CacheProcessors.binaryGet()))
                        .get(10, TimeUnit.SECONDS));
                Binary value = (Binary) service.getBackingMapContext().getValueToInternalConverter().convert(42);
                InvocableMap.EntryProcessor contains = new BinaryProcessors.BinaryContainsValueProcessor(value);
                assertEquals(Boolean.TRUE, pool.submit(() -> cache.invoke("key", contains)).get(10, TimeUnit.SECONDS));
                assertEquals(expected, pool.submit(() -> cache.invokeAll(Set.of("key", "second", "missing"),
                        CacheProcessors.get())).get(10, TimeUnit.SECONDS));
                assertEquals(Integer.valueOf(42), cache.async().get("key").get(10, TimeUnit.SECONDS));
                assertEquals(expected, cache.async().getAll(Set.of("key", "second", "missing")).get(10, TimeUnit.SECONDS));
                assertEquals(expected, cache.async().getAll(AlwaysFilter.INSTANCE()).get(10, TimeUnit.SECONDS));

                assertFalse(pool.submit(() ->
                    {
                    boolean acquired = locks.lock(key, 0);
                    if (acquired)
                        {
                        locks.unlock(key);
                        }
                    return acquired;
                    }).get(10, TimeUnit.SECONDS));
                }
            finally
                {
                locks.unlock(key);
                }
            }
        finally
            {
            pool.shutdownNow();
            }
        }

    private static void assertRepositoryReads(NamedCache<String, Integer> cache,
            ExecutorService pool, Map<String, Integer> expected) throws Exception
        {
        var sync = new AbstractRepository<String, Integer>()
            {
            protected String getId(Integer value) { return value.toString(); }
            protected Class<Integer> getEntityType() { return Integer.class; }
            protected NamedMap<String, Integer> getMap() { return cache; }
            };
        var async = new AbstractAsyncRepository<String, Integer>()
            {
            protected String getId(Integer value) { return value.toString(); }
            protected Class<Integer> getEntityType() { return Integer.class; }
            protected AsyncNamedMap<String, Integer> getMap() { return cache.async(); }
            };

        var projection = IdentityExtractor.<Integer>INSTANCE();
        var keys       = expected.keySet();
        var filter     = AlwaysFilter.<Integer>INSTANCE();
        assertEquals(Integer.valueOf(42), pool.submit(() -> sync.get("key", projection)).get(10, TimeUnit.SECONDS));
        assertEquals(expected, pool.submit(() -> sync.getAll(keys, projection)).get(10, TimeUnit.SECONDS));
        assertEquals(expected, pool.submit(() -> sync.getAll(filter, projection)).get(10, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(42), async.get("key", projection).get(10, TimeUnit.SECONDS));
        assertEquals(expected, async.getAll(keys, projection).get(10, TimeUnit.SECONDS));
        assertEquals(expected, async.getAll(filter, projection).get(10, TimeUnit.SECONDS));

        Map<String, Integer> streamed = new ConcurrentHashMap<>();
        async.getAll(keys, projection, streamed::put).get(10, TimeUnit.SECONDS);
        assertEquals(expected, streamed);
        streamed.clear();
        async.getAll(filter, projection, streamed::put).get(10, TimeUnit.SECONDS);
        assertEquals(expected, streamed);
        }

    @Test
    public void shouldKeepOneObservationAcrossReplacement()
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-snapshot");
        cache.put("key", 42, 60000L);
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        Storage storage = service.getStorage(cache.getCacheName());
        Binary key = (Binary) service.getBackingMapContext().getKeyToInternalConverter().convert("key");
        int part = service.getKeyPartition(key);
        assertTrue(service.enterPartition(part));
        try
            {
            Storage.BinaryEntry entry = storage.snapshotReadOnlyEntry(key, storage.getDirectInvocationMap(part));
            cache.remove("key");
            Storage.BinaryEntry absent = storage.snapshotReadOnlyEntry(key, storage.getDirectInvocationMap(part));
            cache.put("key", 99, 600000L);
            assertEquals(42, entry.getValue());
            assertEquals(42, entry.getOriginalValue());
            assertEquals(entry.getBinaryValue(), entry.getOriginalBinaryValue());
            assertEquals(42, entry.extract(IdentityExtractor.INSTANCE()));
            assertTrue(entry.getExpiry() > 0 && entry.getExpiry() <= 60000L);
            assertFalse(absent.isPresent());
            assertNull(absent.getBinaryValue());
            assertNull(absent.getOriginalBinaryValue());
            assertNull(absent.getValue());
            assertEquals(Integer.valueOf(99), cache.get("key"));
            }
        finally
            {
            service.exitPartition(part);
            }
        }

    @Test
    public void shouldRestrictAssociatedEntries()
        {
        NamedCache<String, Integer> primary = getNamedCache("dist-pool-test-read-only-main");
        NamedCache<String, Integer> other   = getNamedCache("dist-pool-test-read-only-other");
        primary.put("key", 42);
        other.put("key", 7);
        InvocableMap.EntryProcessor<String, Integer, Integer> read = Processors.readOnly(entry ->
            {
            BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
            String name = "dist-pool-test-read-only-other";
            BinaryEntry<String, Integer> associated = binary.getAssociatedEntry(name, entry.getKey(), true);
            assertSame(associated, binary.getAssociatedEntry(name, entry.getKey(), true));
            assertTrue(associated.isReadOnly());
            return associated.getValue();
            });
        assertEquals(Integer.valueOf(7), primary.invoke("key", read));
        assertEquals(Integer.valueOf(7), primary.async().invoke("key", read).orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(Map.of("key", 7), primary.async().invokeAll(Set.of("key"), read)
                .orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(Map.of("key", 7), primary.async().invokeAll(AlwaysFilter.INSTANCE(), read)
                .orTimeout(10, TimeUnit.SECONDS).join());
        assertThrows(RuntimeException.class, () -> primary.invoke("key", Processors.readOnly(entry ->
                entry.asBinaryEntry().getAssociatedEntry("dist-pool-test-read-only-other", "key", false))));
        assertThrows(java.util.concurrent.CompletionException.class, () -> primary.async().invoke("key",
                Processors.readOnly(entry -> entry.asBinaryEntry()
                        .getAssociatedEntry("dist-pool-test-read-only-other", "key", false)))
                .orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(Integer.valueOf(7), other.get("key"));
        }

    @Test
    public void shouldPreserveLoaderAndSlidingExpiry()
        {
        NamedCache<String, Integer> loading = getNamedCache("roep-load");
        Loader.calls.set(0);
        assertEquals(Integer.valueOf(82), loading.invoke("load", Processors.readOnly(entry ->
            {
            assertTrue(entry.asBinaryEntry().isReadOnly());
            return entry.getValue() + entry.getValue();
            })));
        assertEquals(Integer.valueOf(41), loading.get("load"));
        assertEquals(1, Loader.calls.get());
        assertEquals(Integer.valueOf(41), loading.async().invoke("async-load", Processors.readOnly(e -> e.getValue()))
                .orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(2, Loader.calls.get());
        assertEquals(Integer.valueOf(41), loading.async().get("binary-load").orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(3, Loader.calls.get());

        NamedCache<String, Integer> sliding = getNamedCache("roep-sliding");
        sliding.put("key", 42, 5000L);
        Map<String, Integer> filtered = sliding.async().getAll(AlwaysFilter.INSTANCE())
                .orTimeout(10, TimeUnit.SECONDS).join();
        assertEquals("key", filtered.keySet().iterator().next());
        assertEquals(Integer.valueOf(42), filtered.get("key"));
        assertEquals(Integer.valueOf(42), sliding.invoke("key", Processors.readOnly(entry ->
            {
            assertTrue(entry.asBinaryEntry().isReadOnly());
            assertEquals(1, ((PartitionedCache.InvocationContext) entry.asBinaryEntry().getContext()).getEntryStatuses().size());
            return entry.getValue();
            })));
        LocalCache map = backingMap(sliding, "key");
        assertTrue(map.getCacheEntry(map.keySet().iterator().next()).getExpiryMillis()
                > Base.getSafeTimeMillis() + 10000L);
        }

    public static class Loader implements CacheLoader<String, Integer>
        {
        public Integer load(String key)
            {
            calls.incrementAndGet();
            return 41;
            }

        static final AtomicInteger calls = new AtomicInteger();
        }

    @Test
    public void shouldPreserveTheRestrictionOnTheRemoteOwner() throws Exception
        {
        String name = "roep-remote-" + UUID.randomUUID();
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-remote");
        DistributedCacheService service =
                (DistributedCacheService) cache.getCacheService();
        Member local = CacheFactory.getCluster().getLocalMember();
        CompletableFuture<Integer> pending;
        AtomicInteger terminals = new AtomicInteger();
        try
            {
            var server = startCacheServer(name, "processor", "coherence-cache-config.xml");
            Eventually.assertDeferred(
                    () -> service.getOwnershipEnabledMembers().size(), CoreMatchers.is(2));
            AbstractRollingRestartTest.waitForNodeSafe(service);
            String key = IntStream.range(0, 10000).mapToObj(i -> "key-" + i)
                    .filter(k -> service.getKeyOwner(k) != null && !local.equals(service.getKeyOwner(k)))
                    .findFirst().orElseThrow();
            cache.put(key, 42);
            assertEquals(Integer.valueOf(42), cache.invoke(key, new CheckRead()));
            assertEquals(Integer.valueOf(42), cache.invoke(key, Processors.readOnly(e -> e.getValue())));
            assertEquals(java.util.Map.of(key, 42), cache.invokeAll(Set.of(key), new CheckRead()));
            assertEquals(java.util.Map.of(key, 42), cache.invokeAll(AlwaysFilter.INSTANCE(), new CheckRead()));
            assertAsyncReads(cache, key);
            var absent = IntStream.range(0, 10000).mapToObj(i -> "absent-" + i)
                    .filter(k -> service.getKeyOwner(k) != null && !local.equals(service.getKeyOwner(k)))
                    .limit(16).toList();
            assertEquals(16, absent.size());
            var results = cache.invokeAll(absent, Processors.readOnly(entry -> entry.isPresent()));
            assertEquals(Set.copyOf(absent), results.keySet());
            assertEquals(Set.of(false), Set.copyOf(results.values()));
            assertFalse(local.equals(service.getKeyOwner(key)));

            // Stop the remote primary only after its callback has entered.
            pending = cache.async().invoke(key, new FailoverRead(local.getId()));
            pending.whenComplete((value, error) -> terminals.incrementAndGet());
            Eventually.assertDeferred(() -> server.invoke(() -> FailoverRead.entered), CoreMatchers.is(true));
            assertFalse(pending.isDone());
            }
        finally
            {
            stopCacheServer(name);
            }
        Eventually.assertDeferred(
                () -> service.getOwnershipEnabledMembers().size(), CoreMatchers.is(1));
        assertEquals(Integer.valueOf(42), pending.get(30, TimeUnit.SECONDS));
        Eventually.assertDeferred(terminals::get, CoreMatchers.is(1));
        assertEquals(1, cache.size());
        assertEquals(Integer.valueOf(42), cache.invoke(cache.keySet().iterator().next(), new CheckRead()));
        }

    @Test
    public void shouldKeepSameKeyCallbacksOrderedWithoutMutations() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-order");
        cache.put("key", 42);
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        AtomicInteger changes = new AtomicInteger();
        CountDownLatch updated = new CountDownLatch(1);
        MapListener<String, Integer> listener =
                new SimpleMapListener<String, Integer>()
                        .addEventHandler(event ->
                            {
                            changes.incrementAndGet();
                            if (Integer.valueOf(43).equals(event.getNewValue()))
                                {
                                updated.countDown();
                                }
                            }).synchronous();
        cache.addMapListener(listener);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        OrderedRead.entered = new CountDownLatch(1);
        OrderedRead.release = new CountDownLatch(1);
        OrderedRead.calls.set(0);
        try
            {
            Future<Integer> first = pool.submit(() -> cache.invoke("key", new OrderedRead()));
            assertTrue(OrderedRead.entered.await(10, TimeUnit.SECONDS));
            Future<Integer> second = pool.submit(() -> cache.invoke("key", new OrderedRead()));
            Eventually.assertDeferred(
                    () -> service.getDaemonPool().getBacklog() > 0 || OrderedRead.calls.get() > 1,
                    CoreMatchers.is(true));
            assertEquals(1, OrderedRead.calls.get());
            assertFalse(second.isDone());
            OrderedRead.release.countDown();
            assertEquals(Integer.valueOf(42), first.get(10, TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(42), second.get(10, TimeUnit.SECONDS));
            assertEquals(2, OrderedRead.calls.get());
            assertEquals(0, changes.get());
            cache.put("key", 43);
            assertTrue(updated.await(10, TimeUnit.SECONDS));
            assertEquals(1, changes.get());
            }
        finally
            {
            OrderedRead.release.countDown();
            pool.shutdownNow();
            cache.removeMapListener(listener);
            }
        }

    @Test
    public void shouldHonorExecutionInterceptorLocksAndVeto() throws Exception
        {
        NamedCache<String, Integer> cache = getNamedCache("dist-pool-test-read-only-events");
        cache.put("key", 42);
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
        Storage storage = service.getStorage(cache.getCacheName());
        EventDispatcher dispatcher = storage.getEventDispatcher();
        CompletableFuture<BinaryEntry> executed = new CompletableFuture<>();
        AtomicReference<BinaryEntry> executing = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        EventInterceptor<EntryProcessorEvent> interceptor = event ->
            {
            BinaryEntry entry = event.getEntrySet().iterator().next();
            if (event.getType() == EntryProcessorEvent.Type.EXECUTING)
                {
                assertEquals(event.getProcessor().isReadOnly(), entry.isReadOnly());
                assertTrue(storage.getEntryStatusMap().containsKey(entry.getBinaryKey()));
                executing.set(entry);
                if (calls.incrementAndGet() == 1)
                    {
                    throw new IllegalStateException("veto");
                    }
                }
            else
                {
                executed.complete(entry);
                }
            };
        dispatcher.addEventInterceptor("roep-test-events", interceptor,
                Set.of(EntryProcessorEvent.Type.EXECUTING, EntryProcessorEvent.Type.EXECUTED), false);
        try
            {
            assertThrows(RuntimeException.class, () -> cache.invoke("key", Processors.readOnly(e -> e.getValue())));
            assertEquals(1, calls.get());
            assertFalse(executed.isDone());
            assertEquals(Integer.valueOf(42), cache.invoke("key", Processors.readOnly(e -> e.getValue())));
            assertEquals(2, calls.get());
            BinaryEntry observed = executed.get(10, TimeUnit.SECONDS);
            assertNotSame(executing.get(), observed);
            cache.put("key", 43);
            assertTrue(observed.isReadOnly());
            assertEquals(42, observed.getValue());
            assertEquals(Map.of("key", 43), cache.async().invokeAll(AlwaysFilter.INSTANCE(),
                    Processors.readOnly(e -> e.getValue())).get(10, TimeUnit.SECONDS));
            assertEquals(3, calls.get());
            assertEquals(Integer.valueOf(43), cache.invoke("key", Processors.extract(IdentityExtractor.INSTANCE)));
            assertEquals(4, calls.get());
            }
        finally
            {
            dispatcher.removeEventInterceptor("roep-test-events");
            }
        assertEquals(Integer.valueOf(43), cache.invoke("key", new CheckRead()));
        }

    private static class ConflictingAsyncRead
            extends SingleEntryAsynchronousProcessor<String, Integer, Integer>
            implements InvocableMap.EntryProcessor<String, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        ConflictingAsyncRead()
            {
            super(entry -> entry.setValue(99));
            }
        }

    public static class FailoverRead extends CheckRead
        {
        public FailoverRead(int caller)
            {
            f_caller = caller;
            }

        @Override
        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            Integer value = super.process(entry);
            if (CacheFactory.getCluster().getLocalMember().getId() != f_caller)
                {
                entered = true;
                try
                    {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    }
                throw new AssertionError("Remote primary was not stopped");
                }
            return value;
            }

        static volatile boolean entered;
        private final int f_caller;
        }

    public static class OrderedRead
            implements InvocableMap.EntryProcessor<String, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        @Override
        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            if (calls.incrementAndGet() == 1)
                {
                entered.countDown();
                try
                    {
                    assertTrue(release.await(20, TimeUnit.SECONDS));
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                    }
                }
            return entry.getValue();
            }

        static volatile CountDownLatch entered;
        static volatile CountDownLatch release;
        static final AtomicInteger calls = new AtomicInteger();
        }

    public static class CheckRead
            implements InvocableMap.EntryProcessor<String, Integer, Integer>
        {
        @Override
        public int characteristics()
            {
            return READ_ONLY;
            }

        @Override
        public Integer process(InvocableMap.Entry<String, Integer> entry)
            {
            BinaryEntry<String, Integer> binary = entry.asBinaryEntry();
            assertTrue(binary.isReadOnly());
            Storage storage = ((Storage.BinaryEntry) binary).getStorage();
            PartitionedCache.InvocationContext ctx = (PartitionedCache.InvocationContext) binary.getContext();
            assertTrue(ctx.isReadOnly());
            assertTrue(ctx.getEntryStatuses().isEmpty());
            assertFalse(storage.getEntryStatusMap().containsKey(binary.getBinaryKey()));
            assertSame(binary, binary.getBackingMapContext().getReadOnlyEntry(binary.getBinaryKey()));
            assertThrows(IllegalStateException.class, () -> binary.getBackingMapContext().getBackingMapEntry(binary.getBinaryKey()));
            assertThrows(IllegalStateException.class, () -> binary.getAssociatedEntry(storage.getCacheName(), entry.getKey()));
            assertThrows(UnsupportedOperationException.class, () -> entry.setValue(99));
            assertThrows(UnsupportedOperationException.class, () -> entry.setValue(99, true));
            assertThrows(UnsupportedOperationException.class, () -> entry.remove(false));
            assertThrows(UnsupportedOperationException.class, () -> binary.expire(1));
            assertThrows(UnsupportedOperationException.class, () -> binary.updateBinaryValue(null));
            assertThrows(UnsupportedOperationException.class, () -> binary.updateBinaryValue(null, true));
            AtomicInteger calls = new AtomicInteger();
            assertThrows(UnsupportedOperationException.class, () -> entry.update((v, arg) -> calls.incrementAndGet(), 10));
            assertEquals(0, calls.get());
            assertTrue(binary.isPresent());
            assertEquals(binary.getBinaryValue(), binary.getOriginalBinaryValue());
            assertEquals(binary.getValue(), binary.getOriginalValue());
            return entry.getValue();
            }
        }
    }
