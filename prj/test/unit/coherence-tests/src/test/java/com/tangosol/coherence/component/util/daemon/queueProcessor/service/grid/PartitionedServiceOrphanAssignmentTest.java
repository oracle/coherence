/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.persistence.PersistenceManager;
import com.tangosol.net.internal.PartitionRecoverInfo;
import com.tangosol.net.partition.PartitionSet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Orphan assignment without accepted quorum evidence retains ordinary service startup.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class PartitionedServiceOrphanAssignmentTest
    {
    @Test
    public void shouldCompleteNonpersistentAssignmentWithoutOpeningQuorumStore()
        {
        assignWithoutEvidence(false);
        }

    @Test
    public void shouldCompletePersistentAssignmentWithoutOpeningUnrequestedQuorumStore()
        {
        assignWithoutEvidence(true);
        }

    private void assignWithoutEvidence(boolean persistent)
        {
        var service = mock(PartitionedService.class);
        var control = mock(PartitionedService.PersistenceControl.class);
        var partition = mock(PartitionedService.PartitionControl.class);
        var continuations = mock(PartitionedService.Continuations.class);
        var manager = persistent ? mock(PersistenceManager.class) : null;
        when(service.getServiceState()).thenReturn(PartitionedService.SERVICE_STARTED);
        when(service.isActivePersistence()).thenReturn(persistent);
        when(service.getPersistenceControl()).thenReturn(control);
        when(control.getActiveManager()).thenReturn(manager);
        when(service.getPartitionControl(0)).thenReturn(partition);
        when(service.getContinuations()).thenReturn(continuations);
        when(service.instantiatePartitionSet(false)).thenAnswer(ignored -> new PartitionSet(31));
        when(partition.ensureOpenPersistentStore()).thenThrow(
                new AssertionError("assignment without quorum evidence must not open a quorum store"));
        doCallRealMethod().when(service).recoverPartitions(any(), anyMap(), anyMap(), any(), any());

        var request = new PartitionedService.PartitionRecoverRequest();
        request.setService(service);
        request.setGUIDs(new String[0]);
        request.setPartsAssign(new PartitionSet(31));
        request.getPartsAssign().add(0);
        request.setRecoverJobs(new AtomicInteger(1));
        var info = new PartitionRecoverInfo(request, new HashMap<>(), new ArrayList<>(), manager,
                new PartitionSet(31), new PartitionSet(31), new PartitionSet(31));
        var job = new PartitionedService.PartitionRecoverRequest.RecoverJob();
        job.setRecoverInfo(info);
        job.setListGUID(List.of());

        service.recoverPartitions(job, Map.of(), Map.of(), new PartitionSet(31), new PartitionSet(31));

        verify(service).assignOrphan(0);
        verify(service).onPartitionsRecovered(any(), isNull(), any());
        verify(partition, never()).ensureOpenPersistentStore();
        verify(service, never()).forceRecoveryQuorum(any(), anyInt(), any(), nullable(String.class));
        }
    }
