/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.oracle.coherence.common.util.MemorySize;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.internal.util.QueryResult;
import com.tangosol.internal.util.processor.CacheProcessors;
import com.tangosol.io.ReadBuffer;
import com.tangosol.net.partition.ObservableSplittingBackingMap;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.persistence.journal.JournalBackingMap;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filter;
import com.tangosol.util.Processors;
import com.tangosol.util.SimpleMapIndex;
import com.tangosol.util.Streamer;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.LongSum;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AndFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.LessFilter;

import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import static com.tangosol.util.ExternalizableHelper.toBinary;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Read and consistency boundaries for residual queries over journal primaries.
 *
 * @author Aleks Seovic  2026.12.19
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StorageJournalQueryTest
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
        storage.setConverterUp(value -> ExternalizableHelper.fromBinary((Binary) value));
        storage.getIndexExtractorMap().put(BUCKET, null);
        when(map.getPartitionMap(0)).thenReturn(journal);
        when(map.containsKey(FIRST)).thenReturn(true);
        when(map.containsKey(SECOND)).thenReturn(true);
        when(map.get(FIRST)).thenReturn(VALUE);
        when(map.get(SECOND)).thenReturn(toBinary(22L));
        }

    @Test
    public void shouldPreserveLazyJournalAndIndexedProjections()
        {
        assertFalse(storage.canInvokeDirectly(Processors.extract(COUNTER), PARTS));
        assertFalse(storage.canInvokeDirectly(CacheProcessors.nop(), PARTS));
        assertFalse(storage.canInvokeDirectly(CacheProcessors.remove(), PARTS));
        verify(map, never()).get(any());

        storage.setPersistentBackingMap(false);
        storage.setBackingMapInternal(new com.tangosol.util.ObservableHashMap());
        storage.getPartitionIndexMap(0).put(BUCKET, mock(SimpleMapIndex.class));
        assertTrue(storage.canInvokeDirectly(Processors.extract(COUNTER), PARTS));
        assertFalse(storage.canInvokeDirectly(Processors.extract(BUCKET), PARTS));
        assertTrue(storage.canInvokeDirectly(CacheProcessors.get(), PARTS));

        storage.getPartitionIndexMap(0).put(IdentityExtractor.INSTANCE, mock(SimpleMapIndex.class));
        assertFalse(storage.canInvokeDirectly(Processors.extract(COUNTER), PARTS));
        assertFalse(storage.canInvokeDirectly(CacheProcessors.get(), PARTS));
        assertFalse(storage.canInvokeDirectly(CacheProcessors.getOrDefault(), PARTS));
        assertTrue(storage.canInvokeDirectly(CacheProcessors.binaryGet(), PARTS));
        }

    @Test
    public void shouldCaptureJournalPayloadOnlyOnceForReadOnlyInvocation()
        {
        PersistentStore<ReadBuffer> store = mock(PersistentStore.class);
        JournalBackingMap backing = new JournalBackingMap();
        backing.setStore(store);
        backing.setExtentId(11L);
        when(store.isOpen()).thenReturn(true);
        when(store.containsExtent(11L)).thenReturn(true);
        when(store.load(11L, FIRST)).thenReturn(VALUE);
        when(store.load(11L, SECOND)).thenReturn(toBinary(22L));
        when(map.getPartitionMap(0)).thenReturn(backing);

        storage.remaining = KEY_RANGE;
        QueryResult result = storage.query(KEY_RANGE, Storage.QUERY_READ_ONLY_INVOKE, PARTS, 0);
        assertEquals(1, result.getCount());
        Storage.BinaryEntry entry = (Storage.BinaryEntry) result.getResults()[0];
        assertTrue(entry.isReadOnly());
        assertEquals(11L, entry.getValue());
        assertEquals(11L, entry.getOriginalValue());
        assertSame(VALUE, entry.getBinaryValue());
        assertSame(VALUE, entry.getOriginalBinaryValue());
        verify(store).load(11L, FIRST);
        verify(store, never()).load(11L, SECOND);

        // A covered index yields keys with no residual. The callback
        // still needs one stable observation for each selected key.
        clearInvocations(store);
        storage.remaining = null;
        result = storage.query(new LessFilter<>(COUNTER, 30L), Storage.QUERY_READ_ONLY_INVOKE, PARTS, 0);
        assertEquals(2, result.getCount());
        verify(store).load(11L, FIRST);
        verify(store).load(11L, SECOND);
        verify(context, never()).lockEntry(any(), any(Binary.class), anyBoolean());
        }

    @Test
    public void shouldRecheckSuspectIndexedSelectionOnCapturedBytes()
        {
        PersistentStore<ReadBuffer> store = mock(PersistentStore.class);
        JournalBackingMap backing = new JournalBackingMap();
        backing.setStore(store);
        backing.setExtentId(11L);
        when(store.isOpen()).thenReturn(true);
        when(store.containsExtent(11L)).thenReturn(true);
        when(map.getPartitionMap(0)).thenReturn(backing);
        when(store.load(11L, FIRST)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            return toBinary(77L); // the previously matching value was replaced
            });
        when(store.load(11L, SECOND)).thenReturn(toBinary(12L));
        storage.remaining = null;

        QueryResult result = storage.query(new LessFilter<>(COUNTER, 20L),
                Storage.QUERY_READ_ONLY_INVOKE, PARTS, 0);
        assertEquals(1, result.getCount());
        Storage.BinaryEntry entry = (Storage.BinaryEntry) result.getResults()[0];
        assertEquals(SECOND, entry.getBinaryKey());
        assertEquals(12L, entry.getValue());
        verify(store).load(11L, FIRST);
        verify(store).load(11L, SECOND);
        verify(context, never()).lockEntry(any(), any(Binary.class), anyBoolean());
        }

    @Test
    public void shouldFilterKeysWithoutFetchingPayloads()
        {
        Object[] keys = {SECOND, toBinary(0), FIRST};
        assertEquals(1, storage.createQueryResult(KEY_RANGE, KEY_RANGE, keys, Storage.QUERY_KEYS, PARTS, -1));
        assertEquals(FIRST, keys[0]);
        verify(map, never()).get(any());
        }

    @Test
    public void shouldReuseOneDecoratedValueForOriginalExpirySizeAndResponse()
        {
        Binary decorated = ExternalizableHelper.encodeExpiry(VALUE, 12345L).toBinary();
        when(map.get(FIRST)).thenReturn(decorated, toBinary(33L));
        Object[] keys = {SECOND, FIRST};
        assertEquals(1, storage.createQueryResult(KEY_RANGE, KEY_RANGE, keys, Storage.QUERY_ENTRIES, PARTS, 0));
        Storage.BinaryEntry entry = (Storage.BinaryEntry) keys[0];
        assertTrue(entry.isReadOnly());
        assertEquals(FIRST, entry.getBinaryKey());
        assertEquals(12345L, entry.getExpiry());
        assertSame(decorated, entry.getOriginalBinaryValue());
        QueryResult result = new QueryResult(PARTS, keys, 1);
        long size = result.getSize();
        assertTrue(size > 0);
        QueryResult merged = new QueryResult(new QueryResult[] {result});
        assertSame(result, merged.split(new MemorySize(1L))[0]);
        assertEquals(size, result.getSize());
        assertSame(decorated, PartitionedCache.QueryResponse.extractBinaryValue(entry));
        assertSame(decorated, PartitionedCache.QueryResponse.ensureSimpleEntry(entry).getValue());
        verify(map).get(FIRST);
        verify(map, never()).get(SECOND);
        }

    @Test
    public void shouldSkipAKeyRemovedBetweenPresenceAndFetch()
        {
        when(map.get(FIRST)).thenReturn(null);
        assertEquals(0, storage.createQueryResult(KEY_RANGE, KEY_RANGE, new Object[] {FIRST},
                Storage.QUERY_ENTRIES, PARTS, 0));
        InOrder reads = inOrder(map);
        reads.verify(map).containsKey(FIRST);
        reads.verify(map).get(FIRST);
        }

    @Test
    public void shouldRecheckOriginalFilterAgainstFetchedBytes()
        {
        Filter original = new AndFilter(KEY_RANGE, new EqualsFilter<>(COUNTER, 7L));
        assertEquals(0, storage.createQueryResult(KEY_RANGE, original, new Object[] {FIRST},
                Storage.QUERY_ENTRIES, PARTS, 0));
        verify(map).get(FIRST);
        }

    @Test
    public void shouldNotReturnNewBytesUsingAnOldIndexBeforeEventSubmission()
        {
        Filter bucket = new EqualsFilter<>(BUCKET, 7);
        SimpleMapIndex index = mock(SimpleMapIndex.class);
        storage.getPartitionIndexMap(0).put(BUCKET, index);
        when(index.get(FIRST)).thenReturn(7);
        when(map.get(FIRST)).thenAnswer(call ->
            {
            // The put is visible but its backing-map event has not run yet.
            storage.getEntryStatusMap().put(FIRST, mock(Storage.EntryStatus.class));
            return VALUE;
            });

        assertEquals(0, storage.createQueryResult(bucket, new Object[] {FIRST},
                Storage.QUERY_ENTRIES, PARTS, 0));
        assertEquals(0, storage.createQueryResult(KEY_RANGE, new AndFilter(bucket, KEY_RANGE),
                new Object[] {FIRST}, Storage.QUERY_ENTRIES, PARTS, 0));
        assertEquals(0, storage.getVersion().getSubmittedVersion());
        verify(map, times(2)).get(FIRST);
        }

    @Test
    public void shouldRecheckTheOriginalPredicateDuringACoveredWrite()
        {
        storage.remaining = KEY_RANGE;
        SimpleMapIndex index = mock(SimpleMapIndex.class);
        storage.getIndexExtractorMap().put(COUNTER, null);
        storage.getPartitionIndexMap(0).put(COUNTER, index);
        when(index.isForwardIndexSupported()).thenReturn(true);
        when(journal.containsKey(FIRST)).thenReturn(true);
        when(index.get(FIRST)).thenAnswer(call ->
            {
            storage.getEntryStatusMap().put(FIRST, mock(Storage.EntryStatus.class));
            return -1L;
            });

        Filter filter = new AndFilter(new EqualsFilter<>(BUCKET, 7), KEY_RANGE);
        assertFalse(storage.createStreamer(filter, new LongSum(COUNTER), PARTS).hasNext());
        assertEquals(0, storage.getVersion().getSubmittedVersion());
        verify(map).get(FIRST);
        verify(index).get(FIRST);
        }

    @Test
    public void shouldDiscardStaleEntryWhenUpdateCommitsDuringFetch()
        {
        Filter original = new AndFilter(KEY_RANGE, new EqualsFilter<>(COUNTER, 11L));
        when(map.get(FIRST)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            storage.getVersion().commit(0);
            return VALUE;
            }).thenReturn(toBinary(22L));
        assertEquals(0, storage.createQueryResult(KEY_RANGE, original, new Object[] {FIRST},
                Storage.QUERY_ENTRIES, PARTS, 0));
        assertEquals(1L, storage.getStatsQueryContentionCount().get());
        verify(map, times(2)).get(FIRST);
        }

    @Test
    public void shouldSeedOriginalOnFullyIndexedEntryResponses()
        {
        Object[] keys = {FIRST};
        assertEquals(1, storage.createQueryResult(null, keys, Storage.QUERY_ENTRIES, PARTS, 0));
        Storage.BinaryEntry entry = (Storage.BinaryEntry) keys[0];
        assertSame(VALUE, entry.getBinaryValue());
        assertSame(VALUE, entry.getOriginalBinaryValue());
        verify(map).get(FIRST);
        }

    @Test
    public void shouldNotDeferOnUnknownMap()
        {
        when(map.getPartitionMap(0)).thenReturn(null);
        assertEquals(1, storage.createQueryResult(KEY_RANGE, KEY_RANGE, new Object[] {FIRST},
                Storage.QUERY_KEYS, PARTS, -1));
        verify(map).get(FIRST);
        verify(map, never()).containsKey(any());
        }

    @Test
    public void shouldNotDeferWithSlidingExpiry()
        {
        storage.setExpirySliding(true);
        assertEquals(1, storage.createQueryResult(KEY_RANGE, KEY_RANGE, new Object[] {FIRST},
                Storage.QUERY_KEYS, PARTS, -1));
        verify(map).get(FIRST);
        verify(map, never()).containsKey(any());
        }

    @Test
    public void shouldKeepCustomComparisonsEagerAndPropagateFailures()
        {
        Filter custom = new LessFilter<Integer, Integer>(new KeyExtractor<>(), 2)
            {
            @Override
            public boolean evaluateEntry(java.util.Map.Entry entry)
                {
                Storage.BinaryEntry binary = (Storage.BinaryEntry) entry;
                assertSame(VALUE, binary.getBinaryValue());
                assertSame(VALUE, binary.getOriginalBinaryValue());
                throw new IllegalArgumentException("failed predicate");
                }
            };
        assertThrows(IllegalArgumentException.class, () -> storage.createQueryResult(custom, custom,
                new Object[] {FIRST}, Storage.QUERY_KEYS, PARTS, -1));
        verify(map).get(FIRST);
        verify(map, never()).containsKey(any());
        }

    @Test
    public void shouldKeepInvokePreselectionEagerAndReadAgainUnderLock()
        {
        Storage.EntryStatus status = mock(Storage.EntryStatus.class);
        Storage.BinaryEntry entry = storage.instantiateBinaryEntry(FIRST, null, false);
        when(context.lockEntry(storage, FIRST, false)).thenReturn(status);
        when(status.getBinaryEntry()).thenReturn(entry);
        when(map.get(FIRST)).thenReturn(VALUE, toBinary(22L));

        Object[] keys = {FIRST};
        assertEquals(1, storage.createQueryResult(KEY_RANGE, KEY_RANGE, keys, Storage.QUERY_KEYS, PARTS, 0));
        assertEquals(0, storage.createQueryResult(new EqualsFilter<>(COUNTER, 11L), keys,
                Storage.QUERY_INVOKE, PARTS, 0));
        InOrder order = inOrder(map, context);
        order.verify(map).get(FIRST);
        order.verify(context).lockEntry(storage, FIRST, false);
        order.verify(map).get(FIRST);
        verify(map, never()).containsKey(any());
        }

    @Test
    public void shouldFilterAndAccumulateTheSameLoadedEntry()
        {
        storage.remaining = new LessFilter<>(COUNTER, 20L);
        Filter filter = new AndFilter(new EqualsFilter<>(BUCKET, 11), storage.remaining);
        LongSum sum = new LongSum(COUNTER);
        Streamer stream = storage.createStreamer(filter, sum, PARTS);
        assertFalse(stream.isSized());
        sum.accumulate(stream);
        assertEquals(11L, sum.finalizeResult());
        assertFalse(stream.hasNext());
        verify(map).get(FIRST);
        verify(map).get(SECOND);
        verify(map, never()).containsKey(any());
        assertEquals(1, storage.calls);
        assertEquals(2, storage.scanned);
        assertEquals(1, storage.matched);
        }

    @Test
    public void shouldKeepCustomSumExtractorOnOrdinaryQueryPath()
        {
        storage.remaining = new LessFilter<>(COUNTER, 20L);
        LongSum sum = new LongSum(new ReflectionExtractor<Long, Long>("longValue") {});
        sum.accumulate(storage.createStreamer(storage.remaining, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        // the ordinary path first selects keys, then loads the survivor again
        verify(map, times(2)).get(FIRST);
        verify(map).get(SECOND);
        }

    @Test
    public void shouldCoverSumAfterKeyReduction()
        {
        storage.remaining = KEY_RANGE;
        SimpleMapIndex index = mock(SimpleMapIndex.class);
        storage.getIndexExtractorMap().put(COUNTER, null);
        storage.getPartitionIndexMap(0).put(COUNTER, index);
        when(index.isForwardIndexSupported()).thenReturn(true);
        when(index.get(FIRST)).thenReturn(11L);
        when(journal.containsKey(FIRST)).thenReturn(true);
        LongSum sum = new LongSum(COUNTER);
        sum.accumulate(storage.createStreamer(KEY_RANGE, sum, PARTS));
        assertEquals(11L, sum.finalizeResult());
        verify(map, never()).get(any());
        verify(index).get(FIRST);
        verify(index, never()).get(SECOND);
        }

    @Test
    public void shouldApplyEachPartitionsOwnResidualAndReportStatisticsOnce()
        {
        when(map.getPartitionMap(1)).thenReturn(mock(JournalBackingMap.class));
        PartitionSet parts = new PartitionSet(2, 0);
        parts.add(1);
        storage.remaining = KEY_RANGE;
        LongSum sum = new LongSum(COUNTER);
        Filter filter = new AndFilter(KEY_RANGE, new LessFilter<>(COUNTER, 20L));
        sum.accumulate(storage.createStreamer(filter, sum, parts));
        assertEquals(11L, sum.finalizeResult());
        verify(map).containsKey(FIRST);
        verify(map, never()).containsKey(SECOND);
        verify(map).get(FIRST);
        verify(map).get(SECOND);
        assertEquals(1, storage.calls);
        assertEquals(2, storage.scanned);
        assertEquals(1, storage.matched);
        }

    @Test
    public void shouldRecheckSuspectSelectionBeforeContributing()
        {
        storage.remaining = KEY_RANGE;
        Filter filter = new AndFilter(new EqualsFilter<>(BUCKET, 7), KEY_RANGE);
        when(map.get(FIRST)).thenAnswer(call ->
            {
            storage.getVersion().submit(0);
            return VALUE;
            });
        Streamer stream = storage.createStreamer(filter, new LongSum(COUNTER), PARTS);
        assertFalse(stream.hasNext());
        verify(map).get(FIRST);
        verify(map, never()).get(SECOND);
        assertEquals(0, storage.matched);
        }

    private class TestStorage
            extends Storage
        {
        @Override
        public void onInit()
            {
            }

        @Override
        public PartitionedCache get_Parent()
            {
            return service;
            }

        @Override
        public boolean isPotentiallyEvicting()
            {
            return true;
            }

        @Override
        public int calculateSize(PartitionSet parts, boolean strict)
            {
            return 2;
            }

        @Override
        protected QueryResult applyIndex(Filter filter, PartitionSet parts)
            {
            if (parts.getPartitionCount() == 2)
                {
                return parts.first() == 0
                        ? new QueryResult(parts, new Object[] {FIRST}, 1, KEY_RANGE)
                        : new QueryResult(parts, new Object[] {SECOND}, 1, new LessFilter<>(COUNTER, 20L));
                }
            return new QueryResult(parts, new Object[] {FIRST, SECOND}, 2, remaining);
            }

        @Override
        protected void updateQueryStatistics(Filter filter, boolean optimized, long start,
                int total, int count, int results, int type, PartitionSet parts)
            {
            ++calls;
            scanned = count;
            matched = results;
            }

        private Filter remaining;
        private int calls;
        private int scanned;
        private int matched;
        }

    private static final PartitionSet PARTS = new PartitionSet(1, 0);
    private static final Binary FIRST  = toBinary(1);
    private static final Binary SECOND = toBinary(2);
    private static final Binary VALUE  = toBinary(11L);
    private static final Filter KEY_RANGE = new LessFilter<>(new KeyExtractor<>(), 2);
    private static final ValueExtractor<Long, Long> COUNTER = new ReflectionExtractor<>("longValue");
    private static final ValueExtractor<Long, Integer> BUCKET = new ReflectionExtractor<>("intValue");

    private final PartitionedCache service = mock(PartitionedCache.class);
    private final PartitionedCache.InvocationContext context = mock(PartitionedCache.InvocationContext.class);
    private final TestStorage storage = new TestStorage();
    private final ObservableSplittingBackingMap map = mock(ObservableSplittingBackingMap.class);
    private final JournalBackingMap journal = mock(JournalBackingMap.class);
    }
