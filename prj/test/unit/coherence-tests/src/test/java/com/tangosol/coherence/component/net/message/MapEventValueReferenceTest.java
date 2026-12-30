/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.net.message;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.util.List;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * A backup must resolve only the values referenced by the event holder.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class MapEventValueReferenceTest
    {
    @Test
    public void shouldReplayLogicalValuesFromTheOriginalStoredVersions() throws Exception
        {
        Binary prior = new Binary(new byte[64_000]);
        Binary next  = new Binary(new byte[96_000]);
        var oldCopy = ValueCompression.ENABLED.store(prior);
        var newCopy = ValueCompression.ENABLED.store(next);
        assertTrue(oldCopy.isCompressed());
        assertTrue(newCopy.isCompressed());

        MapEventMessage pending = new MapEventMessage();
        pending.setEventType(MapEventMessage.ENTRY_UPDATED
                | MapEventMessage.EVT_OPT_OLD_SKIP | MapEventMessage.EVT_OPT_NEW_SKIP);
        MapEventMessage swapped = new MapEventMessage();
        swapped.setEventType(MapEventMessage.ENTRY_UPDATED
                | MapEventMessage.EVT_OPT_OLD_SWAP | MapEventMessage.EVT_OPT_NEW_SWAP);
        MapEventMessage.resolveEventHolder(List.of(pending, swapped), 7, Binary.TRUE, oldCopy, newCopy);

        // A resend uses the normal event wire format. Neither an internal
        // holder nor an LZ4 payload may be visible to the recipient.
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(512);
        pending.writeImpl(buffer.getBufferOutput(), false);
        MapEventMessage replay = new MapEventMessage();
        replay.readImpl(buffer.getReadBuffer().getBufferInput(), false);
        assertEquals(7L, replay.getCacheId());
        assertEquals(Binary.TRUE, replay.getKey());
        assertEquals(MapEventMessage.ENTRY_UPDATED, replay.getEventType());
        assertEquals(prior, replay.getOldValue());
        assertEquals(next, replay.getNewValue());
        assertEquals(next, swapped.getOldValue());
        assertEquals(prior, swapped.getNewValue());
        assertSame(swapped.getOldValue(), swapped.getOldValue());
        assertSame(swapped.getNewValue(), swapped.getNewValue());
        }

    @Test
    public void shouldShareOneLogicalValueForAReplayedExpiryChange()
        {
        Binary logical = new Binary(new byte[64_000]);
        var stored = ValueCompression.ENABLED.store(logical);
        MapEventMessage event = new MapEventMessage();
        event.setEventType(MapEventMessage.ENTRY_UPDATED
                | MapEventMessage.EVT_OPT_OLD_SKIP | MapEventMessage.EVT_OPT_NEW_SKIP);
        MapEventMessage.resolveEventHolder(event, 7, Binary.TRUE, stored.withExpiry(9000), stored.withExpiry(9500));
        assertEquals(logical, event.getNewValue());
        assertSame(event.getNewValue(), event.getOldValue());
        }

    @Test
    public void shouldPreserveDistinctDecorationsAcrossRepeatedDeferredResends() throws Exception
        {
        Binary data = new Binary(new byte[64_000]);
        Binary old = ExternalizableHelper.decorate(data, ExternalizableHelper.DECO_APP_1, Binary.FALSE);
        Binary current = ExternalizableHelper.decorate(data, ExternalizableHelper.DECO_APP_1, Binary.TRUE);
        var oldCopy = ValueCompression.ENABLED.store(old).withExpiry(9000);
        var newCopy = ValueCompression.ENABLED.store(current).withExpiry(9500);
        assertTrue(oldCopy.isCompressed());
        assertTrue(newCopy.isCompressed());

        MapEventMessage pending = new MapEventMessage();
        pending.setEventType(MapEventMessage.ENTRY_UPDATED
                | MapEventMessage.EVT_OPT_OLD_SWAP | MapEventMessage.EVT_OPT_NEW_SWAP);
        MapEventMessage.resolveEventHolder(pending, 7, Binary.TRUE, oldCopy, newCopy);
        assertEquals(old, pending.getNewValue());
        for (int i = 0; i < 2; i++)
            {
            ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(512);
            pending.writeImpl(buffer.getBufferOutput(), false);
            MapEventMessage replay = new MapEventMessage();
            replay.readImpl(buffer.getReadBuffer().getBufferInput(), false);
            assertEquals(current, replay.getOldValue());
            assertEquals(old, replay.getNewValue());
            }

        pending.setOldValue(null);
        pending.setNewValue(Binary.TRUE);
        assertNull(pending.getOldValue());
        assertSame(Binary.TRUE, pending.getNewValue());
        }

    @Test
    public void shouldFollowSwappedReferencesToTheirSource()
        {
        Binary oldValue = new Binary(new byte[]{11});
        Binary newValue = new Binary(new byte[]{22});
        MapEventMessage old = new MapEventMessage();
        MapEventMessage next = new MapEventMessage();
        old.setNewValue(oldValue);
        next.setOldValue(newValue);
        var events = List.of(old, next);
        MapEventMessage.compressEventHolder(events, oldValue, newValue);

        assertTrue(MapEventMessage.isCompressedOldValue(old));
        assertFalse(MapEventMessage.isCompressedNewValue(old));
        assertTrue(MapEventMessage.isCompressedNewValue(next));
        assertFalse(MapEventMessage.isCompressedOldValue(next));
        assertTrue(MapEventMessage.isCompressedOldValue(events));
        assertTrue(MapEventMessage.isCompressedNewValue(events));

        old.setNewValue(null);
        next.setOldValue(null);
        MapEventMessage.decompressEventHolder(events, 7, Binary.TRUE, oldValue, newValue);
        assertEquals(oldValue, old.getNewValue());
        assertEquals(newValue, next.getOldValue());
        assertFalse(MapEventMessage.isCompressedOldValue(events));
        assertFalse(MapEventMessage.isCompressedNewValue(events));
        }
    }
