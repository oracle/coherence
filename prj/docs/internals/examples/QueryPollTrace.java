/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache.PartitionedQueryRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache.PartitionedQueryResponse;
import com.tangosol.net.partition.PartitionSet;

import java.util.ArrayList;

/** Show why a completed query poll can still leave a partition to retry. */
public class QueryPollTrace
    {
    public static void main(String[] args)
        {
        var owner = new Member();
        owner.setId(1);
        var request = new PartitionedQueryRequest();
        var remaining = new PartitionSet(3).fill();
        var replies = new PartitionSet(remaining);
        request.setPartitions(remaining);
        request.setRequestMask(new PartitionSet(remaining));
        request.setRepliesMask(replies);
        request.setPartResults(new ArrayList<>());
        var poll = new QueryPoll(request, owner);

        // the first fragment accounts for partition zero
        poll.onResponse(fragment(owner, new PartitionSet(3, 0)));
        if (poll.isClosed() || remaining.contains(0) || replies.cardinality() != 2)
            {
            throw new AssertionError("A single fragment cannot finish this poll");
            }

        // an explicit empty response mask contributes no results
        var rejection = fragment(owner, new PartitionSet(3));
        rejection.setRejectPartitions(new PartitionSet(3, 1));
        poll.onResponse(rejection);
        if (poll.isClosed() || !replies.equals(new PartitionSet(3, 2))
                || !remaining.contains(1) || request.getRequestMask().contains(1))
            {
            throw new AssertionError("A rejected partition must stay in the caller's work set");
            }

        poll.onResponse(fragment(owner, new PartitionSet(3, 2)));
        if (!poll.isClosed() || !replies.isEmpty() || !remaining.equals(new PartitionSet(3, 1))
                || !poll.getRespondedMemberSet().contains(owner))
            {
            throw new AssertionError("Only partition one should need another owner");
            }
        System.out.println("Owner replied. Poll closed. Partition 1 still needs a retry.");
        }

    private static PartitionedQueryResponse fragment(Member owner, PartitionSet reported)
        {
        var response = new PartitionedQueryResponse();
        response.setFromMember(owner);
        response.setResponsePartitions(reported);
        response.setResult(new Object[0]);
        return response;
        }

    private static class QueryPoll extends PartitionedQueryRequest.Poll
        {
        QueryPoll(PartitionedQueryRequest request, Member owner)
            {
            super("Poll", request, true);
            onInit();
            var members = new MemberSet();
            members.add(owner);
            setRemainingMemberSet(members);
            }
        }
    }
