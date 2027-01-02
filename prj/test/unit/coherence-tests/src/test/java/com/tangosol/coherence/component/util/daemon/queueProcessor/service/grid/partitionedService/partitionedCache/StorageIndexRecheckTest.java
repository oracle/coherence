/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.internal.StorageVersion;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;
import com.tangosol.util.Filter;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.filter.EntryFilter;
import com.tangosol.util.filter.IndexAwareFilter;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Rechecks must apply each partition's index and residual only to its keys. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StorageIndexRecheckTest
    {
    @Test
    public void shouldRetainMatchesInDifferentPartitionIndexes()
        {
        Fixture f = new Fixture();
        f.check(new Indexed(false), Storage.QUERY_ENTRIES, f.parts(0, 1));
        assertEquals(f.all, f.values.keySet());
        }

    @Test
    public void shouldRetainInvokeStatusesInDifferentPartitionIndexes()
        {
        Fixture f = new Fixture();
        f.check(new Indexed(false), Storage.QUERY_INVOKE, f.parts(0, 1));
        assertEquals(f.all, f.values.keySet());
        for (Binary key : f.all)
            {
            assertSame(f.statuses.get(key), f.values.get(key));
            }
        }

    @Test
    public void shouldApplyEachPartitionsResidualFilter()
        {
        Fixture f = new Fixture();
        f.check(new Indexed(true), Storage.QUERY_ENTRIES, f.parts(0, 1));
        assertEquals(new HashSet<>(Arrays.asList(f.a, f.c)), f.values.keySet());
        }

    @Test
    public void shouldApplyEachPartitionsResidualToInvokeStatuses()
        {
        Fixture f = new Fixture();
        f.check(new Indexed(true), Storage.QUERY_INVOKE, f.parts(0, 1));
        assertEquals(new HashSet<>(Arrays.asList(f.a, f.c)), f.values.keySet());
        }

    @Test
    public void shouldKeepSinglePartitionBehavior()
        {
        Fixture f = new Fixture();
        f.values.keySet().retainAll(Arrays.asList(f.a, f.b));
        f.check(new Indexed(true), Storage.QUERY_ENTRIES, f.parts(0));
        assertEquals(Collections.singleton(f.a), f.values.keySet());
        }

    @Test
    public void shouldKeepEmptyRechecksEmpty()
        {
        Fixture f = new Fixture();
        f.values.clear();
        f.check(new Indexed(false), Storage.QUERY_ENTRIES, f.parts(0, 1));
        assertTrue(f.values.isEmpty());
        }

    @Test
    public void shouldEvaluateUnindexedResiduals()
        {
        Fixture f = new Fixture();
        f.check(new Residual(new HashSet<>(Arrays.asList(f.a, f.c))),
                Storage.QUERY_ENTRIES, f.parts(0, 1));
        assertEquals(new HashSet<>(Arrays.asList(f.a, f.c)), f.values.keySet());
        }

    @Test
    public void shouldReloadStaleInvokeEntries()
        {
        Fixture f = new Fixture();
        for (Storage.BinaryEntry entry : f.entries.values())
            {
            when(entry.isValueStale()).thenReturn(true);
            }
        f.check(new Indexed(false), Storage.QUERY_INVOKE, f.parts(0, 1));
        assertEquals(f.all, f.values.keySet());
        for (Binary key : f.all)
            {
            verify(f.entries.get(key)).reset(key);
            verify(f.entries.get(key)).ensureWriteable();
            }
        }

    private static class Indexed implements IndexAwareFilter
        {
        Indexed(boolean residual) { this.residual = residual; }
        public int calculateEffectiveness(Map indexes, Set keys) { return 1; }
        public Filter applyIndex(Map indexes, Set keys)
            {
            List<Binary> local = (List<Binary>) indexes.get("keys");
            keys.retainAll(local);
            return residual ? new Residual(Collections.singleton(local.get(0))) : null;
            }
        public boolean evaluate(Object value) { return true; }
        public boolean evaluateEntry(Map.Entry entry) { return true; }
        final boolean residual;
        }

    private static class Residual implements EntryFilter
        {
        Residual(Set<Binary> allowed) { this.allowed = allowed; }
        public boolean evaluateEntry(Map.Entry entry) { return allowed.contains(entry.getKey()); }
        public boolean evaluate(Object value) { throw new AssertionError("Expected entry evaluation"); }
        final Set<Binary> allowed;
        }

    private static class Fixture extends Storage
        {
        Fixture()
            {
            setBackingMapInternal(new com.tangosol.util.ObservableHashMap());
            when(version.getCommittedVersion()).thenReturn(1L);
            PartitionedCache.ResourceCoordinator coordinator = mock(PartitionedCache.ResourceCoordinator.class);
            when(service.getResourceCoordinator()).thenReturn(coordinator);
            for (Binary key : all)
                {
                when(service.getKeyPartition(key)).thenReturn(key.equals(a) || key.equals(b) ? 0 : 1);
                Storage.BinaryEntry entry = mock(Storage.BinaryEntry.class);
                when(entry.getKey()).thenReturn(key);
                when(entry.getBinaryKey()).thenReturn(key);
                when(entry.getBinaryValue()).thenReturn(new Binary(new byte[]{9}));
                entries.put(key, entry);
                EntryStatus status = mock(EntryStatus.class);
                when(status.getBinaryEntry()).thenReturn(entry);
                when(coordinator.getStatus(this, key)).thenReturn(status);
                statuses.put(key, status);
                values.put(key, entry);
                }
            }
        @Override public void onInit() {}
        @Override public PartitionedCache get_Parent() { return service; }
        @Override public PartitionedCache getService() { return service; }
        @Override public StorageVersion getVersion() { return version; }
        @Override public Map<ValueExtractor, MapIndex> getIndexMap(int part)
            {
            return (Map) Collections.singletonMap("keys", part == 0 ? Arrays.asList(a, b) : Arrays.asList(c, d));
            }
        @Override protected long checkBackingMapVersion(Map map, PartitionSet parts) { return 1L; }
        void check(Filter filter, int type, PartitionSet parts)
            {
            reevaluateQueryResults(filter, values, type, parts);
            }
        PartitionSet parts(int... ids)
            {
            PartitionSet set = new PartitionSet(3);
            for (int id : ids) { set.add(id); }
            return set;
            }
        final PartitionedCache service = mock(PartitionedCache.class);
        final StorageVersion version = mock(StorageVersion.class);
        final Binary a = new Binary(new byte[]{1});
        final Binary b = new Binary(new byte[]{2});
        final Binary c = new Binary(new byte[]{3});
        final Binary d = new Binary(new byte[]{4});
        final Set<Binary> all = new HashSet<>(Arrays.asList(a, b, c, d));
        final Map<Binary, Storage.BinaryEntry> entries = new HashMap<>();
        final Map<Binary, EntryStatus> statuses = new HashMap<>();
        final Map<Binary, Object> values = new HashMap<>();
        }
    }
