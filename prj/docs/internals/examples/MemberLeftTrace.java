/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.util.UUID;

import java.net.InetAddress;

/** Exercise MemberLeft twice in memory. No service starts or sends a message. */
public class MemberLeftTrace
    {
    public static void main(String[] args)
        {
        var service = new ClusterService();
        var members = service.getClusterMemberSet();
        var sender  = new Peer(1, 1000);
        var old     = new Peer(7, 2000);
        members.add(sender);

        // the departure reaches this observer before the join
        var left = new ClusterService.MemberLeft();
        left.setService(service);
        left.setFromMember(sender);
        left.setMemberCount(1);
        left.setMemberIDs(new short[] {7});
        left.setMemberUUIDs(new UUID[] {old.getUuid()});
        left.setMemberTimestamps(new long[] {3000});
        left.onReceived();

        if (members.findDeadMember(old) == null || service.ensureMember(old, "unused") != null)
            {
            throw new AssertionError("The late join revived a departed member");
            }
        System.out.println("Late join ignored for the departed member");

        // install the state after ID reuse without waiting for induction
        var current = new Peer(7, 4000);
        members.add(current);
        left.onReceived();

        if (!members.contains(old) || old.equals(current)
                || members.getMember(old.getUuid()) != null
                || members.getMember(7) != current || members.getMember(current.getUuid()) != current
                || members.getRecycleSet().contains(7))
            {
            throw new AssertionError("Unexpected membership after the delayed departure");
            }
        System.out.println("ID 7 is present. The new UUID survived the old departure.");
        }

    private static class Peer extends Member
        {
        Peer(int id, long joined)
            {
            setId(id);
            configure(new UUID(joined, InetAddress.getLoopbackAddress(), 8000 + id, 1));
            }
        }
    }
