/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.cache;

import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;

import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ConcurrentMap;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.SegmentedConcurrentMap;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Explicit flush must dispatch queued tombstones to erase, including without LOCK_ALL.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@RunWith(Parameterized.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public class ReadWriteBackingMapFlushTest
    {
    public ReadWriteBackingMapFlushTest(boolean fBatch)
        {
        m_fBatch = fBatch;
        }

    @Parameterized.Parameters(name = "batch={0}")
    public static Collection<Object[]> cases()
        {
        return Arrays.asList(new Object[][] {{true}, {false}});
        }

    @Test
    public void shouldFlushPendingErasesAsErases()
        {
        CacheFactory.getCluster();
        Binary key     = ExternalizableHelper.toBinary(1);
        Binary removed = ExternalizableHelper.toBinary(2);
        BackingMapManagerContext context = mock(BackingMapManagerContext.class);
        when(context.isKeyOwned(any())).thenReturn(true);
        BinaryEntryStore store  = mock(BinaryEntryStore.class);
        Set<Binary> writes = new HashSet<Binary>();
        Set<Binary> erases = new HashSet<Binary>();
        doAnswer(call ->
            {
            writes.add(((BinaryEntry) call.getArguments()[0]).getBinaryKey());
            return null;
            }).when(store).store(any());
        doAnswer(call ->
            {
            ((Set<BinaryEntry>) call.getArguments()[0]).forEach(entry -> writes.add(entry.getBinaryKey()));
            return null;
            }).when(store).storeAll(anySet());
        doAnswer(call ->
            {
            erases.add(((BinaryEntry) call.getArguments()[0]).getBinaryKey());
            return null;
            }).when(store).erase(any());
        doAnswer(call ->
            {
            ((Set<BinaryEntry>) call.getArguments()[0]).forEach(entry -> erases.add(entry.getBinaryKey()));
            return null;
            }).when(store).eraseAll(anySet());
        ReadWriteBackingMap map = new ReadWriteBackingMap(context, new LocalCache(), null, store, false, 600, 0, true)
            {
            @Override
            protected ConcurrentMap instantiateControlMap()
                {
                return new SegmentedConcurrentMap()
                    {
                    @Override
                    public boolean lock(Object key, long delay)
                        {
                        return key == ConcurrentMap.LOCK_ALL && !m_fBatch ? false : super.lock(key, delay);
                        }
                    };
                }
            };
        try
            {
            map.put(key, ExternalizableHelper.toBinary("write"));
            map.put(removed, ExternalizableHelper.toBinary("erase"));
            map.remove(removed);
            assertEquals(2, map.getWriteQueue().size());
            map.flush();
            assertEquals(Collections.singleton(key), writes);
            assertEquals(Collections.singleton(removed), erases);
            assertFalse(map.getInternalCache().containsKey(removed));
            assertEquals(1, map.size());
            assertEquals(0, map.getWriteQueue().size());
            }
        finally
            {
            map.release();
            }
        }

    private final boolean m_fBatch;
    }
