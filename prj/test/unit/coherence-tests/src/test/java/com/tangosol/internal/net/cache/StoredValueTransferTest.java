/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.internal.net.cache.StoredValueTransfer.ExpiryDelta;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.net.cache.CacheMap;

import com.tangosol.util.Binary;
import com.tangosol.util.BinaryWriteBuffer;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;

import org.junit.Test;

import static com.tangosol.internal.net.cache.StoredValueTransfer.read;
import static com.tangosol.internal.net.cache.StoredValueTransfer.write;

import static org.junit.Assert.*;

/**
 * Compatibility and validation of full copies and expiry deltas for partitioned storage.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class StoredValueTransferTest
    {
    @Test
    public void shouldLeaveLegacyValuesAndSentinelsUnchanged() throws IOException
        {
        Binary frame = ValueCompression.ENABLED.store(new Binary(new byte[8192])).binary();
        for (Binary value : new Binary[] {null, Binary.EMPTY, Binary.TRUE, frame})
            {
            var original = new BinaryWriteBuffer(64);
            ExternalizableHelper.writeObject(original.getBufferOutput(), value);
            Binary encoded = encode(value);
            assertEquals(original.toBinary(), encoded);
            assertEquals(value, read(encoded.getBufferInput(), true));
            }
        }

    @Test
    public void shouldPreservePerEntryKindsAndServiceMetadata() throws IOException
        {
        Binary logical = new Binary(new byte[131_073]);
        StoredValue frame = ValueCompression.ENABLED.store(logical);
        StoredValue copy = frame.withExpiry(42_000).withPendingBackup();
        var buffer = new BinaryWriteBuffer(128);
        var out = buffer.getBufferOutput();
        write(out, StoredValue.raw(frame.binary()));
        write(out, copy);
        write(out, Binary.EMPTY);
        write(out, null);

        var in = buffer.toBinary().getBufferInput();
        StoredValue raw = (StoredValue) read(in, false);
        assertFalse(raw.isCompressed());
        assertEquals(frame.binary(), raw.logical());
        StoredValue received = (StoredValue) read(in, false);
        assertTrue(received.isCompressed());
        assertEquals(42_000, ExternalizableHelper.decodeExpiry(received.binary()));
        assertTrue(ExternalizableHelper.isDecorated(received.binary(), ExternalizableHelper.DECO_BACKUP));
        assertEquals(frame.binary(), received.withoutTransferMetadata(true).binary());
        assertEquals(logical, received.withoutTransferMetadata(true).logical());
        assertTrue(ExternalizableHelper.isDecorated(received.withoutTransferMetadata(false).binary(),
                ExternalizableHelper.DECO_BACKUP));
        assertEquals(Binary.EMPTY, read(in, true));
        assertNull(read(in, true));
        assertEquals(0, in.available());
        }

    @Test
    public void shouldSendOnlyDeadlineAndRetainBackupPayload() throws IOException
        {
        StoredValue frame = ValueCompression.ENABLED.store(new Binary(new byte[131_073]));
        for (long deadline : new long[] {CacheMap.EXPIRY_NEVER, 1_800_000_000_000L})
            {
            Binary encoded = encode(new ExpiryDelta(deadline));
            assertEquals(encode(3).length() + Long.BYTES, encoded.length());
            var in = encoded.getBufferInput();
            ExpiryDelta delta = (ExpiryDelta) read(in, true);
            assertEquals(0, in.available());
            assertEquals(deadline, delta.expiry());
            assertTrue(StoredValueTransfer.size(delta) >= encoded.length());
            assertThrows(IOException.class, () -> read(encoded.getBufferInput(), false));
            assertNull(delta.applyExpiry(null));
            for (StoredValue base : new StoredValue[] {frame, StoredValue.raw(frame.binary())})
                {
                StoredValue previous = base.withExpiry(42_000).withPendingBackup();
                StoredValue updated  = (StoredValue) delta.applyExpiry(previous);
                assertEquals(base.isCompressed(), updated.isCompressed());
                assertEquals(deadline, ExternalizableHelper.decodeExpiry(updated.binary()));
                assertEquals(42_000, ExternalizableHelper.decodeExpiry(previous.binary()));
                assertEquals(previous.withoutTransferMetadata(false).binary(),
                        updated.withoutTransferMetadata(false).binary());
                }
            Binary legacy = (Binary) delta.applyExpiry(Binary.TRUE);
            assertEquals(Binary.TRUE, ExternalizableHelper.getUndecorated(legacy));
            assertEquals(deadline, ExternalizableHelper.decodeExpiry(legacy));
            }
        }

    @Test
    public void shouldRejectMalformedDeadline() throws IOException
        {
        Binary valid = encode(new ExpiryDelta(1));
        assertThrows(IOException.class, () -> read(valid.getReadBuffer(0, valid.length() - 1).getBufferInput(), true));
        for (long invalid : new long[] {CacheMap.EXPIRY_DEFAULT, -2})
            {
            assertThrows(IllegalArgumentException.class, () -> new ExpiryDelta(invalid));
            var buffer = new BinaryWriteBuffer(16);
            var out = buffer.getBufferOutput();
            ExternalizableHelper.writeObject(out, 3);
            out.writeLong(invalid);
            assertThrows(IOException.class, () -> read(buffer.toBinary().getBufferInput(), true));
            }
        }

    @Test
    public void shouldRejectInvalidCopiesBeforeInstallation() throws IOException
        {
        assertThrows(IOException.class, () -> read(encode(null).getBufferInput(), false));
        assertThrows(IOException.class, () -> read(encode(999).getBufferInput(), true));
        assertThrows(IOException.class, () -> read(encode(1).getBufferInput(), true));

        byte[] bytes = encode(ValueCompression.ENABLED.store(new Binary(new byte[8192]))).toByteArray();
        bytes[bytes.length - 1] ^= 1;
        assertThrows(IOException.class, () -> read(new Binary(bytes).getBufferInput(), false));
        }

    private static Binary encode(Object value) throws IOException
        {
        var buffer = new BinaryWriteBuffer(64);
        write(buffer.getBufferOutput(), value);
        return buffer.toBinary();
        }
    }
