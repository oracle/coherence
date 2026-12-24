<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow a member liveness decision

A service can lose a [transport receipt][transport], a TCP ring buddy
can lose its connection, and an IP probe can fail for an entire
machine. Each observation enters ClusterService through a different
path. Start with the first observer and the affected member or address,
then follow the membership decision and the service notifications.

## Identify the first observer

| Observer | What it measures | Where to follow the signal |
| --- | --- | --- |
| Datagram publisher | A packet still needs acknowledgment at the resend deadline. | `Cluster.PacketPublisher.onUndeliverablePacket` submits `doNotifyTcmpTimeout` with a copy of the packet and the late members. |
| Shared message bus | A member's connection has stopped making receipt progress. | `TransportService.MessageHandler.Connection.onDeliveryTimeout` submits the same notification with the member and a null packet. The socket bus can also try a replacement socket based on its own acknowledgment and reconnect policy. |
| TCP ring | A connection that monitors a ring or role buddy closed or failed. | `TcpRing.onDisconnect` decides whether to retry or invoke `onDeadBuddy`. The cluster's ring implementation sends a confirmed buddy departure directly to ClusterService. |
| IP monitor | A remote machine address remains unreachable across the allowed interval. | `IpMonitor.onNotify` posts `doNotifyIpTimeout`. ClusterService collects the members with that address before passing the timed-out set to quorum control. |
| Guardian | A guarded local component stopped reporting its own progress. | A soft timeout gives its `Guardable` a chance to recover. A hard timeout invokes termination and can trigger the configured service failure policy. |

The [cluster component][cluster] wires these observers during startup.
It configures its publisher and receiver with the resend parameters,
attaches the TCP ring to the cluster acceptor, and starts the IP monitor
when enabled. ClusterService and IpMonitor guard each other when both
the guard timeout and the IP monitor are enabled. See
[GuardSupport][guard-support] and the
[default failure policy][failure-policy] for the local recovery path.

## Distinguish the heartbeats

A log reports type 33. Start with the receiving service. Two different
senders use that ID to generate traffic on a quiet link.

| Receiver | What triggered the send | What to check next |
| --- | --- | --- |
| [ClusterService 33](../reference/behavior.md#send-a-member-heartbeat) | The running timer selected individual members. | Compare recent incoming and outgoing traffic with the timestamp in `MemberHeartbeat`. |
| [TransportService 33](../reference/behavior.md#probe-an-idle-transport) | A compatible bus connection became idle. | Inspect receipt progress. `Heartbeat` has no member timestamp. |
| [ClusterService 17](../reference/behavior.md#resolve-conflicting-senior-views) | The senior broadcast its membership view. | Check the senior, the last join time and whether this incarnation appears in the view. |

For either type 33, follow the [timeout evidence](../reference/behavior.md#evaluate-timeout-evidence)
if delivery stalls. For type 17, an accepted view that omits the local
member and covers its join time can stop the local service even when
the heartbeat arrived promptly.

## Distinguish a broken connection from a timeout

The cluster's [TcpRing][ring] normally monitors the previous member by
member ID, wrapping at the start of the ring. It can also monitor the
previous member with the same role. The [ClusterService ring][service]
recomputes those buddies as membership changes. Failure of all outgoing
connections to a buddy can trigger `onDeadBuddy`, which invokes
`onNotifyTcpDeparture`. In that path ClusterService checks the member
still belongs to the cluster and calls `doMemberLeft` directly. It
removes the member and uses `ensureMemberLeft` to share the departure
with the remaining cluster members.

`TcpRing.onDisconnect` retries a connection timeout or no-route
failure on a later heartbeat. It also retries when another connection
to the same buddy survives. Losing the last *inbound* monitoring
connection is an isolation signal for the local member. With multiple
members in its view, the local member sends an announcement to solicit
a senior heartbeat and reestablish contact.

The [IP monitor][ip-monitor] groups remote members by IP address. The
machine senior scans those addresses. `verifyReachable` first checks
recent incoming traffic from members at that address, then tests the
address and checks the traffic timestamps again. After a failed probe
it sends a cluster heartbeat to those members to gather evidence for the
next check. A timeout at this layer can implicate several members,
including members the local TCP ring does not watch directly.

## Follow confirmation and departure

1. [ClusterService.onNotifyTcmpTimeout][service] examines the late set.
   For a new suspect, `verifyMemberLeft` compares recent traffic,
   signs of slowness and available witnesses. It can mark a member deaf
   and send `WitnessRequest`, then wait for the poll to complete. The
   same procedure can implicate the local member if the evidence points
   to its isolation.
2. [ClusterService.QuorumControl][service] handles the timed-out set
   from transport or IP monitoring. It tries the configured cluster
   policy against the suspected members. If the policy blocks removal,
   quorum control uses a roll call to learn which machines respond. An observed TCP ring departure uses the
   direct path described above. For a service-specific bus connection,
   check [MessageHandler.Connection.onDisconnect][handler]. An
   unexpected disconnect registers a guard while the handler waits for
   the service departure notification.
3. `ClusterService.onMemberLeft` marks the member leaving, informs the
   transport components and TCP ring, and posts `NotifyMemberLeft` to
   local services. Services reconcile the departing member with their
   own membership. [Grid.onNotifyServiceLeft][grid] closes polls
   involving the member. A partitioned service also
   [reconciles ownership][ownership] before work can resume on the new
   primary.

## Locate an unexpected departure

- **A log mentions a peer departure in TcpRing.** Correlate the member
  ID and connection reason with `onNotifyTcpDeparture`. If the ring
  logs that it is retrying, follow the later timeout or closure that
  actually changed membership.
- **Several members share the suspect IP address.** Compare their last
  incoming timestamps with the address's `IpMonitor` timeout. Check the
  quorum decision after `onNotifyIpTimeout`.
- **One transport or only one service loses progress.** Compare that
  connection's receipt or acknowledgment counters with other
  connections. Check for a `WitnessRequest` or a service departure
  notification before attributing the symptom to a cluster departure.
- **A local guardian reports a recovery or termination.** Check which
  component it guarded and whether local progress resumed before the
  hard timeout. The affected member can miss traffic during the same
  pause that triggered its guardian.

[WitnessProtocolTests][witness-test] covers removal of a client or
server after simulated connection failures. [GuardianTests][guardian-test] has
separate recovery and termination cases. The
[put trace exercise][example] shows how a real member departure reaches
the partitioned service and affects the next operation.

[transport]: transport.md
[cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java
[service]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java
[ring]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/TcpRing.java
[ip-monitor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/IpMonitor.java
[guard-support]: ../../../coherence-core/src/main/java/com/tangosol/net/GuardSupport.java
[failure-policy]: ../../../coherence-core/src/main/java/com/tangosol/internal/net/cluster/DefaultServiceFailurePolicy.java
[handler]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java
[grid]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java
[ownership]: ownership-change.md#when-the-primary-leaves
[example]: ../examples/put-trace.md
[witness-test]: ../../../test/functional/tcmp/src/main/java/tcmp/WitnessProtocolTests.java
[guardian-test]: ../../../test/functional/guardian/src/main/java/guardian/GuardianTests.java
