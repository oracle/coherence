/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.RequestContext;
import com.tangosol.coherence.component.util.DaemonPool;

import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.ConditionalExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.filter.AlwaysFilter;

import java.util.Collections;
import java.util.Comparator;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.*;

/** Exercise the map an already pinned query holds during initial index population. */
@SuppressWarnings({"rawtypes", "unchecked"})
public class StorageIndexPublicationTest
    {
    @Test
    public void shouldRequireEveryPartitionOfTheSameRegistration()
        {
        Map pinned = storage.getIndexMap();
        Map first  = start(SIZE);
        Map other  = start(HASH);

        storage.completeIndexBuild(0, first);
        storage.completeIndexBuild(0, first);
        assertTrue(pinned.isEmpty());
        assertTrue(storage.isIndexed());
        storage.completeIndexBuild(1, first);
        assertSame(first.get(SIZE), pinned.get(SIZE));
        assertNull(pinned.get(HASH));
        storage.completeIndexBuild(1, other);
        storage.completeIndexBuild(0, other);
        assertSame(other.get(HASH), pinned.get(HASH));
        assertSame(pinned, storage.indexesForUpdate());
        }

    @Test
    public void shouldIgnoreCancelledCompletionAndRespectUnderlyingExtractor()
        {
        ValueExtractor aware = new ConditionalExtractor(AlwaysFilter.INSTANCE, SIZE, true);
        storage.addIndex(null, parts, aware, null);
        Map stale = Collections.singletonMap(SIZE, storage.indexesForUpdate().get(SIZE));
        assertNotNull(stale.get(SIZE));
        storage.removeIndex(null, parts, aware, null);
        Map current = start(SIZE);
        assertNotSame(stale.get(SIZE), current.get(SIZE));
        storage.completeIndexBuild(0, stale);
        storage.completeIndexBuild(1, current);
        assertTrue(storage.getIndexMap().isEmpty());
        storage.completeIndexBuild(0, current);
        assertSame(current.get(SIZE), storage.getIndexMap().get(SIZE));
        }

    @Test
    public void shouldPublishEmptyAndSynchronousBuilds()
        {
        storage.addIndex(null, new PartitionSet(2), SIZE, null);
        assertNotNull(storage.getIndexMap().get(SIZE));
        storage.service.pool.running = false;
        storage.addIndex(null, parts, HASH, null);
        assertNotNull(storage.getIndexMap().get(HASH));
        assertSame(storage.getIndexMap(), storage.indexesForUpdate());
        }

    private Map start(ValueExtractor extractor)
        {
        storage.addIndex(null, parts, extractor, null);
        Object index = storage.indexesForUpdate().get(extractor);
        assertNotNull(index);
        return Collections.singletonMap(extractor, index);
        }

    private static class Storage extends PartitionedCache$Storage
        {
        @Override public void onInit() {}
        @Override public com.tangosol.net.BackingMapManagerContext getManagerContext()
            {
            return com.tangosol.util.NullImplementation.getBackingMapManagerContext();
            }
        @Override public com.tangosol.util.ObservableMap getBackingMap() { return null; }
        @Override public PartitionedCache getService() { return service; }
        @Override public void checkAccess(RequestContext context, int access, int reason) {}
        @Override protected void persistIndexRegistration(PartitionSet mask, ValueExtractor extractor,
                                                         Comparator comparator, boolean add) {}
        @Override public void addIndex(MapIndex index) { assertFalse(getIndexMap().containsValue(index)); }

        final Service service = new Service();
        }

    private static class Service extends PartitionedCache
        {
        Service()
            {
            super("Publication", null, true);
            setDaemonPool(pool);
            }

        @Override
        public void scheduleInitialIndexUpdate(int part, int event, PartitionedCache$Storage storage,
                                               ValueExtractor extractor, MapIndex index)
            {
            assertFalse(storage.getIndexMap().containsValue(index));
            }

        final Pool pool = new Pool();
        }

    private static class Pool extends DaemonPool
        {
        @Override public boolean isStarted() { return running; }
        boolean running = true;
        }

    private static final ValueExtractor SIZE = new ReflectionExtractor("size");
    private static final ValueExtractor HASH = new ReflectionExtractor("hashCode");
    private final Storage storage = new Storage();
    private final PartitionSet parts = new PartitionSet(2).fill();
    }
