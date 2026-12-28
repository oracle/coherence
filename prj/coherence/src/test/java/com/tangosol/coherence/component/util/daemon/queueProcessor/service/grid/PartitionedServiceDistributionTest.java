/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.ThreadGateLite;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Distribution scheduling while a new primary awaits transfer confirmations.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class PartitionedServiceDistributionTest
    {
    @Test
    public void shouldRetryAfterVersionSyncWithoutWaitingForThePeriodicCheck()
        {
        TestService service = new TestService();
        service.first.markVersionInSync();
        service.checkDistribution();
        long deadline = service.getDistributionNextMillis();

        assertFalse(service.isDistributionDue(deadline - 1));
        assertTrue(service.isDistributionDue(deadline));

        service.first.unmarkVersionInSync();
        assertTrue(service.isDistributionDue(deadline - 1));
        }

    @Test
    public void shouldAwaitBothConfirmationsInEitherOrder()
        {
        for (boolean syncFirst : new boolean[]{true, false})
            {
            TestService service = new TestService();
            service.first.preventTransfer();
            service.first.markVersionInSync();
            service.checkDistribution();
            long now = service.getDistributionNextMillis() - 1;

            if (syncFirst)
                {
                service.first.unmarkVersionInSync();
                assertFalse(service.isDistributionDue(now));
                service.first.enableTransfer();
                }
            else
                {
                service.first.enableTransfer();
                assertFalse(service.isDistributionDue(now));
                service.first.unmarkVersionInSync();
                }
            assertTrue(service.isDistributionDue(now));
            }
        }

    @Test
    public void shouldRecheckOtherPartitionsAndRecovery()
        {
        TestService service = new TestService();
        service.first.markVersionInSync();
        service.second.markVersionInSync();
        service.checkDistribution();

        service.first.unmarkVersionInSync();
        assertTrue(service.isDistributionDue(0));
        service.checkDistribution();
        assertFalse(service.isDistributionDue(0));

        service.recovering = true;
        service.second.unmarkVersionInSync();
        assertTrue(service.isDistributionDue(0));
        service.checkDistribution();
        assertFalse(service.isDistributionDue(0));
        }

    @Test
    public void shouldPreserveTheConfigurationBarrier()
        {
        TestService service = new TestService();
        service.first.markVersionInSync();
        service.checkDistribution();
        service.first.unmarkVersionInSync();
        service.pending = 2;
        assertTrue(service.isDistributionDue(0));
        service.checkDistribution();
        assertFalse(service.isDistributionDue(0));
        assertTrue(service.checkDeferredDistribution());
        service.pending = 1;
        assertFalse(service.isDistributionDue(0));
        service.pending = 0;
        assertTrue(service.isDistributionDue(0));
        }

    @Test
    public void shouldOnlyResumeScheduledConfigurationChecks()
        {
        TestService service = new TestService();
        service.setDistributionNextMillis(100);
        service.pending = 1;
        assertTrue(service.checkDeferredDistribution());
        service.pending = 0;
        assertFalse(service.isDistributionDue(99));

        service.pending = 1;
        service.checkDistribution();
        service.setDistributionNextMillis(Long.MAX_VALUE);
        service.pending = 0;
        assertFalse(service.isDistributionDue(100));
        }

    @Test
    public void shouldNotOverrideAnActiveDistribution()
        {
        TestService service = new TestService();
        service.busy = true;
        service.first.markVersionInSync();
        service.checkDistribution();
        service.first.unmarkVersionInSync();
        assertFalse(service.isDistributionDue(0));
        }

    @Test
    public void shouldLeaveTheShortTimerAloneUntilItExpires()
        {
        TestService service = new TestService();
        service.setDistributionNextMillis(100);
        service.first.markVersionInSync();
        assertTrue(service.isOwnershipChangeInProgress());
        assertTrue(service.checkDeferredDistribution());
        service.first.unmarkVersionInSync();

        assertFalse(service.isDistributionDue(99));
        assertTrue(service.isDistributionDue(100));
        }

    @Test
    public void shouldHonorANewerScheduleIncludingDisabledDistribution()
        {
        for (long next : new long[]{500, Long.MAX_VALUE})
            {
            TestService service = new TestService();
            service.first.markVersionInSync();
            service.checkDistribution();
            service.setDistributionNextMillis(next);
            service.first.unmarkVersionInSync();
            assertFalse(service.isDistributionDue(next - 1));
            }
        }

    private static class TestService extends PartitionedService
        {
        TestService()
            {
            super(null, null, false);
            setDistributionStrategy(new PartitionedService$CentralDistribution("Distribution", this, false));
            setTransferControl(new PartitionedService$TransferControl("Transfer", this, true));
            setPartitionControl(new PartitionedService$PartitionControl[]{first, second});
            setDistributionRepeatMillis(2000);
            setDistributionSynchronized(true);
            setPartitionConfigMap(new PartitionedService$PartitionConfig$Map(null, null, false)
                {
                @Override
                public int getPendingConfigRequestCount()
                    {
                    return pending;
                    }
                });
            }

        @Override
        public PartitionSet collectOwnedPartitions(boolean primary)
            {
            PartitionSet owned = new PartitionSet(2);
            owned.add(0);
            owned.add(1);
            return owned;
            }

        @Override
        public boolean isDistributionInProgress()
            {
            return busy;
            }

        @Override
        public boolean isRecoveryInProgress()
            {
            return recovering;
            }

        final TestControl first  = new TestControl(this);
        final TestControl second = new TestControl(this);
        boolean busy;
        boolean recovering;
        int pending;
        }

    private static class TestControl extends PartitionedService$PartitionControl
        {
        TestControl(PartitionedService service)
            {
            super(null, service, false);
            set_Feed(new ThreadGateLite<>());
            }
        }
    }
