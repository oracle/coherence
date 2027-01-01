/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.serviceMemberSet.MasterMemberSet;
import com.tangosol.coherence.component.net.requestContext.asyncContext.AsyncProcessorContext;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.BinaryMap;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.Storage;

import com.tangosol.net.RequestTimeoutException;
import com.tangosol.net.internal.PartitionInfo;
import com.tangosol.net.security.StorageAccessAuthorizer;
import com.tangosol.util.Binary;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.SparseArray;
import com.tangosol.util.processor.AsynchronousProcessor;

import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

/**
 * Owner-side admission, failure and cleanup without a live cluster.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
public class PartitionedCacheReadOnlyInvokeTest
    {
    @Before
    public void setUp()
        {
        when(agent.characteristics()).thenReturn(InvocableMap.EntryProcessor.READ_ONLY);
        doCallRealMethod().when(service).onInvokeRequest(request);
        doCallRealMethod().when(service).onReadOnlyInvoke(request, response, storage, 0);
        when(service.instantiateMessage("Response")).thenReturn(response);
        when(service.validateRequestForStorage(request, response, true)).thenReturn(storage);
        when(service.pinOwnedPartition(0, 0)).thenReturn(true);
        when(service.ensureInvocationContext(0)).thenReturn(ctx);
        when(service.getResourceCoordinator()).thenReturn(mock(PartitionedCache.ResourceCoordinator.class));
        when(service.isReadOnlyInvocationCompatible()).thenReturn(true);
        when(request.getKey()).thenReturn(key);
        when(request.deserializeProcessor()).thenReturn(agent);
        when(storage.getDirectInvocationMap(0)).thenReturn(map);
        when(storage.snapshotSingleReadOnly(key, map, 0)).thenReturn(entry);
        when(entry.getStorage()).thenReturn(storage);
        doReturn(service).when(ctx).getService();
        }

    @Test
    public void shouldBypassLockAndCommitOnOwner()
        {
        Binary result = new Binary(new byte[] {42});
        when(storage.invokeReadOnly(entry, agent, false)).thenReturn(result);
        service.onInvokeRequest(request);
        verify(service).checkQuorum(request, true);
        verify(service).registerSingleResult(null, key, result);
        verify(response).setValue(result);
        verify(request).setProcessedPartition(0);
        verify(service).post(response);
        verify(ctx, never()).lockEntry(any(), any(Binary.class), anyBoolean());
        verify(ctx, never()).postInvoke();
        verify(service).unpinPartition(0);
        verify(service).releaseInvocationContext(ctx);
        }

    @Test
    public void shouldRetryBeforeDeserializingOnOwnershipChange()
        {
        when(service.pinOwnedPartition(0, 0)).thenReturn(false);
        service.onInvokeRequest(request);
        verify(request, never()).deserializeProcessor();
        verify(response).setResult(PartitionedCache.Response.RESULT_RETRY);
        verify(service).post(response);
        verify(service, never()).unpinPartition(0);
        }

    @Test
    public void shouldNotRunDuplicate()
        {
        when(service.postPriorResult(null, key, response)).thenReturn(true);
        service.onInvokeRequest(request);
        verify(service, never()).pinOwnedPartition(anyInt(), anyInt());
        verify(request, never()).deserializeProcessor();
        }

    @Test
    public void shouldNotAdmitAnOrdinaryProcessorUnderReadQuorum()
        {
        when(request.deserializeProcessor()).thenReturn(mock(InvocableMap.EntryProcessor.class));
        assertRejected();
        verify(service, never()).checkQuorum(any(), anyBoolean());
        }

    @Test
    public void shouldRejectMixedVersions()
        {
        when(service.isReadOnlyInvocationCompatible()).thenReturn(false);
        assertRejected();
        verify(request, never()).deserializeProcessor();
        }

    @Test
    public void shouldRequireWriteQuorumBeforeCoordinatedRead()
        {
        when(storage.getDirectInvocationMap(0)).thenReturn(null);
        doThrow(new SecurityException()).when(service).checkQuorum(request, false);
        assertRejected();
        verify(service).checkQuorum(request, false);
        }

    @Test
    public void shouldPublishAdditionalEntriesEnlistedByReadThrough()
        {
        Storage.EntryStatus primary = mock(Storage.EntryStatus.class);
        java.util.List<Storage.EntryStatus> statuses = java.util.List.of(primary, mock(Storage.EntryStatus.class));
        PartitionedCache.BatchContext batch = mock(PartitionedCache.BatchContext.class);
        when(storage.getDirectInvocationMap(0)).thenReturn(null);
        doReturn(primary).when(ctx).lockEntry(storage, key, false);
        doReturn(statuses).when(ctx).getEntryStatuses();
        when(service.instantiateBatchContext(response)).thenReturn(batch);
        when(storage.snapshotCoordinatedEntry(key, null)).thenReturn(entry);

        service.onInvokeRequest(request);
        verify(service).checkQuorum(request, false);
        verify(storage).get(ctx, primary, key);
        verify(storage).invokeReadOnly(entry, agent, true);
        verify(service).processChanges(null, null, 0L, statuses, batch);
        verify(service).releaseInvocationContext(ctx);
        verify(service).unpinPartition(0);
        }

    @Test
    public void shouldCheckReadPermissionBeforeProcessorOrEvents()
        {
        StorageAccessAuthorizer auth = mock(StorageAccessAuthorizer.class);
        when(storage.getAccessAuthorizer()).thenReturn(auth);
        doThrow(new SecurityException()).when(auth).checkRead(entry, null, StorageAccessAuthorizer.REASON_INVOKE);
        assertRejected();
        verify(auth).checkRead(entry, null, StorageAccessAuthorizer.REASON_INVOKE);
        }

    @Test
    public void shouldRejectUnownedJobBeforeProcessorAndReplayCompletedPartition()
        {
        PartitionedCache.InvokeAllRequest.InvokeJob job = mock(PartitionedCache.InvokeAllRequest.InvokeJob.class);
        PartitionedCache.ReadOnlyInvokeAllRequest batch = mock(PartitionedCache.ReadOnlyInvokeAllRequest.class);
        PartitionedCache.PartialMapResponse reply = mock(PartitionedCache.PartialMapResponse.class);
        PartitionedCache.ResultInfo prior = mock(PartitionedCache.ResultInfo.class);
        Object[] keys = new Object[1];
        Object[] values = new Object[1];
        Binary result = new Binary(new byte[] {42});
        when(job.getRequest()).thenReturn(batch);
        when(job.getResponse()).thenReturn(reply);
        when(job.getMap()).thenReturn(java.util.Map.of(key, key));
        when(reply.getKey()).thenReturn(keys);
        when(reply.getValue()).thenReturn(values);
        when(reply.getSize()).thenReturn(1);
        when(service.getKnownStorage(0)).thenReturn(storage);
        when(service.getResultInfo(null)).thenReturn(prior);
        when(prior.extractResults(0)).thenReturn(java.util.Map.of(key, result));
        doCallRealMethod().when(service).onInvokeAllRequest(job);

        when(service.pinOwnedPartition(0, 0)).thenReturn(false, true);
        service.onInvokeAllRequest(job);
        verify(reply).rejectPartition(0);
        verify(reply).setSize(0);
        verify(prior, never()).extractResults(0);
        service.onInvokeAllRequest(job);
        org.junit.Assert.assertEquals(key, keys[0]);
        org.junit.Assert.assertEquals(result, values[0]);
        verify(service).unpinPartition(0);
        verify(job, never()).deserializeProcessor();
        verify(service, never()).ensureInvocationContext(0);
        }

    @Test
    public void shouldCheckBothCalendarAndCommercialVersionLines()
        {
        MasterMemberSet cluster = mock(MasterMemberSet.class);
        when(service.isReadOnlyInvocationCompatible()).thenCallRealMethod();
        when(service.isVersionCompatible(27, 1, 0, 0, 0)).thenReturn(false);
        when(service.getClusterMemberSet()).thenReturn(cluster);
        when(service.getServiceMemberSet()).thenReturn(mock(ServiceMemberSet.class));
        when(cluster.isVersionConsistent()).thenReturn(true);
        for (String version : new String[] {"15.0.0.27.01", "27.01", "15.1.1.27.07"})
            {
            when(cluster.getMinimumVersion()).thenReturn(ServiceMemberSet.parseVersion(version));
            assertTrue(version, service.isReadOnlyInvocationCompatible());
            }
        for (String version : new String[] {"15.0.0.26.10", "26.10", "26.1.0.0.1", "15.1.1.0.4"})
            {
            when(cluster.getMinimumVersion()).thenReturn(ServiceMemberSet.parseVersion(version));
            assertFalse(version, service.isReadOnlyInvocationCompatible());
            }

        when(cluster.isVersionConsistent()).thenReturn(false);
        when(cluster.toIdArray()).thenReturn(new int[] {1, 2});
        when(cluster.getServiceVersionInt(1)).thenReturn(ServiceMemberSet.parseVersion("15.0.0.27.01"));
        when(cluster.getServiceVersionInt(2)).thenReturn(ServiceMemberSet.parseVersion("26.1.0.0.1"));
        assertFalse(service.isReadOnlyInvocationCompatible());
        when(cluster.getServiceVersionInt(2)).thenReturn(ServiceMemberSet.parseVersion("27.1.0.0.0"));
        assertTrue(service.isReadOnlyInvocationCompatible());
        }

    @Test
    public void shouldIgnoreOnlyPreWelcomeVersionPlaceholders()
        {
        MasterMemberSet  cluster = mock(MasterMemberSet.class);
        ServiceMemberSet members = mock(ServiceMemberSet.class);
        when(service.isReadOnlyInvocationCompatible()).thenCallRealMethod();
        when(service.isVersionCompatible(27, 1, 0, 0, 0)).thenReturn(false);
        when(service.getClusterMemberSet()).thenReturn(cluster);
        when(service.getServiceMemberSet()).thenReturn(members);
        when(cluster.toIdArray()).thenReturn(new int[] {1, 2});
        when(cluster.getServiceVersionInt(1)).thenReturn(ServiceMemberSet.encodeVersion(27, 1, 0, 0, 0));
        when(cluster.getServiceVersionInt(2)).thenReturn(ServiceMemberSet.parseVersion(ClusterService.VERSION_BARRIER));

        when(cluster.getState(2)).thenReturn(ServiceMemberSet.MEMBER_NEW);
        assertTrue(service.isReadOnlyInvocationCompatible());
        when(cluster.getState(2)).thenReturn(ServiceMemberSet.MEMBER_JOINING);
        assertTrue(service.isReadOnlyInvocationCompatible());
        when(members.contains(2)).thenReturn(true);
        assertFalse(service.isReadOnlyInvocationCompatible());
        when(members.contains(2)).thenReturn(false);
        when(cluster.getState(2)).thenReturn(ServiceMemberSet.MEMBER_JOINED);
        assertFalse(service.isReadOnlyInvocationCompatible());
        when(cluster.getState(2)).thenReturn(ServiceMemberSet.MEMBER_JOINING);
        when(cluster.getServiceVersionInt(2)).thenReturn(ServiceMemberSet.encodeVersion(26, 10, 0));
        assertFalse(service.isReadOnlyInvocationCompatible());
        when(cluster.getServiceVersionInt(2)).thenReturn(0);
        assertFalse(service.isReadOnlyInvocationCompatible());
        }

    @Test
    public void shouldRecheckVersionWhenResumingDeferredInvocation()
        {
        when(service.isReadOnlyInvocationCompatible()).thenReturn(false);
        assertDeferredFailure(Long.MAX_VALUE, UnsupportedOperationException.class);
        verify(service).isReadOnlyInvocationCompatible();
        }

    @Test
    public void shouldExpireDeferredInvocationWithoutSendingIt()
        {
        assertDeferredFailure(1L, RequestTimeoutException.class);
        }

    private void assertDeferredFailure(long deadline, Class<? extends Throwable> failure)
        {
        var coordinator = spy(new PartitionedCache.RequestCoordinator());
        var context = spy(new AsyncProcessorContext());
        var processor = mock(AsynchronousProcessor.class);
        var cache = mock(BinaryMap.class);
        var member = mock(Member.class);
        PartitionInfo old = new PartitionInfo(member, 1);
        PartitionInfo next = new PartitionInfo(member, 2);
        old.setDeferredRequests(new SparseArray<>());
        old.getDeferredRequests().set(1L, request);
        coordinator.getDeferredRequestCounter().set(1);
        doReturn(service).when(coordinator).getService();
        doReturn(old).when(coordinator).getPartitionInfo(0);
        doReturn(next).when(coordinator).instantiatePartitionInfo(member, 2);
        doNothing().when(coordinator).setPartitionInfo(0, next);
        doNothing().when(coordinator).decrementBacklog(member, 1);
        doNothing().when(coordinator).doSubmit(request, member);
        when(service.getOwnershipVersion(0)).thenReturn(2);
        when(service.getServiceState()).thenReturn(PartitionedCache.SERVICE_STARTED);
        doReturn(service).when(context).getService();
        doReturn(cache).when(context).getCache();
        when(cache.isActive()).thenReturn(true);
        context.setAsyncProcessor(processor);
        when(request.getRequestContext()).thenReturn(context);
        when(request.getRequestTimeout()).thenReturn(deadline);

        coordinator.transitionPartitionOwner(0, member);
        verify(processor).onException(isA(failure));
        verify(processor).onComplete();
        verify(coordinator, never()).doSubmit(any(), any());
        verify(coordinator).decrementBacklog(member, 1);
        assertEquals(0, next.getCounter().get());
        assertEquals(0, coordinator.getDeferredRequestCounter().get());

        // A later response from another partition cannot finish the context again.
        context.processException(new IllegalStateException());
        context.processCompletion();
        verify(processor, times(1)).onComplete();
        verify(processor, times(1)).onException(any());
        verify(service, times(1)).unregisterRequestContext(context);
        }

    private void assertRejected()
        {
        service.onInvokeRequest(request);
        verify(response).setResult(PartitionedCache.Response.RESULT_FAILURE);
        verify(service).post(response);
        verify(storage, never()).invokeReadOnly(any(), any(), anyBoolean());
        verify(ctx, never()).lockEntry(any(), any(Binary.class), anyBoolean());
        verify(service).unpinPartition(0);
        verify(service).releaseInvocationContext(ctx);
        }

    private final PartitionedCache service = mock(PartitionedCache.class);
    private final PartitionedCache.ReadOnlyInvokeRequest request = mock(PartitionedCache.ReadOnlyInvokeRequest.class);
    private final PartitionedCache.Response response = mock(PartitionedCache.Response.class);
    private final PartitionedCache.InvocationContext ctx = spy(new PartitionedCache.InvocationContext());
    private final Storage storage = mock(Storage.class);
    private final Storage.BinaryEntry entry = mock(Storage.BinaryEntry.class);
    private final InvocableMap.EntryProcessor agent = mock(InvocableMap.EntryProcessor.class);
    private final Binary key = new Binary(new byte[] {1});
    private final HashMap map = new HashMap();
    }
