/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.RequestContext;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.util.Collections;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Retry results retain exact stored versions and expose only logical values to peers.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PartitionedCacheStoredResultTest
    {
    @Test
    public void shouldRetainTheOldSnapshotUntilRetryOrTransfer()
        {
        TestCache cache = new TestCache();
        Binary expected = ExternalizableHelper.decorate(new Binary(new byte[262_145]), 17, Binary.TRUE);
        StoredValue old = ValueCompression.ENABLED.store(expected);
        assertTrue(old.isCompressed());
        cache.backup(new RequestContext(), KEY, Binary.EMPTY, old);
        assertSame(old, ((Map) cache.info.getPartitionResultMap().get(PART)).get(KEY));

        // replacement and metadata changes cannot alter the already registered result
        StoredValue replacement = ValueCompression.ENABLED.store(new Binary(new byte[1024]));
        assertNotEquals(old.binary(), replacement.binary());
        old.withExpiry(100_000);
        assertEquals(Collections.singletonMap(KEY, expected), cache.info.extractResults(KEY));
        assertSame(old, ((Map) cache.info.getPartitionResultMap().get(PART)).get(KEY));
        assertEquals(Collections.singletonMap(KEY, expected), cache.info.extractResults(PART));
        PartitionSet remaining = new PartitionSet(257); remaining.add(PART); remaining.add(8);
        assertEquals(Collections.singletonMap(KEY, expected), cache.info.extractResults(remaining));
        assertFalse(remaining.contains(PART)); assertTrue(remaining.contains(8));
        }

    @Test
    public void shouldMaterializePartitionSetResultsOnlyForRequestedKeys()
        {
        TestCache cache = new TestCache();
        StoredValue old = ValueCompression.ENABLED.store(new Binary(new byte[65_537]));
        Binary another = new Binary(new byte[] {8});
        PartitionSet both = new PartitionSet(257); both.add(PART); both.add(8);
        cache.info.mergeResults(both, Map.of(KEY, old, another, Binary.TRUE));
        assertEquals(Collections.singletonMap(KEY, old.logical()), cache.info.extractResults(PART));
        assertEquals(Collections.singletonMap(another, Binary.TRUE), cache.info.extractResults(8));
        }

    @Test
    public void shouldPreserveNullRawAndExplicitResults()
        {
        for (Object previous : new Object[] {null, Binary.TRUE, StoredValue.raw(Binary.TRUE)})
            {
            TestCache cache = new TestCache();
            cache.backup(new RequestContext(), KEY, Binary.EMPTY, previous);
            assertEquals(Collections.singletonMap(KEY, previous == null ? null : Binary.TRUE), cache.info.extractResults(KEY));
            for (Binary explicit : new Binary[] {null, Binary.FALSE})
                {
                cache.backup(new RequestContext(), KEY, explicit, previous);
                assertEquals(Collections.singletonMap(KEY, explicit), cache.info.extractResults(KEY));
                }
            }
        }

    @Test
    public void shouldSnapshotBorrowedLogicalBuffersImmediately()
        {
        TestCache cache = new TestCache();
        byte[] bytes = new byte[] {1, 2, 3};
        cache.backup(new RequestContext(), KEY, Binary.EMPTY, new com.tangosol.io.ByteArrayReadBuffer(bytes));
        bytes[0] = 99;
        assertEquals(new Binary(new byte[] {1, 2, 3}), cache.info.extractResults(KEY).get(KEY));
        }

    @Test
    public void shouldSkipRegistrationForUntrackedRequests()
        {
        TestCache cache = new TestCache();
        cache.backup(null, KEY, Binary.EMPTY, ValueCompression.ENABLED.store(new Binary(new byte[262_145])));
        assertTrue(cache.info.getPartitionResultMap().isEmpty());
        assertEquals(0, cache.registrations);
        }

    private static class TestCache extends PartitionedCache
        {
        final ResultInfo info = new ResultInfo()
            {
            @Override public PartitionedCache getService() {return TestCache.this;}
            };
        int registrations;
        @Override public int getPartitionCount() {return 257;}
        @Override public int getKeyPartition(Binary key) {return key.byteAt(0);}
        @Override protected ResultInfo ensureResultInfo(RequestContext context) {registrations++; return info;}
        void backup(RequestContext context, Binary key, Binary result, Object previous)
            {
            registerBackupResult(context, key, result, previous);
            }
        }

    private static final int PART = 7;
    private static final Binary KEY = new Binary(new byte[] {PART});
    }
