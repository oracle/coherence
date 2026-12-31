/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.net.cache.CacheMap;
import com.tangosol.net.security.StorageAccessAuthorizer;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static com.tangosol.internal.net.cache.CompressionStatistics.Counter.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Commit-time equality must retain exact semantics without a full old Binary. */
public class CompressedCommitTest
    {
    @Test public void changedPofStringStopsAtFirstDifferentBlock()
        {
        for (boolean bulk : new boolean[] {false, true})
            for (int offset : new int[] {0, 70000, 160000, 262143})
                {
                Fixture f = new Fixture();
                String old = "a".repeat(262144);
                String next = old.substring(0, offset) + "b" + old.substring(offset + 1);
                f.seed(old);
                assertEquals(old, f.entry.getValue());
                long before = f.policy.getStatistics().get(DecompressionBlockCount);
                f.entry.updateBinaryValue(binary(next));
                f.commit(bulk);
                assertEquals(binary(next), f.written);
                assertEquals(1, f.writes);
                assertEquals(0, f.policy.getStatistics().get(DecompressionCount));
                assertTrue(f.policy.getStatistics().get(DecompressionBlockCount) - before <= offset / 65536 + 1);
                assertEquals(binary(old), f.entry.getOriginalBinaryValue());
                }
        }

    @Test public void equalReplacementRemainsElided()
        {
        for (boolean bulk : new boolean[] {false, true})
            {
            Fixture f = new Fixture(); String value = "a".repeat(200000);
            f.seed(value); assertEquals(value, f.entry.getValue());
            f.entry.updateBinaryValue(binary(value)); f.commit(bulk);
            assertEquals(0, f.writes);
            assertEquals(0, f.policy.getStatistics().get(DecompressionCount));
            }
        }

    @Test public void explicitExpiryStillCommitsEqualValueWithoutComparison()
        {
        Fixture f = new Fixture(); String value = "a".repeat(200000);
        f.seed(value); f.entry.updateBinaryValue(binary(value)); f.entry.expire(CacheMap.EXPIRY_NEVER);
        f.commit(false);
        assertEquals(1, f.writes);
        assertEquals(0, f.policy.getStatistics().get(DecompressionBlockCount));
        assertEquals(0, f.policy.getStatistics().get(DecompressionCount));
        }

    @Test public void rawAndMissingValuesPreserveCommitBehavior()
        {
        for (boolean bulk : new boolean[] {false, true})
            for (String old : new String[] {null, "small"})
                {
                Fixture f = new Fixture();
                if (old != null) f.seed(old);
                f.entry.updateBinaryValue(binary("next")); f.commit(bulk);
                assertEquals(1, f.writes); assertEquals(binary("next"), f.written);
                assertEquals(old == null ? null : binary(old), f.entry.getOriginalBinaryValue());
                }
        }

    @Test public void decorationDifferenceIsNotElided()
        {
        Fixture f = new Fixture(); String value = "a".repeat(200000);
        f.seed(value);
        Binary next = ExternalizableHelper.decorate(binary(value), ExternalizableHelper.DECO_APP_1, Binary.TRUE);
        f.entry.updateBinaryValue(next); f.commit(true);
        assertEquals(1, f.writes); assertEquals(next, f.written);
        assertEquals(0, f.policy.getStatistics().get(DecompressionCount));
        }

    @Test public void authorizerKeepsExistingMaterializedFallback()
        {
        Fixture f = new Fixture(); f.seed("a".repeat(200000));
        f.authorizer = mock(StorageAccessAuthorizer.class);
        f.entry.updateBinaryValue(binary("b".repeat(200000))); f.commit(false);
        assertEquals(1, f.writes);
        assertTrue(f.policy.getStatistics().get(DecompressionCount) > 0);
        }

    @Test public void earlyDifferenceStillRejectsCorruptLateBlock()
        {
        Fixture f = new Fixture();
        byte[] bytes = f.policy.store(binary("a".repeat(200000))).binary().toByteArray();
        var frame = java.nio.ByteBuffer.wrap(bytes);
        int at = 16;
        while (at + 4 + Math.abs(frame.getInt(at)) < bytes.length)
            at += 4 + Math.abs(frame.getInt(at));
        assertTrue("last block must be compressed", frame.getInt(at) > 4);
        java.util.Arrays.fill(bytes, at + 4, at + 8, (byte) 0);
        var crc = new java.util.zip.CRC32C();
        crc.update(bytes, 0, 12); crc.update(bytes, 16, bytes.length - 16);
        frame.putInt(12, (int) crc.getValue());
        f.heap.putStored(KEY, f.policy.readCompressed(new Binary(bytes)), CacheMap.EXPIRY_NEVER);
        f.entry.updateBinaryValue(binary("b" + "a".repeat(199999)));
        assertThrows(com.tangosol.internal.util.HeuristicCommitException.class, () -> f.commit(false));
        assertEquals(0, f.writes);
        }

    static Binary binary(String value) {return ExternalizableHelper.toBinary(value, POF);}
    static final SimplePofContext POF = new SimplePofContext();
    static final Binary KEY = binary("key");

    static class Fixture extends Storage
        {
        Fixture()
            {
            setBackingMapInternal(heap); setBackingInternalCache(heap);
            setConverterUp(value -> value == null ? null : ExternalizableHelper.fromReadBuffer((ReadBuffer) value, POF));
            when(service.getSerializer()).thenReturn(POF);
            entry.reset(KEY);
            }
        public void onInit() {}
        void seed(String value) {heap.put(KEY, binary(value));}
        void commit(boolean bulk) {if (bulk) postInvokeAll(List.of(entry)); else postInvoke(entry);}
        public PartitionedCache getService() {return service;}
        public StorageAccessAuthorizer getAccessAuthorizer() {return authorizer;}
        protected Binary putPrimaryResource(Binary key, Binary value, long expiry, boolean blind, boolean synthetic)
            {written = value; writes++; return null;}
        protected void putAllPrimaryResource(Map values)
            {written = (Binary) values.get(KEY); writes += values.size();}
        final ValueCompression policy = new ValueCompression(true, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE);
        final CompressedLocalCache heap = new CompressedLocalCache(policy);
        final PartitionedCache service = mock(PartitionedCache.class);
        final BinaryEntry entry = new BinaryEntry()
            {
            public Storage getStorage() {return Fixture.this;}
            public PartitionedCache getService() {return service;}
            public int getKeyPartition() {return 0;}
            };
        StorageAccessAuthorizer authorizer;
        Binary written;
        int writes;
        }
    }
