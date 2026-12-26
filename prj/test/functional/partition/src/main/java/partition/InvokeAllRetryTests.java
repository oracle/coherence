/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.util.processor.NumberIncrementor;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.*;

/** Verify result collection when a local split request must retry a partition. */
@RunWith(Parameterized.class)
public class InvokeAllRetryTests extends AbstractFunctionalTest
    {
    public InvokeAllRetryTests(int rejected)
        {
        super("invokeall-retry-cache-config.xml");
        m_rejected = rejected;
        }

    @Parameterized.Parameters(name = "rejected partition={0}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][] {{1}, {2}, {3}});
        }

    @BeforeClass
    public static void startup()
        {
        setupProps();
        }

    @Test
    public void shouldReturnEveryResultAfterPartitionRetry() throws Exception
        {
        NamedCache<SimplePartitionKey, Integer> cache = getNamedCache("invokeall-retry");
        PartitionedCache service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
        Map<SimplePartitionKey, Integer> values = new LinkedHashMap<>();
        for (int partition = 1; partition <= 3; ++partition)
            {
            assertTrue(service.isPrimaryOwner(partition));
            values.put(SimplePartitionKey.getPartitionKey(partition), 0);
            }
        cache.putAll(values);
        assertTrue("Request must split into partition jobs", service.isTaskSplitWorthy(values.size()));
        PartitionedService.PartitionControl control = service.getPartitionControl(m_rejected);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Map<SimplePartitionKey, Integer>> result = null;
        boolean locked = false;
        try
            {
            locked = control.lock(10000L, PartitionedService.PartitionControl.LOCK_PRIMARY_XFER_OUT);
            assertTrue("Could not hold the partition transfer gate", locked);
            result = executor.submit(() -> cache.invokeAll(values.keySet(),
                    new NumberIncrementor<SimplePartitionKey, Integer, Integer>((String) null, 1, false)));
            Eventually.assertDeferred(() -> service.getPartitionContention()[m_rejected] != null,
                    is(true), within(15, TimeUnit.SECONDS));
            assertFalse("The rejected partition must still be awaiting retry", result.isDone());
            control.unlock();
            locked = false;
            service.clearContention(m_rejected);
            Map<SimplePartitionKey, Integer> actual = result.get(20, TimeUnit.SECONDS);
            values.replaceAll((key, value) -> 1);
            assertEquals("Each key must be processed once", values, cache.getAll(values.keySet()));
            assertEquals("Successful results after the rejected slot must be retained", values, actual);
            }
        finally
            {
            if (locked)
                {
                control.unlock();
                }
            service.clearContention(m_rejected);
            if (result != null && !result.isDone())
                {
                result.cancel(true);
                }
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS));
            cache.clear();
            }
        }

    private final int m_rejected;
    }

