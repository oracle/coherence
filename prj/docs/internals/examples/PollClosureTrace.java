/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.Poll;
import com.tangosol.coherence.component.net.message.RequestMessage;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;

/** Drive the local handlers directly, without starting a service or sending packets. */
public class PollClosureTrace
    {
    public static void main(String[] args)
        {
        var first = new Member();
        first.setId(1);
        var second = new Member();
        second.setId(2);

        var poll = new TracePoll(false, first, second);
        deliver(poll);
        if (poll.isClosed() || poll.getRemainingMemberSet().size() != 2)
            {
            throw new AssertionError("A receipt consumed a reply");
            }

        depart(poll, first);
        depart(poll, first);
        if (poll.isClosed() || !poll.getLeftMemberSet().contains(first)
                || poll.getRemainingMemberSet().size() != 1
                || !poll.getRemainingMemberSet().contains(second))
            {
            throw new AssertionError("The second member should still owe a reply");
            }
        poll.onResponded(second);
        if (!poll.isClosed() || !poll.getRespondedMemberSet().contains(second))
            {
            throw new AssertionError("The last reply did not complete the poll");
            }
        System.out.println("Receipt, departure, duplicate departure, final reply: closed");

        var last = new TracePoll(false, first);
        depart(last, first);
        if (!last.isClosed() || !last.getRespondedMemberSet().isEmpty())
            {
            throw new AssertionError("Departure should close without a reply");
            }

        var forced = new TracePoll(false, second);
        var close = new Grid.NotifyPollClosed();
        close.setNotifyPoll(forced);
        close.onReceived();
        if (!forced.isClosed() || !forced.getRemainingMemberSet().contains(second))
            {
            throw new AssertionError("Explicit close should preserve the missing recipient");
            }

        var eligible = new TracePoll(true, second);
        deliver(eligible);
        if (!eligible.isClosed() || !eligible.getRespondedMemberSet().isEmpty())
            {
            throw new AssertionError("An eligible poll should close on delivery alone");
            }
        System.out.println("Last departure, explicit close and eligible delivery: closed without replies");
        }

    private static void deliver(Poll poll)
        {
        var receipt = new Grid.NotifyMessageReceipt();
        receipt.setNotifyMessage(new TraceRequest(poll));
        receipt.onReceived();
        }

    private static void depart(Poll poll, Member member)
        {
        var left = new Grid.NotifyPollClosed();
        left.setNotifyPoll(poll);
        left.setNotifyMember(member);
        left.onReceived();
        }

    private static class TraceRequest extends RequestMessage
        {
        TraceRequest(Poll poll)
            {
            // supply the association normally created during dispatch
            setRequestPoll(poll);
            setFromPollId(1L);
            }
        }

    private static class TracePoll extends Poll
        {
        TracePoll(boolean closeOnDelivery, Member... members)
            {
            var remaining = new MemberSet();
            for (var member : members)
                {
                remaining.add(member);
                }
            setRemainingMemberSet(remaining);
            setCloseableOnDelivery(closeOnDelivery);
            }
        }
    }
