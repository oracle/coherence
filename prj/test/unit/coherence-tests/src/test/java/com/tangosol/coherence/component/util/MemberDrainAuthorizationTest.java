/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.Security;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.internal.net.DrainOptions;
import com.tangosol.net.Cluster;

import org.junit.Test;

import java.time.Duration;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Every drain mutation must check the caller's current cluster permissions.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainAuthorizationTest
    {
    @Test
    public void shouldRejectAdmissionBeforeRegisteringAHandle()
        {
        ClusterService service = mock(ClusterService.class);
        Cluster cluster = mock(Cluster.class);
        when(service.getCluster()).thenReturn(cluster);
        DrainOptions options = DrainOptions.of(Duration.ofSeconds(1));
        try (var security = mockStatic(Security.class); var coordinator = new MemberDrainCoordinator(service))
            {
            security.when(() -> Security.checkPermission(cluster, "*", null, "destroy"))
                    .thenThrow(new SecurityException("denied"));
            assertThrows(SecurityException.class, () -> coordinator.drain(options));
            assertNull(coordinator.getDrain(options.getRequestId()));
            }
        }

    @Test
    public void shouldAllocateAFreshOperationIdentityForANewIncarnation()
        {
        ClusterService service = mock(ClusterService.class);
        Member member = mock(Member.class);
        when(member.getUid32()).thenReturn(new com.tangosol.util.UUID());
        when(service.getThisMember()).thenReturn(member);
        var options = DrainOptions.of(Duration.ofSeconds(1));
        try (var security = mockStatic(Security.class);
                var first = new MemberDrainCoordinator(service);
                var replacement = new MemberDrainCoordinator(service))
            {
            var original = first.drain(options);
            var next = replacement.drain(options);
            assertNotEquals(options.getRequestId(), original.getId());
            assertNotEquals(original.getId(), next.getId());
            assertSame(original, first.drain(options));
            assertNull(replacement.getDrain(original.getId()));
            }
        }

    @Test
    public void shouldRecheckPermissionsOnObtainedHandles()
        {
        ClusterService service = mock(ClusterService.class);
        Cluster cluster = mock(Cluster.class);
        Member member = mock(Member.class);
        when(member.getUid32()).thenReturn(new com.tangosol.util.UUID());
        when(service.getThisMember()).thenReturn(member);
        when(service.getCluster()).thenReturn(cluster);
        try (var security = mockStatic(Security.class); var coordinator = new MemberDrainCoordinator(service))
            {
            var drain = coordinator.drain(DrainOptions.of(Duration.ofSeconds(1)));
            assertSame(drain, coordinator.getDrain(drain.getId()));
            security.when(() -> Security.checkPermission(cluster, "*", null, "destroy"))
                    .thenThrow(new SecurityException("resume denied"));
            security.when(() -> Security.checkPermission(cluster, "*", null, "create"))
                    .thenThrow(new SecurityException("cancel denied"));
            assertThrows(SecurityException.class, () -> drain.resume(Duration.ofSeconds(1)));
            assertThrows(SecurityException.class, drain::cancel);
            }
        }
    }
