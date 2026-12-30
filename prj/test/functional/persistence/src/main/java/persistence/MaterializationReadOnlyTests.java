/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static persistence.MaterializationCacheTests.*;

/** Run in a separate test JVM so management is read-only from cluster startup. */
public class MaterializationReadOnlyTests
    {
    @ClassRule
    public static final TemporaryFolder DIR = FOLDER;

    @BeforeClass
    public static void startReadOnly() throws Exception
        {
        property("coherence.management.readonly", "true");
        start();
        }

    @AfterClass
    public static void shutdown()
        {
        stop();
        }

    @Test
    public void observeButDenyManagementChanges() throws Exception
        {
        for (String map : new String[] {"heap", "jbm", "local"})
            {
            NamedCache<Integer, Counted> cache = CacheFactory.getCache(map + "-small");
            try
                {
                cache.put(1, new Counted(1));
                Manager m = new Manager(cache);
                m.awaitSize(1);
                assertEquals(0, conversions(cache, 1));
                assertThrows(RuntimeException.class, () -> m.run("clearMaterializationCache"));
                assertThrows(RuntimeException.class, () -> m.run("warmUpMaterializationCache"));
                assertThrows(RuntimeException.class, () -> m.run("resetStatistics"));
                assertThrows(RuntimeException.class, () -> m.resize(3));
                rest(cache, m, true);
                assertEquals(1L, m.get("Hits"));
                assertEquals(4L, m.get("HighUnits"));
                assertEquals(1L, m.get("Size"));
                assertEquals(1, cache.size());
                }
            finally
                {
                cache.destroy();
                }
            }
        }
    }
