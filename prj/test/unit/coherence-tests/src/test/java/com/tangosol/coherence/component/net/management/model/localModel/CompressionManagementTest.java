/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.net.management.model.localModel;

import com.tangosol.coherence.component.manageable.modelAdapter.StorageManagerMBean;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;
import com.tangosol.internal.net.MessageComponent;
import com.tangosol.internal.net.cache.CompressionStatistics;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.util.VersionHelper;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.WrapperBufferInput;
import com.tangosol.io.WrapperBufferOutput;
import com.tangosol.util.Binary;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntPredicate;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

/** Local getters and versioned remote snapshots are passive and read-only. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class CompressionManagementTest
    {
    @Test public void liveCollectionIsPassiveAndResetDelegates()
        {
        var policy = policy(); var storage = storage(policy); var model = new StorageManagerModel();
        model.set_Storage(storage); policy.store(new Binary(new byte[8192]));
        for (int i = 0; i < 100; i++)
            {
            assertEquals("Active", model.getCompressionState());
            assertEquals(1, model.getCompressionCount());
            assertEquals(8192, model.getCompressionInputBytes());
            assertTrue(model.getCompressionSavings() > 0.9);
            }
        assertEquals(0, model.getDecompressionCount());
        assertEquals(0, model.getDecompressionBlockCount());
        model.resetStatistics(); verify(storage).resetStats();
        }

    @Test public void allAttributesAreReadOnlyAndExportable()
        {
        Map attributes = new Exposed().attributes();
        for (var counter : CompressionStatistics.Counter.values())
            {
            Object[] info = (Object[]) attributes.get(counter.name());
            assertNotNull(counter.name(), info); assertNull(info[2]);
            assertTrue(info[4].toString().contains("metrics.value=_default"));
            }
        assertNotNull(attributes.get("CompressionState"));
        assertNotNull(attributes.get("CompressionSavings"));
        }

    @Test public void currentSnapshotsRoundTrip() throws Exception
        {
        roundTrip(VersionHelper.encodeVersion(27, 1, 0, 0, 0), true);
        roundTrip(VersionHelper.encodeVersion(27, 1, 0), true);
        // CE members can also advertise the 15.0.0 manifest prefix
        roundTrip(VersionHelper.encodeVersion(15, 0, 0, 27, 0), true);
        }

    @Test public void olderSnapshotsKeepTheirOriginalBoundary() throws Exception
        {
        roundTrip(VersionHelper.encodeVersion(26, 1, 0, 0, 0), false);
        roundTrip(VersionHelper.encodeVersion(26, 10, 0), false);
        roundTrip(VersionHelper.encodeVersion(15, 0, 0, 26, 32), false);
        roundTrip(VersionHelper.encodeVersion(15, 1, 1, 0, 7), false);
        }

    private void roundTrip(int version, boolean compatible) throws Exception
        {
        var policy = policy(); policy.store(new Binary(new byte[8192]));
        var model = new StorageManagerModel()
            {
            public boolean isMaterializationCacheEnabled() {return true;}
            public String getMaterializationCachePopulation() {return "eager";}
            public long getMaterializationCacheHits() {return 42L;}
            };
        model.set_Storage(storage(policy));
        MessageComponent message = mock(MessageComponent.class);
        when(message.isSenderCompatible(any(IntPredicate.class)))
                .thenAnswer(i -> i.<IntPredicate>getArgument(0).test(version));
        when(message.isRecipientCompatible(any(IntPredicate.class)))
                .thenAnswer(i -> i.<IntPredicate>getArgument(0).test(version));
        // the legacy fields use fixed-version overloads; both ends must agree
        when(message.isSenderCompatible(anyInt(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(true);
        when(message.isRecipientCompatible(anyInt(), anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(true);
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(2048);
        var out = new WrapperBufferOutput.VersionAwareBufferOutput(buffer.getBufferOutput(), message);
        model.writeExternal(out); out.writeInt(0x12345678);
        var in = new WrapperBufferInput.VersionAwareBufferInput(buffer.getReadBuffer().getBufferInput(), null, message);
        var copy = new StorageManagerModel(); copy.readExternal(in);
        assertEquals(0x12345678, in.readInt()); assertEquals(0, in.available());
        Map snapshot = copy.get_SnapshotMap();
        if (compatible)
            {
            assertEquals(true, snapshot.get("MaterializationCacheEnabled"));
            assertEquals("eager", snapshot.get("MaterializationCachePopulation"));
            assertEquals(42L, snapshot.get("MaterializationCacheHits"));
            }
        else
            {
            assertFalse(snapshot.containsKey("MaterializationCacheEnabled"));
            }
        assertEquals(compatible ? "Active" : "Unavailable", snapshot.get("CompressionState"));
        assertEquals(compatible ? 1L : 0L, snapshot.get("CompressionCount"));
        assertEquals(compatible ? 8192L : 0L, snapshot.get("CompressionInputBytes"));
        assertEquals(0, policy.getStatistics().get(CompressionStatistics.Counter.DecompressionCount));
        }

    private ValueCompression policy()
        {return new ValueCompression(true, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE);}

    private Storage storage(ValueCompression policy)
        {
        Storage storage = mock(Storage.class, i ->
            {
            Class<?> type = i.getMethod().getReturnType();
            if (type == AtomicLong.class) return new AtomicLong();
            if (Map.class.isAssignableFrom(type)) return Map.of();
            if (Set.class.isAssignableFrom(type)) return Set.of();
            return RETURNS_DEFAULTS.answer(i);
            });
        when(storage.getCompressionStatistics()).thenReturn(policy.getStatistics());
        when(storage.getCompressionState()).thenReturn("Active");
        return storage;
        }

    private static class Exposed extends StorageManagerMBean
        {Map attributes() {return get_PropertyInfo();}}
    }
