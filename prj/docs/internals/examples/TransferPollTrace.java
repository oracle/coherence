/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.Poll;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.TransferRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.TransferResponse;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.partition.PartitionSet;

import java.util.Map;

/** Drive the two transfer polls without moving data or starting a cluster. */
public class TransferPollTrace
    {
    public static void main(String[] args)
        {
        var sender = new Member();
        sender.setId(1);
        var receiver = new Member();
        receiver.setId(2);
        var oldOwner = new ProbeService();
        var newOwner = new ProbeService();

        var request = new TransferRequest();
        request.setStore(0);
        request.setLastInTransfer(true);
        request.setFromMember(sender);
        request.setFromPollId(101);
        var outbound = new Outbound(request, oldOwner, receiver);

        var response = new TransferResponse();
        response.respondTo(request);
        response.setService(oldOwner);
        response.setFromMember(receiver);
        response.setFromPollId(202);
        response.setValue(Map.of(0, TransferRequest.RESPONSE_RELEASE));
        // only the sending copy of type 38 retains the local partition set
        var sent = new TransferResponse();
        sent.setFromPollId(202);
        sent.setPrimaryPartitions(new PartitionSet(1).fill());
        var confirmation = new Confirmation(sent, newOwner, sender);

        // dispatch calls the message handler before the original poll
        response.onReceived();
        var reply = oldOwner.posted;
        if (response.getToPollId() != 101 || reply.getToPollId() != sent.getFromPollId() || outbound.isClosed())
            {
            throw new AssertionError("The return reply must target the second poll");
            }
        outbound.onResponse(response);
        if (!outbound.isClosed() || !Boolean.TRUE.equals(oldOwner.accepted)
                || confirmation.isClosed() || newOwner.control.enabled)
            {
            throw new AssertionError("Sender completion must leave the second poll pending");
            }
        reply.setFromMember(sender);
        confirmation.onResponse(reply);
        if (!confirmation.isClosed() || !newOwner.control.enabled)
            {
            throw new AssertionError("The second poll must release the transfer restriction");
            }
        System.out.println("101 accepted the map. 202 enabled another transfer.");

        // close each kind of poll without receiving a reply
        var lost = new TransferRequest();
        lost.setStore(0);
        lost.setLastInTransfer(true);
        new Outbound(lost, oldOwner, receiver).onLeft(receiver);
        if (!Boolean.FALSE.equals(oldOwner.accepted)
                || !Integer.valueOf(TransferRequest.RESPONSE_REJECT).equals(lost.getResponse()))
            {
            throw new AssertionError("A missing transfer result should become a rejection");
            }

        var pending = new TransferResponse();
        pending.setPrimaryPartitions(new PartitionSet(1).fill());
        newOwner.control.enabled = false;
        var departed = new Confirmation(pending, newOwner, sender);
        departed.onLeft(sender);
        if (!newOwner.control.enabled || !departed.getRespondedMemberSet().isEmpty())
            {
            throw new AssertionError("A departure can release the restriction without a reply");
            }
        System.out.println("Departure rejected the first attempt and released the second poll.");
        }

    private static MemberSet target(Member member)
        {
        var members = new MemberSet();
        members.add(member);
        return members;
        }

    private static class Outbound extends TransferRequest.Poll
        {
        Outbound(TransferRequest request, ProbeService service, Member member)
            {
            super("Poll", request, true);
            onInit();
            setService(service);
            setRemainingMemberSet(target(member));
            }
        }

    private static class Confirmation extends TransferResponse.Poll
        {
        Confirmation(TransferResponse response, ProbeService service, Member member)
            {
            super("Poll", response, true);
            onInit();
            setService(service);
            setRemainingMemberSet(target(member));
            }
        }

    @SuppressWarnings("unchecked")
    private static class ProbeService extends PartitionedCache
        {
        ProbeService()
            {
            setPartitionControl(new PartitionControl[] {control});
            }

        @Override
        public void post(Message message)
            {
            posted = message;
            }

        @Override
        public void onTransferCompleted(boolean success, Object result, PartitionedService.TransferRequest request)
            {
            accepted = success;
            }

        @Override
        public void onPollClosed(Poll poll)
            {
            // these polls were never registered in a service poll array
            }

        private final ProbeControl control = new ProbeControl();
        private Message posted;
        private Boolean accepted;
        }

    private static class ProbeControl extends PartitionedCache.PartitionControl
        {
        @Override
        public void enableTransfer()
            {
            enabled = true;
            }

        private boolean enabled;
        }
    }
