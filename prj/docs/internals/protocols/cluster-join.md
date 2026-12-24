<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# How a member joins a cluster

A member can log that it joined the cluster while its startup thread is still
waiting. The log entry in `NewMemberRequestIdReply.onReceived()` means the
member has an ID. It still needs the cluster membership list and the service
details that each peer supplies. To diagnose a slow join, check which of these
steps the member has completed.

## Find the participants

[Cluster.configureDaemons()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java)
creates a temporary identity, `AnnounceMember`, with the local address and
ports. `Cluster.startSystemServices()` starts `Cluster.ClusterService` as
service ID 0 and waits for it to join. The states below belong to that
service. The enclosing `Cluster` tracks its own startup state separately.

The base class, [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java),
contains the join logic. Search there for each message class and its
`onReceived()` method.

Each member has a local [MasterMemberSet](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/actualMemberSet/serviceMemberSet/MasterMemberSet.java).
The **senior** is the member that `getOldestMember()` identifies. The senior
assigns member IDs. `MasterMemberSet.compareSeniority()` compares UIDs, so
the lowest numeric member ID need not belong to the senior. Other members
help a newcomer find the senior and later report the services they run.

## Follow a successful join

The diagram shows one successful exchange with an existing cluster. The
numbers in parentheses are message type IDs for service 0. The discovery
arrows show the copy that reaches the senior. Other members can also receive
these broadcasts. The senior sends induction and peer notifications to
different recipients, so their processing can overlap.

```mermaid
sequenceDiagram
    participant J as Joining member
    participant S as Cluster senior
    participant P as Other members
    Note over J: STATE_ANNOUNCE (0)
    J->>S: NewMemberAnnounce (7)
    S-->>J: NewMemberAnnounceReply (8)
    Note over J: STATE_JOINING (1)
    J->>S: NewMemberRequestId (10)
    S->>S: Validate and induct
    S-->>J: NewMemberRequestIdReply (12)
    Note over J: ThisMember has an ID
    S->>J: NewMemberInduct (6)
    S->>P: MemberJoined (4)
    Note over J: STATE_JOINED (2)
    J->>S: NewMemberWelcomeRequest (39)
    J->>P: NewMemberWelcomeRequest (39)
    S-->>J: NewMemberWelcome (37)
    P-->>J: NewMemberWelcome (37)
    Note over J: Welcome poll completes
```

### Discover the senior and agree on time

On the cluster service thread, `onNotify()` selects a timer handler using
`getState()`. In `STATE_ANNOUNCE`, `onTimerAnnouncing()` sends announcements
by multicast or through well-known addresses (WKA).
[DiscoveryMessage.packetize()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/DiscoveryMessage.java)
uses an unacknowledged broadcast packet even for a discovery reply addressed
to one member. The timer gives the sender another chance if a packet is lost.

The senior replies with timing information. The **joining member** checks
that the reply addresses its announce identity and that the senior's host is
authorized. It checks TCP ring connectivity when enabled and, for a remote
machine, IP reachability when the IP monitor is enabled. A failed reachability
check leaves the member announcing.

The joiner estimates the clock offset once for each direction of travel
using the send and receive times at both ends. If the two estimates differ by
more than the allowed variance, it keeps announcing. Otherwise it stores their
average as `TimestampAdjustment`, creates `RequestMember` with the time the
senior sent its reply, and enters `STATE_JOINING`.

### Assign an ID and distribute membership

`onTimerJoining()` sends the ID request. The senior checks for a conflicting
address and port in `validateNewMember()`. It defers a new admission while
membership is suspended or `getPendingServiceJoining()` contains outstanding
service joins. It checks protocol compatibility, cluster name, maximum packet
size, discovery mode, licensing, and the action policy.

`MasterMemberSet.induct()` checks host authorization, license expiry, and
timestamp order. It chooses an unused numeric ID, skipping recently retired
IDs in the recycle set. It also verifies that a packet header addressing the
whole cluster still fits. Two invariants matter when changing this code.

- A new member's timestamp must exceed `getLastJoinTime()`. Two joiners can
  receive replies in the same millisecond. The second may need a fresh timestamp.
