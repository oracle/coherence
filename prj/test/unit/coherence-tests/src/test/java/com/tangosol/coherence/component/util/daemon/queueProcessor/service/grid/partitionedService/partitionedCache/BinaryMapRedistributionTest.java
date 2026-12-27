/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.Contention;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.net.RequestTimeoutException;
import com.tangosol.util.Gate;
import com.tangosol.util.ThreadGateLite;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import static com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionControl.LOCK_BACKUP_XFER_OUT;
import static com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionControl.LOCK_PRIMARY_XFER_IN;
import static com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionControl.LOCK_PRIMARY_XFER_OUT;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Exercise contention registration before and after primary transfers finish.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public class BinaryMapRedistributionTest
    {
    @Test
    public void shouldClearOnlyTheCancelledPartitionAfterOpeningItsGate()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        f_service.registerContention(0);
        f_service.registerContention(1);
        Contention waiting = f_service.getPartitionContention()[0];
        f_control.unlock(true);

        assertTrue(waiting.isCleared());
        assertNull(f_service.getPartitionContention()[0]);
        assertFalse(f_service.getPartitionContention()[1].isCleared());
        }

    @Test
    public void shouldRetryOnceWhenRollbackBeatsRegistration()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        f_control.unlock(true);
        retry();
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldRetryOnceWhenReceiveNotificationBeatsRegistration()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_IN));
        f_control.unlock();
        f_service.clearContention(0);

        retry();
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldWaitForReceiveToFinishBeforeRetrying()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_IN));
        try
            {
            assertThrows(RequestTimeoutException.class, this::retry);
            }
        finally
            {
            f_control.unlock();
            }

        // the ownership notification still releases registered waiters
        Contention waiting = f_service.getPartitionContention()[0];
        assertFalse(waiting.isCleared());
        f_service.clearContention(0);
        assertTrue(waiting.isCleared());
        }

    @Test
    public void shouldNotRetryAfterRolledBackReceive()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_IN));
        f_control.unlock(true);
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldIgnoreReceiveWhenThePrimaryIsNoLongerLocal()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_IN));
        f_control.unlock();
        f_service.m_owner = new Member();
        f_service.registerContention(0);
        assertNotNull(f_service.getContentionForWait(0, f_service.getThisMember()));
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldStillWaitDuringAnOutgoingTransfer()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        try
            {
            assertThrows(RequestTimeoutException.class, this::retry);
            }
        finally
            {
            f_control.unlock(true);
            }
        }

    @Test
    public void shouldKeepWaitingForOwnershipOnSuccessfulTransfer()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        f_service.registerContention(0);
        f_control.unlock(false);
        assertNotNull(f_service.getPartitionContention()[0]);
        assertThrows(RequestTimeoutException.class, this::retry);
        f_service.m_owner = new Member();
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldIgnoreBackupRollback()
        {
        assertTrue(f_control.lock(0, LOCK_BACKUP_XFER_OUT));
        f_service.registerContention(0);
        f_control.unlock(true);
        assertNotNull(f_service.getPartitionContention()[0]);
        }

    @Test
    public void shouldNotUseAnEarlierCancellationForANewTransfer()
        {
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        f_control.unlock(true);
        assertTrue(f_control.lock(0, LOCK_PRIMARY_XFER_OUT));
        try
            {
            assertThrows(RequestTimeoutException.class, this::retry);
            }
        finally
            {
            f_control.unlock(false);
            }
        assertThrows(RequestTimeoutException.class, this::retry);
        }

    @Test
    public void shouldRecheckWhenTheOwnerChanges()
        {
        f_service.registerContention(0);
        Map<Integer, Member> rejected = new HashMap<>();
        rejected.put(0, f_service.getThisMember());
        f_service.m_owner = new Member();
        f_map.waitForPartitionRedistribution(rejected, 0L);
        assertTrue(rejected.isEmpty());
        }

    private void retry()
        {
        Map<Integer, Member> rejected = new HashMap<>();
        rejected.put(0, f_service.getPrimaryOwner(0));
        f_service.registerContention(0);

        // an expired deadline exposes a wait without a wall-clock assertion
        f_map.waitForPartitionRedistribution(rejected, 0L);
        }

    private class TestService extends PartitionedCache
        {
        TestService()
            {
            super(null, null, false);
            }

        @Override
        public Contention[] getPartitionContention()
            {
            return f_contentions;
            }

        @Override
        public PartitionControl getPartitionControl(int i)
            {
            return i == 0 ? f_control : null;
            }

        @Override
        public boolean isOwnershipEnabled()
            {
            return true;
            }

        @Override
        public Member getThisMember()
            {
            return f_local;
            }

        @Override
        public Member getPrimaryOwner(int i)
            {
            return m_owner;
            }

        @Override
        public void clearContention(int i)
            {
            assertFalse(f_control.getGate().isClosed());
            super.clearContention(i);
            }

        private final Contention[] f_contentions = new Contention[2];
        private final Member       f_local       = new Member();
        private Member             m_owner       = f_local;
        }

    private final TestService f_service = new TestService();

    private final PartitionedCache.PartitionControl f_control = new PartitionedCache.PartitionControl(null, null, false)
        {
        @Override
        public PartitionedService getService()
            {
            return f_service;
            }

        @Override
        public Gate getGate()
            {
            return f_gate;
            }

        @Override
        public void endEvent(int i, int nType, boolean fRollback)
            {
            }

        private final Gate f_gate = new ThreadGateLite<>();
        };

    private final BinaryMap f_map = new BinaryMap(null, null, false)
        {
        @Override
        public PartitionedCache getService()
            {
            return f_service;
            }
        };
    }
