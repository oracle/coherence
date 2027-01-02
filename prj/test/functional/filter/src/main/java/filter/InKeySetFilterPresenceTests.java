/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package filter;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.partition.KeyPartitioningStrategy;
import com.tangosol.util.Filter;
import com.tangosol.util.aggregator.Count;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.InKeySetFilter;
import com.tangosol.util.filter.PresentFilter;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;

/**
 * Restricted queries must distinguish an absent key from a stored null.
 *
 * @author Aleks Seovic  2027.01.02
 * @since 27.01
 */
@RunWith(Parameterized.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public class InKeySetFilterPresenceTests
    {
    public InKeySetFilterPresenceTests(boolean remote)
        {
        m_remote = remote;
        }

    @Parameterized.Parameters(name = "remote={0}")
    public static Collection<Object[]> clients()
        {
        return Arrays.asList(new Object[][] {{false}, {true}});
        }

    @BeforeClass
    public static void start()
        {
        System.setProperty("coherence.cluster", "key-presence-" + UUID.randomUUID());
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.ttl", "0");
        s_member = CacheFactory.getCacheFactoryBuilder().getConfigurableCacheFactory(
                "key-presence-cache-config.xml", null);
        s_member.activate();
        s_remote = CacheFactory.getCacheFactoryBuilder().getConfigurableCacheFactory(
                "key-presence-client-config.xml", null);
        }

    @AfterClass
    public static void stop()
        {
        try
            {
            if (s_remote != null) { s_remote.dispose(); }
            }
        finally
            {
            try
                {
                if (s_member != null) { s_member.dispose(); }
                }
            finally
                {
                CacheFactory.shutdown();
                }
            }
        }

    @Test public void shouldOmitAbsentKeyWithAlwaysFilter() { checkPresence(AlwaysFilter.INSTANCE); }
    @Test public void shouldOmitAbsentKeyWithPresentFilter() { checkPresence(PresentFilter.INSTANCE); }
    @Test public void shouldOmitAbsentKeyWithoutInnerFilter() { checkPresence(null); }

    @Test
    public void shouldOmitRemovedKeyOnRepeatedQuery()
        {
        NamedCache cache = cache("removed");
        Object missing = samePartitionKey(cache, "nullable");
        cache.put("nullable", null);
        cache.put(missing, "value");
        InKeySetFilter filter = new InKeySetFilter(AlwaysFilter.INSTANCE, keys("nullable", missing));
        assertEquals(keys("nullable", missing), cache.keySet(filter));
        cache.remove(missing);
        assertFalse(cache.containsKey(missing));
        assertEquals(Collections.singleton("nullable"), cache.keySet(filter));
        assertEquals(1, cache.entrySet(filter).size());
        }

    @Test
    public void shouldPreserveIndexedAndUnindexedPredicates()
        {
        NamedCache cache = cache("predicate");
        Object missing = samePartitionKey(cache, "nullable");
        cache.put("nullable", null);
        cache.put("matched", "match");
        cache.put("other", "other");
        Set requested = keys("nullable", missing, "matched", "other");
        for (int i = 0; i < 2; i++)
            {
            if (i == 1) { cache.addIndex(IdentityExtractor.INSTANCE, false, null); }
            Filter nulls = new InKeySetFilter(new EqualsFilter(IdentityExtractor.INSTANCE, null), requested);
            Filter matches = new InKeySetFilter(new EqualsFilter(IdentityExtractor.INSTANCE, "match"), requested);
            assertEquals(Collections.singleton("nullable"), cache.keySet(nulls));
            assertEquals(Collections.singleton("matched"), cache.keySet(matches));
            assertEquals(1, cache.entrySet(nulls).size());
            assertEquals(1, cache.entrySet(matches).size());
            }
        cache.removeIndex(IdentityExtractor.INSTANCE);
        }

    @Test
    public void shouldPreserveScalarKeyTypes()
        {
        NamedCache cache = cache("types");
        cache.put(Integer.valueOf(42), null);
        cache.put(Long.valueOf(42), "long");
        Filter filter = new InKeySetFilter(AlwaysFilter.INSTANCE,
                keys(Integer.valueOf(42), Long.valueOf(42), "absent"));
        assertEquals(keys(Integer.valueOf(42), Long.valueOf(42)), cache.keySet(filter));
        assertEquals(2, cache.entrySet(filter).size());
        }

    @Test
    public void shouldKeepEmptyRestrictionAndEmptyCacheEmpty()
        {
        NamedCache cache = cache("empty");
        assertTrue(cache.keySet(new InKeySetFilter(AlwaysFilter.INSTANCE, keys("absent"))).isEmpty());
        cache.put("nullable", null);
        assertTrue(cache.keySet(new InKeySetFilter(AlwaysFilter.INSTANCE, Collections.emptySet())).isEmpty());
        }

    private void checkPresence(Filter inner)
        {
        NamedCache cache = cache("presence");
        Object missing = samePartitionKey(cache, "nullable");
        cache.put("nullable", null);
        assertTrue(cache.containsKey("nullable"));
        assertFalse(cache.containsKey(missing));
        Filter filter = new InKeySetFilter(inner, keys("nullable", missing));
        assertEquals(Collections.singleton("nullable"), cache.keySet(filter));
        Set<Map.Entry> entries = cache.entrySet(filter);
        assertEquals(1, entries.size());
        assertEquals("nullable", entries.iterator().next().getKey());
        assertNull(entries.iterator().next().getValue());
        assertEquals(1, ((Number) cache.aggregate(filter, new Count())).intValue());
        }

    private NamedCache cache(String suffix)
        {
        String name = "key-presence-" + m_remote + "-" + suffix;
        NamedCache cache = (m_remote ? s_remote : s_member).ensureCache(name, null);
        cache.clear();
        return cache;
        }

    private Object samePartitionKey(NamedCache cache, Object key)
        {
        NamedCache local = s_member.ensureCache(cache.getCacheName(), null);
        KeyPartitioningStrategy strategy = ((PartitionedService) local.getCacheService()).getKeyPartitioningStrategy();
        int partition = strategy.getKeyPartition(key);
        for (int i = 0; i < 100000; i++)
            {
            String candidate = "missing-" + i;
            if (strategy.getKeyPartition(candidate) == partition)
                {
                assertFalse(local.containsKey(candidate));
                return candidate;
                }
            }
        throw new AssertionError("No key found in the requested partition");
        }

    private static Set keys(Object... values)
        {
        return new HashSet(Arrays.asList(values));
        }

    private final boolean m_remote;
    private static ConfigurableCacheFactory s_member;
    private static ConfigurableCacheFactory s_remote;
    }
