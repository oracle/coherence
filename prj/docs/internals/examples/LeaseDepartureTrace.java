/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Lease;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.CacheHandler;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache;

import java.util.Map;

/** Exercise the replica's farewell handler against a fixed post-departure view. */
public class LeaseDepartureTrace
    {
    public static void main(String[] args)
        {
        var senior = member(1);
        var holder = member(2);
        var issuer = member(3);
        var members = new ServiceMemberSet();
        members.add(senior);
        members.add(holder);

        // supply only the service state read by the handler and leases
        var service = new ReplicatedCache(null, null, false)
            {
            @Override public ServiceMemberSet getServiceMemberSet() { return members; }
            @Override public Member getThisMember()                 { return senior; }
            @Override public Member getServiceOldestMember()        { return senior; }
            @Override public long getClusterTime()                  { return 1000L; }
            };

        var free = Lease.instantiate(1, "free", service);
        var held = Lease.instantiate(1, "held", service);
        free.setIssuerId(issuer.getId());
        held.setIssuerId(issuer.getId());
        held.setHolderId(holder.getId());
        held.setExpirationTime(2000L);

        var handler = new CacheHandler(null, null, false)
            {
            @Override public ReplicatedCache getService() { return service; }
            };
        handler.setResourceMap(Map.of("free", "blue", "held", "green"));
        handler.setLeaseMap(Map.of("free", free, "held", held));
        handler.onFarewell(issuer);
        check(free, senior, 0);
        check(held, holder, holder.getId());

        members.remove(holder);
        handler.onFarewell(holder);
        check(held, senior, 0);
        }

    private static Member member(int id)
        {
        var member = new Member();
        member.setId(id);
        return member;
        }

    private static void check(Lease lease, Member issuer, int holderId)
        {
        if (lease.getIssuerId() != issuer.getId() || lease.getHolderId() != holderId)
            {
            throw new AssertionError("Unexpected lease for " + lease.getResourceKey());
            }
        System.out.printf("%s issuer=%d holder=%d%n", lease.getResourceKey(),
                lease.getIssuerId(), lease.getHolderId());
        }
    }
