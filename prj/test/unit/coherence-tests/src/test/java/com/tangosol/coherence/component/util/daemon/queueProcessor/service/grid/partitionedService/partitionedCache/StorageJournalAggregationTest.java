/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.QueryResult;
import com.tangosol.net.partition.ObservableSplittingBackingMap;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.security.StorageAccessAuthorizer;
import com.tangosol.persistence.journal.JournalBackingMap;
import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapIndex;
import com.tangosol.util.SimpleMapIndex;
import com.tangosol.util.Streamer;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.extractor.ReflectionExtractor;

import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Set;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Exercise the actual storage streamers with controlled changes between
 * selection, presence, forward lookup and accumulation.
 *
 * @author Aleks Seovic  2026.12.19
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StorageJournalAggregationTest
    {
    @Before
    public void setup()
        {
        when(service.getBackingMapContext()).thenReturn(mock(PartitionedCache.BackingMapContext.class));
        when(service.getInvocationContext()).thenReturn(context);
        storage.setBackingMapInternal(map);
        storage.setBackingInternalCache(map);
        storage.setPartitionAwareBackingMap(map);
        storage.setPersistentBackingMap(true);
        storage.setQueryRetries(10);
        storage.setConverterUp(value -> 11L);
        storage.getIndexExtractorMap().put(COUNTER, null);
        storage.getPartitionIndexMap(0).put(COUNTER, index);

        when(map.getPartitionMap(0)).thenReturn(journal);
        when(map.get(KEY)).thenReturn(VALUE);
        when(journal.containsKey(KEY)).thenReturn(true);
        when(index.isForwardIndexSupported()).thenReturn(true);
        when(index.get(KEY)).thenReturn(7L);
        }

    @Test
    public void shouldReuseEntryWithoutLeakingAbsenceNullOrForcedExtraction()
        {
        storage.keys = new Binary[] {KEY, MISSING, SECOND, KEY};
        when(journal.containsKey(SECOND)).thenReturn(true);
        when(index.get(SECOND)).thenReturn(null);
        Streamer stream = storage.createStreamer(MATCH, sum, PARTS);
        Storage.BinaryEntry entry = (Storage.BinaryEntry) stream.next();
        assertTrue(entry.isReadOnly());
        assertTrue(entry.isPresent());
        assertEquals(7L, entry.extract(COUNTER));
        entry.setForceExtract(true);
        assertSame(entry, stream.next());
        assertTrue(entry.isPresent());
        assertNull(entry.extract(COUNTER));
        assertSame(entry, stream.next());
        assertEquals(7L, entry.extract(COUNTER));
        assertFalse(stream.hasNext());
        verify(index, never()).get(MISSING);
        verify(map, never()).get(any());
        }

    @Test
    public void shouldNotLookUpAgainAfterSelection()
        {
        Streamer stream = storage.createStreamer(MATCH, sum, PARTS);
        assertTrue(stream.hasNext());
        storage.getVersion().submit(0);
        storage.getPartitionIndexMap(0).clear();
        storage.getVersion().commit(0);
        sum.accumulate((InvocableMap.Entry) stream.next());
        assertEquals(7L, sum.finalizeResult());
        verify(index).get(KEY);
        verify(map, never()).get(any());
        }

    @Test
    public void shouldRecheckOriginalPredicateWhenWriteIsPending()
        {
        when(index.get(KEY)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            return 7L;
            });
        Filter<Long> oldValue = n -> n == 7L;
        assertFalse(storage.createStreamer(oldValue, sum, PARTS).hasNext());
        verify(map).get(KEY);
        verify(index).get(KEY);
        }

    @Test
    public void shouldUseOneConsistentContributionWhenValueChanges()
        {
        when(journal.containsKey(KEY)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            storage.getVersion().commit(0);
            return true;
            });
        sum.accumulate(storage.createStreamer(MATCH, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        verify(map).get(KEY);
        }

    @Test
    public void shouldSkipMissingExplicitKeyAndDisableReadThrough()
        {
        sum.accumulate(storage.createStreamer(Set.of(MISSING, KEY), sum));
        assertEquals(7L, sum.finalizeResult());
        verify(context).setAllowReadThrough(false);
        verify(map, never()).get(any());
        }

    @Test
    public void shouldFallBackForMissingForwardMapping()
        {
        when(index.get(KEY)).thenReturn(MapIndex.NO_VALUE);
        sum.accumulate(storage.createStreamer(MATCH, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        verify(map).get(KEY);
        }

    @Test
    public void shouldRejectIndexRemovedDuringExplicitLookup()
        {
        when(index.get(KEY)).thenAnswer(call ->
            {
            storage.getPartitionIndexMap(0).remove(COUNTER);
            return 7L;
            });
        sum.accumulate(storage.createStreamer(Set.of(KEY), sum));
        assertEquals(11L, sum.finalizeResult());
        verify(map).get(KEY);
        }

    @Test
    public void shouldNotRetryStaleIndexDuringScan()
        {
        when(index.get(KEY)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            return 7L;
            });
        sum.accumulate(storage.createStreamer(null, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        verify(index).get(KEY);
        verify(map).get(KEY);
        }

    @Test
    public void shouldNotProbePresenceForAnUncoveredScan()
        {
        storage.getIndexExtractorMap().clear();
        storage.getPartitionIndexMap(0).clear();
        sum.accumulate(storage.createStreamer(null, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldNotDeferAResidualFilter()
        {
        storage.remaining = MATCH;
        assertTrue(storage.createStreamer(MATCH, sum, PARTS).hasNext());
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldLoadForReadSideEffects()
        {
        storage.setExpirySliding(true);
        assertTrue(storage.createStreamer(MATCH, sum, PARTS).hasNext());
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldLoadForPartialIndex()
        {
        when(index.isPartial()).thenReturn(true);
        assertTrue(storage.createStreamer(MATCH, sum, PARTS).hasNext());
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldLoadForUnknownPartitionMap()
        {
        when(map.getPartitionMap(0)).thenReturn(new HashMap<>());
        assertTrue(storage.createStreamer(MATCH, sum, PARTS).hasNext());
        verify(map).get(KEY);
        verify(index, never()).get(any());
        }

    @Test
    public void shouldLoadForRetainingConsumersAndPreserveAbsentEntries()
        {
        InvocableMap.StreamingAggregator agent = mock(InvocableMap.StreamingAggregator.class);
        when(agent.isRetainsEntries()).thenReturn(true);
        Streamer stream = storage.createStreamer(Set.of(KEY, MISSING), agent);
        Storage.BinaryEntry first  = (Storage.BinaryEntry) stream.next();
        Storage.BinaryEntry second = (Storage.BinaryEntry) stream.next();
        assertNotSame(first, second);
        assertNotEquals(first.getBinaryKey(), second.getBinaryKey());
        verify(map).get(KEY);
        verify(map).get(MISSING);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldNotAssumeLongSumSubclassOnlyExtracts()
        {
        LongSum custom = new LongSum(COUNTER) {};
        assertTrue(storage.createStreamer(MATCH, custom, PARTS).hasNext());
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    @Test
    public void shouldPreserveAuthorizationEvenForAnIndexHit()
        {
        StorageAccessAuthorizer authorizer = mock(StorageAccessAuthorizer.class);
        storage.setAccessAuthorizer(authorizer);
        when(context.getAccessReason()).thenReturn(1);
        doThrow(new SecurityException("denied")).when(authorizer).checkRead(any(), isNull(), eq(1));
        Streamer stream = storage.createStreamer(MATCH, sum, PARTS);
        assertThrows(SecurityException.class, () -> sum.accumulate(stream));
        verify(map).get(KEY);
        verify(journal, never()).containsKey(any());
        }

    private class TestStorage
            extends Storage
        {
        @Override
        public void onInit()
            {
            }

        @Override
        public boolean isPotentiallyEvicting()
            {
            return true;
            }

        @Override
        public PartitionedCache get_Parent()
            {
            return service;
            }

        @Override
        public QueryResult query(Filter filter, int nType, PartitionSet parts, long cTimeout)
            {
            return new QueryResult(parts, keys, keys.length, remaining);
            }

        @Override
        public Object[] collectKeys(int nPart, Object[] reuse)
            {
            return keys;
            }

        private Filter remaining;
        private Binary[] keys = {KEY};
        }

    private static final Binary KEY     = new Binary(new byte[] {1});
    private static final Binary MISSING = new Binary(new byte[] {2});
    private static final Binary SECOND  = new Binary(new byte[] {3});
    private static final Binary VALUE   = new Binary(new byte[] {4});
    private static final PartitionSet PARTS = new PartitionSet(1, 0);
    private static final ValueExtractor COUNTER = new ReflectionExtractor<>("longValue");
    private static final Filter<Long> MATCH = n -> n > 0;

    private final PartitionedCache service = mock(PartitionedCache.class);
    private final PartitionedCache.InvocationContext context = mock(PartitionedCache.InvocationContext.class);
    private final TestStorage storage = new TestStorage();
    private final ObservableSplittingBackingMap map = mock(ObservableSplittingBackingMap.class);
    private final JournalBackingMap journal = mock(JournalBackingMap.class);
    private final SimpleMapIndex index = mock(SimpleMapIndex.class);
    private final LongSum sum = new LongSum(COUNTER);
    }
