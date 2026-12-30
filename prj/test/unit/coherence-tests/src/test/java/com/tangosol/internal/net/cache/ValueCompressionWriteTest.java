/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.WriteBuffer.BufferOutput;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** Exact bytes and single invocation across streaming and serializer fallbacks. */
public class ValueCompressionWriteTest
    {
    @Test public void compressiblePofMatchesOrdinarySerialization()
        {
        SimplePofContext pof = new SimplePofContext();
        for (int size : new int[] {0, 1, 1023, 1024, 65530, 65536, 65537, 262016})
            {
            byte[] source = new byte[size];
            Binary expected = ExternalizableHelper.toBinary(source, pof);
            var value = ValueCompression.ENABLED.serialize(source, pof);
            assertEquals(expected, value.logical());
            assertEquals(expected, value.readBuffer().toBinary());
            if (size > 1024) assertTrue(value.isCompressed());
            }
        }

    @Test public void incompressibleResultReconstructsExactlyOnce()
        {
        byte[] bytes = new byte[200000]; new Random(211).nextBytes(bytes);
        Script serializer = new Script(0, bytes);
        Binary expected = ExternalizableHelper.toBinary(bytes, serializer);
        serializer.calls = 0;
        var value = ValueCompression.ENABLED.serialize(bytes, serializer);
        assertFalse(value.isCompressed()); assertEquals(expected, value.logical());
        assertEquals(1, serializer.calls);
        }

    @Test public void backpatchAcrossEmittedBlocksKeepsSerializerContract() {script(1);}
    @Test public void exposedByteBufferKeepsSerializerContract() {script(2);}
    @Test public void inspectingOutputKeepsSerializerContract() {script(3);}
    @Test public void retainingOutputKeepsSerializerContract() {script(4);}
    @Test public void seekPastEndKeepsSerializerContract() {script(5);}
    @Test public void writeViewKeepsSerializerContract() {script(6);}

    @Test public void exceedingLimitFallsBackWithoutTruncation()
        {
        Script serializer = new Script(0, new byte[200000]);
        Binary expected = ExternalizableHelper.toBinary("x", serializer); serializer.calls = 0;
        var value = new ValueCompression(true, 1024, 64, 1250, 70000).serialize("x", serializer);
        assertFalse(value.isCompressed()); assertEquals(expected, value.logical());
        assertEquals(1, serializer.calls);
        }

    @Test public void failedSerializerIsNotRetried()
        {
        Script serializer = new Script(7, new byte[200000]);
        assertThrows(RuntimeException.class, () -> ValueCompression.ENABLED.serialize("x", serializer));
        assertEquals(1, serializer.calls);
        assertTrue(ValueCompression.ENABLED.serialize(new byte[200000], new SimplePofContext()).isCompressed());
        }

    @Test public void nonPofKeepsOrdinarySerialization()
        {
        DefaultSerializer serializer = new DefaultSerializer();
        byte[] source = new byte[200000];
        assertEquals(ExternalizableHelper.toBinary(source, serializer),
                ValueCompression.ENABLED.serialize(source, serializer).logical());
        }

    @Test public void validatesProducerPolicyAndDoesNotGuessFrameKind()
        {
        Binary binary = new Binary(new byte[100000]);
        var value = ValueCompression.ENABLED.store(binary);
        assertEquals(binary, ValueCompression.ENABLED.acceptWrite(value.binary(), true).logical());
        assertSame(value.binary(), ValueCompression.ENABLED.acceptWrite(value.binary(), false).logical());
        assertThrows(IllegalArgumentException.class,
                () -> new ValueCompression(true, 1024, 64, 1250, 50000).acceptWrite(value.binary(), true));
        byte[] corrupt = value.binary().toByteArray(); corrupt[corrupt.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class,
                () -> ValueCompression.ENABLED.acceptWrite(new Binary(corrupt), true));
        assertEquals(ValueCompression.ENABLED.writePolicy(),
                ValueCompression.fromWritePolicy(ValueCompression.ENABLED.writePolicy()).writePolicy());
        assertNull(new ValueCompression(true, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE, false).writePolicy());
        }

    @Test public void preservesPofReferencesAndUnknownProperties()
        {
        var pof = new SimplePofContext();
        pof.registerUserType(211, ValueCompressionReadTest.Document.class, ValueCompressionReadTest.POF.getPofSerializer(211));
        pof.setReferenceEnabled(true);
        var doc = new ValueCompressionReadTest.Document(42, new byte[200000], 99);
        Object[] graph = {doc, doc};
        Binary ordinary = ExternalizableHelper.toBinary(graph, pof);
        var stored = ValueCompression.ENABLED.serialize(graph, pof);
        assertEquals(ordinary, stored.logical());
        Object[] restored = ExternalizableHelper.fromBinary(stored.logical(), pof);
        assertSame(restored[0], restored[1]);
        }

    @Test public void inputMutationCannotChangeStoredBytes()
        {
        byte[] source = new byte[200000];
        var pof = new SimplePofContext();
        Binary expected = ExternalizableHelper.toBinary(source, pof);
        var stored = ValueCompression.ENABLED.serialize(source, pof);
        Arrays.fill(source, (byte) 127);
        assertEquals(expected, stored.logical());
        }

    private void script(int mode)
        {
        byte[] bytes = new byte[200000]; Arrays.fill(bytes, (byte) 11);
        Script serializer = new Script(mode, bytes);
        Binary expected = ExternalizableHelper.toBinary("x", serializer); serializer.calls = 0;
        var value = ValueCompression.ENABLED.serialize("x", serializer);
        assertEquals(expected, value.logical()); assertEquals(1, serializer.calls);
        }

    static class Script extends SimplePofContext
        {
        Script(int mode, byte[] bytes) {this.mode = mode; this.bytes = bytes;}
        @Override public void serialize(BufferOutput out, Object value) throws IOException
            {
            ++calls; out.write(bytes);
            switch (mode)
                {
                case 1 -> {int end = out.getOffset(); out.setOffset(10); out.writeInt(987654); out.setOffset(end); out.writeByte(9);}
                case 2 -> out.getByteBuffer(8).putLong(123456L);
                case 3 -> {Binary snapshot = out.getBuffer().getReadBuffer().toBinary(); out.writeInt(snapshot.length()); assertEquals(bytes.length + 1, snapshot.length());}
                case 4 -> {out.getBuffer().retain(17, 100); out.setOffset(100); out.writeInt(999);}
                case 5 -> {out.setOffset(out.getOffset() + 19); out.writeInt(988);}
                case 6 -> out.getBuffer().getWriteBuffer(7, 10).write(0, new byte[] {8,9,10});
                case 7 -> throw new IOException("test serializer failure");
                default -> {}
                }
            }
        final int mode; final byte[] bytes; int calls;
        }
    }
