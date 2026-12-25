<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# How a member joins a service

A log line such as `Service Orders joined the cluster with senior service member 3`
can appear while an application is still waiting for its cache. At that line,
the local service has a membership list. It may still need to exchange
configuration with its peers and finish its own startup.

This chapter follows a named [Grid service](../components/services.md) after
[cluster join](cluster-join.md). It uses two different seniors. The **cluster
senior** coordinates admission to the service. The **service senior** is the
oldest member running that service. Some cluster members may never run it.

## Locate the wait

| Last observation | Next place to look |
| --- | --- |
| The member has a cluster ID but ClusterService still blocks callers. | Check induction and the [cluster welcome poll](cluster-join.md#learn-which-services-each-peer-runs). |
| The service has no positive ID. | Follow `Grid.register()` into `ClusterService.ensureService()`. Check the requested name and type. |
| The service has an ID but its own `getServiceMemberSet()` returns `null`. | Inspect `ServiceJoinRequest.Poll` on the requester. On the cluster senior, inspect `getPendingServiceJoining()` and each poll's remaining members. |
| The log says `joined the cluster with senior service member` but you see no welcome request. | In [Grid.onServiceState()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java), check `MessageHandler.connectAll()`, whether this member is the service senior, and `getDelay("join")`. |
| A welcome request is outstanding with no retry log. | Check `getRemainingMemberSet()` on the target service's welcome poll. A missing response can hold the poll open before it decides to retry. |
| The service has a member set and logs `Retrying service handshake request`. | Compare the sender's view of service membership with the rejected and departed sets in `MemberWelcomeRequest.Poll`. |
| The welcome exchange has finished but client threads still wait. | Inspect the concrete service's `onServiceStarted()`, `isAcceptingOthers()` and `isAcceptingClients()`. For partitioned caches, follow `finalizeStartup()`. |
| `Service.start()` returned but opening a cache still blocks. | Compare the [local storage ID poll](#follow-the-first-cache-request) with the service thread's stack. |

Match the service instance and member incarnation across observations. A
restart can replace the object you inspected. If a peer rejects a rejoin,
[trace the old endpoint through release](member-restart.md#follow-the-departure-on-a-survivor).
Use the [message lookup](../reference/message-types.md) to interpret a numeric type
in the service that dispatched it.

## Register the name before admission

On the calling thread, [Grid.start()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) first calls `register()`
for a service in `SERVICE_INITIAL`. [ClusterService.ensureService()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java)
polls the cluster senior with `ServiceRegisterRequest` (47). For a new
name, the senior allocates an ID and propagates `ServiceRegister` (46) to
other cluster members excluding the requester, if any, before replying.
For an existing name it returns the ID and registered type. The local
service records the ID and cluster membership. A registration identifies
a service across the cluster even on members that never start it.

Later, on the **joining service's thread**, `Grid.NotifyStartup` advances the
lifecycle to `SERVICE_STARTED`. The resulting `Grid.onServiceState()` calls
`ClusterService.doServiceJoining(this)`. That method executes on the calling
thread. The local ClusterService thread remains free to process replies.

## Trace the admission polls

For a trace with message IDs, match the [request](../reference/behavior.md#service-join-request)
to its [validation polls](../reference/behavior.md#service-admission-polls).
Switch to the [cache welcome exchange](../reference/behavior.md#cache-welcome-exchange)
once the cache service has its member set.

This example assumes a remote requester, an existing service, and a
successful decision. All messages in the diagram belong to ClusterService,
which has service ID 0. The target service ID travels in the payload.
The peer column includes members that do not run the target service.

```mermaid
sequenceDiagram
    participant J as Joiner
    participant S as Cluster senior
    participant P as Other cluster members
    J->>S: ServiceJoinRequest (42)
    S->>S: Record join time and validate
    S->>P: ServiceJoining (43)
    P-->>S: ServiceUpdateResponse (48)
    Note over S: Peer poll completes
    S->>J: ServiceJoining (43) answers 42
    J-->>S: ServiceUpdateResponse (48)
    Note over J: Install service membership
```

1. **The requester waits for admission.** Its local ClusterService polls the
   cluster senior with the service version, endpoint, member configuration
   snapshot and, where required, permission information. The senior's
   `ServiceJoinRequest.onReceived()` records the joining member in the
   [ServiceInfo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/ServiceInfo.java) membership and starts validation.
2. **The senior waits for peers.** On success, `ServiceJoinRequest.proceed()`
   excludes itself and the requester from the cluster member set and sends
   `ServiceJoining` to that set. The senior continues processing messages.
   Each recipient updates its own service directory and replies after
   validation. A [poll](../concepts/messaging.md) tracks replies and departures.
3. **The senior replies and requests an acknowledgment.**
   `ServiceJoining.Poll.onCompletion()` sends a second `ServiceJoining` to
   the successful remote requester. It answers the original request and
   opens a poll for the final acknowledgment. The requester replies with
   `ServiceUpdateResponse`. If the senior itself requested admission, the
   senior uses `ServiceUpdateResponse` directly.
4. **The requester installs its membership.** On success,
   `ServiceJoinRequest.Poll.onCompletion()` copies the directory membership
   into a separate [ServiceMemberSet](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/actualMemberSet/ServiceMemberSet.java), sets the local member and
   installs the set on the joining service. This enables communication over
   the service endpoint. The original waiting thread can now resume.

**Where validation can pause.** In `ClusterService.validateNewService()`,
a member running the target service with its member set installed can ask
that local service to validate a remote join. It sends `NotifyServiceJoining`
(−10) to the local member. When that poll closes, `NotifyResponse` (−20)
resumes the ClusterService continuation. A peer without the service can
update its directory and proceed directly. Its **cluster-level reply still
matters**. The senior can wait until that peer replies or leaves. If the
peer has already detected that the joiner left, it can reject the update
before local service validation. Check the remaining recipients and the
peer's ClusterService queue before investigating the network.

## Follow a retry after the senior leaves

The old senior can tell peers about the join and leave before replying to
the requester. The diagram follows the case where the new senior knows the
same service ID and the joiner has no installed service membership.

```mermaid
sequenceDiagram
    participant J as Joiner
    participant S as Old senior
    participant N as New senior
    J->>S: ServiceJoinRequest (42)
    S->>N: ServiceJoining (43)
    Note over S: Leaves before replying
    Note over J: Request poll closes on departure
    J->>N: ServiceRegisterRequest (47)
    N-->>J: ServiceRegister (46) with same ID
    J->>J: Reinitialize transport
    J->>N: Retry ServiceJoinRequest (42)
```

In `doServiceJoining()`, check the result **and** the installed member set.
A missing set triggers registration again. A changed service ID requires
a restart. With the same ID, an exception result fails the join. A soft
rejection can retry after a pause if the senior is unchanged. The loop
reinitializes transport before retrying. When the senior has no registration
record, `ServiceJoinRequest.onReceived()` can send an empty response to
trigger this path.

A peer can have an entry from the previous attempt. Inspect the cleanup
in `ServiceJoining.onReceived()` before changing how it handles duplicates.
A late success at the requester still needs an acknowledgment even if its
original poll has closed. It must not install stale membership.

## Welcome the member and finish startup

After the joined log, `Grid.onServiceState()` attaches the member
configuration listener and connects the message handler if present.
The service senior then goes straight to `onServiceStarted()`. Other
members can delay the welcome task through `getDelay("join")` before
they run
`MemberWelcomeRequestTask` to ask **other members of this service** for
configuration using `MemberWelcomeRequest` (−1) and `MemberWelcome` (−2).
In `MemberWelcomeRequest.populateWelcomeMessage()`, a responder
compares the size and contents of the sender's member set with its own.
A mismatch produces a rejection with details about missing or extra
members in the log. The welcome poll can retry after a membership change
or proceed if the requester becomes the service senior.

The base `Grid.onServiceStarted()` validates configuration, calls
`notifyServiceJoined()`, then opens peer and client admission.
[PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) prepares the backing-map context before
calling [PartitionedService.onServiceStarted()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java).
Follow that service's `finalizeStartup()` and `onFinalizeStartup()`. When
member or partition configuration is still incomplete, `isFinalizing()`
is true and `onNotify()` retries finalization. After validation, the
partitioned service opens peer admission, initializes partition state
and opens client admission before calling `notifyServiceJoined()`.

The final notifications have different audiences. `Grid.MemberJoined` (4)
goes to service peers. `ClusterService.doServiceJoined()` sends
`ServiceJoined` (49) locally first. Its handler relays the update to the
other cluster members so that their service directories reflect the join.

## Follow the first cache request

If `Service.start()` returned but `PartitionedCache.ensureCache(String)`
still waits, check whether the local binary map exists. For a missing
map, the caller sends [StorageIdRequest (78)](../reference/behavior.md#resolve-a-storage-id)
to its own service and waits in `poll()`.

Compare the caller and service thread stacks on the same member.
On a storage-enabled member, `PartitionedCache.onFinalizeStartup()`
calls its superclass to admit clients before it calls `ensureKnownStorage()`.
This lets the startup caller release locks that backing-map creation
may need. While the service thread initializes known storage, the
request can wait in its queue even though `isAcceptingClients()` is true.

If the map already exists and the caller is in `BinaryMap.confirmCache()`,
follow [storage confirmation](../reference/behavior.md#confirm-cache-storage).
Check [cache readiness](../components/services.md#startup-and-shutdown)
separately.

## Check a change

[Pause the senior during admission](../examples/admission-and-versions.md#lose-the-senior-during-a-join)
to compare the two poll targets with the seniors visible to the requester.

- Preserve the member configuration snapshot from the original request
  until the join poll installs membership. The completion handler asserts
  equality before the service starts publishing subsequent changes.
- Preserve the final acknowledgment and cleanup of pending joins. Check
  both a remote join and the case where the requester is the cluster senior.
- Read [ConfigurationTests.testMisconfiguredPartitionCount()](../../../test/functional/partition/src/main/java/partition/ConfigurationTests.java).
  It checks membership and service startup on two servers, then checks that
  both agree on the partition count. It does not force a delayed peer reply
  or a rejected welcome. For a retry fix, also reproduce senior
  departure between peer notification and the reply. Verify that the
  surviving members agree and no pending join remains.

[Coherence internals](../README.md) · [Messages and polls](../concepts/messaging.md)
