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

import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for a remote read grant followed by an unsuccessful local acquire.
 *
 * @author Sebastien Tardif  2026.12.31
 */
@SuppressWarnings("unchecked")
public class RemoteReadWriteLockRollbackTest
    {
    @Test
    public void tryReadLockReleasesServerLockWhenAWriterIsWaiting()
        {
        Fixture fixture = new Fixture();
        fixture.sync.m_fBlockAfterGrant = true;
        fixture.sync.m_nStateAfterGrant = RemoteReadWriteLock.Sync.SHARED_UNIT;
        assertFalse(fixture.sync.tryReadLock());
        fixture.assertGrantReleased();
        }

    @Test
    public void tryReadLockReleasesServerLockWhenExclusiveStateChanges()
        {
        Fixture fixture = new Fixture();
        fixture.sync.m_nStateAfterGrant = 1;
        assertFalse(fixture.sync.tryReadLock());
        fixture.assertGrantReleased();
        }

    @Test
    public void tryReadLockReleasesServerLockWhenMaximumCountIsReached()
        {
        Fixture fixture = new Fixture();
        fixture.sync.m_nStateAfterGrant = RemoteReadWriteLock.Sync.MAX_COUNT
                * RemoteReadWriteLock.Sync.SHARED_UNIT;
        Error error = assertThrows(Error.class, fixture.sync::tryReadLock);
        assertEquals("Maximum lock count exceeded", error.getMessage());
        fixture.assertGrantReleased();
        }

    @Test
    public void tryReadLockKeepsServerLockWhenTheLocalAcquireSucceeds()
        {
        Fixture fixture = new Fixture();
        assertTrue(fixture.sync.tryReadLock());
        assertEquals(1, fixture.holder.getReadLockCount());
        assertEquals(1, fixture.sync.getReadHoldCount());
        assertTrue(fixture.sync.releaseShared(1));
        assertEquals(0, fixture.holder.getReadLockCount());
        }

    @Test
    public void tryReadLockRetriesCompareAndSetWithoutAnotherServerGrant()
        {
        Fixture fixture = new Fixture();
        fixture.sync.m_nStateAfterGrant = RemoteReadWriteLock.Sync.SHARED_UNIT;
        assertTrue(fixture.sync.tryReadLock());
        assertEquals(1, fixture.m_cInvocations);
        assertEquals(1, fixture.holder.getReadLockCount());
        assertEquals(1, fixture.sync.getReadHoldCount());
        assertFalse(fixture.sync.releaseShared(1));
        assertEquals(0, fixture.holder.getReadLockCount());
        }

    @Test
    public void tryReadLockDoesNotContactServerWhenAlreadyBlocked()
        {
        Fixture fixture = new Fixture();
        fixture.sync.m_fBlock = true;
        assertFalse(fixture.sync.tryReadLock());
        assertEquals(0, fixture.m_cInvocations);
        }

    @Test
    public void tryReadLockDoesNotReleaseARejectedServerGrant()
        {
        Fixture fixture = new Fixture();
        LockOwner writer = new LockOwner(otherMember(), 999L);
        assertTrue(fixture.holder.lockWrite(writer));
        assertFalse(fixture.sync.tryReadLock());
        assertEquals(1, fixture.m_cInvocations);
        assertTrue(fixture.holder.isWriteLockedBy(writer));
        assertEquals(0, fixture.holder.getReadLockCount());
        }

    @Test
    public void tryReadLockPreservesExistingReentrantHoldOnBlockedAttempt()
        {
        Fixture fixture = new Fixture();
        assertTrue(fixture.sync.tryReadLock());
        fixture.sync.m_fBlock = true;
        assertFalse(fixture.sync.tryReadLock());
        assertEquals(1, fixture.holder.getReadLockCount());
        assertEquals(1, fixture.sync.getReadHoldCount());
        fixture.sync.m_fBlock = false;
        assertTrue(fixture.sync.tryReadLock());
        assertEquals(2, fixture.sync.getReadHoldCount());
        assertFalse(fixture.sync.releaseShared(1));
        assertEquals(1, fixture.holder.getReadLockCount());
        assertTrue(fixture.sync.releaseShared(1));
        assertEquals(0, fixture.holder.getReadLockCount());
        }

    @Test
    public void tryReadLockPreservesExistingHoldAtMaximumCount()
        {
        Fixture fixture = new Fixture();
        assertTrue(fixture.sync.tryReadLock());
        fixture.sync.state(RemoteReadWriteLock.Sync.MAX_COUNT * RemoteReadWriteLock.Sync.SHARED_UNIT);
        assertThrows(Error.class, fixture.sync::tryReadLock);
        assertEquals(1, fixture.holder.getReadLockCount());
        assertEquals(1, fixture.sync.getReadHoldCount());
        fixture.sync.state(RemoteReadWriteLock.Sync.SHARED_UNIT);
        assertTrue(fixture.sync.releaseShared(1));
        }

    private static LocalMember otherMember()
        {
        LocalMember member = mock(LocalMember.class);
        when(member.getUuid()).thenReturn(new UUID());
        return member;
        }

    private static class Fixture
        {
        Fixture()
            {
            LocalMember member = mock(LocalMember.class);
            when(member.getUuid()).thenReturn(new UUID());
            Cluster cluster = mock(Cluster.class);
            when(cluster.getLocalMember()).thenReturn(member);
            DistributedCacheService service = mock(DistributedCacheService.class);
            when(service.getCluster()).thenReturn(cluster);
            NamedMap<String, ReadWriteLockHolder> locks = mock(NamedMap.class);
            when(locks.getService()).thenReturn(service);
            when(locks.invoke(any(), any())).thenAnswer(call ->
                {
                InvocableMap.Entry<String, ReadWriteLockHolder> entry = mock(InvocableMap.Entry.class);
                when(entry.isPresent()).thenReturn(true);
                when(entry.getValue()).thenReturn(holder);
                when(entry.extract(any())).thenAnswer(extraction ->
                        ((com.tangosol.util.ValueExtractor) extraction.getArgument(0)).extract(holder));
                when(entry.getValue(any(Supplier.class))).thenReturn(holder);
                Object result = ((InvocableMap.EntryProcessor<String, ReadWriteLockHolder, ?>)
                        call.getArgument(1)).process(entry);
                if (++m_cInvocations == 1 && Boolean.TRUE.equals(result))
                    {
                    sync.afterGrant();
                    }
                return result;
                });
            sync = new ControlledSync(locks);
            }

        void assertGrantReleased()
            {
            assertEquals(0, holder.getReadLockCount());
            assertEquals(0, sync.getReadHoldCount());
            assertTrue(holder.lockWrite(new LockOwner(otherMember(), 999L)),
                    "an abandoned read grant must not prevent the next writer");
            }

        final ReadWriteLockHolder holder = new ReadWriteLockHolder();
        ControlledSync sync;
        int m_cInvocations;
        }

    private static class ControlledSync extends RemoteReadWriteLock.Sync
        {
        ControlledSync(NamedMap<String, ReadWriteLockHolder> locks)
            {
            super("rollback-test", locks);
            }

        @Override
        boolean readerShouldBlock()
            {
            return m_fBlock;
            }

        void afterGrant()
            {
            if (m_nStateAfterGrant != 0)
                {
                setState(m_nStateAfterGrant);
                }
            m_fBlock = m_fBlockAfterGrant;
            }

        void state(int nState)
            {
            setState(nState);
            }

        int m_nStateAfterGrant;
        boolean m_fBlockAfterGrant;
        boolean m_fBlock;
        }
    }
