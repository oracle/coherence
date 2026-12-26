/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.io.DecorationOnlyDeltaCompressor;
import com.tangosol.io.DeltaCompressor;
import com.tangosol.io.ReadBuffer;
import com.tangosol.net.cache.ConfigurableCacheMap;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.NullImplementation;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Qualifies the unchanged-value proof and custom backup compressors.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class PartitionedCacheExpiryDeltaTest
    {
    @Test
    public void shouldRetainIdentityProofOnlyThroughExpiryDecoration()
        {
        Binary original = new Binary(new byte[] {1, 2, 3});
        Storage.EntryStatus status = status(original, original);
        status.preparePublish();
        assertTrue(status.isBackupValueUnchanged());
        assertEquals(61000L, ExternalizableHelper.decodeExpiry(status.getMergedNewValue()));
        status.setMergedNewValue(new Binary(new byte[] {9}));
        assertFalse(status.isBackupValueUnchanged());
        status.preparePublish();
        assertFalse(status.isBackupValueUnchanged());
        }

    @Test
    public void shouldRejectMissingOrEqualButDistinctBases()
        {
        Binary original = new Binary(new byte[] {1, 2, 3});
        for (Binary old : new Binary[] {null, new Binary(original.toByteArray())})
            {
            Storage.EntryStatus status = status(old, original);
            status.preparePublish();
            assertFalse(status.isBackupValueUnchanged());
            }
        Storage.EntryStatus removed = status(original, null);
        removed.preparePublish();
        assertFalse(removed.isBackupValueUnchanged());
        }

    @Test
    public void shouldInvalidateProofWhenBaseChangesOrStatusIsReused()
        {
        Binary original = new Binary(new byte[] {1, 2, 3});
        Storage.EntryStatus status = status(original, original);
        status.preparePublish();
        status.setOldValue(new Binary(new byte[] {4}));
        assertFalse(status.isBackupValueUnchanged());
        status = status(original, original);
        status.preparePublish();
        status.reset();
        assertFalse(status.isBackupValueUnchanged());
        }

    @Test
    public void shouldRetainCustomAndNullCompressorBehavior()
        {
        Binary old = new Binary(new byte[] {1, 2, 3});
        ReadBuffer next = ExternalizableHelper.encodeExpiry(old, 1000L);
        DeltaCompressor custom = mock(DeltaCompressor.class);
        when(custom.extractDelta(old, next)).thenReturn(next);
        TestService service = new TestService(custom);
        assertSame(next, service.extractDelta(old, next, true));
        verify(custom).extractDelta(old, next);
        service = new TestService(NullImplementation.getDeltaCompressor());
        assertSame(next, service.extractDelta(old, next, true));
        }

    @Test
    public void shouldRetainSubclassOverrides()
        {
        Binary old = new Binary(new byte[] {1, 2, 3});
        ReadBuffer next = ExternalizableHelper.encodeExpiry(old, 1000L);
        DecorationOnlyDeltaCompressor custom = new DecorationOnlyDeltaCompressor()
            {
            @Override
            public ReadBuffer extractDelta(ReadBuffer before, ReadBuffer after)
                {
                return after;
                }
            @Override
            public ReadBuffer extractDecorationDelta(ReadBuffer before, ReadBuffer after)
                {
                throw new AssertionError("Bypassed the configured override");
                }
            };
        assertSame(next, new TestService(custom).extractDelta(old, next, true));
        }

    @Test
    public void shouldFallBackForReplacementValuesAndMissingBases()
        {
        Binary old = new Binary(new byte[] {1, 2, 3});
        Binary next = new Binary(new byte[] {4, 5, 6});
        TestService service = new TestService(new DecorationOnlyDeltaCompressor());
        assertSame(next, service.extractDelta(old, next, false));
        assertSame(next, service.extractDelta(null, next, true));
        }

    private static Storage.EntryStatus status(Binary old, ReadBuffer next)
        {
        Storage storage = mock(Storage.class);
        PartitionedCache service = mock(PartitionedCache.class);
        when(storage.getService()).thenReturn(service);
        when(service.getClusterTime()).thenReturn(1000L);
        when(storage.getBackingConfigurableCache()).thenReturn(mock(ConfigurableCacheMap.class));
        Storage.BinaryEntry entry = mock(Storage.BinaryEntry.class);
        when(entry.getExpiry()).thenReturn(60000L);
        Storage.EntryStatus status = new Storage.EntryStatus()
            {
            @Override
            public Storage getStorage() {return storage;}
            };
        status.setBinaryEntry(entry);
        status.setOldValue(old);
        status.setMergedNewValue(next);
        status.setAnyAction(true);
        return status;
        }

    private static class TestService extends PartitionedCache
        {
        TestService(DeltaCompressor compressor) {setBackupDeltaCompressor(compressor);}
        }
    }
