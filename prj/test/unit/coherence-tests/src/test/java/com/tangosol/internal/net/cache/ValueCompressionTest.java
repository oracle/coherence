/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.pof.SimplePofContext;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.nio.ByteBuffer;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.zip.CRC32C;

import org.junit.Test;

import static com.tangosol.internal.net.cache.ValueCompression.DISABLED;
import static com.tangosol.internal.net.cache.ValueCompression.ENABLED;
import static com.tangosol.util.ExternalizableHelper.DECO_EXPIRY;
import static com.tangosol.util.ExternalizableHelper.DECO_STORE;

import static org.junit.Assert.*;

/**
 * Binary format, policy and bounds checks for {@link ValueCompression}.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class ValueCompressionTest
    {
    @Test
    public void shouldKeepIneligibleValuesByIdentity()
        {
        Binary small  = new Binary(new byte[1023]);
        Binary large  = new Binary(new byte[1025]);
        byte[] random = new byte[100_000];
        new Random(211).nextBytes(random);
        Binary entropy = new Binary(random);
        ValueCompression limited = new ValueCompression(true, 1024, 64, 1250, 1024);

        assertSame(large, DISABLED.store(large).binary());
        assertSame(small, ENABLED.store(small).logical());
        assertSame(large, limited.store(large).binary());
        assertSame(entropy, ENABLED.store(entropy).binary());
        assertTrue(limited.store(new Binary(new byte[1024])).isCompressed());
        assertSame(Binary.NO_BINARY, ENABLED.store(Binary.NO_BINARY).logical());
        }

    @Test
    public void shouldCheckBothSavingsThresholdsIncludingHeaderAndBlockLengths()
        {
        Binary bin = new Binary(new byte[1024]);
        int cb = bin.length() - ENABLED.store(bin).binary().length();
        assertTrue(new ValueCompression(true, 1, cb, 0, 1024).store(bin).isCompressed());
        assertSame(bin, new ValueCompression(true, 1, cb + 1, 0, 1024).store(bin).binary());

        int c = cb * 10_000 / bin.length();
        assertTrue(new ValueCompression(true, 1, 0, c, 1024).store(bin).isCompressed());
        assertSame(bin, new ValueCompression(true, 1, 0, c + 1, 1024).store(bin).binary());
        }

    @Test
    public void shouldRejectInvalidPolicy()
        {
        assertThrows(IllegalArgumentException.class, () -> new ValueCompression(true, 0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ValueCompression(true, 2, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ValueCompression(true, 1, -1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ValueCompression(true, 1, 0, 10_001, 1));
        assertThrows(IllegalArgumentException.class, () -> new ValueCompression(true, 1, 0, 0, Integer.MAX_VALUE));
        }

    @Test
    public void shouldReadReferenceFrameOnlyWhenExplicitlyIdentified()
        {
        Binary frame = new Binary(REFERENCE);
        Binary zero  = new Binary(new byte[1024]);
        assertSame(frame, ENABLED.store(frame).logical());
        assertSame(frame, StoredValue.raw(frame).logical());
        assertEquals(zero, DISABLED.readCompressed(frame).logical());

        // a valid frame can itself be application data
        Binary nested = ENABLED.store(new Binary(new byte[1024 * 1024])).binary();
        assertTrue(nested.length() > 1024);
        StoredValue value = ENABLED.store(nested);
        assertTrue(value.isCompressed());
        assertEquals(nested, value.logical());
        }

    @Test
    public void shouldMixLiteralAndCompressedBlocksAndHandlePartialTails()
        {
        for (int n : new int[]{65_535, 65_536, 65_537, 131_072, 131_073, 262_052})
            {
            byte[] bytes = new byte[n];
            if (n >= 131_072)
                {
                new Random(211).nextBytes(bytes);
                Arrays.fill(bytes, 65_536, n, (byte) 0);
                }
            Binary bin = new Binary(bytes);
            StoredValue value = ENABLED.store(bin);
            assertTrue(value.isCompressed());
            assertEquals(n, ENABLED.validateJournalFrame(value.binary()));
            if (n >= 131_072)
                {
                assertEquals(-65_536, value.binary().toByteBuffer().getInt(16));
                }
            assertEquals(bin, value.logical());
            assertEquals(bin, DISABLED.readCompressed(value.binary()).logical());
            }
        }

    @Test
    public void shouldPreservePayloadAndOuterDecorations()
        {
        SimplePofContext pof = new SimplePofContext();
        byte[] bytes = new byte[262_016];
        Binary bin = ExternalizableHelper.toBinary(bytes, pof);
        ReadBuffer buf = ExternalizableHelper.encodeExpiry(bin, 125_000L);
        buf = ExternalizableHelper.decorate(buf, DECO_STORE, new Binary(new byte[]{1}));
        buf = ExternalizableHelper.decorate(buf, 17, new Binary(new byte[]{2, 3}));
        Binary decorated = buf.toBinary();
        StoredValue value = ENABLED.store(decorated);

        assertTrue(value.isCompressed());
        for (int n : new int[]{DECO_EXPIRY, DECO_STORE, 17})
            {
            assertEquals(ExternalizableHelper.getDecoration(buf, n),
                    ExternalizableHelper.getDecoration((ReadBuffer) value.binary(), n));
            }
        Binary decoded = DISABLED.readCompressed(value.binary()).logical();
        assertEquals(decorated, decoded);
        assertArrayEquals(bytes, (byte[]) ExternalizableHelper.fromBinary(decoded, pof));

        Binary noPayload = ExternalizableHelper.decorate((ReadBuffer) null, 17, bin).toBinary();
        assertSame(noPayload, ENABLED.store(noPayload).binary());
        }

    @Test
    public void shouldRejectDamagedFramesBeforeAllocation()
        {
        for (int i = 0; i < REFERENCE.length; ++i)
            {
            byte[] damaged = REFERENCE.clone();
            damaged[i] ^= 1;
            reject(damaged);
            reject(Arrays.copyOf(REFERENCE, i));
            }
        for (int cb : new int[]{0, 1, Integer.MAX_VALUE, Integer.MIN_VALUE, -1, -1024})
            {
            reject(changeInt(16, cb));
            }
        reject(changeInt(4, 0));
        reject(changeInt(4, Integer.MAX_VALUE));
        reject(changeInt(4, 65_537));
        reject(changeInt(8, Integer.MAX_VALUE));
        reject(changeInt(0, 0xF1010201));
        reject(changeInt(0, 0xF1010102));
        reject(changeInt(16, 13));

        ValueCompression limited = new ValueCompression(false, 1, 0, 0, 1023);
        assertThrows(IllegalArgumentException.class, () -> limited.readCompressed(new Binary(REFERENCE)));
        }

    @Test
    public void shouldFailWhenDecodedLengthDisagreesWithHeader()
        {
        StoredValue value = ENABLED.readCompressed(new Binary(changeInt(4, 1025)));
        assertThrows(IllegalArgumentException.class, value::logical);
        }

    @Test
    public void shouldRejectMalformedJournalBlocksEvenWithValidChecksums()
        {
        assertEquals(1024, ENABLED.validateJournalFrame(new Binary(REFERENCE)));
        for (byte[] bytes : new byte[][]{changeInt(4, 1025), changeInt(4, 1023),
                changeInt(20, 0x1f000000), changeInt(20, 0x1f000200),
                changeInt(20, 0xf0000100), changeInt(24, 0xffffffff)})
            {
            // The envelope is intact. The decoded size, match or literal sequence is invalid.
            Binary frame = new Binary(bytes);
            ENABLED.readCompressed(frame);
            assertThrows(IllegalArgumentException.class, () -> ENABLED.validateJournalFrame(frame));
            }
        }

    @Test
    public void shouldShareImmutableFramesAcrossConcurrentReaders()
        {
        Binary bin = new Binary(new byte[262_052]);
        StoredValue stored = ENABLED.store(bin);
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[8];
        for (int i = 0; i < tasks.length; ++i)
            {
            tasks[i] = CompletableFuture.runAsync(() ->
                {
                for (int j = 0; j < 10; ++j)
                    {
                    assertEquals(bin, stored.logical());
                    assertEquals(bin, ENABLED.store(bin).logical());
                    }
                });
            }
        CompletableFuture.allOf(tasks).join();
        }

    @Test
    public void shouldMaterializeDecoratedValuesWithOnePayloadAllocation()
        {
        Binary payload = new Binary(new byte[262_145]);
        Binary expected = ExternalizableHelper.decorate(payload, DECO_STORE, Binary.TRUE);
        expected = ExternalizableHelper.encodeExpiry(expected, 125_000L).toBinary();
        StoredValue stored = ENABLED.store(expected);
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        assertTrue(bean.isThreadAllocatedMemorySupported());
        assertTrue(bean.isThreadAllocatedMemoryEnabled());
        for (int i = 0; i < 200; i++)
            {
            assertEquals(expected, stored.logical());
            }
        long thread = Thread.currentThread().threadId();
        long before = bean.getThreadAllocatedBytes(thread);
        Binary actual = stored.logical();
        long allocated = bean.getThreadAllocatedBytes(thread) - before;
        assertEquals(expected, actual);
        assertTrue("decoded payload copied: " + allocated,
                allocated < expected.length() + 32_768L);
        }

    @Test
    public void shouldAvoidOutputAllocationForRejectedCompression()
        {
        byte[] bytes = new byte[16_384];
        new Random(211).nextBytes(bytes);
        Binary raw = new Binary(bytes);
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (int i = 0; i < 200; i++) assertSame(raw, ENABLED.store(raw).binary());
        long thread = Thread.currentThread().threadId();
        long before = bean.getThreadAllocatedBytes(thread);
        StoredValue result = ENABLED.store(raw);
        long allocated = bean.getThreadAllocatedBytes(thread) - before;
        assertSame(raw, result.binary());
        // allow the LZ4 block and hash table plus overhead, but no third 16 KiB output
        assertTrue("unused output allocated: " + allocated, allocated < 40_960L);
        }

    @Test
    public void shouldValidateHeapFramesWithoutChecksumScratchCopies()
        {
        byte[] bytes = new byte[262_145];
        byte[] pattern = new byte[16_384];
        new Random(211).nextBytes(pattern);
        for (int i = 0; i < bytes.length; i++) bytes[i] = pattern[i % pattern.length];
        Binary frame = ENABLED.store(new Binary(bytes)).binary();
        assertTrue(frame.length() > 4096);
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (int i = 0; i < 200; i++) assertEquals(bytes.length, ENABLED.validateCompressed(frame));
        long thread = Thread.currentThread().threadId();
        long before = bean.getThreadAllocatedBytes(thread);
        int size = ENABLED.validateCompressed(frame);
        long allocated = bean.getThreadAllocatedBytes(thread) - before;
        assertEquals(bytes.length, size);
        assertTrue("checksum scratch copied: " + allocated, allocated < 2048);
        }

    @Test
    public void shouldValidateNioFramesWithoutMaterializingThem()
        {
        byte[] bytes = new byte[262_145];
        byte[] pattern = new byte[16_384];
        new Random(211).nextBytes(pattern);
        for (int i = 0; i < bytes.length; i++) bytes[i] = pattern[i % pattern.length];
        Binary frame = ENABLED.store(new Binary(bytes)).binary();
        ByteBuffer direct = ByteBuffer.allocateDirect(frame.length());
        direct.put(frame.toByteArray()).flip();
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (ByteBuffer buffer : new ByteBuffer[] {direct, frame.toByteBuffer()})
            {
            ReadBuffer nio = new com.tangosol.io.nio.ByteBufferReadBuffer(buffer);
            for (int i = 0; i < 200; i++) assertEquals(bytes.length, ENABLED.validateCompressed(nio));
            long thread = Thread.currentThread().threadId();
            long before = bean.getThreadAllocatedBytes(thread);
            int size = ENABLED.validateCompressed(nio);
            long allocated = bean.getThreadAllocatedBytes(thread) - before;
            assertEquals(bytes.length, size);
            assertTrue("NIO checksum materialized: " + allocated, allocated < (buffer.isDirect() ? 2048 : 8192));
            assertEquals(0, buffer.position());
            assertEquals(frame.length(), buffer.limit());
            }
        }

    @Test
    public void shouldValidateSlicedHeapAndDirectFramesWithoutChangingBuffers()
        {
        Binary frame = ENABLED.store(new Binary(new byte[131_073])).binary();
        byte[] padded = new byte[frame.length() + 13];
        frame.copyBytes(0, frame.length(), padded, 7);
        ReadBuffer heap = new com.tangosol.io.ByteArrayReadBuffer(padded).getReadBuffer(7, frame.length());
        ByteBuffer direct = ByteBuffer.allocateDirect(frame.length() + 13);
        direct.position(7); direct.put(frame.toByteArray()); direct.flip(); direct.position(7);
        ReadBuffer nativeFrame = new com.tangosol.io.nio.ByteBufferReadBuffer(direct.slice());
        for (ReadBuffer buffer : new ReadBuffer[] {frame, heap, nativeFrame})
            {
            assertEquals(131_073, ENABLED.validateCompressed(buffer));
            assertEquals(131_073, ENABLED.validateJournalFrame(buffer));
            assertEquals(frame, buffer.toBinary());
            }
        assertEquals(7, direct.position());
        assertEquals(frame.length() + 7, direct.limit());
        }

    private static void reject(byte[] bytes)
        {
        assertThrows(IllegalArgumentException.class, () -> ENABLED.readCompressed(new Binary(bytes)));
        }

    private static byte[] changeInt(int of, int value)
        {
        byte[]     bytes = REFERENCE.clone();
        ByteBuffer buf   = ByteBuffer.wrap(bytes);
        buf.putInt(of, value);
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, 12);
        crc.update(bytes, 16, bytes.length - 16);
        buf.putInt(12, (int) crc.getValue());
        return bytes;
        }

    // 1,024 zero bytes with a single LZ4 block and CRC32C
    private static final byte[] REFERENCE = HexFormat.of().parseHex(
            "f1010101000004000000001232ff94f10000000e1f000100ffffffea500000000000");
    }
