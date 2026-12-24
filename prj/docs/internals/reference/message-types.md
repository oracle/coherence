<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Message types for cluster and service join

Use the **dispatching service** and **message type** together. The service ID
in a message header selects the registry. A service ID inside the payload
may identify a different service. A poll ID identifies one exchange.

## What does type 42 mean?

| Dispatching service | Implementation to inspect | Purpose |
| --- | --- | --- |
| [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) | `ClusterService.ServiceJoinRequest` | Ask the cluster senior for admission to a named service. |
| [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java).`OwnershipResponse` | Return partition ownership information. |
| [ReplicatedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) | `ReplicatedCache.LeaseUpdateRequest` | Request an update to a leased resource. |

These examples illustrate why a numeric search can produce several valid
answers. When a cache service starts, its admission request uses the **first**
row. The target service ID travels inside `ServiceJoinRequest`. The
[concrete message class](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java)
inherits the handler shown in that row. Follow [the admission polls](../protocols/service-join.md#trace-the-admission-polls)
for the senior's decision, then [locate the wait](../protocols/service-join.md#locate-the-wait)
if the service has joined but the caller is still blocked. See the
[generated catalog](grid-messages.md) for the class, handler and poll
in each service.

## ClusterService messages

The following types belong to [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java)
(service ID 0). Search for the nested class by name. Start with
`onReceived()` and follow the corresponding `Poll.onCompletion()` if present.

| Type | Class | When to look |
| ---: | --- | --- |
| 7 | `NewMemberAnnounce` | A member begins discovery. |
| 8 | `NewMemberAnnounceReply` | The senior replies with timing information. |
| 9 | `NewMemberAnnounceWait` | A peer directs the joiner to wait during discovery. |
| 10 | `NewMemberRequestId` | The joiner asks for an ID. |
| 11 | `NewMemberRequestIdReject` | The reason determines whether to restart or fail. |
| 12 | `NewMemberRequestIdReply` | The joiner learns its ID. |
| 13 | `NewMemberRequestIdWait` | A peer asks the joiner to keep waiting for an ID. |
| 36 | `MemberLeft` | The senior can share recent departures before induction. |
| 6 | `NewMemberInduct` | The joiner learns membership and the service directory. |
| 4 | `MemberJoined` | The senior announces the admission to the remaining peers. |
| 39 | `NewMemberWelcomeRequest` | The joiner asks its peers about running services. |
| 37 | `NewMemberWelcome` | Each peer reports service details. |
| 38 | `NewMemberWelcomeAnnounce` | The joiner is still waiting for welcome replies. |
| 47 | `ServiceRegisterRequest` | A local service needs the ID for a name and type. |
| 46 | `ServiceRegister` | The senior propagates the registration or answers the requester. |
| 42 | `ServiceJoinRequest` | A member asks to join a registered service. |
| 43 | `ServiceJoining` | The senior polls the other members, then answers a successful remote requester. |
| 48 | `ServiceUpdateResponse` | Acknowledge an update or carry a decision. Check the poll it answers. |
| -20 | `NotifyResponse` | Resume validation locally after the target service responds. |
| 49 | `ServiceJoined` | The local ClusterService relays completed startup to the cluster. |

## Grid messages on the target service

These [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) types can have service-specific subclasses.
A negative ID alone does not tell you whether a message crosses the network.

| Type | Class | Recipient |
| ---: | --- | --- |
| -4 | `NotifyMemberJoined` | Running local services learn that another member joined the cluster. |
| -14 | `NotifyStartup` | The local service advances its lifecycle. |
| -10 | `NotifyServiceJoining` | A local service validates a remote member's admission. |
| -1 | `MemberWelcomeRequest` | Other members of the target service compare membership views. |
| -2 | `MemberWelcome` | The requester receives configuration or learns of disagreement. |
| 4 | `MemberJoined` | Service peers learn that the member finished starting the service. |

These tables cover selected messages in the two walkthroughs. For another
type, [search the Grid registries](catalog.md#query-the-json-catalog)
or follow [message registration](../concepts/messaging.md#how-a-service-identifies-a-message)
in the concrete service. Check its child mapping, the implementation's
`setMessageType` assignment and the call site that sends it.

[Cluster join](../protocols/cluster-join.md) · [Service join](../protocols/service-join.md) · [Internals guide](../README.md)
