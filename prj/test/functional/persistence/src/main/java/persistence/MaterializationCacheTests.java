/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.coherence.repository.AbstractRepository;
import com.oracle.coherence.repository.Accelerated;

import com.sun.net.httpserver.HttpServer;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.http.SimpleHttpHandler;
import com.tangosol.internal.management.resources.StorageManagerResource;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.management.MBeanServerProxy;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Copyable;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MaterializationUnitCalculator;
import com.tangosol.util.ValueCopier;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.extractor.DeserializationAccelerator;
import com.tangosol.util.extractor.IdentityExtractor;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Exercise configured retention through ordinary cache operations, without a storage test switch. */
public class MaterializationCacheTests
    {
    @BeforeClass
    public static void start() throws IOException
        {
        property("coherence.cluster", "materialization-config-" + UUID.randomUUID());
        property("coherence.localhost", "127.0.0.1");
        property("coherence.wka", "127.0.0.1");
        property("coherence.distributed.localstorage", "true");
        property("coherence.management", "all");
        property("coherence.cacheconfig", "materialization-scheme-cache-config.xml");
        property("coherence.override", "common-tangosol-coherence-override.xml");
        property("test.persistent-environment", "simple-journal-environment");
        for (String directory : new String[] {"active", "backup", "snapshot", "trash"})
            {
            property("test.persistence." + directory + ".dir", FOLDER.newFolder(directory).getAbsolutePath());
            }
        }

    @AfterClass
    public static void stop()
        {
        try
            {
            var service = CacheFactory.getCluster().getService("Materialization-jbm");
            PartitionedCache journal = service instanceof SafeService safe
                    ? (PartitionedCache) safe.getRunningService() : null;
            CacheFactory.shutdown();
            if (journal != null)
                {
                assertTrue("release journal before temporary folder cleanup", journal.join(30000));
                }
            }
        finally
            {
            ORIGINAL.forEach((key, value) ->
                {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
                });
            }
        }

    static void property(String name, String value)
        {
        ORIGINAL.put(name, System.setProperty(name, value));
        }

    @Test
    public void realizationAndInputFiltering() throws Exception
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            for (String suffix : new String[] {"-lazy", "-warm"})
                {
                NamedCache<Integer, Number> cache = CacheFactory.getCache(map + suffix);
                try
                    {
                    Substituted.RESOLVES.set(0);
                    cache.put(1, new Substituted());
                    Manager m = new Manager(cache);
                    if (suffix.equals("-warm"))
                        {
                        m.awaitSize(1);
                        }
                    for (int i = 0; i < 2; i++)
                        {
                        assertEquals(Long.valueOf(42), cache.aggregate(new LongSum<Number>(IdentityExtractor.INSTANCE)));
                        }
                    assertEquals(1, Substituted.RESOLVES.get());
                    if (com.tangosol.io.internal.SerializationAllowlist.isProdMode())
                        {
                        cache.put(1, new UnlistedValue());
                        if (suffix.equals("-warm"))
                            {
                            m.await("WarmupFailures", 1L);
                            }
                        assertThrows(RuntimeException.class, () -> cache.aggregate(new LongSum<Number>(IdentityExtractor.INSTANCE)));
                        assertEquals(0L, m.get("Size"));
                        }
                    }
                finally
                    {
                    cache.destroy();
                    }
                }
            }
        }

    public static class Substituted extends Number implements com.oracle.coherence.inject.Injectable
        {
        public Object readResolve() throws java.io.ObjectStreamException
            {
            com.oracle.coherence.inject.Injectable.super.readResolve();
            RESOLVES.incrementAndGet();
            return new Counted(42);
            }

        public int intValue()       { return 0; }
        public long longValue()     { return 0; }
        public float floatValue()   { return 0; }
        public double doubleValue() { return 0; }

        private static final AtomicInteger RESOLVES = new AtomicInteger();
        }

    public static class UnlistedValue extends Substituted {}

    @Test
    public void subjectAndLoaderIsolation()
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + "-lazy");
            try
                {
                cache.put(1, new Counted(1));
                assertEquals(1, conversions(cache, 1));
                Manager m = new Manager(cache);
                var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getRunningService();
                var storage = service.getStorage(cache.getCacheName());
                var key = (com.tangosol.util.Binary) service.getBackingMapContext().getKeyToInternalConverter().convert(1);
                int part = service.getKeyPartition(key);
                assertTrue(service.enterPartition(part, 0));
                try
                    {
                    var primary = storage.getDirectInvocationMap(part);
                    var shared = storage.snapshotSingleReadOnly(key, primary, part).getValue();
                    var captured = storage.snapshotSingleReadOnly(key, primary, part);
                    javax.security.auth.Subject.callAs(new javax.security.auth.Subject(), () ->
                        {
                        assertNotSame(shared, captured.getValue());
                        assertNotSame(shared, storage.snapshotSingleReadOnly(key, primary, part).getValue());
                        return null;
                        });
                    assertSame(shared, storage.snapshotSingleReadOnly(key, primary, part).getValue());
                    assertEquals(2L, m.get("Bypasses"));
                    }
                finally
                    {
                    service.exitPartition(part);
                    }
                ClassLoader original = service.getContextClassLoader();
                try
                    {
                    service.setContextClassLoader(new ClassLoader(original) {});
                    assertEquals(0L, m.get("Size"));
                    assertEquals(1, conversions(cache, 1));
                    assertEquals(0, conversions(cache, 1));
                    }
                finally
                    {
                    service.setContextClassLoader(original);
                    }
                assertEquals(0L, m.get("Size"));
                }
            finally
                {
                cache.destroy();
                }
            }
        }

    @Test
    public void clearCancelsPendingWarmup() throws Exception
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + "-warm");
            try
                {
                cache.put(1, new Counted(1));
                Manager m = new Manager(cache);
                m.awaitSize(1);
                m.run("clearMaterializationCache");
                var started = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                Counted.readHook = () ->
                    {
                    started.countDown();
                    try
                        {
                        assertTrue(release.await(15, TimeUnit.SECONDS));
                        }
                    catch (InterruptedException e)
                        {
                        throw new AssertionError(e);
                        }
                    };
                try
                    {
                    m.run("warmUpMaterializationCache");
                    assertTrue(started.await(15, TimeUnit.SECONDS));
                    assertTrue((int) m.get("WarmingPartitions") > 0);
                    m.run("warmUpMaterializationCache");
                    m.run("clearMaterializationCache");
                    }
                finally
                    {
                    Counted.readHook = null;
                    release.countDown();
                    }
                m.await("CancelledFills", 1L);
                m.await("WarmingPartitions", 0);
                assertEquals(0L, m.get("Size"));
                assertEquals(1, cache.size());

                Counted.readHook = () -> { throw new SecurityException("rejected during realization"); };
                try
                    {
                    m.run("warmUpMaterializationCache");
                    m.await("WarmupFailures", 1L);
                    assertEquals(0L, m.get("Size"));
                    assertThrows(RuntimeException.class, () -> conversions(cache, 1));
                    assertEquals(0L, m.get("Size"));
                    }
                finally
                    {
                    Counted.readHook = null;
                    }
                assertEquals(1, conversions(cache, 1));
                assertEquals(0, conversions(cache, 1));
                }
            finally
                {
                cache.destroy();
                }
            }
        }

    @Test
    public void manageHeapAndJournal() throws Exception
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            for (String suffix : new String[] {"-off", "-lazy", "-small", "-copy"})
                {
                NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + suffix);
                try
                    {
                    cache.putAll(Map.of(1, new Counted(1), 2, new Counted(2), 3, new Counted(3)));
                    Manager m = new Manager(cache);
                    if (suffix.equals("-off"))
                        {
                        assertEquals(false, m.get("Enabled"));
                        assertEquals("disabled", m.get("Population"));
                        assertEquals(0L, m.get("Size"));
                        assertThrows(RuntimeException.class, () -> m.run("warmUpMaterializationCache"));
                        continue;
                        }
                    assertEquals(true, m.get("Enabled"));
                    if (suffix.equals("-copy"))
                        {
                        assertEquals("custom", m.get("UnitCalculator"));
                        assertEquals(3, conversions(cache, 6));
                        assertEquals(4L, m.get("Units"));
                        assertEquals(2L, m.get("Size"));
                        continue;
                        }
                    if (suffix.equals("-small"))
                        {
                        assertEquals("eager", m.get("Population"));
                        assertEquals(true, m.get("Limited"));
                        m.awaitSize(3);
                        assertEquals(4L, m.get("HighUnits"));
                        m.resize(1);
                        assertEquals(1L, m.get("Size"));
                        assertEquals(2L, m.get("Evictions"));
                        assertThrows(RuntimeException.class, () -> m.resize(0));
                        assertEquals(1L, m.get("HighUnits"));
                        rest(cache, m, false);
                        continue;
                        }
                    assertEquals("lazy", m.get("Population"));
                    assertEquals(false, m.get("Limited"));
                    assertThrows(RuntimeException.class, () -> m.resize(4));
                    m.run("resetStatistics");
                    assertEquals(3, conversions(cache, 6));
                    assertEquals(0, conversions(cache, 6));
                    assertEquals(3L, m.get("Hits"));
                    assertEquals(3L, m.get("Misses"));
                    assertEquals(3L, m.get("Admissions"));
                    assertEquals(Integer.valueOf(1), cache.invoke(1, new Mutate()));
                    assertEquals(1L, m.get("Copies"));
                    cache.put(1, new Counted(10));
                    assertEquals(1L, m.get("Invalidations"));
                    assertEquals(2L, m.get("Size"));
                    m.run("resetStatistics");
                    assertEquals(0L, m.get("Admissions"));
                    assertEquals(0L, m.get("Hits"));
                    assertEquals(0L, m.get("Copies"));
                    assertEquals(2L, m.get("Size"));
                    m.run("clearMaterializationCache");
                    assertEquals(0L, m.get("Size"));
                    assertEquals(3, cache.size());
                    m.run("warmUpMaterializationCache");
                    m.awaitSize(3);
                    assertEquals(0L, m.get("Misses"));
                    assertEquals(0, conversions(cache, 15));
                    cache.put(1, new Counted(1));
                    assertEquals(2L, m.get("Size"));
                    }
                finally
                    {
                    cache.destroy();
                    }
                }
            }
        }

    static void rest(NamedCache<Integer, Counted> cache, Manager m, boolean readOnly) throws Exception
        {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        SimpleHttpHandler handler = new SimpleHttpHandler((body, out) -> new java.io.PrintStream(out).print(body));
        new StorageManagerResource().addRoutes(handler.getRouter(), "/storage/{cacheName}");
        server.createContext("/", handler);
        server.start();
        String uri = "http://127.0.0.1:" + server.getAddress().getPort() + "/storage/" + cache.getCacheName();
        try (HttpClient client = HttpClient.newHttpClient())
            {
            var response = client.send(HttpRequest.newBuilder(URI.create(uri)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(response.body(), 200, response.statusCode());
            assertTrue(response.body(), response.body().contains("materializationCacheSize=1"));
            if (readOnly)
                {
                post(client, uri + "/clearMaterializationCache", 401);
                post(client, uri + "/warmUpMaterializationCache", 401);
                post(client, uri + "/resizeMaterializationCache?highUnits=1", 401);
                post(client, uri + "/resetStatistics", 401);
                return;
                }
            post(client, uri + "/resizeMaterializationCache?highUnits=-1", 400);
            assertEquals(1L, m.get("HighUnits"));
            post(client, uri + "/resizeMaterializationCache?highUnits=3", 200);
            assertEquals(3L, m.get("HighUnits"));
            post(client, uri + "/clearMaterializationCache", 200);
            assertEquals(0L, m.get("Size"));
            assertEquals(3, cache.size());
            cache.put(1, new Counted(4));
            m.awaitSize(1);
            post(client, uri + "/warmUpMaterializationCache", 200);
            m.awaitSize(3);
            assertEquals(0, conversions(cache, 9));
            }
        finally
            {
            server.stop(0);
            }
        }

    private static void post(HttpClient client, String uri, int status) throws Exception
        {
        var response = client.send(HttpRequest.newBuilder(URI.create(uri)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(uri + ": " + response.body(), status, response.statusCode());
        }

    static class Manager
        {
        Manager(NamedCache<?, ?> cache)
            {
            var names = proxy.queryNames("type=StorageManager,cache=" + cache.getCacheName() + ",*", null);
            assertEquals(names.toString(), 1, names.size());
            name = names.iterator().next();
            }

        Object get(String attribute)
            {
            return proxy.getAttribute(name, "MaterializationCache" + attribute);
            }

        void run(String operation)
            {
            proxy.invoke(name, operation, new Object[0], new String[0]);
            }

        void resize(long units)
            {
            proxy.invoke(name, "resizeMaterializationCache", new Object[]{units}, new String[]{"long"});
            }

        void awaitSize(long expected) throws InterruptedException
            {
            await("Size", expected);
            }

        void await(String attribute, Object expected) throws InterruptedException
            {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!expected.equals(get(attribute)) && System.nanoTime() < deadline)
                {
                Thread.sleep(10);
                }
            assertEquals(name + " " + attribute, expected, get(attribute));
            }

        final MBeanServerProxy proxy = CacheFactory.getCluster().getManagement().getMBeanServerProxy();
        final String name;
        }

    @Test
    public void heap() throws Exception
        {
        exercise("heap");
        }

    @Test
    public void localMap() throws Exception
        {
        exercise("local");
        }

    @Test
    public void journal() throws Exception
        {
        exercise("jbm");
        }

    @Test
    public void copyOnWriteAndCustomCost()
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            for (String suffix : new String[] {"-lazy", "-copy"})
                {
                NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + suffix);
                try
                    {
                    cache.put(1, new Counted(11));
                    assertEquals(1, conversions(cache, 11));
                    assertEquals(0, conversions(cache, 11));
                    Counted.COPIES.set(0);
                    Copier.CALLS.set(0);
                    assertEquals(Integer.valueOf(11), cache.invoke(1, new Mutate()));
                    assertEquals(suffix.equals("-copy") ? 1 : 0, Copier.CALLS.get());
                    assertEquals(suffix.equals("-lazy") ? 1 : 0, Counted.COPIES.get());
                    assertEquals(0, conversions(cache, 11));
                    assertEquals(11, cache.get(1).intValue());

                    cache.addIndex(IdentityExtractor.INSTANCE, false, null);
                    assertEquals(Integer.valueOf(11), cache.invoke(1, new Mutate()));
                    assertEquals(11, cache.get(1).intValue());
                    cache.removeIndex(IdentityExtractor.INSTANCE);
                    assertEquals(0, conversions(cache, 11));

                    cache.putAll(Map.of(2, new Counted(2), 3, new Counted(3)));
                    conversions(cache, 16);
                    assertEquals(suffix.equals("-copy") ? 1 : 0, conversions(cache, 16));
                    }
                finally
                    {
                    cache.destroy();
                    }
                }
            }
        }

    @Test
    public void acceleratorAndRepository()
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + "-lazy");
            NamedCache<Integer, Counted> off   = CacheFactory.getCache(map + "-off");
            try
                {
                cache.put(1, new Counted(11));
                assertRejected(() -> cache.addIndex(new DeserializationAccelerator()));
                assertRejected(() -> new AcceleratedRepository(cache).initialize());
                assertEquals(1, conversions(cache, 11));
                assertEquals(0, conversions(cache, 11));

                new AcceleratedRepository(off).initialize();
                off.put(1, new Counted(42));
                assertEquals(42, off.get(1).intValue());
                off.removeIndex(new DeserializationAccelerator());
                }
            finally
                {
                cache.destroy();
                off.destroy();
                }
            }
        }

    private static void assertRejected(Runnable action)
        {
        Throwable error = assertThrows(RuntimeException.class, action::run);
        while (error.getCause() != null && !error.toString().contains("materialization-cache"))
            {
            error = error.getCause();
            }
        assertTrue(error.toString(), error.toString().contains("materialization-cache"));
        }

    @Test
    public void eagerFillDuringAggregate() throws Exception
        {
        NamedCache<Integer, Counted> off  = CacheFactory.getCache("local-off");
        NamedCache<Integer, Counted> warm = CacheFactory.getCache("heap-warm");
        try (AutoCloseable destroyOff  = off::destroy;
             AutoCloseable destroyWarm = warm::destroy;
             var executor = Executors.newVirtualThreadPerTaskExecutor())
            {
            // use separate services so the held read cannot block a single-worker service
            off.put(1, new Counted(11));
            Manager manager = new Manager(warm);
            AtomicInteger fills = Counted.eagerReads(warm);
            fills.set(0);
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            Counted.readHook = () ->
                {
                started.countDown();
                try
                    {
                    assertTrue(release.await(15, TimeUnit.SECONDS));
                    }
                catch (InterruptedException e)
                    {
                    throw new AssertionError(e);
                    }
                };

            var aggregate = executor.submit(() -> conversions(off, 11));
            try
                {
                assertTrue(started.await(15, TimeUnit.SECONDS));
                Counted.readHook = null;
                // finish a real eager conversion inside the aggregate's measurement window
                warm.put(1, new Counted(42));
                manager.awaitSize(1);
                assertEquals(1, fills.get());
                }
            finally
                {
                Counted.readHook = null;
                release.countDown();
                }
            assertEquals(Integer.valueOf(1), aggregate.get(15, TimeUnit.SECONDS));
            }
        }

    private void exercise(String map) throws Exception
        {
        NamedCache<Integer, Counted> off   = CacheFactory.getCache(map + "-off");
        NamedCache<Integer, Counted> lazy  = CacheFactory.getCache(map + "-lazy");
        NamedCache<Integer, Counted> small = CacheFactory.getCache(map + "-small");
        NamedCache<Integer, Counted> large = CacheFactory.getCache(map + "-large");
        NamedCache<Integer, Counted> warm  = CacheFactory.getCache(map + "-warm");
        Map<Integer, Counted> values = new HashMap<>();
        try (AutoCloseable destroyOff   = off::destroy;
             AutoCloseable destroyLazy  = lazy::destroy;
             AutoCloseable destroyLarge = large::destroy;
             AutoCloseable destroyWarm  = warm::destroy)
            {
            try (AutoCloseable destroySmall = small::destroy)
                {
                for (int i = 0; i < 16; i++)
                    {
                    values.put(i, new Counted(i));
                    }

                off.putAll(values);
                assertEquals(16, conversions(off, 120));
                assertEquals(16, conversions(off, 120));

                // empty override of the bounded eager parent restores lazy unlimited defaults
                lazy.putAll(values);
                assertEquals(16, conversions(lazy, 120));
                assertEquals(0, conversions(lazy, 120));
                lazy.put(0, new Counted(100));
                assertEquals(1, conversions(lazy, 220));
                assertEquals(0, conversions(lazy, 220));

                small.putAll(values);
                large.putAll(values);
                awaitConversions(small, 12);
                awaitConversions(large, 8);
                small.truncate();
                assertEquals(0, small.size());
                small.putAll(values);
                awaitConversions(small, 12);
                }
            assertEquals(8, conversions(large, 120));
            assertEquals(16, conversions(off, 120));

            AtomicInteger fills = Counted.eagerReads(warm);
            fills.set(0);
            warm.putAll(values);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (fills.get() < values.size() && System.nanoTime() < deadline)
                {
                Thread.sleep(10);
                }
            assertTrue("eager population before the first read", fills.get() >= values.size());
            awaitConversions(warm, 0);
            warm.clear();
            assertEquals(0, warm.size());
            }
        }

    private static void awaitConversions(NamedCache<Integer, Counted> cache, int expected) throws InterruptedException
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        int actual;
        while ((actual = conversions(cache, 120)) != expected && System.nanoTime() < deadline)
            {
            Thread.sleep(20);
            }
        assertEquals(cache.getCacheName(), expected, actual);
        }

    static int conversions(NamedCache<Integer, Counted> cache, long sum)
        {
        Counted.READS.set(0);
        assertEquals(Long.valueOf(sum), cache.aggregate(new LongSum<Counted>(IdentityExtractor.INSTANCE)));
        return Counted.READS.get();
        }

    @Accelerated
    private static class AcceleratedRepository extends AbstractRepository<Integer, Counted>
        {
        AcceleratedRepository(NamedCache<Integer, Counted> cache) { f_cache = cache; }

        void initialize() { ensureInitialized(); }

        protected Integer getId(Counted entity) { return entity.intValue(); }
        protected Class<Counted> getEntityType() { return Counted.class; }
        protected NamedCache<Integer, Counted> getMap() { return f_cache; }

        private final NamedCache<Integer, Counted> f_cache;
        }

    public static class Mutate implements InvocableMap.EntryProcessor<Integer, Counted, Integer>
        {
        public Integer process(InvocableMap.Entry<Integer, Counted> entry)
            {
            Counted value = entry.extract(IdentityExtractor.<Counted>INSTANCE());
            assertSame(value, entry.getValue());
            int result = value.intValue();
            value.m_value[0] = 99;
            assertSame(value, entry.extract(IdentityExtractor.<Counted>INSTANCE()));
            return result;
            }
        }

    public static class Cost implements MaterializationUnitCalculator<Counted>
        {
        public long calculateUnits(Counted value) { return 2; }
        }

    public static class Copier implements ValueCopier<Counted>
        {
        public Counted copyForUpdate(Counted value)
            {
            CALLS.incrementAndGet();
            return new Counted(value.intValue());
            }

        private static final AtomicInteger CALLS = new AtomicInteger();
        }

    public static final class Counted extends Number implements Copyable<Counted>
        {
        Counted(int value) { m_value = new int[]{value}; }

        public Counted copyForUpdate()
            {
            COPIES.incrementAndGet();
            return new Counted(intValue());
            }

        @Serial
        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException
            {
            in.defaultReadObject();
            Runnable hook = readHook;
            if (hook != null)
                {
                hook.run();
                }
            // a destroyed cache can still have a conversion in flight on its eager worker
            String name = Thread.currentThread().getName();
            if (name.startsWith(EAGER_PREFIX))
                {
                EAGER_READS.computeIfAbsent(name, ignored -> new AtomicInteger()).incrementAndGet();
                }
            else
                {
                READS.incrementAndGet();
                }
            }

        static AtomicInteger eagerReads(NamedCache<?, ?> cache)
            {
            return EAGER_READS.computeIfAbsent(EAGER_PREFIX + cache.getCacheName(), ignored -> new AtomicInteger());
            }

        public int intValue()       { return m_value[0]; }
        public long longValue()     { return m_value[0]; }
        public float floatValue()   { return m_value[0]; }
        public double doubleValue() { return m_value[0]; }

        @Serial
        private static final long serialVersionUID = 1L;
        private final int[] m_value;
        private static final AtomicInteger COPIES = new AtomicInteger();
        private static final AtomicInteger READS = new AtomicInteger();

        // match Storage.MaterializationCache.warmUp and verify the worker in eagerFillDuringAggregate
        private static final String EAGER_PREFIX = "Materialize-";
        private static final Map<String, AtomicInteger> EAGER_READS = new ConcurrentHashMap<>();
        private static volatile Runnable readHook;
        }

    @ClassRule
    public static final TemporaryFolder FOLDER = new TemporaryFolder();
    private static final Map<String, String> ORIGINAL = new HashMap<>();
    }
