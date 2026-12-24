/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.oracle.coherence.common.io.BufferManagers;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.Packet;
import com.tangosol.coherence.component.net.Poll;
import com.tangosol.coherence.component.net.memberSet.SingleMemberSet;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.net.packet.messagePacket.Directed;
import com.tangosol.coherence.component.net.packet.notifyPacket.Ack;
import com.tangosol.coherence.component.util.Queue;
import com.tangosol.coherence.component.util.daemon.queueProcessor.packetProcessor.PacketReceiver;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;

/** Hold the middle packet of a Grid response. No sockets or service threads. */
public class MultipartTrace
    {
    private static final int MESSAGE_ID = 17;

    public static void main(String[] args) throws IOException
        {
        System.setProperty("coherence.log.level", "2");
        trace(false);
        trace(true);
        }

    private static void trace(boolean senderLeaves) throws IOException
        {
        var sender = member(1);
        var caller = member(2);
        var grid = new FixtureGrid(sender);
        var receiver = new Receiver(grid, sender, caller);
        var poll = new PendingPoll(sender);
        long id = grid.getPollArray().add(poll);

        var response = new Grid.Response();
        response.setService(grid);
        response.setFromMember(sender);
        response.setToMemberSet(SingleMemberSet.instantiate(caller));
        response.setToPollId(id);
        response.setValue("x".repeat(600));
        var body = new ByteArrayWriteBuffer(1024);
        grid.serializeMessage(response, body.getBufferOutput());
        // A single recipient needs no publisher or base set for packetization.
        response.packetize(null, null, body.getReadBuffer(), 256, 256);
        check(response.getMessagePartCount() == 3, "Need three packets");
        // This is the first response to this caller, but the sender has sent other messages.
        ((Directed) response.getPacket(0)).setToMessageId(1);
        response.setFromMessageId(MESSAGE_ID);

        receiver.deliver(response, 0);
        receiver.deliver(response, 2);
        var partial = (Message) sender.getMessageIncoming().get(1L);
        check(partial != null && partial.getNullPacketCount() == 1 && partial.getPacket(1) == null
                && sender.getMessagePile().get(MESSAGE_ID) == partial && grid.getQueue().isEmpty()
                && response.getPacket(1).getToId() == caller.getId()
                && sender.getLastIncomingMessageId() == 0 && !poll.isClosed(), "Gap in reassembly");
        System.out.println("ACKs for 0 and 2, missing 1, no dispatch, poll open");

        if (senderLeaves)
            {
            // Drive the two independent departure callbacks without a membership service.
            receiver.discardPartialMessage();
            check(sender.getMessagePile() == null && sender.getMessageIncoming() == null
                    && grid.getQueue().isEmpty() && !poll.isClosed(), "Receiver cleanup");
            poll.onLeft(sender);
            check(poll.isClosed() && poll.getLeftMemberSet().contains(sender)
                    && poll.getRespondedMemberSet().isEmpty() && grid.getPollArray().get(id) == null,
                    "Departure should close the poll without a response");
            System.out.println("Sender left, partial message discarded, poll closed without a reply");
            return;
            }

        receiver.deliver(response, 1);
        check(grid.getQueue().size() == 1 && sender.getMessagePile().isEmpty()
                && sender.getLastIncomingMessageId() == MESSAGE_ID && !poll.isClosed(), "Reassembly");
        var reply = (Grid.Response) grid.getQueue().removeNoWait();
        check(reply == partial && reply.getNullPacketCount() == 0, "Incomplete response");
        System.out.println("ACK for 1, one complete message, poll open");

        check(grid.deserializeMessage(reply) && response.getValue().equals(reply.getValue())
                && reply.getPoll() == poll && !poll.isClosed(), "Response decode or correlation");
        grid.onMessage(reply);
        check(poll.isClosed() && poll.getRespondedMemberSet().contains(sender)
                && grid.getPollArray().get(id) == null, "Poll completion");
        System.out.println("Response dispatched, poll closed and removed");
        }

    private static Member member(int id)
        {
        var member = new Member();
        member.setId(id);
        member.setPreferredPacketLength(256);
        member.initCommSupport();
        return member;
        }

    @SuppressWarnings("unchecked") // Inherited raw return types on the generated service.
    private static class FixtureGrid extends PartitionedCache
        {
        FixtureGrid(Member sender)
            {
            setSerializer(ExternalizableHelper.ensureSerializer(null));
            setBufferManager(BufferManagers.getHeapManager());
            setServiceId(3);
            var members = new ServiceMemberSet();
            members.add(sender);
            setServiceMemberSet(members);
            }
        }

    private static class PendingPoll extends Poll
        {
        PendingPoll(Member sender)
            {
            setRemainingMemberSet(SingleMemberSet.instantiate(sender));
            }
        }

    private static class Receiver extends PacketReceiver
        {
        private final Grid grid;
        private final Member sender;
        private final Member caller;

        Receiver(Grid grid, Member sender, Member caller)
            {
            super(null, null, false);
            this.grid = grid;
            this.sender = sender;
            this.caller = caller;
            setPreferredPacketLength(256);
            setBufferManager(grid.getBufferManager());
            setAckSendQueue(new Queue());
            }

        @Override
        public Member getMember(int id)
            {
            return id == sender.getId() ? sender : null;
            }

        @Override
        public int getMemberId()
            {
            return caller.getId();
            }

        @Override
        public Grid getService(int id)
            {
            return id == grid.getServiceId() ? grid : null;
            }

        void discardPartialMessage()
            {
            cleanup(sender);
            }

        void deliver(Message message, int part) throws IOException
            {
            var packet = message.getPacket(part);
            packet.setFromMessageId(message.getFromMessageId());
            onPacket(roundTrip(packet, caller));

            // Close each ACK after onPacket, bypassing the publisher's batching and timers.
            var outgoing = (Ack) getAckSendQueue().removeNoWait();
            check(outgoing != null, "No ACK for part " + part);
            outgoing.close(sender);
            var ack = (Ack) roundTrip(outgoing, sender);
            check(ack.getFromId() == caller.getId() && ack.getToId() == sender.getId()
                    && ack.getNotifyCount() == 1 && ack.getMessageId(0) == MESSAGE_ID
                    && ack.getMessagePartIndex(0) == part, "ACK for part " + part);
            check(ack.getContiguousFromMessageId() == MESSAGE_ID
                    && ack.getContiguousFromMessagePartIndex() == (part == 1 ? 2 : 0), "Contiguous part");
            check(packet.registerAck(caller) && packet.getToId() == 0, "ACK registration");
            }

        private Packet roundTrip(Packet packet, Member destination) throws IOException
            {
            var bytes = new ByteArrayWriteBuffer(256);
            packet.write(bytes.getBufferOutput());
            var buffer = getBufferManager().acquire(bytes.length()).put(bytes.toByteArray()).flip();
            return Packet.extract(null, buffer, getBufferManager(), new Packet[1], destination.getId())[0];
            }
        }

    private static void check(boolean condition, String message)
        {
        if (!condition)
            {
            throw new AssertionError(message);
            }
        }
    }
