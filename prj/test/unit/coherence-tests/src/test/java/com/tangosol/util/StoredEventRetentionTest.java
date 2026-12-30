/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.util;

import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.CompressedLocalCache.StoredEvent;
import com.tangosol.internal.net.cache.ValueCompression;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.pof.PofBufferWriter;
import com.tangosol.io.pof.PortableObjectSerializer;
import com.tangosol.io.pof.SimplePofContext;

import com.tangosol.util.listener.SimpleMapListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * A deferred listener must see the versions from dispatch without keeping
 * the logical input or decoded copies in MapEvent's strong value slots.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StoredEventRetentionTest
    {
    @Test
    public void shouldKeepUnreadInputOutOfStrongValueSlots()
        {
        var cache = new CompressedLocalCache(ValueCompression.ENABLED);
        List<StoredEvent> events = listen(cache);
        Binary input = value("first", Binary.TRUE);
        cache.put(KEY, input);
        StoredEvent insert = events.get(0);
        assertTrue(insert.getStoredNewValue().isCompressed());
        assertNoLogicalCopies(insert);
        assertSame(input, insert.getNewValue());
        assertNull(insert.getOldValue());
        assertNoLogicalCopies(insert);
        }

    @Test
    public void shouldShareOnlyTheCapturedVersionsWithRelaysAfterRemoval()
        {
        var cache = new CompressedLocalCache(ValueCompression.ENABLED);
        Binary original = value("same", Binary.TRUE);
        Binary latest   = value("same", Binary.FALSE);
        cache.put(KEY, original);
        var old = cache.snapshot(KEY).value();
        List<StoredEvent> events = listen(cache);
        cache.putAll(java.util.Map.of(KEY, latest));
        var current = cache.snapshot(KEY).value();
        StoredEvent update = events.get(0);
        StoredEvent relay  = update.relay(new ObservableHashMap<>(), true);
        cache.put(KEY, Binary.TRUE);
        cache.remove(KEY);
        assertSame(old, relay.getStoredOldValue());
        assertSame(current, relay.getStoredNewValue());
        assertTrue(relay.isSynthetic());
        assertEquals(latest, relay.getNewEntry().getValue());
        assertEquals(original, update.getOldEntry().getValue());
        assertSame(update.getOldValue(), relay.getOldValue());
        assertSame(update.getNewValue(), relay.getNewValue());
        assertEquals(latest, events.get(1).getOldValue());
        assertEquals(Binary.TRUE, events.get(2).getOldValue());
        assertNull(events.get(2).getNewValue());
        assertNoLogicalCopies(update);
        assertNoLogicalCopies(relay);
        }

    @Test
    public void shouldSerializeTheOriginalUpdateAfterTheKeyIsReused() throws Exception
        {
        var cache = new CompressedLocalCache(ValueCompression.ENABLED);
        Binary first = value("old", Binary.FALSE);
        Binary last  = value("new", Binary.TRUE);
        cache.put(KEY, first);
        List<StoredEvent> events = listen(cache);
        cache.put(KEY, last);
        StoredEvent update = events.get(0);
        update.with(41, 987L);
        cache.clear();
        cache.put(KEY, Binary.FALSE);
        var buffer = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(buffer))
            {
            out.writeObject(update);
            }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray())))
            {
            MapEvent event = (MapEvent) in.readObject();
            assertFalse(event instanceof StoredEvent);
            assertEquals(41, event.getPartition());
            assertEquals(987L, event.getVersion());
            assertEquals(first, event.getOldValue());
            assertEquals(last, event.getNewValue());
            }
        assertNoLogicalCopies(update);
        }

    @Test
    public void shouldWriteBothInstalledVersionsToPofAfterRemoval() throws Exception
        {
        var cache = new CompressedLocalCache(ValueCompression.ENABLED);
        Binary oldValue = value("before", Binary.TRUE);
        Binary newValue = value("after", Binary.FALSE);
        cache.putStored(KEY, ValueCompression.ENABLED.store(oldValue), 0);
        List<StoredEvent> events = listen(cache);
        cache.putStored(KEY, ValueCompression.ENABLED.store(newValue), 0);
        StoredEvent update = events.get(0);
        update.with(11, 23L);
        cache.removeBlind(KEY);

        var context = new SimplePofContext();
        context.registerUserType(1, MapEvent.class, new PortableObjectSerializer(1));
        var buffer = new ByteArrayWriteBuffer(512);
        var writer = new PofBufferWriter.UserTypeWriter(buffer.getBufferOutput(), context, 1, -1);
        update.writeExternal(writer);
        writer.writeRemainder(null);
        MapEvent event = (MapEvent) context.deserialize(buffer.getReadBuffer().getBufferInput());
        assertEquals(MapEvent.ENTRY_UPDATED, event.getId());
        assertEquals(KEY, event.getKey());
        assertEquals(11, event.getPartition());
        assertEquals(23L, event.getVersion());
        assertEquals(oldValue, event.getOldValue());
        assertEquals(newValue, event.getNewValue());
        assertNoLogicalCopies(update);
        }

    @Test
    public void shouldShareOneProjectionAcrossBothExpiryFields()
        {
        var cache = new CompressedLocalCache(ValueCompression.ENABLED);
        Binary input = value("expiring", Binary.TRUE);
        cache.put(KEY, input);
        List<StoredEvent> events = listen(cache);
        assertTrue(cache.updateExpiry(KEY, 60_000));
        StoredEvent event = events.get(0);
        cache.evict(KEY);
        assertTrue(event.isExpiryUpdate());
        assertEquals(input, event.getNewValue());
        assertSame(event.getNewValue(), event.getOldValue());
        assertNoLogicalCopies(event);
        }

    private static List<StoredEvent> listen(CompressedLocalCache cache)
        {
        var events = new ArrayList<StoredEvent>();
        cache.addMapListener(new SimpleMapListener<Binary, Binary>()
                .addEventHandler(event -> events.add((StoredEvent) event)).synchronous());
        return events;
        }

    private static Binary value(String text, Binary decoration)
        {
        return ExternalizableHelper.decorate(ExternalizableHelper.toBinary(text.repeat(4096)),
                ExternalizableHelper.DECO_APP_1, decoration);
        }

    private static void assertNoLogicalCopies(MapEvent event)
        {
        assertTrue("old logical binary retained", event.m_valueOld == null);
        assertTrue("new logical binary retained", event.m_valueNew == null);
        }

    private static final Binary KEY = ExternalizableHelper.toBinary(1);
    }
