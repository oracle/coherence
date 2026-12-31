/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.concurrent.locks;

import com.oracle.coherence.concurrent.locks.internal.ReadWriteLockHolder;

import com.tangosol.net.Cluster;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.LocalMember;
import com.tangosol.net.NamedMap;

import com.tangosol.util.InvocableMap;
import com.tangosol.util.UUID;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for {@link RemoteReadWriteLock.Sync#tryReadLock}.
 *
 * @author Sebastien Tardif  2026.12.31
 */
@SuppressWarnings("unchecked")
public class RemoteReadWriteLockRollbackTest
    {
    @Test
    public void tryReadLockReleasesServerLockWhenAWriterIsWaiting()
        {
        AtomicReference<ReadWriteLockHolder> refHolder = new AtomicReference<>();
        AtomicReference<BlockingSync>        refSync   = new AtomicReference<>();
        BlockingSync sync = new BlockingSync(map(refHolder, refSync, true), true);
        refSync.set(sync);

        assertFalse(sync.tryReadLock());
        assertEquals(0, refHolder.get().getReadLockCount());
        }

    @Test
    public void tryReadLockKeepsServerLockWhenTheLocalAcquireSucceeds()
        {
        AtomicReference<ReadWriteLockHolder> refHolder = new AtomicReference<>();
        AtomicReference<BlockingSync>        refSync   = new AtomicReference<>();
        BlockingSync sync = new BlockingSync(map(refHolder, refSync, false), false);
        refSync.set(sync);

        assertTrue(sync.tryReadLock());
        assertEquals(1, refHolder.get().getReadLockCount());
        }

    private static NamedMap<String, ReadWriteLockHolder> map(
            AtomicReference<ReadWriteLockHolder> refHolder,
            AtomicReference<BlockingSync> refSync,
            boolean fSpoilCompareAndSet)
        {
        LocalMember member = mock(LocalMember.class);
        when(member.getUuid()).thenReturn(new UUID());
        when(member.isRemoteClient()).thenReturn(false);

        Cluster cluster = mock(Cluster.class);
        when(cluster.getLocalMember()).thenReturn(member);

        DistributedCacheService service = mock(DistributedCacheService.class);
        when(service.getCluster()).thenReturn(cluster);

        NamedMap<String, ReadWriteLockHolder> locks = mock(NamedMap.class);
        when(locks.getService()).thenReturn(service);
        when(locks.invoke(any(), any())).thenAnswer(call ->
            {
            InvocableMap.Entry<String, ReadWriteLockHolder> entry = mock(InvocableMap.Entry.class);
            when(entry.getValue()).thenAnswer(ignored -> refHolder.get());
            when(entry.getValue(any(Supplier.class))).thenAnswer(supplierCall ->
                {
                ReadWriteLockHolder value = refHolder.get();
                return value == null
                        ? ((Supplier<ReadWriteLockHolder>) supplierCall.getArgument(0)).get()
                        : value;
                });
            when(entry.setValue(any())).thenAnswer(setCall ->
                {
                ReadWriteLockHolder previous = refHolder.get();
                refHolder.set(setCall.getArgument(0));
                return previous;
                });

            Object result = ((InvocableMap.EntryProcessor<String, ReadWriteLockHolder, ?>) call.getArgument(1))
                    .process(entry);
            if (fSpoilCompareAndSet)
                {
                refSync.get().spoilCompareAndSet();
                }
            return result;
            });
        return locks;
        }

    /**
     * A lock synchronizer whose second block check reports a waiting writer,
     * after the server read lock has already been taken.
     */
    static class BlockingSync
            extends RemoteReadWriteLock.Sync
        {
        BlockingSync(NamedMap<String, ReadWriteLockHolder> locks, boolean fBlockAfterLock)
            {
            super("lock", locks);
            f_fBlockAfterLock = fBlockAfterLock;
            }

        @Override
        boolean readerShouldBlock()
            {
            return f_fBlockAfterLock && ++m_cBlock > 1;
            }

        void spoilCompareAndSet()
            {
            setState(SHARED_UNIT);
            }

        private final boolean f_fBlockAfterLock;

        private int m_cBlock;
        }
    }
