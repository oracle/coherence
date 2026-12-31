/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.net.NamedCache;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

/** Journal, ordinary storage and read-through compatibility. */
public class StreamingReadExtendedTests extends AbstractFunctionalTest
    {
    public StreamingReadExtendedTests() {super(CONFIG);}
    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        System.setProperty("coherence.override", "streaming-read-override.xml");
        AbstractFunctionalTest._startup();
        Path root;
        try
            {
            root = Files.createTempDirectory("gh211-reads-journal-");
            }
        catch (IOException e)
            {
            throw new UncheckedIOException(e);
            }
        for (int i = 1; i <= 2; i++)
            {
            Properties p = new Properties();
            p.setProperty("coherence.distributed.localstorage", "true");
            p.setProperty("com.sun.management.jmxremote.port", "0");
            p.setProperty("coherence.override", "streaming-read-override.xml");
            for (String kind : new String[] {"active", "backup", "snapshot", "trash"})
                p.setProperty("reads." + kind, root.resolve(i + "/" + kind).toString());
            startCacheServer("StreamingReadExtended-" + i, "cache", CONFIG, p);
            }
        }
    @Test public void directJournal() {exercise("journal");}
    @Test public void ordinaryStorage() {exercise("raw");}
    @Test public void readThroughFallback()
        {
        NamedCache<Integer, StreamingReadModel.Document> cache = getNamedCache("loader");
        waitForBalanced(cache.getCacheService());
        var loaded = cache.get(-999);
        assertEquals(999, loaded.first);
        assertEquals(16320, loaded.body.length);
        assertEquals(999, (int) cache.invoke(-999, new StreamingReadModel.Operation("FIRST", 0)));
        cache.invoke(-999, new StreamingReadModel.Operation("SET_LAST", 54321));
        assertEquals(54321, cache.get(-999).last);
        assertNull(cache.get(-998));
        }
    @Test
    public void conditionalStringReplacementPreservesEventsAndIndexes() throws Exception
        {
        for (String name : new String[] {"journal", "heap", "split", "raw"})
            {
            NamedCache<Integer, String> cache = getNamedCache(name);
            waitForBalanced(cache.getCacheService()); cache.clear();
            String original = "a".repeat(262144);
            String next = "b" + original.substring(1);
            cache.put(1, original); cache.put(2, original);
            assertTrue(cache.replace(1, original, next));
            assertFalse(cache.replace(1, original, "stale"));
            assertTrue(cache.replace(1, next, next));
            var filter = new com.tangosol.util.filter.EqualsFilter<>(
                    com.tangosol.util.extractor.IdentityExtractor.INSTANCE, original);
            cache.invokeAll(java.util.Set.of(1, 2), new com.tangosol.util.processor.ConditionalPut<>(filter, next));
            assertEquals(java.util.Map.of(1, next, 2, next), cache.getAll(java.util.Set.of(1, 2)));

            var events = new java.util.concurrent.LinkedBlockingQueue<com.tangosol.util.MapEvent<? extends Integer, ? extends String>>();
            var listener = new com.tangosol.util.listener.SimpleMapListener<Integer, String>().addUpdateHandler(events::add);
            var extractor = com.tangosol.util.extractor.IdentityExtractor.INSTANCE;
            cache.addIndex(extractor, false, null); cache.addMapListener(listener, 1, false);
            try
                {
                assertTrue(cache.replace(1, next, original));
                var event = events.poll(30, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(name + " event", event);
                assertEquals(next, event.getOldValue()); assertEquals(original, event.getNewValue());
                assertEquals(java.util.Set.of(1), cache.keySet(new com.tangosol.util.filter.EqualsFilter<>(extractor, original)));
                assertEquals(java.util.Set.of(2), cache.keySet(new com.tangosol.util.filter.EqualsFilter<>(extractor, next)));
                }
            finally
                {
                cache.removeMapListener(listener, 1); cache.removeIndex(extractor); cache.clear();
                }
            }
        }

    void exercise(String name)
        {
        NamedCache<Integer, StreamingReadModel.Document> cache = getNamedCache(name);
        waitForBalanced(cache.getCacheService());
        StreamingReadModel.exercise(cache);
        }
    static final String CONFIG = "streaming-read-extended-cache-config.xml";
    }
