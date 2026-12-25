/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.AbstractRollingRestartTest;

import com.tangosol.coherence.component.util.SafeService;

import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.JournalEntry;

import com.tangosol.internal.util.PartitionedCacheComponent;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Cluster;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.KeyPartitioningStrategy;

import com.tangosol.util.Processors;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.GreaterFilter;
import com.tangosol.util.filter.LimitFilter;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.junit.BeforeClass;
import org.junit.Test;

import static com.oracle.bedrock.deferred.DeferredHelper.invoking;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Functional tests for journal-backed backing map integration.
 *
 * @author Aleks Seovic  2026.04.02
 * @since 26.04
 */
public class JournalBackingMapTests
        extends AbstractFunctionalTest
    {
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.management", "all");
        System.setProperty("coherence.management.remote", "true");
        System.setProperty("coherence.management.refresh.expiry", "1s");
        System.setProperty("coherence.management.http", "inherit");
        System.setProperty("coherence.management.metrics.port", "0");

        AbstractFunctionalTest._startup();
        }

    @Test
    public void testSingleMemberRestartRecovery()
            throws IOException
        {
        File       fileActive   = FileHelper.createTempDir();
        File       fileSnapshot = FileHelper.createTempDir();
        File       fileTrash    = FileHelper.createTempDir();
        Properties props        = createPersistenceProperties(fileActive, fileSnapshot, fileTrash);
        Cluster    cluster      = CacheFactory.getCluster();

        CoherenceClusterMember   member  = startMember("JournalBacking-1", cluster, props);
        ConfigurableCacheFactory factory = ensureFactory();
        NamedCache               cache   = factory.ensureCache("journal-backing-map", null);
        NamedCache               cacheTwo = factory.ensureCache("journal-backing-map-two", null);
        DistributedCacheService  service = (DistributedCacheService) cache.getCacheService();

        try
            {
            waitForServiceReady(member, service, cache);

            cache.put("key-1", "value-1");
            cache.put("key-2", "value-2");
            cache.put("key-3", "value-3");
            cache.put("shared-key", "value-one");
            cacheTwo.put("shared-key", "value-two");

            assertKeyQueries(cache, cacheTwo);
            assertEquals("value-1", cache.get("key-1"));
            assertEquals("value-2", cache.get("key-2"));
            assertEquals("value-3", cache.get("key-3"));
            assertEquals("value-one", cache.get("shared-key"));
            assertEquals("value-two", cacheTwo.get("shared-key"));

            cache.put("invoke-remove", "old-value");
            cache.put("key-set-remove", "old-value");
            assertEquals("old-value", cache.invoke("invoke-remove", Processors.remove(true)));
            assertTrue(cache.keySet().remove("key-set-remove"));
            assertNull(cache.get("invoke-remove"));
            assertFalse(cache.containsKey("invoke-remove"));
            assertNull(cache.get("key-set-remove"));
            assertFalse(cache.containsKey("key-set-remove"));

            stopCacheServer("JournalBacking-1");
            Eventually.assertThat(invoking(cluster).getMemberSet().size(), is(1));

            member = startMember("JournalBacking-2", cluster, props);
            waitForServiceReady(member, service, cache);

            assertKeyQueries(cache, cacheTwo);
            assertEquals("value-1", cache.get("key-1"));
            assertEquals("value-2", cache.get("key-2"));
            assertEquals("value-3", cache.get("key-3"));
            assertEquals("value-one", cache.get("shared-key"));
            assertEquals("value-two", cacheTwo.get("shared-key"));
            assertNull(cache.get("key-missing"));
            assertFalse(cache.containsKey("invoke-remove"));
            assertFalse(cache.containsKey("key-set-remove"));
            }
        finally
            {
            stopAllApplications();
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(fileActive);
            FileHelper.deleteDirSilent(fileSnapshot);
            FileHelper.deleteDirSilent(fileTrash);
            }
        }

    @Test
    public void testTruncateDirectJournalWrites()
            throws IOException
        {
        File       fileActive   = FileHelper.createTempDir();
        File       fileSnapshot = FileHelper.createTempDir();
        File       fileTrash    = FileHelper.createTempDir();
        Properties props        = createPersistenceProperties(fileActive, fileSnapshot, fileTrash);
        Cluster    cluster      = CacheFactory.getCluster();

        CoherenceClusterMember   member  = startMember("JournalBacking-1", cluster, props);
        ConfigurableCacheFactory factory = ensureFactory();

        try
            {
            NamedCache<String, String> first = factory.ensureCache("journal-backing-map", null);
            waitForServiceReady(member, (DistributedCacheService) first.getCacheService(), first);
            first.put("shared", "keep");

            // create the second extent after the service owns its partitions
            NamedCache<String, String> second = factory.ensureCache("journal-backing-map-two", null);
            second.putAll(java.util.Map.of("shared", "remove", "other", "remove"));
            assertEquals(2, second.size());

            second.truncate();
            assertEquals(0, second.size());
            assertNull(second.get("shared"));
            assertNull(second.get("other"));
            assertEquals("keep", first.get("shared"));

            second.put("shared", "replacement");
            assertEquals("replacement", second.get("shared"));
            }
        finally
            {
            stopAllApplications();
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(fileActive);
            FileHelper.deleteDirSilent(fileSnapshot);
            FileHelper.deleteDirSilent(fileTrash);
            }
        }

    @Test
    public void testMultiCacheSameKeyRestartRecovery()
            throws IOException
        {
        File       fileActive   = FileHelper.createTempDir();
        File       fileSnapshot = FileHelper.createTempDir();
        File       fileTrash    = FileHelper.createTempDir();
        Properties props        = createPersistenceProperties(fileActive, fileSnapshot, fileTrash);
        Cluster    cluster      = CacheFactory.getCluster();

        CoherenceClusterMember   member  = startMember("JournalBacking-1", cluster, props);
        ConfigurableCacheFactory factory = ensureFactory();
        NamedCache               cache   = factory.ensureCache("journal-backing-map", null);
        NamedCache               cacheTwo = factory.ensureCache("journal-backing-map-two", null);
        DistributedCacheService  service = (DistributedCacheService) cache.getCacheService();

        try
            {
            waitForServiceReady(member, service, cache);

            String                  sSharedKey = "path-b-shared-key";
            KeyPartitioningStrategy strategy   = service.getKeyPartitioningStrategy();
            int                     nPartOne   = strategy.getKeyPartition(sSharedKey);
            int                     nPartTwo   = strategy.getKeyPartition(sSharedKey);

            assertEquals(nPartOne, nPartTwo);
            assertEquals(nPartOne, service.getKeyPartitioningStrategy().getKeyPartition(sSharedKey));

            cache.put(sSharedKey, "cache-one");
            cacheTwo.put(sSharedKey, "cache-two");

            assertEquals("cache-one", cache.get(sSharedKey));
            assertEquals("cache-two", cacheTwo.get(sSharedKey));

            stopCacheServer("JournalBacking-1");
            Eventually.assertThat(invoking(cluster).getMemberSet().size(), is(1));

            member = startMember("JournalBacking-2", cluster, props);
            waitForServiceReady(member, service, cache);

            assertEquals("cache-one", cache.get(sSharedKey));
            assertEquals("cache-two", cacheTwo.get(sSharedKey));
            }
        finally
            {
            stopAllApplications();
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(fileActive);
            FileHelper.deleteDirSilent(fileSnapshot);
            FileHelper.deleteDirSilent(fileTrash);
            }
        }

    @Test
    public void testSinglePutProducesSingleJournalStoreEntryImmediately()
            throws Exception
        {
        File       fileActive   = FileHelper.createTempDir();
        File       fileSnapshot = FileHelper.createTempDir();
        File       fileTrash    = FileHelper.createTempDir();
        Properties props        = createPersistenceProperties(fileActive, fileSnapshot, fileTrash);
        Cluster    cluster      = CacheFactory.getCluster();

        CoherenceClusterMember   member  = startMember("JournalBacking-1", cluster, props);
        ConfigurableCacheFactory factory = ensureFactory();
        NamedCache               cache   = factory.ensureCache("journal-backing-map", null);
        DistributedCacheService  service = (DistributedCacheService) cache.getCacheService();

        try
            {
            waitForServiceReady(member, service, cache);

            String sKey = "single-write-key";
            int    nPart = service.getKeyPartitioningStrategy().getKeyPartition(sKey);
            long   lExtentId = resolveServiceComponent(service).getCacheId(cache.getCacheName());

            cache.put(sKey, "value-one");

            assertEquals("value-one", cache.get(sKey));

            assertEquals(1, countRawStoreEntriesForExtent(fileActive, nPart, lExtentId));
            }
        finally
            {
            stopAllApplications();
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(fileActive);
            FileHelper.deleteDirSilent(fileSnapshot);
            FileHelper.deleteDirSilent(fileTrash);
            }
        }

    @Test
    public void testJournalBackingMapRaisesInsertUpdateDeleteEvents()
            throws IOException
        {
        File       fileActive   = FileHelper.createTempDir();
        File       fileSnapshot = FileHelper.createTempDir();
        File       fileTrash    = FileHelper.createTempDir();
        Properties props        = createPersistenceProperties(fileActive, fileSnapshot, fileTrash);
        Cluster    cluster      = CacheFactory.getCluster();

        CoherenceClusterMember   member  = startMember("JournalBacking-1", cluster, props);
        ConfigurableCacheFactory factory = ensureFactory();
        NamedCache               cache   = factory.ensureCache("journal-backing-map", null);
        DistributedCacheService  service = (DistributedCacheService) cache.getCacheService();
        List<String>             listEvents = Collections.synchronizedList(new ArrayList<>());
        String                   sKey = "listener-key";
        SimpleMapListener        listener = new SimpleMapListener<>()
                .addInsertHandler(evt -> listEvents.add("insert:" + evt.getOldValue() + ":" + evt.getNewValue()))
                .addUpdateHandler(evt -> listEvents.add("update:" + evt.getOldValue() + ":" + evt.getNewValue()))
                .addDeleteHandler(evt -> listEvents.add("delete:" + evt.getOldValue() + ":" + evt.getNewValue()));

        try
            {
            waitForServiceReady(member, service, cache);

            cache.addMapListener(listener, sKey, false);

            assertNull(cache.put(sKey, "one"));
            assertEquals("one", cache.put(sKey, "two"));
            cache.putAll(Map.of(sKey, "three", "other", "three"));
            cache.invoke(sKey, Processors.put(AlwaysFilter.INSTANCE, "four"));
            cache.invokeAll(Set.of(sKey, "other"), Processors.put(AlwaysFilter.INSTANCE, "five"));
            assertEquals("five", cache.get("other"));
            assertEquals("five", cache.remove(sKey));

            Eventually.assertDeferred(() -> listEvents.size(), is(6));
            assertEquals(List.of("insert:null:one", "update:one:two", "update:two:three",
                    "update:three:four", "update:four:five", "delete:five:null"), listEvents);
            }
        finally
            {
            cache.removeMapListener(listener, sKey);
            stopAllApplications();
            CacheFactory.shutdown();
            FileHelper.deleteDirSilent(fileActive);
            FileHelper.deleteDirSilent(fileSnapshot);
            FileHelper.deleteDirSilent(fileTrash);
            }
        }

    private void assertKeyQueries(NamedCache<String, String> cache, NamedCache<String, String> cacheTwo)
        {
        Set<String> keys = Set.of("key-1", "key-2", "key-3", "shared-key");
        assertEquals(4, cache.size());
        assertEquals(keys, new HashSet<>(cache.keySet(AlwaysFilter.INSTANCE)));
        assertEquals(Set.of("shared-key"), new HashSet<>(cacheTwo.keySet(AlwaysFilter.INSTANCE)));
        IdentityExtractor<String> extractor = IdentityExtractor.INSTANCE;
        ReflectionExtractor<String, Integer> length = new ReflectionExtractor<>("length");
        cache.addIndex(extractor, false, null);
        try
            {
            assertEquals(Set.of("key-2"), new HashSet<>(cache.keySet(new EqualsFilter<>(extractor, "value-2"))));
            assertTrue(cache.keySet(new EqualsFilter<>(extractor, "value-two")).isEmpty());
            assertEquals(Set.of("shared-key"), new HashSet<>(cache.keySet(new EqualsFilter<>(extractor, "value-one"))));
            cache.addIndex(length, false, null);
            try
                {
                assertEquals(Long.valueOf(7), cache.aggregate(new EqualsFilter<>(extractor, "value-2"), new LongSum<>(length)));
                assertEquals(Long.valueOf(9), cache.aggregate(Set.of("shared-key", "missing"), new LongSum<>(length)));
                assertEquals(Long.valueOf(30), cache.aggregate(AlwaysFilter.INSTANCE, new LongSum<>(length)));
                }
            finally
                {
                cache.removeIndex(length);
                }
            assertEquals(Long.valueOf(7), cache.aggregate(new EqualsFilter<>(extractor, "value-2"), new LongSum<>(length)));

            GreaterFilter<String, String> range = new GreaterFilter<>(new KeyExtractor<>(), "key-1");
            Set<String> matches = Set.of("key-2", "key-3", "shared-key");
            assertEquals(matches, new HashSet<>(cache.keySet(range)));
            assertEquals(Long.valueOf(23), cache.aggregate(range, new LongSum<>(length)));
            assertEquals(Long.valueOf(9), cache.aggregate(new GreaterFilter<>(length, 7), new LongSum<>(length)));

            List<Map.Entry<String, String>> entries = new ArrayList<>(cache.entrySet(range, null));
            assertEquals(List.of(Map.entry("key-2", "value-2"), Map.entry("key-3", "value-3"),
                    Map.entry("shared-key", "value-one")), entries);
            LimitFilter<String> page = new LimitFilter<>(range, 2);
            Set<String> paged = new HashSet<>(cache.keySet(page));
            assertEquals(2, paged.size());
            page.nextPage();
            Set<String> last = cache.keySet(page);
            assertEquals(1, last.size());
            paged.addAll(last);
            assertEquals(matches, paged);
            }
        finally
            {
            cache.removeIndex(extractor);
            }
        }

    private Properties createPersistenceProperties(File fileActive, File fileSnapshot, File fileTrash)
        {
        Properties props = new Properties();
        props.setProperty("test.persistence.active.dir", fileActive.getAbsolutePath());
        props.setProperty("test.persistence.snapshot.dir", fileSnapshot.getAbsolutePath());
        props.setProperty("test.persistence.trash.dir", fileTrash.getAbsolutePath());
        props.setProperty("test.persistent-environment", "simple-journal-environment");
        props.setProperty("coherence.distribution.2server", "false");
        props.setProperty("coherence.override", "common-tangosol-coherence-override.xml");
        return props;
        }

    private CoherenceClusterMember startMember(String sName, Cluster cluster, Properties props)
        {
        CoherenceClusterMember member = startCacheServer(sName,
                "persistence", "journal-backing-map-cache-config.xml", props);
        Eventually.assertThat(invoking(cluster).getMemberSet().size(), is(2));
        return member;
        }

    private ConfigurableCacheFactory ensureFactory()
        {
        ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder()
                .getConfigurableCacheFactory("client-cache-config.xml", null);
        setFactory(factory);
        return factory;
        }

    private void waitForServiceReady(CoherenceClusterMember member, DistributedCacheService service, NamedCache cache)
        {
        Eventually.assertThat(invoking(member).isServiceRunning(service.getInfo().getServiceName()), is(true));
        Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(1));
        Eventually.assertDeferred(() -> service.getPartitionOwner(0) != null, is(true));
        AbstractRollingRestartTest.waitForNoOrphans(cache.getCacheService());
        AbstractRollingRestartTest.waitForBalanced(cache.getCacheService());
        }

    private PartitionedCacheComponent resolveServiceComponent(DistributedCacheService service)
        {
        if (service instanceof PartitionedCacheComponent)
            {
            return (PartitionedCacheComponent) service;
            }

        if (service instanceof SafeService)
            {
            return (PartitionedCacheComponent) ((SafeService) service).getRunningService();
            }

        throw new IllegalStateException("Unable to resolve partitioned cache component from service " + service);
        }
    private int countRawStoreEntriesForExtent(File fileActive, int nPartition, long lExtentId)
            throws Exception
        {
        File   dirCluster = singleSubdirectory(fileActive);
        File   dirService = new File(dirCluster, "JournalDistributedCache");
        File   dirStore   = findPartitionStoreDirectory(dirService, nPartition);
        File   dirExtents = new File(dirStore, "extents");
        File   dirExtent  = new File(dirExtents, String.format("%016d", lExtentId));

        assertTrue("Expected extent directory " + dirExtent + " to exist", dirExtent.isDirectory());

        Class<?> clsJournalUtils = Class.forName("com.tangosol.io.journal2.JournalUtils");
        Class<?> clsVisitor      = Class.forName("com.tangosol.io.journal2.JournalUtils$JournalEntryVisitor");
        Method   mDiscover       = clsJournalUtils.getDeclaredMethod("discoverFileIds", File.class);
        Method   mScan           = clsJournalUtils.getDeclaredMethod("scanFile", File.class, int.class, long.class, clsVisitor);

        mDiscover.setAccessible(true);
        mScan.setAccessible(true);

        @SuppressWarnings("unchecked")
        List<Integer> listFileIds = (List<Integer>) mDiscover.invoke(null, dirExtent);
        int[]         cStores     = new int[1];
        Object        visitor     = Proxy.newProxyInstance(clsVisitor.getClassLoader(), new Class<?>[] {clsVisitor},
                (proxy, method, args) ->
                    {
                    if ("visit".equals(method.getName()))
                        {
                        JournalEntry entry = (JournalEntry) args[2];
                        if (entry.isValid() && entry.getType() == JournalEntry.TYPE_STORE)
                            {
                            cStores[0]++;
                            }
                        return true;
                        }

                    return null;
                    });

        for (Integer nFileId : listFileIds)
            {
            File fileJournal = new File(dirExtent, String.format("journal-%06d.coh", nFileId.intValue()));
            mScan.invoke(null, fileJournal, nFileId.intValue(), 0L, visitor);
            }

        return cStores[0];
        }

    private File singleSubdirectory(File dirParent)
        {
        File[] aDir = dirParent.listFiles(File::isDirectory);

        assertTrue("Expected at least one child directory in " + dirParent, aDir != null && aDir.length > 0);

        return aDir[0];
        }

    private File findPartitionStoreDirectory(File dirService, int nPartition)
        {
        File[] aDir = dirService.listFiles(file -> file.isDirectory()
                && file.getName().startsWith(nPartition + "-"));

        assertTrue("Expected a store directory for partition " + nPartition + " in " + dirService,
                aDir != null && aDir.length > 0);

        return aDir[0];
        }
    }
