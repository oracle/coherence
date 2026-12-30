/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.journal2.JournalRecoveryGuard;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Binary;

import java.io.IOException;
import java.util.List;

import org.junit.Test;
import org.mockito.Answers;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

/**
 * Ownership-response evidence compatibility controls.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public class JournalRecoveryEvidenceMessageTest
    {
    @Test
    public void shouldReadStoredEvidenceRequestOnlyWhenExplicitlySelected() throws Exception
        {
        for (var logical : new PartitionSet[]{null,
                new PartitionSet(1), new PartitionSet(1, 0)})
            {
            var message = ownership();
            message.setLogicalComparisons(logical);
            var buffer = new ByteArrayWriteBuffer(256);
            message.write(buffer.getBufferOutput());
            var input = buffer.getReadBuffer().getBufferInput();
            var read = ownership();
            read.read(input);
            assertEquals(logical, read.getLogicalComparisons());
            assertEquals(0, input.available());
            if (logical != null)
                {
                var truncated = buffer.getReadBuffer().getReadBuffer(0, buffer.length() - 1);
                assertThrows(IOException.class, () -> ownership().read(truncated.getBufferInput()));
                buffer.getBufferOutput(buffer.length()).writeByte(1);
                assertThrows(IOException.class, () -> ownership().read(buffer.getReadBuffer().getBufferInput()));
                }
            }
        }

    private static PartitionedService.OwnershipRequest ownership()
        {
        var request = new PartitionedService.OwnershipRequest();
        request.setService(mock(PartitionedService.class));
        request.setSenderMemberSet(new com.tangosol.coherence.component.net.MemberSet());
        request.setRequestAssignments(new int[][]{{0, 0}});
        request.setRecoveryPartitions(new PartitionSet(1, 0));
        return request;
        }

    @Test
    public void shouldRoundTripEvidenceInOwnershipResponse() throws Exception
        {
        var response = response(true);
        var expected = List.of(new JournalRecoveryGuard.Candidate("0-4-1-1", new Binary(new byte[32])));
        response.setJournalRecoveryEvidence(expected);
        var buffer = new ByteArrayWriteBuffer(256);
        response.write(buffer.getBufferOutput());
        var read = response(true);
        read.read(buffer.getReadBuffer().getBufferInput());
        assertTrue(read.isSuccess());
        assertEquals(expected, read.getJournalRecoveryEvidence());
        }

    @Test
    public void shouldReadLegacyBodyAsMissingEvidence() throws Exception
        {
        var buffer = new ByteArrayWriteBuffer(64);
        response(true).write(buffer.getBufferOutput());
        var read = response(true);
        read.read(buffer.getReadBuffer().getBufferInput());
        assertNull(read.getJournalRecoveryEvidence());
        }

    @Test
    public void shouldOmitTrailerForOldDestination() throws Exception
        {
        var response = response(false);
        response.setJournalRecoveryEvidence(List.of());
        var buffer = new ByteArrayWriteBuffer(64);
        response.write(buffer.getBufferOutput());
        var read = response(false);
        read.read(buffer.getReadBuffer().getBufferInput());
        assertNull(read.getJournalRecoveryEvidence());
        }

    @Test
    public void shouldRejectTruncatedTrailer() throws Exception
        {
        var response = response(true);
        response.setJournalRecoveryEvidence(List.of());
        var buffer = new ByteArrayWriteBuffer(64);
        response.write(buffer.getBufferOutput());
        var input = buffer.getReadBuffer().getReadBuffer(0, buffer.length()-1).getBufferInput();
        assertThrows(IOException.class, () -> response(true).read(input));
        }

    @Test
    public void shouldRoundTripRecoveryVersionFloor() throws Exception
        {
        var request = request(true);
        request.setRecoveryVersions(new int[]{100});
        var buffer = new ByteArrayWriteBuffer(128);
        request.write(buffer.getBufferOutput());
        var read = request(true);
        var input = buffer.getReadBuffer().getBufferInput();
        read.read(input);
        assertArrayEquals(new int[]{100}, read.getRecoveryVersions());
        assertEquals("0-1-a-1", read.getGUIDs()[0]);
        assertEquals(0, input.available());
        }

    @Test
    public void shouldOmitRecoveryVersionsForLegacyDestination() throws Exception
        {
        var request = request(false);
        request.setRecoveryVersions(new int[]{100});
        var buffer = new ByteArrayWriteBuffer(128);
        request.write(buffer.getBufferOutput());
        var read = request(false);
        var input = buffer.getReadBuffer().getBufferInput();
        read.read(input);
        assertNull(read.getRecoveryVersions());
        assertEquals(0, input.available());
        }

    @Test
    public void shouldRejectInvalidRecoveryVersions() throws Exception
        {
        for (int[] versions : new int[][]{new int[]{1, 2}, new int[]{-1}, new int[]{Integer.MAX_VALUE}})
            {
            var request = request(true);
            request.setRecoveryVersions(versions);
            assertThrows(IOException.class, () -> request.write(new ByteArrayWriteBuffer(128).getBufferOutput()));
            }
        var request = request(true);
        request.setRecoveryVersions(new int[]{100});
        var buffer = new ByteArrayWriteBuffer(128);
        request.write(buffer.getBufferOutput());
        assertThrows(IOException.class, () -> request(true).read(
                buffer.getReadBuffer().getReadBuffer(0, buffer.length() - 1).getBufferInput()));
        buffer.getBufferOutput(buffer.length() - 8).writeInt(2);
        assertThrows(IOException.class, () -> request(true).read(buffer.getReadBuffer().getBufferInput()));
        }

    @Test
    public void shouldAdvanceAboveAllObservedGenerationsBeforeAssigningOwnership()
        {
        for (int existing : new int[]{0, 5, 200})
            {
            var service = mock(PartitionedService.class);
            var control = mock(PartitionedService.PartitionControl.class);
            org.mockito.Mockito.when(service.ensurePartitionControl(0)).thenReturn(control);
            org.mockito.Mockito.when(service.getOwnershipVersion(0)).thenReturn(existing);
            var request = request(true);
            request.setRecoveryVersions(new int[]{100});
            org.mockito.Mockito.doCallRealMethod().when(service).lockForRecovery(request);
            service.lockForRecovery(request);
            var order = org.mockito.Mockito.inOrder(service);
            if (existing < 100)
                order.verify(service).setOwnershipVersion(0, 100);
            else
                org.mockito.Mockito.verify(service, org.mockito.Mockito.never())
                        .setOwnershipVersion(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
            order.verify(service).assignPrimaryPartition(0, 'r');
            }
        }

    private static PartitionedService.PartitionRecoverRequest request(boolean compatible)
        {
        var service = mock(PartitionedService.class, invocation ->
            invocation.getMethod().getName().equals("isVersionCompatible")
                ? compatible : Answers.RETURNS_DEFAULTS.answer(invocation));
        var request = new PartitionedService.PartitionRecoverRequest();
        request.setService(service);
        request.setGUIDs(new String[]{"0-1-a-1"});
        request.setPartsAssign(new PartitionSet(2));
        return request;
        }

    private static PartitionedService.OwnershipResponse response(boolean compatible)
        {
        var service = mock(PartitionedService.class, invocation ->
            invocation.getMethod().getName().equals("isVersionCompatible")
                ? compatible : Answers.RETURNS_DEFAULTS.answer(invocation));
        var response = new PartitionedService.OwnershipResponse();
        response.setService(service);
        response.setSuccess(true);
        return response;
        }
    }
