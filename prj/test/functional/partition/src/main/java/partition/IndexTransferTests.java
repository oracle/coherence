/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Filter;
import com.tangosol.util.MapIndex;
import com.tangosol.util.QueryRecord;
import com.tangosol.util.aggregator.QueryRecorder;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.GreaterFilter;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.BeforeClass;
import org.junit.Test;

import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.*;

/**
 * Regression coverage for stale partition-index maps after primary transfer (GH #244).
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class IndexTransferTests
        extends AbstractFunctionalTest
    {
    public IndexTransferTests()
        {
        super("index-transfer-cache-config.xml");
        }

    @BeforeClass
    public static void startup()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void shouldRetireEmptyIndexMapsWithPrimaryOwnership()
        {
        Properties props = new Properties();
        props.setProperty("coherence.distributed.localstorage", "true");
        CoherenceClusterMember first = startCacheServer("index-transfer-first", "partition",
                "index-transfer-cache-config.xml", props);
        try
            {
            first.invoke(() -> CacheFactory.getCache(NAMES[0]).size());
            Map<Integer, Integer> data = new HashMap<>();
            for (int i = 0; i < 32; i++)
                {
                data.put(i, i % 4);
                }
            for (String name : NAMES)
                {
                getNamedCache(name).putAll(data);
                }

            NamedCache removed  = getNamedCache(NAMES[0]);
            NamedCache queried  = getNamedCache(NAMES[1]);
            NamedCache retained = getNamedCache(NAMES[2]);
            removed.addIndex(IdentityExtractor.INSTANCE, true, null);
            retained.addIndex(IdentityExtractor.INSTANCE, true, null);
            awaitIndexes(first, NAMES[0]);
            awaitIndexes(first, NAMES[2]);
            removed.removeIndex(IdentityExtractor.INSTANCE);
            assertEquals(8, queried.entrySet(new EqualsFilter(IdentityExtractor.INSTANCE, 1)).size());

            // prove both histories created empty maps before ownership changes
            for (String name : new String[] {NAMES[0], NAMES[1]})
                {
                assertTrue(first.invoke(() -> emptyMaps(name)) > 0);
                }

            CoherenceClusterMember second = startCacheServer("index-transfer-second", "partition",
                    "index-transfer-cache-config.xml", props);
            second.invoke(() -> CacheFactory.getCache(NAMES[0]).size());
            Eventually.assertDeferred(() ->
                {
                int[] a = first.invoke(IndexTransferTests::ownership);
                int[] b = second.invoke(IndexTransferTests::ownership);
                return a != null && Arrays.equals(a, b);
                }, is(true), within(2, TimeUnit.MINUTES));

            // inspect existing maps only; per-partition index getters create absent maps
            for (String name : NAMES)
                {
                assertEquals(name, 0, (int) first.invoke(() -> unownedMaps(name)));
                assertEquals(name, 0, (int) second.invoke(() -> unownedMaps(name)));
                getNamedCache(name).addIndex(IdentityExtractor.INSTANCE, true, null);
                awaitIndexes(first, name);
                awaitIndexes(second, name);
                verifyQueries(getNamedCache(name), data);
                }

            // reinstalling an index must not introduce stale partition state
            removed.removeIndex(IdentityExtractor.INSTANCE);
            removed.addIndex(IdentityExtractor.INSTANCE, true, null);
            awaitIndexes(first, NAMES[0]);
            awaitIndexes(second, NAMES[0]);
            verifyQueries(removed, data);
            }
        finally
            {
            stopCacheServer("index-transfer-second");
            stopCacheServer("index-transfer-first");
            }
        }

    private static PartitionedCache service(String name)
        {
        return (PartitionedCache) ((SafeService) CacheFactory.getCache(name).getCacheService()).getService();
        }

    private static int emptyMaps(String name)
        {
        Storage storage = service(name).getStorage(name);
        int count = 0;
        for (Object value : storage.getPartitionedIndexMap().values())
            {
            if (((Map) value).isEmpty())
                {
                count++;
                }
            }
        return count;
        }

    private static int unownedMaps(String name)
        {
        PartitionedCache service = service(name);
        PartitionSet owned = service.getOwnedPartitions(service.getCluster().getLocalMember());
        int count = 0;
        for (Object partition : service.getStorage(name).getPartitionedIndexMap().keySet())
            {
            if (!owned.contains((Integer) partition))
                {
                count++;
                }
            }
        return count;
        }

    private static int[] ownership()
        {
        PartitionedCache service = service(NAMES[0]);
        if (service.getOwnershipEnabledMembers().size() != 2
                || service.isDistributionInProgress() || service.isTransferInProgress())
            {
            return null;
            }
        int partitions = service.getPartitionCount();
        int owned = service.getOwnedPartitions(service.getCluster().getLocalMember()).cardinality();
        if (Math.abs(partitions - 2 * owned) > 1)
            {
            return null;
            }
        int[] result = new int[partitions * 3];
        for (int p = 0; p < partitions; p++)
            {
            Member primary = service.getPartitionOwner(p);
            Member backup  = service.getBackupOwner(p, 1);
            if (primary == null || backup == null || primary.equals(backup))
                {
                return null;
                }
            result[p * 3]     = primary.getId();
            result[p * 3 + 1] = backup.getId();
            result[p * 3 + 2] = service.getOwnershipVersion(p);
            }
        return result;
        }

    private static void awaitIndexes(CoherenceClusterMember member, String name)
        {
        Eventually.assertDeferred(() -> member.invoke(() ->
            {
            PartitionedCache service = service(name);
            Storage storage = service.getStorage(name);
            PartitionSet owned = service.getOwnedPartitions(service.getCluster().getLocalMember());
            Map byPartition = storage.getPartitionedIndexMap();
            for (int p = owned.next(0); p >= 0; p = owned.next(p + 1))
                {
                Map indexes = (Map) byPartition.get(p);
                MapIndex index = indexes == null ? null : (MapIndex) indexes.get(IdentityExtractor.INSTANCE);
                if (index == null || index.isPartial() || !index.isOrdered())
                    {
                    return false;
                    }
                }
            MapIndex index = (MapIndex) storage.getIndexMap().get(IdentityExtractor.INSTANCE);
            return index != null && !index.isPartial() && index.isOrdered();
            }), is(true), within(1, TimeUnit.MINUTES));
        }

    private static void verifyQueries(NamedCache cache, Map<Integer, Integer> data)
        {
        for (Filter filter : new Filter[] {new EqualsFilter(IdentityExtractor.INSTANCE, 1),
                                          new GreaterFilter(IdentityExtractor.INSTANCE, 1)})
            {
            Set<Integer> expected = new HashSet<>();
            data.forEach((key, value) -> { if (filter.evaluate(value)) expected.add(key); });
            assertEquals(expected, cache.keySet(filter));
            Set<Integer> entryKeys = new HashSet<>();
            for (Object value : cache.entrySet(filter))
                {
                Map.Entry entry = (Map.Entry) value;
                assertEquals(data.get(entry.getKey()), entry.getValue());
                entryKeys.add((Integer) entry.getKey());
                }
            assertEquals(expected, entryKeys);

            QueryRecord record = (QueryRecord) cache.aggregate(filter,
                    new QueryRecorder(QueryRecorder.RecordType.TRACE));
            int before = 0;
            int after  = 0;
            for (QueryRecord.PartialResult partial : record.getResults())
                {
                boolean lookup = false;
                for (QueryRecord.PartialResult.Step step : partial.getSteps())
                    {
                    if (step.getIndexLookupRecords().isEmpty())
                        {
                        assertEquals("unexpected residual scan: " + record, 0, step.getPreFilterKeySetSize());
                        }
                    else
                        {
                        lookup = true;
                        before += step.getPreFilterKeySetSize();
                        after  += step.getPostFilterKeySetSize();
                        for (QueryRecord.PartialResult.IndexLookupRecord index : step.getIndexLookupRecords())
                            {
                            assertNotNull(index.getIndexDescription());
                            assertTrue(index.isOrdered());
                            }
                        }
                    }
                assertTrue("missing index lookup: " + record, lookup);
                }
            assertEquals(data.size(), before);
            assertEquals(expected.size(), after);
            }
        }

    private static final String[] NAMES = {"index-transfer-removed", "index-transfer-queried",
                                          "index-transfer-retained", "index-transfer-writes"};
    }
