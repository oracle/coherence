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
 * Verifies explicit expiry resets independently of delta optimization.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class PartitionedCacheExpiryResetTest
    {
    @Test
    public void shouldPublishAnExplicitNeverExpireReset()
        {
        Binary original = new Binary(new byte[] {1, 2, 3});
        Storage.EntryStatus status = status(original, original);
        when(status.getStorage().getBackingMapExpiryDelay()).thenReturn(-1);
        when(status.getBinaryEntry().getExpiry()).thenReturn(-1L);
        when(status.getBinaryEntry().isExpireChanged()).thenReturn(true);
        status.preparePublish();
        assertTrue(ExternalizableHelper.isDecorated(status.getMergedNewValue(), ExternalizableHelper.DECO_EXPIRY));
        assertEquals(-1L, ExternalizableHelper.decodeExpiry(status.getMergedNewValue()));
        }

    @Test
    public void shouldResolveAnExplicitDefaultResetToNeverExpire()
        {
        Storage storage = mock(Storage.class);
        ConfigurableCacheMap map = mock(ConfigurableCacheMap.class);
        when(storage.getBackingConfigurableCache()).thenReturn(map);
        Storage.BinaryEntry entry = new Storage.BinaryEntry()
            {
            @Override
            public Storage getStorage() {return storage;}
            };
        entry.expire(0L);
        assertEquals(-1L, entry.getExpiry());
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

    }
