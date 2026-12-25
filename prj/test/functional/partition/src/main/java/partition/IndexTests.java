/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.coherence.component.util.safeService.safeCacheService.SafeDistributedCacheService;

import com.tangosol.io.ExternalizableLite;

import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.SimpleMemoryCalculator;
import com.tangosol.net.partition.PartitionSet;

import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.LessFilter;
import com.tangosol.util.filter.PartitionedFilter;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.sun.management.HotSpotDiagnosticMXBean;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

import java.lang.management.ManagementFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import junit.framework.Assert;

import org.junit.BeforeClass;
import org.junit.Test;

import com.tangosol.util.filter.AlwaysFilter;

import static org.hamcrest.CoreMatchers.is;

/**
 * @author coh 2010.09.15
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class IndexTests
        extends AbstractFunctionalTest
    {
    public IndexTests()
        {
        super("regression-cache-config.xml");
        }


    // ----- test lifecycle -------------------------------------------------

    /**
    * Initialize the test class.
    */
    @BeforeClass
    public static void _startup()
        {
        // this test requires local storage to be enabled
        System.setProperty("coherence.distributed.localstorage", "true");

        AbstractFunctionalTest._startup();
        }


    // ----- test methods ---------------------------------------------------

    /**
     * Basic functional test for adding an index after data has already been added.
     */
    @Test
    public void testIndexAfterData()
        {
        final NamedCache cache = getNamedCache("index-test");
        cache.clear();

        int cKeys   = 500;
        Map mapData = new HashMap();
        for (int i = 0; i < cKeys; i++)
            {
            mapData.put(i, i);
            }
        cache.putAll(mapData);

        ReflectionExtractor extractor = new ReflectionExtractor("intValue");
        cache.addIndex(extractor, true, null);

        Assert.assertEquals(500, cache.keySet(AlwaysFilter.INSTANCE).size());

        Map<ValueExtractor, MapIndex> indexMap = awaitIndexMap(cache, extractor);
        Assert.assertEquals(1, indexMap.size());
        MapIndex index = getIndex(extractor, indexMap);
        Assert.assertNotNull(index);
        Assert.assertEquals(cKeys, index.getIndexContents().size());

        cache.removeIndex(extractor);
        Assert.assertTrue(indexMap.isEmpty());
        }

    /**
     * The query has already pinned the partition, so the pending-build
     * barrier cannot protect it from a subsequently registered index.
     */
    @Test
    public void testPinnedQueryDuringIndexBuild() throws Exception
        {
        NamedCache<Integer, Integer> cache = getNamedCache("index-pinned");
        cache.clear();
        cache.put(1, 11);
        DistributedCacheService service = (DistributedCacheService) cache.getCacheService();
        int part = service.getKeyPartitioningStrategy().getKeyPartition(1);
        var parts = new PartitionSet(service.getPartitionCount(), part);
        var filter = new PartitionedFilter<>(new PinnedFilter(), parts);
        var executor = Executors.newFixedThreadPool(2);
        BuildGate gate = s_gate = new BuildGate();
        try
            {
            var query = executor.submit(() -> Set.copyOf(cache.keySet(filter)));
            gate.await(gate.pinned);
            var add = executor.submit(() -> cache.addIndex(new PausedExtractor(), false, null));
            gate.await(gate.inserting);
            gate.resume.countDown();
            Assert.assertEquals(Set.of(1), query.get(30, TimeUnit.SECONDS));
            gate.finish.countDown();
            add.get(30, TimeUnit.SECONDS);
            Assert.assertEquals(Set.of(1), cache.keySet(new LessFilter<>(new PausedExtractor(), 20)));
            Assert.assertNotNull(getPartitionedIndexMap(cache, part).get(new PausedExtractor()));
            }
        finally
            {
            gate.resume.countDown();
            gate.finish.countDown();
            executor.shutdown();
            executor.awaitTermination(30, TimeUnit.SECONDS);
            cache.removeIndex(new PausedExtractor());
            s_gate = null;
            }
        }

    public static class PinnedFilter extends LessFilter<Integer, Integer>
        {
        public PinnedFilter()
            {
            super(new PausedExtractor(), 20);
            }

        @Override
        public Filter applyIndex(Map indexes, Set keys)
            {
            BuildGate gate = s_gate;
            gate.pinned.countDown();
            gate.await(gate.resume);
            return super.applyIndex(indexes, keys);
            }
        }

    public static class PausedExtractor extends ReflectionExtractor<Integer, Integer>
        {
        public PausedExtractor()
            {
            super("intValue");
            }

        @Override
        public Integer extract(Integer value)
            {
            BuildGate gate = s_gate;
            if (gate != null && gate.first.compareAndSet(true, false))
                {
                gate.inserting.countDown();
                gate.await(gate.finish);
                }
            return value;
            }
        }

    private static class BuildGate
        {
        void await(CountDownLatch latch)
            {
            try
                {
                Assert.assertTrue("timed out waiting for index interleaving", latch.await(45, TimeUnit.SECONDS));
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
                }
            }

        final AtomicBoolean first = new AtomicBoolean(true);
        final CountDownLatch pinned = new CountDownLatch(1);
        final CountDownLatch inserting = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        }

    private static volatile BuildGate s_gate;

    /**
     * To test the difference between the actual index cost with the calculated index cost.
     */
    @Test
    public void testIndexSize() throws InterruptedException
        {
        final NamedCache cache = getNamedCache("index-size");
        cache.clear();

        int    cKeys  = 500;
        Random random = new Random();
        Map map       = new HashMap();

        for (int i = 0; i < 10; i++)
            {
            for (int j = 1; j <= 100000; j++)
                {
                map.put(Integer.toString(i * 100000 + j), random.nextInt(cKeys));
                }

            cache.putAll(map);
            map.clear();
            }
        map = null;

        IdentityExtractor extractor = IdentityExtractor.INSTANCE;

        System.gc();
        long beforeIndex = getMemoryUsage();

        System.out.println("Creating index...");
        cache.addIndex(extractor, false, null);

        Map<ValueExtractor, MapIndex> indexMap = awaitIndexMap(cache, extractor);
        Assert.assertEquals(1, indexMap.size());
        MapIndex index = getIndex(extractor, indexMap);
        Assert.assertNotNull(index);

        System.gc();
        long afterIndex = getMemoryUsage();

        long overhead = afterIndex - beforeIndex;
        Assert.assertTrue("Measured index memory must be positive: " + overhead, overhead > 0);

        long    cbCalculated = index.getUnits();
        boolean fCompact     = isCompactObjectHeadersEnabled();
        int     cbHeader     = TestMemoryCalculator.getObjectHeaderSize();

        // temporarily allow overestimation from the legacy header model (COH-34026)
        // restore the normal bounds once the calculator supports compact headers
        double dUpperLimit = fCompact && cbHeader > Long.BYTES ? 0.15 : 0.1;
        double variance    = (cbCalculated - overhead) * 1.0 / overhead;

        System.out.println("Overhead=" + Base.toMemorySizeString(overhead, false));
        System.out.println(index);
        System.out.printf("Compact object headers=%s, calculator header=%d, calculated=%d, measured=%d, "
                        + "relative error=%f, bounds=(-0.10, %.2f)%n",
                fCompact, cbHeader, cbCalculated, overhead, variance, dUpperLimit);

        long keySizes = 0L;

        SimpleMemoryCalculator calc = new SimpleMemoryCalculator();

        for (int k = 0; k < cKeys; k++)
            {
            for (int i = 0; i < ((DistributedCacheService) cache.getCacheService()).getPartitionCount(); i++)
                {
                Set<Binary> setKeys = (Set<Binary>) getPartitionedIndexMap(cache, i).get(extractor).getIndexContents().get(k);
                keySizes += setKeys == null ? 0 : setKeys.stream().mapToLong(calc::sizeOf).sum();
                }
            }

        System.out.printf("\nInverse index keys: %s (%,d)", Base.toMemorySizeString(keySizes, false), keySizes);
        System.out.println();

        Assert.assertTrue("The relative error is " + variance + ". Real memory cost for index: " +
                    overhead + "; but calculated memory cost: " + cbCalculated +
                    "; compact object headers: " + fCompact + "; calculator header: " + cbHeader +
                    "; expected bounds: (-0.10, " + dUpperLimit + ")",
                    variance > -0.1 && variance < dUpperLimit);
        }

    /**
     * Return whether this JVM uses compact object headers.
     * <p>
     * This method can be removed when COH-34026 is complete and
     * {@link SimpleMemoryCalculator} accounts for compact object headers.
     *
     * @return true if the VM option is available and enabled
     */
    private static boolean isCompactObjectHeadersEnabled()
        {
        try
            {
            HotSpotDiagnosticMXBean bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            return bean != null && Boolean.parseBoolean(bean.getVMOption("UseCompactObjectHeaders").getValue());
            }
        catch (RuntimeException | LinkageError e)
            {
            Base.log("Compact object header flag is unavailable; retaining the normal index-size tolerance: " + e);
            return false;
            }
        }

    /**
     * Expose the calculator's object-header size, which is protected in this release.
     */
    private static class TestMemoryCalculator
            extends SimpleMemoryCalculator
        {
        /**
         * Return the object-header size used by the calculator.
         *
         * @return the calculator's object-header size
         */
        static int getObjectHeaderSize()
            {
            return SIZE_BASIC_OBJECT;
            }
        }

    //@Test
    public void testInteger()
        {
        final NamedCache cache = getNamedCache("index-test");
        cache.clear();

        ReflectionExtractor extractor = new ReflectionExtractor("intValue");
        cache.addIndex(extractor, true, null);

        Map<ValueExtractor, MapIndex> indexMap = awaitIndexMap(cache, extractor);
        Assert.assertEquals(1, indexMap.size());
        MapIndex index = getIndex(extractor, indexMap);
        Assert.assertNotNull(index);

        int valueSize = s_calculator.sizeOf(10);
        int expectedSize = 0;

        checkSize(index, expectedSize);
        cache.put("A", 2);

        checkSize(index, expectedSize += valueSize );
        cache.put("B", 3);

        checkSize(index, expectedSize += valueSize );
        cache.put("B", 3);

        checkSize(index, expectedSize);
        cache.put("B", 3);

        checkSize(index, expectedSize);
        cache.put("C", 3);

        checkSize(index, expectedSize);
        cache.put("B", 65765);

        checkSize(index, expectedSize += valueSize);
        cache.put("A", 323);

        checkSize(index, expectedSize);
        cache.remove("A");

        checkSize(index, expectedSize -= valueSize);
        cache.remove("B");

        checkSize(index, expectedSize -= valueSize);

        cache.removeIndex(extractor);

        Assert.assertNull(indexMap.get(extractor));
        Assert.assertEquals(0, indexMap.size());
        }

    /**
     * Return the used memory of the JVM.
     *
     * @return the used memory of the JVM
     */
    public static long getMemoryUsage()
        {
        long current = 0;
        long previous = Long.MAX_VALUE;

        try{
            do
                {
                Runtime runtime = Runtime.getRuntime();
                runtime.gc();

                current = runtime.totalMemory() - runtime.freeMemory();

                Thread.sleep(1000);
                if (Math.abs(previous - current) < 100)
                    {
                    break;
                    }
                else
                    {
                    previous = current;
                    current = 0;
                    }

                }
            while (true);
        }
        catch (Exception e) {}

        return current;
        }

    /**
     * @param index
     * @param expectedSize
     */
    private void checkSize(MapIndex index, int expectedSize)
        {
        Assert.assertEquals(expectedSize, index.getUnits());
        }

    // @Test
    public void testString()
        {
        final NamedCache cache = getNamedCache("index-string-test");

        ValueExtractor extractor = new ReflectionExtractor("toString");
        cache.addIndex(extractor, true, null);

        Map<ValueExtractor, MapIndex> indexMap = awaitIndexMap(cache, extractor);
        Assert.assertEquals(1, indexMap.size());
        MapIndex index = getIndex(extractor, indexMap);
        Assert.assertNotNull(index);

        int expectedSize = 0;
        checkSize(index, expectedSize);

        String value = "AAAA";
        int valueSize = s_calculator.sizeOf(value);

        cache.put("A", value);
        checkSize(index, expectedSize += valueSize);

        value = "ABCDEFGHIJKLMNOPQRSTUVXYZ";
        cache.put("B", value);
        checkSize(index, expectedSize += s_calculator.sizeOf(value));
        expectedSize -= s_calculator.sizeOf(value);
        value = "ABCDEFGHIJKLMNOPQRSTUVXYZ123456789abcdefghijklmnopqrstuvxyz";
        cache.put("B", value);

        expectedSize += s_calculator.sizeOf(value);

        checkSize(index, expectedSize);

        value = (String) cache.remove("B");
        checkSize(index, expectedSize -= s_calculator.sizeOf(value));

        value = (String) cache.remove("A");
        checkSize(index, expectedSize -= s_calculator.sizeOf(value));

        cache.removeIndex(extractor);
        Assert.assertNull(indexMap.get(extractor));
        Assert.assertEquals(0, indexMap.size());
        }

    // @Test
    public void testCustom()
        {
//        IndexCalculator.addCalculator(Result.class, new UnitCalculator()
//            {
//                public String getName()
//                    {
//                    return "Type unit calculator";
//                    }
//
//                public int calculateUnits(Object oObject)
//                    {
//                    Result result = (Result) oObject;
//                    return calculator.sizeOf(result.m_name)
//                            + calculator.sizeOf(result.m_val);
//                    }
//
//                public int calculateUnits(Object oKey, Object oValue)
//                    {
//                    return 0;
//                    }
//
//                private SimpleMemoryCalculator calculator = new SimpleMemoryCalculator();
//            });

        final NamedCache cache = getNamedCache("index-custom-test");

        ValueExtractor extractor = new ReflectionExtractor("getValue");
        cache.addIndex(extractor, true, null);

        Map<ValueExtractor, MapIndex> indexMap = awaitIndexMap(cache, extractor);
        MapIndex index = getIndex(extractor, indexMap);

        checkSize(index, 0);
        Type bar = new Type("bar", 1);
        cache.put("Foo", bar);
        //checkSize(index, index.getCalculator().calculateUnits(null, bar.getValue()));
        }

    public static class Type implements ExternalizableLite
        {
        public Type()
            {
            }

        public Type(String name, int val)
            {
            m_result = new Result(name, val);
            }

        private Result m_result;

        public Result getValue()
            {
            return m_result;
            }

        @Override
        public void readExternal(DataInput in) throws IOException
            {
            Result result = new Result();
            result.readExternal(in);
            m_result = result;
            }

        @Override
        public void writeExternal(DataOutput out) throws IOException
            {
            m_result.writeExternal(out);
            }
        }

    public static class Result implements ExternalizableLite
        {
        private String m_name;
        private int    m_val;

        public Result(String name, int val)
            {
            m_name = name;
            m_val = val;
            }

        public Result()
            {
            }

        @Override
        public void readExternal(DataInput in) throws IOException
            {
            m_val = in.readInt();
            m_name = in.readUTF();
            }

        @Override
        public void writeExternal(DataOutput out) throws IOException
            {
            out.writeInt(m_val);
            out.writeUTF(m_name);
            }
        }

    /**
     * @param extractor
     * @param indexMap
     * @return
     */
    private MapIndex getIndex(ValueExtractor extractor,
                              Map<ValueExtractor, MapIndex> indexMap)
        {
        return indexMap.get(extractor);
        }

    /**
     * Wait for asynchronous index publication before inspecting contents or memory usage.
     */
    private Map<ValueExtractor, MapIndex> awaitIndexMap(NamedCache cache, ValueExtractor extractor)
        {
        SafeDistributedCacheService service = (SafeDistributedCacheService) cache
                .getCacheService().getCluster()
                .getService(cache.getCacheService().getInfo().getServiceName());
        PartitionedCache distCache = (PartitionedCache) service.getService();
        Storage          storage   = distCache.getStorage(cache.getCacheName());
        int              cParts    = distCache.getPartitionCount();

        // The aggregate map can expose the extractor after just one partition is ready.
        Eventually.assertDeferred(() -> IntStream.range(0, cParts)
                .filter(part -> storage.getPartitionIndexMap(part).containsKey(extractor))
                .count(), is((long) cParts));
        return storage.getIndexMap();
        }

    private Map<ValueExtractor, MapIndex> getPartitionedIndexMap(
            final NamedCache cache, int nPart)
        {
        SafeDistributedCacheService service = (SafeDistributedCacheService) cache
                .getCacheService().getCluster()
                .getService(cache.getCacheService().getInfo().getServiceName());
        PartitionedCache distCache = (PartitionedCache) service.getService();
        return distCache.getStorage(cache.getCacheName()).getPartitionIndexMap(nPart);
        }

    private static final SimpleMemoryCalculator s_calculator = new SimpleMemoryCalculator();
    }
