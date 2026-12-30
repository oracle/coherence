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

/** A PUT retries with logical bytes when the recipient or policy changes. */
public class StreamingPutTest
    {
    @Test public void fallsBackToLegacyOwnerWithoutReserializing() {retry(POLICY, null, true, false);}
    @Test public void fallsBackOnPolicyChangeWithoutReserializing() {retry(POLICY, "2048:64:1250:67108864", true, false);}
    @Test public void retainsFrameForMatchingReplacementOwner() {retry(POLICY, POLICY, true, true);}
    @Test public void legacyFirstAttemptRemainsLogical() {retry(null, POLICY, false, false);}

    @Test public void binaryViewNeverGuessesFrameKind()
        {
        Fixture f = new Fixture(POLICY, POLICY);
        Binary frame = ValueCompression.ENABLED.store(RAW).binary();
        f.map.put(KEY, frame);
        assertEquals(List.of(false), f.requested);
        assertSame(frame, f.values.get(0));
        }

    @Test public void rawDecisionSkipsSecondCompressionAttempt()
        {
        Fixture f = new Fixture(POLICY, POLICY);
        f.map.putObject(KEY, new byte[10], 0, new com.tangosol.io.pof.SimplePofContext());
        assertEquals(List.of(true), f.requested);
        assertEquals(List.of(false), f.compressed);
        }

    @Test public void explicitBufferAndNonPofKeepOrdinaryConverter()
        {
        var converter = new PartitionedCache.ConverterValueToBinary();
        converter.setSerializer(new com.tangosol.io.pof.SimplePofContext());
        assertTrue(converter.canStream());
        try
            {
            PartitionedCache.ConverterValueToBinary.setWriteBuffer(new com.tangosol.io.ByteArrayWriteBuffer(32));
            assertFalse(converter.canStream());
            }
        finally {PartitionedCache.ConverterValueToBinary.setWriteBuffer(null);}
        converter.setSerializer(new com.tangosol.io.DefaultSerializer());
        assertFalse(converter.canStream());
        }

    void retry(String first, String second, boolean a, boolean b)
        {
        Fixture f = new Fixture(first, second); f.retry = true;
        var serializer = new ValueCompressionWriteTest.Script(0, new byte[100000]);
        f.map.putObject(KEY, "x", 1234L, serializer);
        assertEquals(1, serializer.calls);
        assertEquals(List.of(a,b), f.requested);
        Binary expected = com.tangosol.util.ExternalizableHelper.toBinary("x", serializer);
        for (int i = 0; i < 2; i++)
            {
            assertEquals(expected, f.compressed.get(i)
                    ? ValueCompression.ENABLED.readCompressedBuffer(f.values.get(i)).toBinary() : f.values.get(i));
            }
        assertTrue(f.cleared);
        }

    static class Fixture
        {
        Fixture(String first, String second)
            {
            one.setId(1); two.setId(2);
            when(service.getServiceMemberSet()).thenReturn(members);
            when(members.getMember(anyInt())).thenAnswer(i -> i.getArgument(0, Integer.class) == 1 ? one : two);
            when(service.getWritePolicy(same(one), anyLong())).thenReturn(first);
            when(service.getWritePolicy(same(two), anyLong())).thenReturn(second);
            when(service.instantiateMessage(anyString())).thenAnswer(i -> message());
            when(service.instantiateMessage(anyInt())).thenAnswer(i -> message());
            when(service.poll(any())).thenAnswer(i ->
                {
                var m = (PartitionedCache.PutRequest) i.getArgument(0);
                requested.add(m.getWritePolicy() != null); compressed.add(m.isCompressedWrite()); values.add(m.getValue());
                return null;
                });
            }
        PartitionedCache.PutRequest message()
            {var message = new PartitionedCache.PutRequest(); message.setService(service); return message;}
        final PartitionedCache service = mock(PartitionedCache.class);
        final ServiceMemberSet members = mock(ServiceMemberSet.class);
        final Member one = new Member(), two = new Member();
        final List<Boolean> requested = new ArrayList<>(), compressed = new ArrayList<>();
        final List<Binary> values = new ArrayList<>();
        boolean retry, cleared;
        final BinaryMap map = new BinaryMap()
            {
            public PartitionedCache getService() {return service;}
            protected RequestContext registerRequestContext(boolean required) {return new RequestContext();}
            protected void clearStatus(RequestStatus status) {cleared = true;}
            protected boolean checkResponse(DistributedCacheKeyRequest message, Object value)
                {return !retry || requested.size() > 1;}
            protected KeyRequestStatus ensureRequestTarget(Binary key, KeyRequestStatus status, DistributedCacheKeyRequest message)
                {
                KeyRequestStatus target = mock(KeyRequestStatus.class); MemberSet owners = mock(MemberSet.class);
                when(owners.getFirstId()).thenReturn(requested.isEmpty() ? 1 : 2);
                when(target.getOwnerSet()).thenReturn(owners); return target;
                }
            };
        }
    static final String POLICY = ValueCompression.ENABLED.writePolicy();
    static final Binary RAW = new Binary(new byte[100000]);
    static final Binary KEY = new Binary(new byte[] {1});
    }
