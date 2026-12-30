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
import com.tangosol.util.Copyable;
import com.tangosol.util.ValueCopier;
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

import java.util.Map;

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
@org.junit.runner.RunWith(org.junit.runners.Parameterized.class)
public class StorageJournalQueryTest
    {
    @org.junit.runners.Parameterized.Parameters(name = "local-map={0}")
    public static java.util.List<Object[]> heapImplementations()
        {
        return java.util.List.of(new Object[]{false}, new Object[]{true});
        }

    @org.junit.runners.Parameterized.Parameter
    public boolean localMap;

    private com.tangosol.util.ObservableMap<Binary, Binary> newHeap()
        {
        return localMap ? new com.tangosol.internal.util.LocalMap() : new com.tangosol.util.ObservableHashMap<>();
        }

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

    private void enable(boolean immutable, ValueCopier copier)
        {
        try
            {
            var method = Storage.class.getDeclaredMethod("enableMaterialization", boolean.class, ValueCopier.class,
                    com.tangosol.internal.util.Materializations.Budget.class, boolean.class);
            method.setAccessible(true);
            method.invoke(storage, immutable, copier, null, false);
            }
        catch (java.lang.reflect.InvocationTargetException e)
            {
            throw (RuntimeException) e.getCause();
            }
        catch (ReflectiveOperationException e)
            {
            throw new AssertionError(e);
            }
        }

    @Test
    public void coldCaptureWaitsForInvalidationAndCommit() throws Exception
        {
        var heap = newHeap();
        heap.put(FIRST, VALUE);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var observer = new com.tangosol.internal.util.MaterializationObserver()
            {
            public void invalidate(Binary key)
                {
                entered.countDown();
                try
                    {
                    assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    }
                catch (InterruptedException e)
                    {
                    throw new AssertionError(e);
                    }
                }
            public void retire() {}
            public boolean retired() { return false; }
            };
        if (heap instanceof com.tangosol.internal.util.LocalMap local)
            local.observeMaterializations(observer);
        else
            ((com.tangosol.util.ObservableHashMap<Binary, Binary>) heap).observeMaterializations(observer);
        var writer = new java.util.concurrent.FutureTask<>(() -> heap.put(FIRST, toBinary(22L)));
        Thread.ofPlatform().daemon().start(writer);
        var capture = Storage.class.getDeclaredMethod("readMaterializationValue", Map.class, Binary.class);
        capture.setAccessible(true);
        var reader = new java.util.concurrent.FutureTask<>(() -> (Binary) capture.invoke(null, heap, FIRST));
        Thread thread = Thread.ofPlatform().daemon().unstarted(reader);
        try
            {
            assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            thread.start();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.BLOCKED
                    && System.nanoTime() < deadline)
                {
                assertFalse(reader.isDone());
                Thread.yield();
                }
            assertFalse(reader.isDone());
            assertTrue(thread.getState() == Thread.State.WAITING || thread.getState() == Thread.State.BLOCKED);
            }
        finally
            {
            release.countDown();
            }
        writer.get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(toBinary(22L), reader.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }

    @Test
    public void rejectExistingAcceleratorBeforeStartingRetention()
        {
        var accelerator = new com.tangosol.util.extractor.DeserializationAccelerator();
        storage.getIndexExtractorMap().put(accelerator, null);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> enable(false, null));
        assertTrue(error.getMessage().contains("materialization-cache"));
        assertTrue(storage.getIndexExtractorMap().containsKey(accelerator));
        }

    private com.tangosol.util.ObservableMap<Binary, Binary> enableHeap()
        {
        var heap = newHeap();
        heap.put(FIRST, VALUE);
        storage.setBackingMapInternal(heap);
        storage.setBackingInternalCache(heap);
        storage.setPersistentBackingMap(false);
        storage.getIndexExtractorMap().clear();
        when(service.getPartitionCount()).thenReturn(1);
        when(service.isPrimaryOwner(0)).thenReturn(true);
        enable(false, null);
        return heap;
        }

    @Test
    public void checkAuthorizationOnReadySnapshots()
        {
        var heap = enableHeap();
        assertEquals(11L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        var first = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        var next  = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        var authorizer = mock(com.tangosol.net.security.StorageAccessAuthorizer.class);
        int reason = com.tangosol.net.security.StorageAccessAuthorizer.REASON_GET;
        when(context.getAccessReason()).thenReturn(reason);
        doThrow(new SecurityException("denied")).when(authorizer).checkRead(any(), isNull(), eq(reason));
        storage.setAccessAuthorizer(authorizer);
        assertThrows(SecurityException.class, first::getValue);
        assertThrows(SecurityException.class, next::getOriginalValue);
        verify(authorizer, times(2)).checkRead(any(), isNull(), eq(reason));
        assertEquals(0L, storage.getMaterializationCache().statistics().hits.sum());
        }

    @Test
    public void shouldNotReserveForDiscardedBulkEntriesOrAttachANewerVersion()
        {
        var heap = enableHeap();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        storage.setConverterUp(value ->
            {
            calls.incrementAndGet();
            return ExternalizableHelper.fromBinary((Binary) value);
            });
        for (int i = 2; i < 2050; i++)
            {
            Binary key = toBinary(i);
            heap.put(key, VALUE);
            storage.snapshotReadOnlyEntry(key, heap);
            }
        var delayed = storage.snapshotReadOnlyEntry(FIRST, heap);
        heap.put(FIRST, toBinary(22L));
        var newer = storage.snapshotReadOnlyEntry(FIRST, heap);
        assertEquals(22L, newer.getOriginalValue());
        assertEquals(22L, newer.getValue());
        assertEquals(VALUE, delayed.getOriginalBinaryValue());
        assertEquals(11L, delayed.getValue());
        assertEquals(11L, delayed.getOriginalValue());
        var hit = storage.snapshotReadOnlyEntry(FIRST, heap);
        heap.put(FIRST, toBinary(33L));
        assertEquals(22L, hit.getValue());
        assertEquals(toBinary(22L), hit.getBinaryValue());
        assertEquals(2, calls.get());
        hit.reset(FIRST, VALUE);
        assertEquals(11L, hit.getValue());
        assertEquals(33L, storage.snapshotReadOnlyEntry(FIRST, heap).getValue());
        assertEquals(4, calls.get());
        }

    @Test
    public void shouldKeepExpiryAndIdentityIndexOnPrivatePath()
        {
        var heap = enableHeap();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        storage.setConverterUp(value ->
            {
            calls.incrementAndGet();
            return 11L;
            });
        Binary decorated = ExternalizableHelper.encodeExpiry(VALUE, 12345L).toBinary();
        if (localMap)
            {
            assertThrows(IllegalArgumentException.class, () -> heap.put(FIRST, decorated));
            }
        else
            {
            heap.put(FIRST, decorated);
            }
        for (int i = 0; i < (localMap ? 0 : 2); i++)
            {
            var entry = storage.snapshotReadOnlyEntry(FIRST, heap);
            assertSame(decorated, entry.getBinaryValue());
            assertEquals(12345L, entry.getExpiry());
            assertEquals(11L, entry.getValue());
            }
        heap.put(FIRST, VALUE);
        storage.snapshotReadOnlyEntry(FIRST, heap).getValue();
        storage.snapshotReadOnlyEntry(FIRST, heap).getValue();
        assertEquals(localMap ? 1 : 3, calls.get());
        storage.getIndexExtractorMap().put(IdentityExtractor.INSTANCE, null);
        storage.getPartitionIndexMap(0).put(IdentityExtractor.INSTANCE, mock(SimpleMapIndex.class));
        assertEquals(11L, storage.snapshotReadOnlyEntry(FIRST, heap).getValue());
        assertEquals(localMap ? 1 : 3, calls.get());
        }

    @Test
    public void shouldKeepWorkingCopiesAndOriginalsSeparate()
        {
        var heap = enableHeap();
        storage.setConverterUp(ignored -> new Graph(11));
        for (int mode = 0; mode < 5; mode++)
            {
            ValueCopier<Graph> copier = switch (mode)
                {
                case 0 -> null;
                case 1 -> graph -> new Graph(graph.data[0]);
                case 2 -> graph -> graph;
                case 3 -> graph -> null;
                default -> graph -> { throw new IllegalArgumentException("broken copy"); };
                };
            enable(false, copier);
            var cold = storage.instantiateBinaryEntry(FIRST, null, false);
            ((Graph) cold.getValue()).data[0] = 77;
            var hit = storage.snapshotReadOnlyEntry(FIRST, heap);
            Graph original = (Graph) hit.getOriginalValue();
            assertSame(original, hit.getValue());
            assertEquals(11, original.data[0]);
            var writer = storage.instantiateBinaryEntry(FIRST, null, false);
            Graph copy = (Graph) writer.getValue();
            assertNotSame(original, copy);
            assertSame(copy, writer.getValue());
            assertEquals(mode == 0 ? 1 : 0, original.copies);
            var stats = storage.getMaterializationCache().statistics();
            assertEquals(mode < 2 ? 1 : 0, stats.copies.sum());
            assertEquals(mode < 2 ? 0 : 1, stats.copyFailures.sum());
            assertEquals(mode < 2 ? 1 : 2, stats.privateConversions.sum());
            copy.data[0] = 88;
            assertEquals(11, ((Graph) writer.getOriginalValue()).data[0]);
            assertSame(original, storage.snapshotReadOnlyEntry(FIRST, heap).getValue());
            hit.ensureWriteable();
            assertNotSame(original, hit.getValue());
            assertEquals(11, original.data[0]);
            }
        }

    @Test
    public void shouldShareOnlyOnExplicitImmutableOptIn()
        {
        var heap = enableHeap();
        storage.setConverterUp(ignored -> new java.util.ArrayList<>(java.util.List.of("unchanged")));
        Object original = storage.snapshotReadOnlyEntry(FIRST, heap).getValue();
        // ArrayList is Cloneable but doesn't implement the deep-copy contract.
        assertNotSame(original, storage.instantiateBinaryEntry(FIRST, null, false).getValue());
        assertThrows(IllegalArgumentException.class,
                () -> enable(true, value -> value));
        storage.setConverterUp(ignored -> new String("immutable"));
        enable(true, null);
        original = storage.snapshotReadOnlyEntry(FIRST, heap).getValue();
        assertSame(original, storage.instantiateBinaryEntry(FIRST, null, false).getValue());
        assertNotSame(original, storage.instantiateBinaryEntry(FIRST, VALUE, false).getValue());
        }

    private static class Graph implements Copyable<Graph>
        {
        Graph(int n)
            {
            data = new int[] {n};
            }

        public Graph copyForUpdate()
            {
            ++copies;
            return new Graph(data[0]);
            }

        final int[] data;
        int copies;
        }

    @Test
    public void shouldReleaseFailedAndReentrantFillsAcrossConverterChange()
        {
        var heap = newHeap();
        heap.put(FIRST, VALUE);
        storage.setBackingMapInternal(heap);
        storage.setBackingInternalCache(heap);
        storage.setPersistentBackingMap(false);
        storage.getIndexExtractorMap().clear();
        when(service.getPartitionCount()).thenReturn(1);
        when(service.isPrimaryOwner(0)).thenReturn(true);

        heap.put(FIRST, VALUE);
        enable(false, null);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        storage.setConverterUp(value ->
            {
            switch (count.incrementAndGet())
                {
                case 1:
                    throw new IllegalStateException("conversion failed");
                case 2:
                    // Nested read must not join the outer reservation.
                    assertEquals(11L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
                    heap.put(FIRST, toBinary(22L));
                    break;
                }
            return ExternalizableHelper.fromBinary((Binary) value);
            });
        assertThrows(IllegalStateException.class,
                () -> storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        assertEquals(11L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        assertEquals(22L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        assertEquals(22L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        assertEquals(4, count.get());

        // An unconsumed capture cannot publish into a replacement lifetime.
        heap.put(FIRST, VALUE);
        var delayed = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        storage.updateConverters();
        storage.setConverterUp(value -> ExternalizableHelper.fromBinary((Binary) value));
        enable(false, null);
        heap.put(FIRST, toBinary(33L));
        assertEquals(11L, delayed.getValue());
        assertEquals(33L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        }

    @Test
    public void shouldKeepCapturedVersionAcrossConcurrentUpdates()
        {
        var heap = newHeap();
        heap.put(FIRST, VALUE);
        storage.setBackingMapInternal(heap);
        storage.setBackingInternalCache(heap);
        storage.setPersistentBackingMap(false);
        storage.getIndexExtractorMap().clear();
        when(service.getPartitionCount()).thenReturn(1);
        when(service.isPrimaryOwner(0)).thenReturn(true);
        enable(false, null);
        var conversions = new java.util.concurrent.atomic.AtomicInteger();
        storage.setConverterUp(value ->
            {
            conversions.incrementAndGet();
            return ExternalizableHelper.fromBinary((Binary) value);
            });

        var unused = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        Storage.releaseReadOnlySnapshot(unused);
        var cold = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        assertEquals(11L, cold.getValue());
        var captured = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        heap.put(FIRST, toBinary(22L));
        assertEquals(VALUE, captured.getBinaryValue());
        assertEquals(11L, captured.getValue());
        assertEquals(1, conversions.get());

        var delayed = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        heap.put(FIRST, toBinary(33L));
        assertEquals(22L, delayed.getValue());
        var fresh = storage.snapshotSingleReadOnly(FIRST, heap, 0);
        assertEquals(33L, fresh.getValue());
        assertEquals(toBinary(33L), fresh.getOriginalBinaryValue());
        assertEquals(33L, storage.snapshotSingleReadOnly(FIRST, heap, 0).getValue());
        assertEquals(3, conversions.get());
        assertEquals(11L, storage.snapshotReadOnlyEntry(FIRST, VALUE, 0L).getValue());
        assertEquals(4, conversions.get());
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
