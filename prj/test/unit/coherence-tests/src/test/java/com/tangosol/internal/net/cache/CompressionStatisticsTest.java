/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;
import static com.tangosol.internal.net.cache.CompressionStatistics.Counter.*;
import static org.junit.Assert.*;

/** Codec accounting must not observe or retain logical values. */
public class CompressionStatisticsTest
    {
    private ValueCompression policy() {return new ValueCompression(true, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE);}

    @Test public void decisionsAndByteVolumes()
        {
        var policy = policy(); var stats = policy.getStatistics();
        var stored = policy.store(new Binary(new byte[8192]));
        byte[] random = new byte[8192]; new Random(7).nextBytes(random);
        assertFalse(policy.store(new Binary(random)).isCompressed());
        assertFalse(policy.store(new Binary(new byte[10])).isCompressed());
        assertEquals(2, stats.get(CompressionCount));
        assertEquals(1, stats.get(CompressionAcceptedCount));
        assertEquals(1, stats.get(CompressionRejectedCount));
        assertEquals(1, stats.get(CompressionSkippedCount));
        assertEquals(16384, stats.get(CompressionInputBytes));
        assertEquals(8192 + stored.binary().length(), stats.get(CompressionOutputBytes));
        for (int i = 0; i < 100; i++) stats.snapshot();
        assertEquals(0, stats.get(DecompressionCount));
        assertEquals(0, stats.get(DecompressionBlockCount));
        }

    @Test public void fullAndStreamingReadsAreSeparate()
        {
        var policy = policy(); var stats = policy.getStatistics();
        var stored = policy.store(new Binary(new byte[131072]));
        assertEquals(131072, stored.logical().length());
        assertEquals(1, stats.get(DecompressionCount));
        assertEquals(2, stats.get(DecompressionBlockCount));
        var buffer = stored.readBuffer();
        assertEquals(2, stats.get(DecompressionBlockCount));
        assertEquals(0, buffer.byteAt(0)); assertEquals(0, buffer.byteAt(1));
        assertEquals(3, stats.get(DecompressionBlockCount));
        assertEquals(0, buffer.byteAt(65536));
        assertEquals(4, stats.get(DecompressionBlockCount));
        assertEquals(1, stats.get(DecompressionCount));
        }

    @Test public void resetKeepsDeferredVersionsAndDecorations()
        {
        var policy = policy(); var stats = policy.getStatistics();
        Binary original = ExternalizableHelper.decorate(new Binary(new byte[8192]),
                ExternalizableHelper.DECO_APP_1, new Binary(new byte[]{7}));
        var stored = policy.store(original).withExpiry(123456).withPendingBackup();
        stats.reset();
        assertEquals(original, stored.withoutTransferMetadata(true).logical());
        assertEquals(0, stats.get(CompressionCount));
        assertEquals(1, stats.get(DecompressionCount));
        }

    @Test public void receivingOwnerDoesNotChargePreviousOwner()
        {
        var a = policy(); var b = policy();
        var original = a.store(new Binary(new byte[8192]));
        var map = new CompressedLocalCache(b);
        map.putStored(Binary.TRUE, original, -1L);
        assertEquals(original.logical(), map.get(Binary.TRUE));
        assertEquals(1, a.getStatistics().get(DecompressionCount));
        assertEquals(1, b.getStatistics().get(DecompressionCount));
        assertEquals(0, b.getStatistics().get(CompressionCount));
        }

    @Test public void gateReadsArePassiveAndDeferredWritesAreCounted()
        {
        var policy = policy(); var map = new CompressedLocalCache(policy);
        map.setJournalWriteGate(() -> false);
        for (int i = 0; i < 100; i++) assertFalse(map.isCompressionActive());
        map.put(Binary.TRUE, new Binary(new byte[8192]));
        assertEquals(1, policy.getStatistics().get(CompressionDeferredCount));
        assertEquals(0, policy.getStatistics().get(CompressionCount));
        assertEquals(0, policy.getStatistics().get(DecompressionCount));
        }

    @Test public void receivedFramesAndValidationFailures()
        {
        var a = policy(); var b = policy();
        var stored = a.store(new Binary(new byte[8192]));
        b.acceptWrite(stored.binary(), true);
        assertEquals(1, b.getStatistics().get(CompressionReceivedCount));
        assertEquals(0, b.getStatistics().get(CompressionCount));
        byte[] bad = stored.binary().toByteArray(); bad[12] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> b.readCompressed(new Binary(bad)));
        assertEquals(1, b.getStatistics().get(CompressionValidationFailureCount));
        var limited = new ValueCompression(true, 16384, 64, 1250, ValueCompression.MAX_DECODED_SIZE);
        assertThrows(IllegalArgumentException.class, () -> limited.acceptWrite(stored.binary(), true));
        assertEquals(1, limited.getStatistics().get(CompressionValidationFailureCount));
        assertEquals(0, limited.getStatistics().get(CompressionReceivedCount));
        }

    @Test public void parallelUpdatesAreNotLost()
        {
        var policy = policy(); var stats = policy.getStatistics();
        CompletableFuture<?>[] workers = new CompletableFuture<?>[4];
        for (int i = 0; i < workers.length; i++) workers[i] = CompletableFuture.runAsync(() ->
            {for (int j = 0; j < 100; j++) policy.store(new Binary(new byte[8192])).logical();});
        CompletableFuture.allOf(workers).join();
        assertEquals(400, stats.get(CompressionAcceptedCount));
        assertEquals(400, stats.get(DecompressionCount));
        assertEquals(400, stats.get(DecompressionBlockCount));
        }
    }
