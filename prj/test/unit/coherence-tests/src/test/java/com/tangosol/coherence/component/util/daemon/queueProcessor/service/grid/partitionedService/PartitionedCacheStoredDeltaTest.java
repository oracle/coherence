/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.io.DecorationOnlyDeltaCompressor;
import com.tangosol.io.ReadBuffer;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Deferred stored events must still honor the configured delta wire contract. */
public class PartitionedCacheStoredDeltaTest
    {
    @Test public void customCompressorReceivesLogicalReplacement()
        {
        for (int size : new int[] {8, 8192})
            {
            var compressor = new TaggedCompressor();
            Binary before = new Binary(new byte[8192]);
            byte[] bytes = new byte[size]; java.util.Arrays.fill(bytes, (byte) 7);
            Binary after = new Binary(bytes);
            var status = status(compressor, before, ValueCompression.ENABLED.store(after));
            ReadBuffer delta = (ReadBuffer) status.getBackupValue(List.of());
            assertEquals(after, compressor.applyDelta(before, delta));
            assertEquals(1, compressor.extractions);
            assertEquals(before, compressor.old);
            assertEquals(after, compressor.next);
            }
        }

    @Test public void customCompressorPreservesExpiryDecoration()
        {
        var compressor = new TaggedCompressor();
        Binary before = new Binary(new byte[8192]);
        StoredValue after = ValueCompression.ENABLED.store(before).withExpiry(123456789L);
        var status = status(compressor, before, after);
        ReadBuffer delta = (ReadBuffer) status.getBackupValue(List.of());
        Binary result = compressor.applyDelta(before, delta).toBinary();
        assertEquals(123456789L, ExternalizableHelper.decodeExpiry(result));
        assertEquals(before, ExternalizableHelper.getUndecorated(result));
        assertEquals(1, compressor.extractions);
        }

    @Test public void ordinaryCompressorStillAcceptsFullLogicalFallback()
        {
        Binary before = new Binary(new byte[8192]);
        var compressor = new DecorationOnlyDeltaCompressor();
        var status = status(compressor, before, ValueCompression.ENABLED.store(before));
        ReadBuffer delta = (ReadBuffer) status.getBackupValue(List.of());
        assertEquals(before, compressor.applyDelta(before, delta));
        }

    @Test public void compatibleChainKeepsStoredVersion()
        {
        var compressor = new TaggedCompressor();
        Binary before = new Binary(new byte[8192]);
        StoredValue next = ValueCompression.ENABLED.store(before);
        var status = status(compressor, before, next);
        when(status.getStorage().canTransferStoredValues(anyList())).thenReturn(true);
        assertSame(next, status.getBackupValue(List.of()));
        assertEquals(0, compressor.extractions);
        }

    private static Storage.EntryStatus status(DecorationOnlyDeltaCompressor compressor,
            Binary before, StoredValue after)
        {
        Storage storage = mock(Storage.class);
        when(storage.getService()).thenReturn(new TestService(compressor));
        var status = new Storage.EntryStatus()
            {
            public Storage getStorage() {return storage;}
            public Binary getOldValue()
                {
                if (compressor.getClass() == DecorationOnlyDeltaCompressor.class)
                    throw new AssertionError("ordinary full replacement must not decode the old value");
                return super.getOldValue();
                }
            };
        status.setOldValue(ValueCompression.ENABLED.store(before));
        status.setMergedStoredValue(after, -1L);
        return status;
        }

    private static class TestService extends PartitionedCache
        {TestService(DecorationOnlyDeltaCompressor compressor) {setBackupDeltaCompressor(compressor);}}

    private static class TaggedCompressor extends DecorationOnlyDeltaCompressor
        {
        public ReadBuffer extractDelta(ReadBuffer before, ReadBuffer after)
            {
            extractions++; old = before; next = after;
            byte[] result = new byte[after.length() + 1]; result[0] = 42;
            after.copyBytes(0, after.length(), result, 1);
            return new Binary(result);
            }
        public ReadBuffer applyDelta(ReadBuffer before, ReadBuffer delta)
            {
            assertEquals("custom delta envelope was bypassed", 42, delta.byteAt(0));
            return delta.getReadBuffer(1, delta.length() - 1).toBinary();
            }
        int extractions;
        ReadBuffer old, next;
        }
    }
