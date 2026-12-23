/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net;

import com.tangosol.internal.net.DefaultDrainStatus;
import com.tangosol.internal.net.DrainOptions;
import com.tangosol.net.partition.SimpleStrategyMBean.HAStatus;

import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Management request options and immutable status values.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class DrainOptionsTest
    {
    @Test
    public void shouldRequireFinitePositiveBoundedTimeout()
        {
        for (Duration timeout : List.of(Duration.ZERO, Duration.ofMillis(-1), Duration.ofDays(8)))
            {
            assertThrows(IllegalArgumentException.class, () -> DrainOptions.of(timeout));
            }
        assertEquals(Duration.ofMillis(1), DrainOptions.of(Duration.ofMillis(1)).getTimeout());
        }

    @Test
    public void shouldRetainExplicitRetryIdentity()
        {
        UUID id = UUID.randomUUID();
        DrainOptions original = DrainOptions.of(Duration.ofMinutes(1));
        DrainOptions retry = original.withRequestId(id);
        assertEquals(id, retry.getRequestId());
        assertEquals(original.getTimeout(), retry.getTimeout());
        assertNotEquals(id, original.getRequestId());
        }

    @Test
    public void shouldSnapshotNestedStatusValues()
        {
        var target = new com.tangosol.util.UUID();
        List<String> blockers = new ArrayList<>(List.of("RECOVERING: Orders"));
        Map<String, Object> service = new HashMap<>(Map.of("service", "Orders", "remainingOwnership", 4,
                "transferParticipants", 2, "requiredBackups", 1, "requiredStrength", HAStatus.MACHINE_SAFE.ordinal()));
        Map<String, Object> values = new HashMap<>(Map.of("id", UUID.randomUUID().toString(),
                "targetUid", target.toString(), "state", "BLOCKED", "attempt", 1, "blockers", blockers,
                "services", List.of(service), "elapsedMillis", 42L, "remainingMillis", 58L));
        DrainStatus status = new DefaultDrainStatus(values);
        blockers.clear();
        service.clear();
        values.put("state", "DRAINED");
        assertEquals(DrainStatus.State.BLOCKED, status.getState());
        assertEquals(target, status.getTargetUuid());
        assertEquals(Duration.ofMillis(42), status.getElapsedTime());
        assertEquals(Duration.ofMillis(58), status.getRemainingTime());
        assertFalse(status.isReadyToStop());
        assertFalse(status.isAttemptComplete());
        assertFalse(status.canResume());
        assertTrue(status.canCancel());
        assertEquals(List.of(new DrainStatus.DrainBlocker("RECOVERING", "Orders")), status.getBlockers());
        assertEquals(Map.of("Orders", new DrainStatus.ServiceProgress(4, 2, 1, HAStatus.MACHINE_SAFE)),
                status.getServiceProgress());
        assertThrows(UnsupportedOperationException.class, () -> status.getBlockers().clear());
        assertThrows(UnsupportedOperationException.class, () -> status.getServiceProgress().clear());
        }
    }
