/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package partition;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.net.CacheFactory;
import com.tangosol.util.extractor.IdentityExtractor;
import java.util.Properties;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Real Storage integration for opt-in LocalMap.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapTests extends AbstractFunctionalTest
    {
    public LocalMapTests() { super("local-map-cache-config.xml"); }

    @BeforeClass public static void startup()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void readinessRequiresActualBalancedOwners()
        {
        var service = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache.class);
        var first   = mock(com.tangosol.coherence.component.net.Member.class);
        var second  = mock(com.tangosol.coherence.component.net.Member.class);
        var third   = mock(com.tangosol.coherence.component.net.Member.class);
        when(service.getOwnershipEnabledMembers()).thenReturn(java.util.Set.of(first, second, third));
        when(service.getPartitionCount()).thenReturn(6);
        for (int p = 0; p < 6; p++)
            {
            when(service.getPartitionOwner(p)).thenReturn(p < 3 ? first : second);
            when(service.getBackupOwner(p, 1)).thenReturn(p < 3 ? second : first);
            }
        assertFalse(LocalMapProcess.ownershipReady(service, 3));
        when(service.getPartitionOwner(0)).thenReturn(third);
        assertFalse(LocalMapProcess.ownershipReady(service, 3));
        when(service.getPartitionOwner(3)).thenReturn(third);
        assertTrue(LocalMapProcess.ownershipReady(service, 3));
        when(service.getBackupOwner(3, 1)).thenReturn(null);
        assertFalse(LocalMapProcess.ownershipReady(service, 3));
        }

    @Test
    public void queryAndInvokeSurviveOwnershipTransferAndBackupPromotion() throws Exception
        {
        Properties properties = new Properties();
        properties.setProperty("coherence.distributed.localstorage", "true");
        properties.setProperty("coherence.serialization.allowed", LocalMapProcess.SetValue.class.getName());
        var first = startCacheServer("local-map-first", "partition", "local-map-cache-config.xml", properties);
        var second = startCacheServer("local-map-second", "partition", "local-map-cache-config.xml", properties);
        try
            {
            var cache = this.<Integer, Integer>getNamedCache("local-map-data");
            cache.addIndex(IdentityExtractor.INSTANCE, true, null);
            LocalMapProcess.normalize(cache);
            LocalMapProcess.verify(cache);
            LocalMapProcess.exercise(getFactory());
            assertTrue(first.invoke(() ->
                {
                var named = CacheFactory.getCache("local-map-data");
                var safe = (com.tangosol.coherence.component.util.SafeService) named.getCacheService();
                var service = (com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache) safe.getService();
                return service.getStorage(named.getCacheName()).getBackingMapInternal() instanceof LocalMap;
                }));
            var third = startCacheServer("local-map-third", "partition", "local-map-cache-config.xml", properties);
            LocalMapProcess.verify(cache);
            stopCacheServer("local-map-first");
            LocalMapProcess.verify(cache);
            cache.truncate();
            assertTrue(cache.isEmpty());
            LocalMapProcess.normalize(cache);
            LocalMapProcess.verify(cache);
            }
        finally
            {
            stopCacheServer("local-map-third");
            stopCacheServer("local-map-second");
            stopCacheServer("local-map-first");
            }
        }
    }
