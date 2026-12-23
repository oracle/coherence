/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.internal.util.VersionHelper;
import com.tangosol.util.UUID;

import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Replicated intent reconstruction and stale-authority fencing.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class MemberDrainCoordinatorTest
    {
    @Test
    public void shouldReconstructRetainedIntentFromWelcomeMetadata()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", fixture.target.getUid32().toString());
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertTrue(coordinator.hasRetainedIntent());
            assertEquals(java.util.Set.of(fixture.target.getUid32().toString()), coordinator.excludedUids());
            }
        }

    @Test
    public void shouldNotRetainTheCompatibilityFenceForADepartedIncarnation()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", new UUID().toString());
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertFalse(coordinator.hasRetainedIntent());
            }
        }

    @Test
    public void shouldPreferANewerCancellationOverAnOlderWelcomeCopy()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", fixture.target.getUid32().toString());
        fixture.members.ensureMemberConfigMap(2).put(MemberDrainCoordinator.REGISTRY,
                Map.of("operation", fixture.record(2, "CANCELLED", fixture.target.getUid32().toString())));
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertFalse(coordinator.hasRetainedIntent());
            assertTrue(coordinator.excludedUids().isEmpty());
            }
        }

    @Test
    public void shouldFailClosedOnConflictingReplicatedRevisions()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", fixture.target.getUid32().toString());
        fixture.members.ensureMemberConfigMap(2).put(MemberDrainCoordinator.REGISTRY,
                Map.of("operation", fixture.record(1, "CANCELLED", fixture.target.getUid32().toString())));
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertThrows(IllegalStateException.class, coordinator::records);
            }
        }

    @Test
    public void shouldRejectAStaleSeniorBeforeInstallingAnything()
        {
        Fixture fixture = new Fixture();
        Grid.Response response = mock(Grid.Response.class);
        when(fixture.service.instantiateMessage("Response")).thenReturn(response);
        ClusterService.DrainRequest request = mock(ClusterService.DrainRequest.class);
        when(request.getFromMember()).thenReturn(fixture.target);
        when(request.getPayload()).thenReturn(Map.of("phase", "install", "authorityUid", fixture.target.getUid32().toString(),
                "membership", "obsolete", "records", Map.of("operation", fixture.record(1, "DRAINED", "target"))));
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            coordinator.receive(request);
            ArgumentCaptor<Object> result = ArgumentCaptor.forClass(Object.class);
            verify(response).setValue(result.capture());
            assertEquals("STALE_AUTHORITY", ((Map) result.getValue()).get("error"));
            assertTrue(coordinator.records().isEmpty());
            }
        }

    @Test
    public void shouldFencePlansOnDeadlineAndResumeButNotOnProgress()
        {
        Fixture fixture = new Fixture();
        Map record = fixture.record(1, "DRAINING", fixture.target.getUid32().toString());
        record.put("deadlineMillis", 100L);
        record.put("attempt", 1);
        try (var coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertNull(coordinator.getPlacementVersion());
            fixture.members.ensureMemberConfigMap(1).put(MemberDrainCoordinator.REGISTRY, Map.of("op", record));
            String initial = coordinator.getPlacementVersion();
            assertNotNull(initial);
            record.put("revision", 2L);
            record.put("remainingOwnership", 42);
            assertEquals(initial, coordinator.getPlacementVersion());

            when(fixture.service.getTimestamp()).thenReturn(100L);
            String expired = coordinator.getPlacementVersion();
            assertNotEquals(initial, expired);
            record.put("attempt", 2);
            record.put("deadlineMillis", 200L);
            assertNotEquals(initial, coordinator.getPlacementVersion());
            assertNotEquals(expired, coordinator.getPlacementVersion());
            record.put("state", "CANCELLED");
            assertNull(coordinator.getPlacementVersion());
            }
        }

    @Test
    public void shouldKeepNumericDiscoveryVersionCompatibility()
        {
        assertEquals(VersionHelper.parseVersion("15.1.1.27.01.0"),
                VersionHelper.parseVersion("15.1.1.27.01.0" + MemberDrainCoordinator.VERSION_SUFFIX));
        }

    @Test
    public void shouldFenceStorageStartsButAllowStorageDisabledServices()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", fixture.service.getThisMember().getUid32().toString());
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            var storage = mock(com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.class);
            when(storage.isOwnershipEnabled()).thenReturn(true);
            when(storage.getServiceName()).thenReturn("LateStorage");
            assertThrows(IllegalStateException.class, () -> coordinator.checkServiceStart(storage));
            when(storage.isOwnershipEnabled()).thenReturn(false);
            coordinator.checkServiceStart(storage);
            }
        }

    @Test
    public void shouldClearCapabilityWhenAMiniIdIsReused()
        {
        Fixture fixture = new Fixture();
        fixture.publish(1, "DRAINED", fixture.target.getUid32().toString());
        fixture.members.ensureMemberConfigMap(2).put(MemberDrainCoordinator.CAPABILITY, 1);
        fixture.members.remove(fixture.target);
        fixture.members.add(new TestMember(2));
        assertFalse(fixture.members.getMemberConfigMap(2).containsKey(MemberDrainCoordinator.CAPABILITY));
        try (MemberDrainCoordinator coordinator = new MemberDrainCoordinator(fixture.service))
            {
            assertFalse(coordinator.hasRetainedIntent());
            }
        }

    private static class TestMember extends Member
        {
        TestMember(int id)
            {
            setId(id);
            setUid32(new UUID());
            }
        }

    private static class Fixture
        {
        Fixture()
            {
            Member senior = member(1);
            target = member(2);
            members.add(senior);
            members.add(target);
            when(service.getServiceMemberSet()).thenReturn(members);
            when(service.getThisMember()).thenReturn(senior);
            when(service.getClusterOldestMember()).thenReturn(senior);
            }

        void publish(long revision, String state, String targetUid)
            {
            members.ensureMemberConfigMap(1).put(MemberDrainCoordinator.REGISTRY,
                    Map.of("operation", record(revision, state, targetUid)));
            }

        Map record(long revision, String state, String targetUid)
            {
            return new HashMap(Map.of("revision", revision, "state", state, "targetUid", targetUid));
            }

        static Member member(int id)
            {
            return new TestMember(id);
            }

        final ClusterService service = mock(ClusterService.class);
        final ServiceMemberSet members = new ServiceMemberSet();
        final Member target;
        }
    }
