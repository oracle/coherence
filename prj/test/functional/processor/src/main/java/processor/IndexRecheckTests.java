/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package processor;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.partition.KeyPartitioningStrategy;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.ContainsAnyFilter;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

/** Unrelated updates must not remove stable matches from other partitions. */
@RunWith(Parameterized.class)
@SuppressWarnings({"unchecked", "rawtypes"})
public class IndexRecheckTests extends AbstractFunctionalTest
    {
    public IndexRecheckTests(String serializer)
        {
        super("index-recheck-cache-config.xml");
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

    @Test public void shouldProcessWithNoConcurrentChanges() throws Exception { exercise(0, false); }
    @Test public void shouldProcessWithOnePartitionChanged() throws Exception { exercise(1, false); }
    @Test public void shouldProcessWithTwoPartitionsChanged() throws Exception { exercise(2, false); }
    @Test public void shouldProcessWithAllPartitionsChanged() throws Exception { exercise(3, false); }
    @Test public void shouldQueryWithTwoPartitionsChanged() throws Exception { exercise(2, true); }
    @Test public void shouldQueryWithAllPartitionsChanged() throws Exception { exercise(3, true); }

    private void exercise(int changed, boolean query) throws Exception
        {
        NamedCache<Integer, Collection<Integer>> cache = getNamedCache("index-recheck-" + serializer);
        PartitionedService service = (PartitionedService) cache.getCacheService();
        assertEquals("Gate and writer require one storage member", 1, service.getOwnershipEnabledMembers().size());
        KeyPartitioningStrategy strategy = service.getKeyPartitioningStrategy();
        List<Integer> matches = new ArrayList<>();
        List<Integer> others = new ArrayList<>();
        for (int part = 0; part < 3; ++part)
            {
            int key = 0;
            while (strategy.getKeyPartition(key) != part) { ++key; }
            matches.add(key++);
            while (strategy.getKeyPartition(key) != part) { ++key; }
            others.add(key);
            }
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Future<Map<Integer, Integer>> invocation = null;
        entered = gate;
        release = resume;
        once.set(false);
        try
            {
            cache.clear();
            for (int key : matches) { cache.put(key, values(1)); }
            for (int key : others) { cache.put(key, values(2)); }
            cache.addIndex(IdentityExtractor.INSTANCE, false, null);
            invocation = executor.submit(() ->
                {
                if (!query)
                    {
                    return cache.invokeAll(new GateFilter(), new Mark());
                    }
                Map<Integer, Integer> result = new HashMap<>();
                for (Map.Entry<Integer, Collection<Integer>> entry : cache.entrySet(new GateFilter()))
                    {
                    result.put(entry.getKey(), entry.getKey());
                    }
                return result;
                });
            assertTrue("Filter did not reach a matching entry", gate.await(15, SECONDS));
            for (int i = 0; i < changed; ++i)
                {
                cache.put(others.get(i), values(3));
                }
            resume.countDown();
            Map<Integer, Integer> replies = invocation.get(30, SECONDS);
            assertEquals("Every original match must be returned", new HashSet<>(matches), replies.keySet());
            for (int key : matches)
                {
                assertEquals(Integer.valueOf(key), replies.get(key));
                assertEquals("Stored mutations must agree with returned keys",
                        query ? values(1) : values(1, 9), new HashSet<>(cache.get(key)));
                assertEquals(query ? 1 : 2, cache.get(key).size());
                }
            for (int i = 0; i < others.size(); ++i)
                {
                assertEquals(values(i < changed ? 3 : 2), new HashSet<>(cache.get(others.get(i))));
                }
            }
        finally
            {
            resume.countDown();
            executor.shutdown();
            try
                {
                if (!executor.awaitTermination(35, SECONDS))
                    {
                    if (invocation != null) { invocation.cancel(true); }
                    executor.shutdownNow();
                    assertTrue("Invocation worker did not stop", executor.awaitTermination(5, SECONDS));
                    }
                }
            finally
                {
                cache.destroy();
                }
            }
        }

    private static Set<Integer> values(Integer... values)
        {
        return new HashSet<>(Arrays.asList(values));
        }

    public static class GateFilter extends ContainsAnyFilter
        {
        public GateFilter() { super(IdentityExtractor.INSTANCE, values(1)); }
        @Override public com.tangosol.util.Filter applyIndex(Map indexes, Set keys)
            {
            super.applyIndex(indexes, keys);
            // Force the same residual-entry gate for queries and invocations.
            return this;
            }
        @Override public boolean evaluateEntry(Map.Entry entry)
            {
            boolean matches = super.evaluateEntry(entry);
            if (matches && once.compareAndSet(false, true))
                {
                entered.countDown();
                try
                    {
                    if (!release.await(20, SECONDS)) { throw new AssertionError("Writer did not release filter"); }
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                    }
                }
            return matches;
            }
        }

    public static class Mark implements InvocableMap.EntryProcessor<Integer, Collection<Integer>, Integer>, PortableObject
        {
        @Override public Integer process(InvocableMap.Entry<Integer, Collection<Integer>> entry)
            {
            Set<Integer> value = new HashSet<>(entry.getValue());
            if (!value.add(9)) { throw new AssertionError("Entry processed twice"); }
            entry.setValue(value);
            return entry.getKey();
            }
        @Override public void readExternal(PofReader in) throws IOException {}
        @Override public void writeExternal(PofWriter out) throws IOException {}
        }

    private final String serializer;
    private static final AtomicBoolean once = new AtomicBoolean();
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch release;
    }
