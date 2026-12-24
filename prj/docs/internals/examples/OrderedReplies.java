/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService;

import java.util.ArrayList;
import java.util.List;

/** Check each outgoing result and poll ID in both completion orders. */
public class OrderedReplies extends InvocationService
    {
    private record Reply(Object result, long pollId) {}

    private final List<Reply> replies = new ArrayList<>();

    public static void main(String[] args)
        {
        System.out.println("Complete A then B");
        new OrderedReplies().complete(false);
        System.out.println("Complete B then A");
        new OrderedReplies().complete(true);
        }

    private void complete(boolean reverse)
        {
        var sender = new Member();
        sender.setId(1);
        var first  = enqueue(sender, 101);
        var second = enqueue(sender, 102);
        if (reverse)
            {
            second.proceed("B");
            if (!replies.isEmpty())
                {
                throw new AssertionError("B replied before A completed");
                }
            first.proceed("A");
            }
        else
            {
            first.proceed("A");
            second.proceed("B");
            }

        var expected = List.of(new Reply("A", 101), new Reply("B", 102));
        if (!replies.equals(expected))
            {
            throw new AssertionError("Expected " + expected + ", received " + replies);
            }
        }

    private InvocationRequest enqueue(Member sender, long poll)
        {
        var request = new InvocationRequest();
        request.setService(this);
        request.setFromMember(sender);
        request.setFromPollId(poll);
        request.setRespondInOrder(true);
        request.setProcessId(getProcessArray(sender).add(request));
        return request;
        }

    @Override
    public void send(Message message)
        {
        var response = (InvocationResponse) message;
        replies.add(new Reply(response.getResult(), response.getToPollId()));
        System.out.printf("Result %s targets poll %d%n", response.getResult(), response.getToPollId());
        }
    }
