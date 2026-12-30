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
import com.tangosol.net.security.StorageAccessAuthorizer;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.extractor.PofExtractor;
import com.tangosol.util.extractor.PofUpdater;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** State transitions of the real storage entry after a streaming read. */
public class StreamingBinaryEntryTest
    {
    @Test
    public void shouldKeepExactBinaryAfterObjectReadAndUpdate()
        {
        Fixture f = new Fixture();
        ValueCompressionReadTest.Fixture source = new ValueCompressionReadTest.Fixture(ValueCompressionReadTest.raw(1000), false);
        new PofUpdater(9).updateEntry(source.entry, 4321);
        f.heap.put(KEY, source.current);
        f.entry.getValue();
        assertEquals(source.current, f.entry.getBinaryValue());
        assertEquals(source.current, f.entry.getOriginalBinaryValue());
        Binary updated = ValueCompressionReadTest.raw(777);
        f.entry.updateBinaryValue(updated);
        assertEquals(updated, f.entry.getValueReadBuffer().toBinary());
        assertEquals(source.current, f.entry.getOriginalValueReadBuffer().toBinary());
        assertEquals(777, ((ValueCompressionReadTest.Document) f.entry.getValue()).first());
        }

    @Test
    public void shouldKeepCapturedVersionAndDiscardBuffersOnReset()
        {
        Fixture f = new Fixture();
        Binary original = ValueCompressionReadTest.raw(1000);
        Binary updated = ValueCompressionReadTest.raw(777);
        f.heap.put(KEY, original);
        ReadBuffer captured = f.entry.getValueReadBuffer();
        f.heap.put(KEY, updated);
        assertEquals(original, f.entry.getValueReadBuffer().toBinary());
        f.entry.reset(KEY);
        assertEquals(updated, f.entry.getValueReadBuffer().toBinary());
        assertEquals(original, captured.toBinary());
        }

    @Test
    public void shouldPreserveRemovalAndOriginalValues()
        {
        Fixture f = new Fixture();
        f.heap.put(KEY, ValueCompressionReadTest.raw(1000));
        new PofExtractor(Integer.class, 0).extractFromEntry(f.entry);
        f.entry.remove(false);
        assertNull(f.entry.getValueReadBuffer());
        assertNull(f.entry.getValue());
        assertEquals(ValueCompressionReadTest.raw(1000), f.entry.getOriginalValueReadBuffer().toBinary());
        }

    @Test
    public void shouldUseBinaryFallbackWhenStorageHasAnAuthorizer()
        {
        Fixture f = new Fixture();
        f.heap.put(KEY, ValueCompressionReadTest.raw(1000));
        when(f.storage.getAccessAuthorizer()).thenReturn(mock(StorageAccessAuthorizer.class));
        assertTrue(f.entry.getValueReadBuffer() instanceof Binary);
        }

    @Test
    public void shouldRejectPofUpdateOnReadOnlyEntry()
        {
        Fixture f = new Fixture();
        f.heap.put(KEY, ValueCompressionReadTest.raw(1000));
        f.entry.ensureReadOnly();
        assertThrows(UnsupportedOperationException.class, () -> new PofUpdater(0).updateEntry(f.entry, 777));
        assertEquals(ValueCompressionReadTest.raw(1000), f.entry.getValueReadBuffer().toBinary());
        }

    @Test
    public void shouldRetainLocalCacheReadAccounting()
        {
        Fixture f = new Fixture();
        f.heap.put(KEY, ValueCompressionReadTest.raw(1000));
        long hits = f.heap.getCacheHits();
        f.entry.getValueReadBuffer();
        assertEquals(hits + 1, f.heap.getCacheHits());
        f.entry.getValueReadBuffer();
        assertEquals(hits + 1, f.heap.getCacheHits());
        }

    static class Fixture
        {
        Fixture()
            {
            when(storage.getBackingMapInternal()).thenReturn(heap);
            when(storage.getBackingMap()).thenReturn(heap);
            when(storage.getConverterUp()).thenReturn(value -> value == null ? null
                    : ExternalizableHelper.fromReadBuffer((ReadBuffer) value, ValueCompressionReadTest.POF));
            when(service.getSerializer()).thenReturn(ValueCompressionReadTest.POF);
            entry.reset(KEY);
            }
        final CompressedLocalCache heap = new CompressedLocalCache(ValueCompression.ENABLED);
        final Storage storage = mock(Storage.class);
        final PartitionedCache service = mock(PartitionedCache.class);
        final Storage.BinaryEntry entry = new Storage.BinaryEntry()
            {
            public Storage getStorage() {return storage;}
            public PartitionedCache getService() {return service;}
            public int getKeyPartition() {return 0;}
            };
        }

    static final Binary KEY = ExternalizableHelper.toBinary(1, ValueCompressionReadTest.POF);
    }
