/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofSerializer;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.io.pof.reflect.SimplePofPath;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.extractor.PofExtractor;
import com.tangosol.util.extractor.PofUpdater;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.zip.CRC32C;

import org.junit.Test;
import static org.junit.Assert.*;

/** Logical buffer, POF and fallback contracts over the production codec. */
public class ValueCompressionReadTest
    {
    @Test
    public void shouldKeepRawValuesByIdentity()
        {
        Binary raw = new Binary(new byte[12]);
        assertSame(raw, ValueCompression.ENABLED.store(raw).readBuffer());
        }

    @Test
    public void shouldPreserveSlicesCopiesAndStableMaterializations() throws Exception
        {
        for (int size : new int[] {1024, 65535, 65536, 65537, 131073, 262052})
            {
            byte[] bytes = new byte[size];
            new Random(211).nextBytes(bytes);
            Arrays.fill(bytes, size / 3, size, (byte) 17);
            Binary raw = new Binary(bytes);
            var stored = ValueCompression.ENABLED.store(raw);
            assertTrue(stored.isCompressed());
            ReadBuffer view = stored.readBuffer();
            assertEquals(raw, view.toBinary());
            int begin = Math.max(0, size / 2 - 19);
            assertEquals(raw.toBinary(begin, 38), view.getReadBuffer(begin, 38).toBinary());
            byte[] read = new byte[size];
            view.getBufferInput().readFully(read);
            assertArrayEquals(bytes, read);
            ByteBuffer stable = view.toByteBuffer(begin, 38);
            assertTrue(stable.isReadOnly());
            var out = new ByteArrayOutputStream();
            view.writeTo(out, begin, 38);
            assertArrayEquals(raw.toByteArray(begin, 38), out.toByteArray());
            out.reset();
            view.writeTo((java.io.DataOutput) new DataOutputStream(out), begin, 38);
            assertArrayEquals(raw.toByteArray(begin, 38), out.toByteArray());
            ValueCompression.ENABLED.store(new Binary(new byte[100_000])).readBuffer().byteAt(7);
            assertEquals(raw.toByteBuffer(begin, 38), stable);
            assertThrows(IndexOutOfBoundsException.class, () -> view.byteAt(size));
            assertThrows(IndexOutOfBoundsException.class, () -> view.copyBytes(0, 2, new byte[1], 0));
            }
        }

    @Test
    public void shouldKeepViewsSafeAcrossInterleavedAndConcurrentReaders()
        {
        byte[] bytes = new byte[200_003];
        new Random(212).nextBytes(bytes);
        Arrays.fill(bytes, 70_000, bytes.length, (byte) 7);
        Binary raw = new Binary(bytes);
        ReadBuffer first = ValueCompression.ENABLED.store(raw).readBuffer();
        ReadBuffer second = ValueCompression.ENABLED.store(new Binary(new byte[bytes.length])).readBuffer();
        ReadBuffer slice = first.getReadBuffer(65_519, 99);
        CompletableFuture.allOf(IntStream.range(0, 4).mapToObj(thread -> CompletableFuture.runAsync(() ->
            {
            for (int n = 0; n < 200; n++)
                {
                int at = (n * 997 + thread * 1237) % bytes.length;
                assertEquals(bytes[at], first.byteAt(at));
                assertEquals(0, second.byteAt(at));
                assertEquals(raw.toBinary(65_519, 99), slice.toBinary());
                }
            })).toArray(CompletableFuture[]::new)).join();
        }

    @Test
    public void shouldPreserveDecorationsAndDeserializePofDuringReads()
        {
        Binary raw = raw(1000);
        Binary decorated = ExternalizableHelper.decorate(raw, 17, new Binary(new byte[] {2, 3}));
        decorated = ExternalizableHelper.encodeExpiry(decorated, 123456L).toBinary();
        ReadBuffer view = ValueCompression.ENABLED.store(decorated).readBuffer();
        assertEquals(decorated, view.toBinary());
        Document value = ExternalizableHelper.fromReadBuffer(view, POF);
        assertEquals(1000, value.first());
        assertArrayEquals(BODY, value.body());
        assertEquals(1000, value.last());
        assertEquals(ExternalizableHelper.getDecoration(decorated, 17),
                ExternalizableHelper.getDecoration(view, 17).toBinary());
        }

    @Test
    public void shouldUseTheSameNonPofDeserializationContract()
        {
        DefaultSerializer serializer = new DefaultSerializer();
        String value = "logical-value".repeat(15000);
        Binary raw = ExternalizableHelper.toBinary(value, serializer);
        assertEquals(value, ExternalizableHelper.fromReadBuffer(
                ValueCompression.ENABLED.store(raw).readBuffer(), serializer));
        }

    @Test
    public void shouldRejectCorruptionInASkippedBlock()
        {
        byte[] bytes = ValueCompression.ENABLED.store(raw(1000)).binary().toByteArray();
        int at = 16;
        ByteBuffer frame = ByteBuffer.wrap(bytes);
        while (at + 4 + Math.abs(frame.getInt(at)) < bytes.length)
            at += 4 + Math.abs(frame.getInt(at));
        assertTrue(frame.getInt(at) > 4);
        Arrays.fill(bytes, at + 4, at + 8, (byte) 0);
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, 12);
        crc.update(bytes, 16, bytes.length - 16);
        frame.putInt(12, (int) crc.getValue());
        var malformed = ValueCompression.ENABLED.readCompressed(new Binary(bytes));
        assertThrows(IllegalArgumentException.class, malformed::readBuffer);
        assertThrows(IllegalArgumentException.class, malformed::readBuffer);
        assertThrows(IllegalArgumentException.class, () -> ValueCompression.ENABLED.readCompressedBuffer(new Binary(bytes)));
        }

    @Test
    public void shouldExtractCurrentOriginalAndKeyWithoutBinaryMaterialization()
        {
        Fixture fixture = new Fixture(raw(1000), true);
        PofExtractor extractor = new PofExtractor(Integer.class, 0);
        assertEquals(1000, extractor.extractFromEntry(fixture.entry));
        assertEquals(999, extractor.extractOriginalFromEntry((MapTrigger.Entry) fixture.entry));
        assertEquals(998, ((PofExtractor) extractor.fromKey()).extractFromEntry(fixture.entry));
        assertEquals(new PofExtractor(Integer.class, 99).extractFromEntry(new Fixture(raw(1000), false).entry),
                new PofExtractor(Integer.class, 99).extractFromEntry(fixture.entry));
        }

    @Test
    public void shouldKeepFullRewriteFallbackForWidthChangesAndMissingFields()
        {
        for (int property : new int[] {0, 2, 9})
            for (int next : new int[] {1001, 1 << 24})
                {
                Fixture streaming = new Fixture(raw(1000), true);
                streaming.allowBinary = true;
                Fixture fallback = new Fixture(raw(1000), false);
                PofUpdater updater = new PofUpdater(property);
                updater.updateEntry(streaming.entry, next);
                updater.updateEntry(fallback.entry, next);
                assertEquals(fallback.current, streaming.current);
                assertEquals(1, streaming.binaryReads);
                assertEquals(raw(999), streaming.original);
                assertEquals(next, new PofExtractor(Integer.class, property).extractFromEntry(streaming.entry));
                }
        }

    @Test
    public void shouldPreserveMissingNavigatorRejection()
        {
        Fixture streaming = new Fixture(raw(1000), true);
        streaming.allowBinary = true;
        Fixture fallback = new Fixture(raw(1000), false);
        PofUpdater updater = new PofUpdater(new SimplePofPath(new int[] {99, 0}));
        RuntimeException expected = assertThrows(RuntimeException.class, () -> updater.updateEntry(fallback.entry, 2));
        RuntimeException actual = assertThrows(RuntimeException.class, () -> updater.updateEntry(streaming.entry, 2));
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(raw(1000), streaming.current);
        }

    static Binary raw(int first)
        {
        return ExternalizableHelper.toBinary(new Document(first, BODY, 1000), POF);
        }

    static class Fixture
        {
        Fixture(Binary value, boolean streaming)
            {
            current = value;
            Class<?>[] interfaces = streaming
                    ? new Class<?>[] {BinaryEntry.class, MapTrigger.Entry.class, ReadBufferEntry.class}
                    : new Class<?>[] {BinaryEntry.class, MapTrigger.Entry.class};
            entry = (BinaryEntry) Proxy.newProxyInstance(getClass().getClassLoader(), interfaces,
                    (proxy, method, args) -> switch (method.getName())
                        {
                        case "getSerializer" -> POF;
                        case "getValueReadBuffer" -> ValueCompression.ENABLED.store(current).readBuffer();
                        case "getOriginalValueReadBuffer" -> ValueCompression.ENABLED.store(original).readBuffer();
                        case "getBinaryValue" ->
                            {
                            if (streaming && !allowBinary) throw new AssertionError("unexpected binary materialization");
                            binaryReads++;
                            yield current;
                            }
                        case "getOriginalBinaryValue" -> original;
                        case "getBinaryKey" -> raw(998);
                        case "updateBinaryValue" -> {current = (Binary) args[0]; yield null;}
                        default -> throw new UnsupportedOperationException(method.getName());
                        });
            }
        Binary current;
        boolean allowBinary;
        int binaryReads;
        final Binary original = raw(999);
        final BinaryEntry entry;
        }

    public record Document(int first, byte[] body, int last) {}

    static final byte[] BODY = new byte[262_016];
    static final SimplePofContext POF = new SimplePofContext();
    static
        {
        new Random(211).nextBytes(BODY);
        for (int at = 0; at < BODY.length; at += 65536)
            {
            int half = Math.min(65536, BODY.length - at) / 2;
            System.arraycopy(BODY, at, BODY, at + half, half);
            }
        POF.registerUserType(211, Document.class, new PofSerializer<Document>()
            {
            public void serialize(PofWriter out, Document value) throws IOException
                {
                out.writeInt(0, value.first());
                out.writeBinary(1, new Binary(value.body()));
                out.writeInt(2, value.last());
                out.writeString(3, "future-property");
                out.writeRemainder(null);
                }
            public Document deserialize(PofReader in) throws IOException
                {
                Document value = new Document(in.readInt(0), in.readByteArray(1), in.readInt(2));
                in.readRemainder();
                return value;
                }
            });
        }
    }
