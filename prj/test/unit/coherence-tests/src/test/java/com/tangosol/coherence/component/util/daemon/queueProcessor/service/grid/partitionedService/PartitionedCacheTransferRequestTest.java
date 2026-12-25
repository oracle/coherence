/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService;

import com.tangosol.coherence.component.net.Lease;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.serviceMemberSet.MasterMemberSet;

import com.tangosol.internal.net.ContinuousAggregationSupport;
import com.tangosol.internal.net.cluster.DefaultClusterDependencies;
import com.tangosol.internal.net.cluster.DefaultMemberIdentity;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.SimplePofContext;

import com.tangosol.net.partition.VersionedOwnership;

import com.tangosol.util.Binary;
import com.tangosol.util.SimpleMapEntry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Tests transfer decoding while cluster and service departure notifications
 * are at different stages.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class PartitionedCacheTransferRequestTest
    {
    @Parameterized.Parameters(name = "serializer={0}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][] {{"pof"}, {"java"}});
        }

    public PartitionedCacheTransferRequestTest(String sSerializer)
        {
        m_serializer = "pof".equals(sSerializer) ? new SimplePofContext() : new DefaultSerializer();
        }

    @Test
    public void shouldReadFinalTransferAfterSenderLeavesCluster()
            throws Exception
        {
        assertTransfer(true, null, true, false, true);
        }

    @Test
    public void shouldReadEventHistoryAfterSenderLeavesCluster()
            throws Exception
        {
        assertTransfer(true, EVENTS, true, false, true);
        }

    @Test
    public void shouldReadIntermediateTransferAfterSenderLeavesCluster()
            throws Exception
        {
        assertTransfer(false, null, true, false, true);
        }

    @Test
    public void shouldReadAggregationStateAfterSenderLeavesCluster()
            throws Exception
        {
        assertTransfer(true, EVENTS, true, true, true);
        }

    @Test
    public void shouldReadIntermediateAggregationStateAfterSenderLeavesCluster()
            throws Exception
        {
        assertTransfer(false, null, true, true, true);
        }

    @Test
    public void shouldReadTransferFromCurrentMember()
            throws Exception
        {
        assertTransfer(true, EVENTS, true, true, false);
        }

    @Test
    public void shouldReadTransferWithoutAggregationCapability()
            throws Exception
        {
        assertTransfer(true, EVENTS, false, false, false);
        }

    private void assertTransfer(boolean fLast, Binary binEvents, boolean fAggregates,
                                boolean fState, boolean fDeparted)
            throws Exception
        {
        Member sender   = member(1);
        Member receiver = member(2);

        MasterMemberSet cluster = new MasterMemberSet();
        cluster.add(sender);
        cluster.add(receiver);
        cluster.setThisMember(receiver);
        cluster.setServiceVersion(sender.getId(), "27.01.0");
        cluster.setServiceVersion(receiver.getId(), "27.01.0");

        ServiceMemberSet members = new ServiceMemberSet();
        members.add(sender);
        members.add(receiver);
        members.setThisMember(receiver);
        if (fAggregates)
            {
            for (Member member : new Member[] {sender, receiver})
                {
                members.ensureMemberConfigMap(member.getId()).put(
                        ContinuousAggregationSupport.MEMBER_CONFIG_KEY,
                        ContinuousAggregationSupport.MEMBER_CONFIG_VERSION);
                }
            }

        TestCache service = new TestCache(m_serializer);
        service.setClusterMemberSet(cluster);
        service.setServiceMemberSet(members);

        VersionedOwnership owners = new VersionedOwnership(1, 7);
        owners.setOwners(new int[] {sender.getId(), receiver.getId()});

        PartitionedCache.TransferRequest outgoing = new PartitionedCache.TransferRequest();
        outgoing.setService(service);
        outgoing.setToMemberSet(MemberSet.instantiate(receiver));
        outgoing.setPartition(23);
        outgoing.setPartitionVersion(91);
        outgoing.setOwners(owners);
        outgoing.setLastInPartition(fLast);
        outgoing.setLastInTransfer(fLast);
        outgoing.setCacheId(-1);
        outgoing.setResource(new Map.Entry[0]);
        outgoing.setLease(new Lease[0]);
        outgoing.setListener(new Map.Entry[0]);
        outgoing.setEventsStoreBinary(binEvents);
        outgoing.setMapEventVersion(EVENT_VERSION);
        Map.Entry[] aState = fState
                ? new Map.Entry[] {new SimpleMapEntry(new Binary(new byte[] {4, 5}),
                                                      new Binary(new byte[] {6, 7, 8}))}
                : new Map.Entry[0];
        outgoing.setContinuousAggregationState(fState ? aState.clone() : null);

        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(256);
        outgoing.write(buffer.getBufferOutput());

        if (fDeparted)
            {
            assertTrue(cluster.remove(sender));
            assertEquals(0, cluster.getServiceVersionInt(sender.getId()));
            assertFalse(service.isVersionCompatible(sender, 21, 6, 0));
            assertSame(sender, members.getMember(sender.getId()));
            assertTrue(service.isContinuousAggregationCompatible(sender));
            }

        PartitionedCache.TransferRequest incoming = new PartitionedCache.TransferRequest();
        incoming.setService(service);
        incoming.setFromMember(sender);
        ReadBuffer.BufferInput input = buffer.getReadBuffer().getBufferInput();
        incoming.read(input);

        assertEquals("the complete transfer must be consumed", 0, input.available());
        assertEquals(EVENT_VERSION, incoming.getMapEventVersion());
        assertEquals(binEvents, incoming.getEventsStoreBinary());
        assertEquals(23, incoming.getPartition());
        assertEquals(91, incoming.getPartitionVersion());
        assertEquals(fLast, incoming.isLastInPartition());
        assertEquals(fLast, incoming.isLastInTransfer());
        assertArrayEquals(owners.getOwners(), incoming.getOwners().getOwners());
        if (fAggregates)
            {
            assertArrayEquals(aState, incoming.getContinuousAggregationState());
            }
        else
            {
            assertNull(incoming.getContinuousAggregationState());
            }
        }

    private static Member member(int nId)
            throws Exception
        {
        DefaultMemberIdentity identity = new DefaultMemberIdentity();
        identity.setClusterName(System.getProperty("coherence.cluster"));
        identity.setMemberName("transfer-member-" + nId);
        DefaultClusterDependencies dependencies = new DefaultClusterDependencies();
        dependencies.setMemberIdentity(identity);

        Member member = new Member();
        member.configure(dependencies, InetAddress.getLoopbackAddress(), 7574 + nId,
                7574 + nId, new int[] {1, 1, nId});
        member.setId(nId);
        return member;
        }

    private static class TestCache
            extends PartitionedCache
        {
        TestCache(Serializer serializer)
            {
            setSerializer(serializer);
            }
        }

    private static final long EVENT_VERSION = 12345L;
    private static final Binary EVENTS = new Binary(new byte[] {1, 2, 3});

    private final Serializer m_serializer;
    }
