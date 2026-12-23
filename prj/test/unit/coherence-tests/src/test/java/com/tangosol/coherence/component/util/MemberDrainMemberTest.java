/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.net.LocalMember;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.net.MemberIdentity;
import com.tangosol.util.ExternalizableHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetAddress;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Drain control is bound to the actual local member and cannot migrate with identity.
 *
 * @author Aleks Seovic  2026.11.07
 * @since 27.01
 */
public class MemberDrainMemberTest
    {
    @Test
    public void shouldExposeControlOnTheLocalMember()
        {
        ClusterService service = mock(ClusterService.class);
        var running = new AtomicBoolean(true);
        when(service.isRunning()).thenAnswer(ignored -> running.get());
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            LocalMember local = member(coordinator);
            when(service.getThisMember()).thenReturn(local);
            ServiceMemberSet members = new ServiceMemberSet();
            members.add(local);
            when(service.getServiceMemberSet()).thenReturn(members);
            assertTrue(local.getCurrentDrain().isEmpty());
            var drain = local.drain(Duration.ofMinutes(1));
            assertSame(drain, local.getCurrentDrain().orElseThrow());
            assertEquals(local.getUuid(), drain.getStatus().getTargetUuid());
            assertFalse(local.isDraining());
            running.set(false);
            assertThrows(IllegalStateException.class, () -> local.drain(Duration.ofMinutes(1)));
            assertTrue(local.getCurrentDrain().isEmpty());
            assertFalse(local.isDraining());
            }
        }

    @Test
    public void shouldKeepControlLocalAcrossSerialization() throws Exception
        {
        LocalMember local = member(null);
        assertThrows(IllegalStateException.class, () -> local.drain(Duration.ofSeconds(1)));
        assertIdentityOnly(local, ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(local)));
        var pof = new ConfigurablePofContext("coherence-pof-config.xml");
        assertIdentityOnly(local, ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(local, pof), pof));
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes))
            {
            out.writeObject(local);
            }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())))
            {
            assertIdentityOnly(local, (Member) in.readObject());
            }
        }

    @Test
    public void shouldRejectAStaleOrCopiedIdentityEvenWithALocalBinding() throws Exception
        {
        ClusterService service = mock(ClusterService.class);
        when(service.isRunning()).thenReturn(true);
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            LocalMember local = member(coordinator);
            LocalMember copy  = new LocalMember(coordinator);
            var buffer = new com.tangosol.io.ByteArrayWriteBuffer(256);
            local.writeExternal(buffer.getBufferOutput());
            copy.readExternal(buffer.getReadBuffer().getBufferInput());
            assertEquals(local, copy);
            when(service.getThisMember()).thenReturn(local);
            assertThrows(IllegalStateException.class, () -> copy.drain(Duration.ofSeconds(1)));
            when(service.getThisMember()).thenReturn(copy);
            assertThrows(IllegalStateException.class, () -> local.drain(Duration.ofSeconds(1)));
            assertFalse(local.isDraining());
            }
        }

    private static void assertIdentityOnly(Member local, Member remote)
        {
        assertFalse(remote instanceof com.tangosol.net.LocalMember);
        assertEquals(local, remote);
        assertEquals(remote, local);
        assertEquals(local.getId(), remote.getId());
        assertEquals(local.getMemberName(), remote.getMemberName());
        assertEquals(local.hashCode(), remote.hashCode());
        }

    private static LocalMember member(MemberDrainCoordinator coordinator)
        {
        LocalMember local = new LocalMember(coordinator);
        MemberIdentity identity = mock(MemberIdentity.class);
        when(identity.getMemberName()).thenReturn("orders");
        local.configure(identity, InetAddress.getLoopbackAddress(), 7574);
        local.setId(1);
        return local;
        }
    }
