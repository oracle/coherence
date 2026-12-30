/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import cache.StreamingReadModel.Document;
import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.tangosol.io.pof.PortableObject;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.net.NamedCache;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.MapTriggerListener;
import com.tangosol.util.extractor.PofExtractor;
import com.tangosol.util.listener.SimpleMapListener;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real owner, backup, entry interceptor, event, expiry and fallback coverage. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StreamingWriteTests extends AbstractFunctionalTest
    {
    public StreamingWriteTests() {super(CONFIG);}
    @BeforeClass public static void startMembers()
        {
        System.setProperty("coherence.distributed.localstorage", "false");
        AbstractFunctionalTest._startup();
        start("StreamingWrite-1"); start("StreamingWrite-2");
        }
    static void start(String name)
        {
        Properties props = new Properties();
        props.setProperty("coherence.distributed.localstorage", "true");
        props.setProperty("com.sun.management.jmxremote.port", "0");
        startCacheServer(name, "cache", CONFIG, props);
        }
    @AfterClass public static void stopMembers()
        {stopCacheServer("StreamingWrite-2"); stopCacheServer("StreamingWrite-1");}

    @Test public void sharedHeap() {StreamingReadModel.exercise(cache("heap"));}
    @Test public void splitHeap() {StreamingReadModel.exercise(cache("split"));}
    @Test public void disabledProducerFallback() {StreamingReadModel.exercise(cache("after"));}

    @Test public void triggerChangesAndRemovalOverrideProducerDecision()
        {
        NamedCache<Integer, Document> cache = cache("heap"); cache.clear();
        var listener = new MapTriggerListener(new Trigger()); cache.addMapListener(listener);
        try
            {
            cache.put(70, doc(5)); assertEquals(15, cache.get(70).first);
            Document old = cache.put(70, doc(6)); assertEquals(15, old.first);
            assertEquals(16, cache.get(70).first);
            old = cache.put(70, doc(-1)); assertEquals(16, old.first); assertNull(cache.get(70));
            }
        finally {cache.removeMapListener(listener); cache.clear();}
        }

    @Test public void preservesDeferredEventsIndexesAndFallbackWrites() throws Exception
        {
        NamedCache<Integer, Document> cache = cache("split"); cache.clear();
        List<Integer> oldValues = new CopyOnWriteArrayList<>(), newValues = new CopyOnWriteArrayList<>();
        var listener = new SimpleMapListener<Integer, Document>().addUpdateHandler(event ->
            {oldValues.add(event.getOldValue().first); newValues.add(event.getNewValue().first);});
        cache.put(71, doc(1)); cache.addMapListener(listener);
        var extractor = new PofExtractor(Integer.class, 0); cache.addIndex(extractor, false, null);
        try
            {
            assertEquals(1, cache.put(71, doc(2)).first);
            assertEquals(2, cache.put(71, doc(3)).first);
            long end = System.nanoTime() + 10_000_000_000L;
            while (newValues.size() < 2 && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(List.of(1,2), oldValues); assertEquals(List.of(2,3), newValues);
            assertEquals(1, cache.entrySet(new com.tangosol.util.filter.EqualsFilter(extractor, 3)).size());
            cache.putAll(Map.of(72, doc(7), 73, doc(8)));
            cache.async().put(74, doc(9)).join();
            assertEquals(7, cache.get(72).first); assertEquals(8, cache.get(73).first); assertEquals(9, cache.get(74).first);
            }
        finally {cache.removeMapListener(listener); cache.removeIndex(extractor); cache.clear();}
        }

    @Test public void expiryAndDefaultResetRemainCorrect() throws Exception
        {
        NamedCache<Integer, Document> cache = cache("heap"); cache.clear();
        cache.put(75, doc(1), 500L); Thread.sleep(1000L); assertNull(cache.get(75));
        cache.put(75, doc(2), 1500L); assertEquals(2, cache.put(75, doc(3)).first);
        Thread.sleep(2000L); assertEquals(3, cache.get(75).first); cache.clear();
        }

    @Test public void backupPromotionRetainsStreamedAndRawValues()
        {
        NamedCache<Integer, Document> cache = cache("split"); cache.clear();
        for (int k = 0; k < 64; k++) cache.put(k, k % 2 == 0 ? doc(k) : new Document(k, new byte[10]));
        stopCacheServer("StreamingWrite-1");
        try
            {
            for (int k = 0; k < 64; k++)
                {
                Document value = cache.get(k); assertEquals(k, value.first);
                assertArrayEquals(k % 2 == 0 ? BODY : new byte[10], value.body);
                }
            }
        finally {start("StreamingWrite-1"); waitForBalanced(cache.getCacheService()); cache.clear();}
        }

    NamedCache<Integer, Document> cache(String name)
        {NamedCache<Integer, Document> cache = getNamedCache(name); waitForBalanced(cache.getCacheService()); return cache;}
    static Document doc(int value) {return new Document(value, BODY);}
    static final byte[] BODY = StreamingReadModel.payload(262016);
    static final String CONFIG = "streaming-write-cache-config.xml";
    public static class Trigger implements MapTrigger, PortableObject
        {
        public void process(MapTrigger.Entry entry)
            {
            Document value = (Document) entry.getValue();
            if (value == null) return;
            if (value.first < 0) entry.remove(false);
            else entry.setValue(new Document(value.first + 10, value.body));
            }
        public boolean equals(Object other) {return other instanceof Trigger;}
        public int hashCode() {return Trigger.class.getName().hashCode();}
        public void readExternal(PofReader in) throws IOException {}
        public void writeExternal(PofWriter out) throws IOException {}
        }
    }
