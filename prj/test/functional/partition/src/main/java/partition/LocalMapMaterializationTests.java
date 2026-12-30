/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package partition;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.Properties;

/**
 * Exercise all LocalMap materialization profiles through real Storage lifetimes.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapMaterializationTests extends AbstractFunctionalTest
    {
    public LocalMapMaterializationTests() { super("local-map-materialization-cache-config.xml"); }

    @BeforeClass
    public static void startup()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        AbstractFunctionalTest._startup();
        }

    @Test
    public void allProfilesSurviveTransferPromotionAndRecreation() throws Exception
        {
        Properties properties = new Properties();
        properties.setProperty("coherence.distributed.localstorage", "true");
        properties.setProperty("coherence.serialization.allowed", LocalMapProcess.Metrics.class.getName());
        String config = "local-map-materialization-cache-config.xml";
        startCacheServer("local-mat-first", "partition", config, properties);
        startCacheServer("local-mat-second", "partition", config, properties);
        try
            {
            var cache = getNamedCache("local-map-data");
            var service = (PartitionedCache) ((SafeService) cache.getCacheService()).getService();
            LocalMapProcess.awaitOwners(service, 2);
            LocalMapProcess.materialized(getFactory(), "seed", folder.newFolder("seed").toPath());
            startCacheServer("local-mat-third", "partition", config, properties);
            LocalMapProcess.awaitOwners(service, 3);
            LocalMapProcess.materialized(getFactory(), "verify", folder.newFolder("joined").toPath());
            stopCacheServer("local-mat-first");
            LocalMapProcess.awaitOwners(service, 2);
            LocalMapProcess.materialized(getFactory(), "verify", folder.newFolder("promoted").toPath());
            LocalMapProcess.materialized(getFactory(), "lifecycle", folder.newFolder("lifecycle").toPath());
            }
        finally
            {
            stopCacheServer("local-mat-third");
            stopCacheServer("local-mat-second");
            stopCacheServer("local-mat-first");
            }
        }

    @Rule public TemporaryFolder folder = new TemporaryFolder();
    }