- A repeated request with a known `getUid32()` can receive the same ID reply
  again. Only a new admission triggers induction and peer notification.

The joiner matches the reply by UID because the senior has just assigned a
numeric ID. It records the senior and sets `ThisMember` in its local member
set. **The joiner remains in `STATE_JOINING`.**

The senior sends recent departures, if any, in `MemberLeft` (36), then calls
`doMemberInduct()`. It sends `MemberJoined` to the remaining peers, excluding
itself and the joiner. Each recipient calls `ensureMember()`. This method
also handles a departure arriving before the corresponding join by checking
the recycled ID and UID. [Replay a delayed departure](member-restart.md#replay-an-old-departure)
to see which check protects the replacement when an ID is reused.

### Learn which services each peer runs

`NewMemberInduct.onReceived()` installs the membership list and the service
directory, including service IDs, names, types, and suspension flags. Only
then does it set `STATE_JOINED`. It joins the TCP ring, requests synchronization
of departed members, marks the local member joined in service 0, and sends a
welcome request to every other member, including the senior.

Each recipient replies with its service details and marks the newcomer joined
in service 0. The joiner uses each reply to update service membership, versions,
join times, and configuration before applying service state changes.

`ClusterService.onServiceStarted()` deliberately leaves client threads waiting.
Once the polled members have replied or left,
`NewMemberWelcomeRequest.Poll.onCompletion()` calls `setAcceptingClients(true)`
if the service is still started. While waiting, `onTimerRunning()` sends
`NewMemberWelcomeAnnounce` (38) to help peers learn about the joiner. If the
joiner becomes senior, that timer can enable client calls itself.

## Trace a wait, rejection, or restart

| Observation | Where to look |
| --- | --- |
| The attempt counter keeps resetting. | `NewMemberAnnounceWait` (9) and `NewMemberRequestIdWait` (13) signal an existing cluster and supply its senior. `addDynamicBroadcast()` temporarily adds the senior's address if it falls outside the configured WKA list. Check the reason passed to `resetBroadcastCounter()` and the elapsed startup time. |
| The senior sends `NewMemberRequestIdReject` (11). | Follow the rejection code from `getReason()` into `onMemberRejected()`. `REJECT_RESTART` clears the time adjustment and request identity and returns to announcing. Other rejections stop the join and log the reason. |
| The ID request exceeds the attempt limit. | Before `ThisMember` exists, `onTimerJoining()` returns to announcing. After assignment it throws `ClusterJoinException`. [SafeCluster.restartCluster()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeCluster.java) can retry with a fresh cluster instance. |
| The joiner has an ID but startup still waits. | Check for `NewMemberInduct` first. If the state is already `STATE_JOINED`, inspect `getRemainingMemberSet()` on the [welcome poll](../concepts/messaging.md). |

## How the first member starts

When announcements exceed the attempt limit, `onTimerAnnouncing()` checks
three conditions. The member must qualify as well-known, it must have received
at least one announcement (`getStatsJoinRequests() > 0`), and
`ensureDiscovery()` must succeed. In multicast mode every member qualifies
as well-known. In WKA mode the member's socket address or its address at the
group port must match the list.

If a check fails, the member resets the counter and keeps trying, subject to
the startup timeout. On success it inducts itself as member 1, enters
`STATE_JOINED`, marks itself joined in service 0, and accepts calls immediately.
There are no peers to welcome it.

## Check a change

Preserve the discovery IDs and the compatibility checks that run before
induction. Verify that duplicate ID requests do not induct a member twice.
Check both the first member and a later joiner, including a peer leaving
while the welcome poll is open. Observe the assigned ID, join state and
client admission separately.

## Tests and next steps

[ClusteringTests.testMembership()](../../../test/functional/tcmp/src/main/java/tcmp/ClusteringTests.java)
checks that the member count grows as servers start and returns to one after
they stop. For the address collision check, compare the two collision tests in
[ClusterServiceTopologyTrustTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/message/ClusterServiceTopologyTrustTest.java).
Both defer admission. Only a matching observed packet source allows removal
of the previous occupant.

Continue with [service join](service-join.md) to see how the member joins a
particular service, or return to the [internals guide](../README.md).
