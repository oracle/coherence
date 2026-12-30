/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.RequestContext;
import com.tangosol.coherence.component.net.RequestStatus;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.BinaryMap;
import com.tangosol.util.Binary;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** A retried GET must renegotiate with the replacement owner before sending. */
public class StreamingGetTest
    {
    @Test public void shouldFallBackWhenRetryMovesToAnOlderOwner()
        {
        Fixture f = new Fixture(true, false);
        f.retry = true;
        assertEquals(RAW, f.map.getReadBuffer(KEY).toBinary());
        assertEquals(List.of(true, false), f.requested);
        verify(f.service).unregisterRequestContext(null);
        assertTrue(f.cleared);
        }
    @Test public void shouldResumeStreamingWhenRetryMovesToACapableOwner()
        {
        Fixture f = new Fixture(false, true);
        f.retry = true;
        f.response = new Binary[] {ValueCompression.ENABLED.store(RAW).binary()};
        assertEquals(RAW, f.map.getReadBuffer(KEY).toBinary());
        assertEquals(List.of(false, true), f.requested);
        }
    @Test public void shouldKeepBinaryViewOnLogicalResponses()
        {
        Fixture f = new Fixture(true, true);
        assertSame(RAW, f.map.get(KEY));
        assertEquals(List.of(false), f.requested);
        }
    @Test public void shouldRejectUnnegotiatedOrMalformedResponses()
        {
        Fixture legacy = new Fixture(false, false);
        legacy.response = new Binary[] {ValueCompression.ENABLED.store(RAW).binary()};
        assertThrows(IllegalStateException.class, () -> legacy.map.getReadBuffer(KEY));
        for (Object response : new Object[] {new Object[0], new Object[] {"frame"}, new Binary[] {RAW,RAW}})
            {
            Fixture f = new Fixture(true, true); f.response = response;
            assertThrows(IllegalStateException.class, () -> f.map.getReadBuffer(KEY));
            assertTrue(f.cleared);
            }
        }

    static class Fixture
        {
        Fixture(boolean first, boolean second)
            {
            one.setId(1); two.setId(2);
            when(service.getServiceMemberSet()).thenReturn(members);
            when(members.getMember(anyInt())).thenAnswer(i -> i.getArgument(0, Integer.class) == 1 ? one : two);
            when(service.supportsStreamingReads(same(one))).thenReturn(first);
            when(service.supportsStreamingReads(same(two))).thenReturn(second);
            when(service.instantiateMessage(anyString())).thenAnswer(i -> message());
            when(service.instantiateMessage(anyInt())).thenAnswer(i -> message());
            when(service.poll(any())).thenAnswer(i ->
                {requested.add(((PartitionedCache.GetRequest) i.getArgument(0)).isReadBufferRequested()); return response;});
            }
        PartitionedCache.GetRequest message()
            {
            var message = new PartitionedCache.GetRequest(); message.setService(service); return message;
            }
        final PartitionedCache service = mock(PartitionedCache.class);
        final ServiceMemberSet members = mock(ServiceMemberSet.class);
        final Member one = new Member(), two = new Member();
        final List<Boolean> requested = new ArrayList<>();
        boolean retry, cleared;
        Object response = RAW;
        final BinaryMap map = new BinaryMap()
            {
            public PartitionedCache getService() {return service;}
            protected RequestContext registerRequestContext(boolean required) {return null;}
            protected void clearStatus(RequestStatus status) {cleared = true;}
            protected boolean checkResponse(DistributedCacheKeyRequest message, Object value)
                {return !retry || requested.size() > 1;}
            protected KeyRequestStatus ensureRequestTarget(Binary key, KeyRequestStatus status, DistributedCacheKeyRequest message)
                {
                KeyRequestStatus target = mock(KeyRequestStatus.class);
                MemberSet owners = mock(MemberSet.class);
                when(owners.getFirstId()).thenReturn(requested.isEmpty() ? 1 : 2);
                when(target.getOwnerSet()).thenReturn(owners);
                return target;
                }
            };
        }
    static final Binary RAW = new Binary(new byte[100000]);
    static final Binary KEY = new Binary(new byte[] {1});
    }
