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
    void exercise(String name)
        {
        NamedCache<Integer, StreamingReadModel.Document> cache = getNamedCache(name);
        waitForBalanced(cache.getCacheService());
        StreamingReadModel.exercise(cache);
        }
    static final String CONFIG = "streaming-read-extended-cache-config.xml";
    }
