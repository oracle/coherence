/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.net.NamedCache;
import java.util.Properties;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** Three-member coverage of object GET, server POF and binary compatibility. */
public class StreamingReadTests extends AbstractFunctionalTest
    {
    public StreamingReadTests() {super(CONFIG);}
    @BeforeClass
    public static void startMembers()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        AbstractFunctionalTest._startup();
        Properties properties = new Properties();
        properties.setProperty("coherence.distributed.localstorage", "true");
        properties.setProperty("com.sun.management.jmxremote.port", "0");
        startCacheServer("StreamingRead-1", "cache", CONFIG, properties);
        startCacheServer("StreamingRead-2", "cache", CONFIG, properties);
        }
    @AfterClass
    public static void stopMembers()
        {stopCacheServer("StreamingRead-2"); stopCacheServer("StreamingRead-1");}
    @Test public void sharedHeap() {exercise("heap");}
    @Test public void partitionedHeap() {exercise("split");}
    @Test public void slidingExpiryFallback() {exercise("sliding");}
    @Test public void shouldRefreshSlidingExpiryOnGet() throws Exception
        {
        NamedCache<Integer, StreamingReadModel.Document> cache = getNamedCache("sliding");
        waitForBalanced(cache.getCacheService());
        cache.put(100001, new StreamingReadModel.Document(99, StreamingReadModel.payload(16320)), 2000L);
        Thread.sleep(1000L);
        org.junit.Assert.assertNotNull(cache.get(100001));
        // the first GET must refresh to the cache's ten-second default
        Thread.sleep(1500L);
        org.junit.Assert.assertNotNull(cache.get(100001));
        cache.remove(100001);
        }
    void exercise(String name)
        {
        NamedCache<Integer, StreamingReadModel.Document> cache = getNamedCache(name);
        waitForBalanced(cache.getCacheService());
        StreamingReadModel.exercise(cache);
        }
    static final String CONFIG = "streaming-read-cache-config.xml";
    }
