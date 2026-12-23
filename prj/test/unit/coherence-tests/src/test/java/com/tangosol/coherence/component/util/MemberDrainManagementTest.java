/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.net.management.model.localModel.ClusterNodeModel;
import com.tangosol.internal.net.MemberDrainSupport;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Drain mutation operations must honor the existing management read-only gate.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainManagementTest
    {
    @Test
    public void shouldDenyEveryMutationBeforeTouchingClusterState()
        {
        ClusterNodeModel model = new ClusterNodeModel();
        model.set_ReadOnly(true);
        String id = UUID.randomUUID().toString();
        assertThrows(SecurityException.class, () -> model.startDrain(1000L, id));
        assertThrows(SecurityException.class, () -> model.startDrain(1000L, id, "old-member"));
        assertThrows(SecurityException.class, () -> model.resumeDrain(id, 1000L));
        assertThrows(SecurityException.class, () -> model.cancelDrain(id));
        assertEquals("NOT_FOUND", model.getDrainStatus(id).get("error"));
        }
    @Test
    public void shouldRejectAChangedTargetBeforeAdmission()
        {
        ClusterNodeModel model = spy(new ClusterNodeModel());
        model.set_ReadOnly(false);
        SafeCluster cluster = mock(SafeCluster.class);
        MemberDrainSupport member = mock(MemberDrainSupport.class);
        when(cluster.isRunning()).thenReturn(true);
        when(cluster.getLocalMember()).thenReturn(member);
        when(member.getUuid()).thenReturn(new com.tangosol.util.UUID());
        doReturn(cluster).when(model).get_Cluster();
        assertThrows(IllegalStateException.class, () -> model.startDrain(1000L, "", "old-member"));
        verify(member, never()).startDrain(any());
        assertEquals(member.getUuid().toString(), model.getDrainInfo().get("targetUid"));
        assertFalse(model.getDrainInfo().containsKey("id"));
        var drain  = mock(com.tangosol.net.MemberDrain.class);
        var status = mock(com.tangosol.net.DrainStatus.class);
        when(drain.getId()).thenReturn(UUID.randomUUID());
        when(drain.getStatus()).thenReturn(status);
        when(status.getAttempt()).thenReturn(2);
        when(member.getCurrentDrain()).thenReturn(java.util.Optional.of(drain));
        var info = model.getDrainInfo();
        assertEquals(drain.getId().toString(), info.get("id"));
        assertEquals(2, info.get("attempt"));
        }

    }
