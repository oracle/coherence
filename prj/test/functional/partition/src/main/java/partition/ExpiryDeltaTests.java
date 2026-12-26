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
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.ExternalizableLite;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.CacheMap;
import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.processor.AbstractProcessor;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import static com.oracle.bedrock.deferred.DeferredHelper.invoking;
import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.*;

/**
 * Verify ordinary expiry updates on both backup hops and after promotion.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class ExpiryDeltaTests extends AbstractFunctionalTest
    {
    public ExpiryDeltaTests(boolean partitioned, String expiry, String async)
        {
        super("expiry-delta-cache-config.xml");
        m_partitioned = partitioned;
        m_expiry = expiry;
        m_async = async;
        }

    @Parameterized.Parameters(name = "partitioned={0}, default={1}, async={2}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][] {{false, "0", "false"}, {true, "1h", "false"}, {false, "1h", "true"}, {true, "0", "250ms"}});
        }

    @BeforeClass
    public static void startup()
        {
        setupProps();
        startCluster();
        }

    @Test
    public void shouldPreserveExpiryOnBackupAndPromotion()
        {
        String prefix = "expiry-delta-" + m_partitioned + "-" + m_expiry + "-" + m_async;
        Properties props = new Properties();
        props.setProperty("test.expiry.partitioned", String.valueOf(m_partitioned));
        props.setProperty("test.expiry.default", m_expiry);
        props.setProperty("test.expiry.async", m_async);
        NamedCache cache = getNamedCache("expiry-delta");
        try
            {
            CoherenceClusterMember[] members = new CoherenceClusterMember[3];
            for (int i = 0; i < members.length; ++i)
                {
                members[i] = startCacheServer(prefix + i, "partition", "expiry-delta-cache-config.xml", props);
                }
            DistributedCacheService service = (DistributedCacheService) cache.getCacheService();
            Eventually.assertThat(invoking(service).getOwnershipEnabledMembers().size(), is(3));
            waitForBalanced(service);
            Map<Object, String> values = new HashMap<>();
            for (int p = 0; p < 257; ++p)
                {
                values.put(SimplePartitionKey.getPartitionKey(p), "original");
                }
            cache.putAll(values);
            long[] initial = deadlines(members);
            verify(members, initial, "original");

            cache.invokeAll(values.keySet(), new Expire(120000L));
            long[] first = deadlines(members);
            verify(members, first, "original");
            assertTrue(first[0] > 0);

            cache.invokeAll(values.keySet(), new Expire(CacheMap.EXPIRY_DEFAULT));
            long[] defaults = deadlines(members);
            if (m_expiry.equals("0")) assertEquals(0L, defaults[0]);
            else assertTrue(defaults[0] - System.currentTimeMillis() > 3500000L);
            verify(members, defaults, "original");
            cache.invokeAll(values.keySet(), new Expire(120000L));
            verify(members, deadlines(members), "original");

            cache.invokeAll(values.keySet(), new Expire(CacheMap.EXPIRY_NEVER));
            long[] never = deadlines(members);
            assertEquals(0L, never[0]);
            verify(members, never, "original");

            cache.invokeAll(values.keySet(), new Expire(CacheMap.EXPIRY_DEFAULT));
            verify(members, deadlines(members), "original");

            // exercise single-key and bulk publication with both update orderings
            Object firstKey = SimplePartitionKey.getPartitionKey(0);
            cache.invoke(firstKey, new Expire(90000L));
            verify(members, deadlines(members), "original");
            cache.invoke(firstKey, new Expire(CacheMap.EXPIRY_DEFAULT));
            if (m_expiry.equals("0")) assertEquals(0L, deadlines(members)[0]);
            verify(members, deadlines(members), "original");
            cache.invokeAll(values.keySet(), new Change(true));
            verify(members, deadlines(members), "expiry-then-value");
            cache.invokeAll(values.keySet(), new Change(false));
            verify(members, deadlines(members), "value-then-expiry");
            cache.putAll(values);

            // coalesce repeated changes, including a deletion
            for (int i = 0; i < 4; ++i)
                {
                cache.invokeAll(values.keySet(), new Expire(180000L + i * 1000L));
                }
            Object removed = SimplePartitionKey.getPartitionKey(0);
            cache.remove(removed);
            for (CoherenceClusterMember member : members)
                {
                Eventually.assertDeferred(() -> member.invoke(() ->
                    {
                    PartitionedCache local = service();
                    Binary key = (Binary) local.getBackingMapManager().getContext().getKeyToInternalConverter()
                            .convert(SimplePartitionKey.getPartitionKey(0));
                    return local.getStorage("expiry-delta").getBackingInternalCache().containsKey(key)
                            || local.getStorage("expiry-delta").getBackupMap().containsKey(key);
                    }), is(false), within(20, TimeUnit.SECONDS));
                }
            cache.put(removed, "original");
            verify(members, deadlines(members), "original");

            values.replaceAll((k, v) -> "replacement");
            cache.putAll(values);
            verify(members, deadlines(members), "replacement");

            cache.invokeAll(values.keySet(), new Expire(300000L));
            for (int p = 0; p < 257; p += 7)
                {
                cache.invoke(SimplePartitionKey.getPartitionKey(p), new Expire(CacheMap.EXPIRY_NEVER));
                }
            long[] last = deadlines(members);
            verify(members, last, "replacement");

            // redistribute under updates, then verify the new backup chains
            CoherenceClusterMember extra = startCacheServer(prefix + "extra", "partition", "expiry-delta-cache-config.xml", props);
            cache.invokeAll(values.keySet(), new Expire(300000L));
            Eventually.assertThat(invoking(service).getOwnershipEnabledMembers().size(), is(4));
            waitForBalanced(service);
            CoherenceClusterMember[] expanded = {members[0], members[1], members[2], extra};
            verify(expanded, deadlines(expanded), "replacement");
            stopCacheServer(prefix + "extra");
            Eventually.assertThat(invoking(service).getOwnershipEnabledMembers().size(), is(3));
            waitForBalanced(service);
            for (int p = 0; p < 257; p += 7)
                {
                cache.invoke(SimplePartitionKey.getPartitionKey(p), new Expire(CacheMap.EXPIRY_NEVER));
                }
            last = deadlines(members);
            verify(members, last, "replacement");
            final long[] promoted = last;

            // verify delivery before forcing loss, so transfer cannot repair the backup
            stopCacheServer(prefix + 0, false);
            Eventually.assertThat(invoking(service).getOwnershipEnabledMembers().size(), is(2));
            CoherenceClusterMember[] survivors = {members[1], members[2]};
            Eventually.assertDeferred(() ->
                {
                try
                    {
                    assertDeadlines(promoted, deadlines(survivors));
                    return "";
                    }
                catch (AssertionError error)
                    {
                    return error.getMessage();
                    }
                }, is(""), within(30, TimeUnit.SECONDS));
            assertEquals(257, cache.size());
            for (Object value : cache.values())
                {
                assertEquals("replacement", value);
                }

            cache.clear();
            Eventually.assertDeferred(cache::size, is(0));
            for (CoherenceClusterMember member : survivors)
                {
                Eventually.assertDeferred(() -> member.invoke(() -> backupSize()), is(0), within(20, TimeUnit.SECONDS));
                }
            }
        finally
            {
            cache.destroy();
            stopAllApplications();
            }
        }

    private static long[] deadlines(CoherenceClusterMember[] members)
        {
        long[] result = new long[257];
        Arrays.fill(result, Long.MIN_VALUE);
        for (CoherenceClusterMember member : members)
            {
            long[] local = member.invoke(() -> inspect(null, null));
            for (int p = 0; p < 257; ++p)
                {
                if (local[p] != Long.MIN_VALUE)
                    {
                    assertEquals("Duplicate primary " + p, Long.MIN_VALUE, result[p]);
                    result[p] = local[p];
                    }
                }
            }
        for (long deadline : result)
            {
            assertTrue("Missing primary", deadline != Long.MIN_VALUE);
            }
        return result;
        }

    private static void verify(CoherenceClusterMember[] members, long[] deadlines, String value)
        {
        for (CoherenceClusterMember member : members)
            {
            Eventually.assertDeferred(() -> member.invoke(() ->
                {
                try
                    {
                    inspect(deadlines, value);
                    return "";
                    }
                catch (AssertionError error)
                    {
                    return error.getMessage();
                    }
                }), is(""), within(20, TimeUnit.SECONDS));
            }
        }

    private static PartitionedCache service()
        {
        return (PartitionedCache) ((SafeService) CacheFactory.getCache("expiry-delta").getCacheService()).getService();
        }

    private static int backupSize()
        {
        return service().getStorage("expiry-delta").getBackupMap().size();
        }

    private static long[] inspect(long[] expected, String value)
        {
        PartitionedCache service = service();
        com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage storage =
                service.getStorage("expiry-delta");
        long[] result = new long[257];
        Arrays.fill(result, Long.MIN_VALUE);
        for (int p = 0; p < 257; ++p)
            {
            Binary key = (Binary) service.getBackingMapManager().getContext().getKeyToInternalConverter()
                    .convert(SimplePartitionKey.getPartitionKey(p));
            Binary binary;
            long deadline;
            if (service.isPrimaryOwner(p))
                {
                ConfigurableCacheMap.Entry entry = storage.getConfigurableCacheMap(p).getCacheEntry(key);
                assertNotNull("Missing primary " + p, entry);
                binary = (Binary) entry.getValue();
                deadline = entry.getExpiryMillis();
                if (deadline != 0)
                    {
                    deadline = service.getClusterService().calcTimestamp(deadline);
                    }
                result[p] = deadline;
                }
            else if (expected != null && service.isBackupOwner(p))
                {
                binary = (Binary) storage.getBackupMap().get(key);
                assertNotNull("Missing backup " + p, binary);
                deadline = Math.max(0L, ExternalizableHelper.decodeExpiry(binary));
                }
            else
                {
                continue;
                }
            if (expected != null)
                {
                assertTrue("Deadline mismatch at partition " + p + " expected " + expected[p] + " got " + deadline,
                        Math.abs(expected[p] - deadline) < 1000L);
                Object logical = service.getBackingMapManager().getContext().getValueFromInternalConverter().convert(binary);
                assertEquals("Value at partition " + p, value, logical);
                }
            }
        return result;
        }

    private static void assertDeadlines(long[] expected, long[] actual)
        {
        for (int p = 0; p < expected.length; ++p)
            {
            assertTrue("Promoted deadline at " + p, Math.abs(expected[p] - actual[p]) < 1000L);
            }
        }

    public static class Expire extends AbstractProcessor implements ExternalizableLite
        {
        public Expire() {}
        public Expire(long duration) {m_duration = duration;}

        public Object process(InvocableMap.Entry entry)
            {
            ((BinaryEntry) entry).expire(m_duration);
            return null;
            }

        public void readExternal(DataInput in) throws IOException {m_duration = in.readLong();}
        public void writeExternal(DataOutput out) throws IOException {out.writeLong(m_duration);}
        private long m_duration;
        }

    public static class Change extends AbstractProcessor implements ExternalizableLite
        {
        public Change() {}
        public Change(boolean first) {m_first = first;}
        public Object process(InvocableMap.Entry entry)
            {
            BinaryEntry binary = (BinaryEntry) entry;
            if (m_first)
                {
                binary.expire(240000L);
                entry.setValue("expiry-then-value");
                }
            else
                {
                entry.setValue("value-then-expiry");
                binary.expire(240000L);
                }
            return null;
            }
        public void readExternal(DataInput in) throws IOException {m_first = in.readBoolean();}
        public void writeExternal(DataOutput out) throws IOException {out.writeBoolean(m_first);}
        private boolean m_first;
        }

    private final String m_async;
    private final boolean m_partitioned;
    private final String m_expiry;
    }
