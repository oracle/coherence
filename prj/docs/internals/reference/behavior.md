<!--
  Copyright (c) 2000, 2027, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a message to its behavior

A member reports type 42. Who should reply? Start with the **receiving
registry**. In one service 42 requests admission, in another it already
is the reply. For an Extend channel, also identify the peer and negotiated
protocol version. Use the [catalog](catalog.md) for the implementation
and the [lookup tool](#look-up-a-mapping) for its evidence and open question.

| Observation | Follow the matching path |
| --- | --- |
| Grid 42 | [Service join](#service-join-request) · [Ownership](#ownership-response) · [Lease update](#lease-update-request) |
| ClusterService 43, 48 or 49 | [Admission polls](#service-admission-polls) · [Directory update](#service-directory-notification) · [Cache welcome](#cache-welcome-exchange) |
| PartitionedCache 33, 43, 45 or 83 | [Ownership rounds](#ownership-rounds) · [Recovery](#recover-a-partition) · [Cleanup](#retire-old-stores) · [Client confirmation](#confirm-cache-storage) |
| PartitionedCache 90, 91 or 92 | [Read-only entry processors](#read-only-entry-processors) |
| Grid 52, 62, 73, 87 or 92 | [Filter requests](#filter-requests) |
| PartitionedCache 72, 80, 2 or 68 | [Put](#a-put-with-a-missing-reply) · [Backup](#single-entry-backup) · [Result](#put-result) · [Event](#cache-event-delivery) |
| Grid −7 or −8 | [Delivery receipts](#delivery-receipts) · [Poll closure](#poll-closure) |
| Grid 1 or 2 | [Roll call](#roll-call-acknowledgment) · [Response by request](#interpret-a-grid-response) |
| Grid −13 | [Grid shutdown](#grid-shutdown) · [Cluster departure](#cluster-service-shutdown) · [Partition transfer](#partitioned-service-shutdown) |
| NamedCacheProtocol 11, 31 or 32 | [Delayed cache proxy cleanup](#delayed-cache-proxy-cleanup) · [Explicit unlock](#unlock-a-key) |
| MessagingProtocol 1, −2, −3, 20 or 10 | [Open a connection](#open-a-peer-connection) · [Local close](#close-a-local-channel-or-connection) · [Peer notification](#notify-the-other-peer) |
| TCMP directed packet, sequel or ACK | [Gap in a multipart reply](#a-gap-in-a-multipart-reply) |
| Extend −9 | [Local control work](#local-peer-responses) |
| Extend 0 registered as `Response` | [Name or invocation](#name-and-invocation-results) · [Cache](#cache-service-and-cache-results) · [Topic](#topic-service-and-topic-results) |

## Follow a related exchange

| Symptom or component | Compare |
| --- | --- |
| A join or shutdown stalls | [Discovery](#discover-the-senior) · [ID assignment](#assign-a-member-id) · [Member drain](#coordinate-a-member-drain) · [Service exit](#retire-a-service-membership) |
| A heartbeat appears in a trace | [Member](#send-a-member-heartbeat) · [Transport](#probe-an-idle-transport) · [Senior](#resolve-conflicting-senior-views) · [Timeout](#evaluate-timeout-evidence) · [Removal](#retire-a-cluster-identity) |
| A replica is stale | [Startup](#populate-a-replica) · [Issuer](#choose-a-lease-issuer) · [Lock](#acquire-or-release-a-lease) · [Mutation](#apply-a-replica-mutation) · [Optimistic clear](#clear-an-optimistic-cache) · [SimpleCache removal](#remove-a-simplecache-resource) |
| A remote task or connection stalls | [Ordered reply](#correlate-an-invocation-reply) · [One-way invocation](#send-a-one-way-invocation) · [Redirect](#redirect-a-proxy-connection) · [Proxy load](#update-proxy-connection-load) |
| A topic subscriber waits | [Channel count](#increase-the-channel-count) · [Assignment](#confirm-a-subscriber-assignment) · [Backlog](#count-remaining-topic-messages) |
| A partition is moving | [Plan](#distribution-advice-and-requests) · [Fragments](#transfer-fragments) · [Return poll](#transfer-response-and-confirmation) · [Backup handoff](#backup-handoff) · [Slot and version](#backup-order-and-version) |
| A snapshot appears incomplete | [Inventory](#snapshot-inventory-and-creation) · [Archive](#archive-or-retrieve-a-snapshot) · [Abandonment](#abandon-ownership) · [Recovery event](#snapshot-recovery-and-notification) |
| Data changed during a retry | [One key](#single-key-reads-and-removal) · [Bulk reads](#read-keys-and-count-entries) · [Bulk changes](#bulk-writes-and-removals) · [Clear](#clear-or-truncate) · [Topic storage](#topic-storage-messages) |
| A lock or listener changed after promotion | [Lease](#key-locks-and-backup-leases) · [Keys](#key-listener-registration-and-backups) · [Filters and triggers](#filter-listeners-and-triggers) |
| Only some results arrived | [Invocation and aggregation](#invoke-and-aggregate-explicit-keys) · [Partial replies](#partial-map-and-value-results) · [Query](#query-fragments-and-retries) · [Indexes](#index-definition-and-rebuild) · [Maintained aggregates](#continuous-aggregation-definitions) |
| A member joins without configuration | [Welcome](#service-welcome-variants) · [Topic](#topic-welcome-exchange) · [Cluster](#cluster-welcome-exchange) · [Configuration](#shared-and-member-configuration) |
| The service has started but clients wait | [Startup](#startup-and-client-readiness) · [Local announcements](#local-membership-announcements) |
| A member disappears | [Client events](#client-connection-events) · [Bus events](#bus-events-on-the-service-thread) · [Service departure](#service-departure-and-pending-polls) |
| A configuration change stalls | [Request and retry](#configuration-request-and-retry) · [Snapshot](#configuration-snapshot-after-departure) |
| Membership changes | [Notifications](#membership-notifications) · [Witness](#witness-confirmation) · [Quorum](#quorum-roll-call) · [Client count](#licensed-client-count) |
| A service starts or stops | [Name registration](#register-a-service-name) · [Local admission](#local-service-admission-and-replies) · [Departure](#local-service-departure) · [Storage ID](#resolve-a-storage-id) |
| A service stops responding | [Suspend or resume](#suspend-or-resume-a-service) · [Local quiescence](#local-quiescence) · [Grid ping](#grid-ping-completion) |
| PartitionedCache 53 | [Scheduled backup](#scheduled-backup) |
| Extend connection | [Local open](#local-connection-open) · [Result](#connection-open-result) · [Peer ping](#connection-ping) |
| Extend channel | [Peer lifecycle](#start-and-stop-an-extend-peer) · [Frame](#dispatch-an-encoded-frame) · [Named receiver](#open-a-named-receiver) · [Pending URI](#create-a-pending-channel) · [Accept](#accept-a-pending-channel) |
| Extend service | [Naming](#resolve-or-bind-a-name) · [Cache lifecycle](#ensure-or-destroy-a-remote-cache) · [Invocation](#run-a-remote-invocation) |
| Remote cache | [Read](#read-through-a-cache-channel) · [Write](#change-entries-through-a-cache-channel) · [Filter listener](#register-a-filter-listener) · [Event](#dispatch-cache-events) |
| Remote query or processor | [Continuation](#resume-a-cache-query) · [Index](#change-a-remote-index) · [Aggregation](#select-a-remote-aggregation) · [Processor](#track-partial-processor-results) |
| Remote topic | [Counts](#inspect-a-remote-topic) · [Lifecycle](#open-or-destroy-a-topic) · [Groups](#manage-a-subscriber-group) · [Destruction](#recognize-topic-destruction) · [Publisher](#create-a-remote-publisher) · [Offer](#publish-a-topic-batch) |
| Remote subscriber | [Create](#create-a-remote-subscriber) · [Initialize](#initialize-a-remote-subscription) · [Ownership](#follow-remote-channel-ownership) · [Receive](#receive-or-peek-at-an-element) · [Commit](#commit-after-remote-reassignment) · [Seek](#seek-on-a-remote-topic) |
| gRPC proxy stream | [Initialization](#grpc-initialization) · [Cancellation](#grpc-stream-cancellation) · [Heartbeats](#grpc-heartbeats) |
| gRPC cache | [Ensure and dispatch](#route-a-grpc-cache-operation) · [Capabilities](#check-a-grpc-cache-capability) · [Replies](#correlate-a-grpc-cache-reply) · [Reads](#decode-grpc-cache-reads) · [Writes](#interpret-grpc-cache-writes) · [Queries](#trace-a-grpc-query-or-page) · [Ordered pages](#traverse-ordered-grpc-query-pages) |
| gRPC cache work | [Aggregation and invoke](#select-a-grpc-aggregation-target) · [Continuous](#manage-a-continuous-grpc-aggregate) · [Listen](#register-a-grpc-cache-listener) · [Event](#decode-a-grpc-cache-event) |
| gRPC queue | [Ensure](#ensure-a-grpc-queue) · [Dispatch](#dispatch-a-grpc-queue-request) · [Result](#read-a-grpc-queue-response) · [Offer](#interpret-a-grpc-queue-offer) |
| gRPC topic | [Routing](#grpc-topic-routing) · [Lifecycle](#grpc-topic-lifecycle) · [Groups](#grpc-topic-groups) · [Publisher](#grpc-topic-publisher) · [Publish](#grpc-topic-publish) |
| gRPC subscriber | [Identify](#grpc-topic-subscriber-identity) · [Ownership](#grpc-topic-ownership) · [Receive](#grpc-topic-receive) · [Simple receive](#grpc-topic-simple-receive) · [Seek](#grpc-topic-seek) · [Commit](#grpc-topic-commit) |
| Legacy gRPC cache | [Read](#read-a-legacy-cache-entry) · [Write](#interpret-a-legacy-write-result) · [Bulk read](#collect-legacy-bulk-reads) · [Processor](#trace-a-legacy-entry-processor) · [Aggregate](#select-a-legacy-aggregation-target) · [Page](#resume-a-legacy-cache-page) |
| Legacy gRPC events | [Initialize](#open-the-legacy-event-stream) · [Match a UID](#match-a-legacy-listener-reply) · [Event](#dispatch-a-legacy-map-event) · [Deactivation](#observe-legacy-cache-deactivation) |
| Datagram discovery | [Broadcast and probe](#cluster-broadcast-and-binding-probe) · [Name lookup](#datagram-name-lookup) |
| TCMP delivery | [Group delivery](#tcmp-group-delivery) · [Diagnostics](#tcmp-diagnostic-exchange) · [Request decoder](#tcmp-request-decoder) |
| Socket bus | [Message layout](#socket-bus-message-layout) · [Connection](#socket-bus-connection-selection) · [Receipts](#socket-bus-receipt-exchange) · [Synchronization](#socket-bus-stream-synchronization) |

## Look up a mapping

From the repository root, run either command with Python 3.9 or later.

```sh
python3 -B prj/docs/tools/internals/behavior.py Grid/PartitionedCache/42
python3 -B prj/docs/tools/internals/behavior.py Extend/NamedCacheProtocol/shared/12/0
```

The first result identifies `OwnershipResponse`. Follow the poll before
looking for work in `onReceived`. The second selects the factory range
that includes version 12. To distinguish the local response on the
control channel, use `Extend/MessagingProtocol/initiator/4/-9`.

For gRPC, qualify the name by descriptor family and package. Compare
`RPC/coherence.NamedCacheService/aggregate` with
`Protobuf/coherence.cache.v1.ExecuteRequest` and
`Enum/coherence.cache.v1.NamedCacheRequestType`. A legacy call has
its own method path. A streaming operation shares `subChannel`.

The [index](behavior-index.json) binds each catalog entry to an explanation
or a question for the responsible subsystem. The output includes the
catalog link, the mapping that supplies the explanation and the evidence
table. Resolve relative links from this page. An **open** entry can still
have a purpose in the [Grid](grid-operations.md) or [Extend](extend-operations.md)
operation guide. **Explained** means the table covers this mapping.
**Reviewed** requires an explicit reviewer and revision for that mapping.
An inherited mapping has its own optional review record.

Run the tool without a key for counts. Direct mappings name a table.
Inherited mappings use the table of another specific registration.
Both count as explained. Use `--variants` to find names
with more than one handler, poll or codec. For example, the ten Grid
shutdown registrations fall into three groups. Each Extend row covers one
contiguous version range for a peer. Count a protobuf descriptor once,
including its fields or enum values. Count packet IDs, bus layouts and
framing constants separately. These units answer different questions.
See [how to maintain the index](../../tools/internals/README.md#check-message-behavior).

## Discover the senior

The runtime registry uses the discovery handlers in ClusterServiceBase.
The nested service in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java)
also manages the discovery sockets. It checks discovery before the base
running timer and can leave the broadcast group on a counter reset.

If the applicant keeps announcing, compare the timing samples in the
[discovery trace](../protocols/cluster-join.md#discover-the-senior-and-agree-on-time)
with the senior address in the last wait message.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.onTimerAnnouncing](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) and the three `NewMemberAnnounce` handlers. [Cluster.ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) registers subclasses that use these handlers. |
| Initiator | The applicant sends `NewMemberAnnounce` (7) by multicast or to well-known addresses. Even an addressed discovery reply travels in an unacknowledged broadcast. |
| Recipient | The senior can send `NewMemberAnnounceReply` (8). A peer can send `NewMemberAnnounceWait` (9) identifying the senior. |
| Thread | The applicant's cluster service thread checks the addressed identity, authorized host, enabled reachability checks and clock variance. |
| Version | Keep the announcement identity and timing fields together. A read error on a wait during discovery can cause version rejection. |
| Outcome | On acceptable timing the applicant stores the average adjustment, creates the request identity and enters `STATE_JOINING`. A wait resets the attempt counter and can add a dynamic broadcast address. |
| Failure | A lost broadcast or excessive variance leaves the applicant announcing. Check the [first member conditions](../protocols/cluster-join.md#how-the-first-member-starts) before predicting a new cluster. |
| Test | [GridMessageCatalogTest.shouldMatchJoinWalkthrough](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks IDs against instantiated messages. It cannot establish reachability or clock agreement. |
| Owner | Cluster membership maintainers |
| Question | Which reply addressed this applicant, and did it pass both the reachability and variance checks? |

## Assign a member ID

A numeric ID appears in the log but startup still waits. Check
[induction and welcome](../protocols/cluster-join.md#assign-an-id-and-distribute-membership)
before treating the member as ready.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines `onTimerJoining`, `validateNewMember`, the `NewMemberRequestId` handlers and `NewMemberWelcomeAnnounce.onReceived`. |
| Initiator | The joiner broadcasts `NewMemberRequestId` (10). A pending service join or suspended admission can delay the senior's decision. A peer can send `NewMemberRequestIdWait` (13) naming the senior. |
| Recipient | The senior rejects (11) or replies with an assignment (12). A joined member still collecting welcomes announces itself (38). A peer missing both ID and UID can ensure it if the named senior matches the oldest or recycled member. |
| Thread | Cluster service threads handle discovery and the running timer. The welcome poll or promotion to senior can release client admission. |
| Version | Check protocol, cluster name, packet size and discovery mode before induction. Match the assignment by UID. A repeated known UID can receive its existing ID. |
| Outcome | A wait refreshes discovery targets. A matching reply installs the local identity but leaves the applicant joining. Induction installs the directory before [welcome replies](#cluster-welcome-exchange). |
| Failure | Inspect the rejection reason. `REJECT_RESTART` restarts discovery. An exhausted ID request after assignment can throw `ClusterJoinException`. Type 38 cannot complete the welcome poll. |
| Test | [ClusterServiceTopologyTrustTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/message/ClusterServiceTopologyTrustTest.java) exercises collision replacement with and without an observed source. It does not run the welcome timer. |
| Owner | Cluster membership maintainers |
| Question | Is this a repeated request for the same UID, an address collision or a missing induction? |

## Send a member heartbeat

Compare [both type 33 recipients](../protocols/liveness.md#distinguish-the-heartbeats)
before investigating an idle link.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.getHeartbeatMemberSet, heartbeat and MemberHeartbeat](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java). |
| Initiator | The running timer samples other nondeaf members using incoming and outgoing times, the heartbeat budget and communication risk. |
| Recipient | Each selected peer receives its own `MemberHeartbeat` (33). The handler delegates to the base message. |
| Thread | The cluster service thread posts the messages and flushes after the loop. |
| Version | The body carries the sender's last incoming time converted to cluster time as a long. The [transport heartbeat](#probe-an-idle-transport) has a different codec. |
| Outcome | The send creates traffic for the transport to acknowledge. The receiver makes no membership change and sends no Grid poll result. |
| Failure | Follow overdue delivery to the [timeout handlers](#evaluate-timeout-evidence). A missing heartbeat alone cannot establish eviction. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks both registries and their handlers. It does not measure idle selection. |
| Owner | Cluster transport maintainers |
| Question | Did the timer choose this peer, or was other traffic already awaiting acknowledgment? |

## Probe an idle transport

A busy cluster can have an idle bus connection. Inspect the connection's
last healthy time and delivery receipts.

Registry · [TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [TransportService.MessageHandler.Connection](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportService.java) implements `onIdle` and `onDeliveryTimeout`. Its `Heartbeat` uses [Message.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java). |
| Initiator | The idle callback samples eligible connections and posts a probe once idle time reaches a third of the delivery timeout, or earlier by random selection. |
| Recipient | The remote transport service receives `Heartbeat` (33) for that connection. Compare [ClusterService 33](#send-a-member-heartbeat). |
| Thread | The connection callback posts through the transport service. No application thread waits for a response. |
| Version | The sender checks `isVersionCompatible(member, 12,2,1,2,1)`. There is no member timestamp in the heartbeat body. |
| Outcome | Receipt progress tests the connection. The base receive hook has no service-specific action. |
| Failure | On delivery timeout, look for a local type 54 with a null packet and the affected member. Follow [confirmation](../protocols/liveness.md#follow-confirmation-and-departure). |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the transport registration. It does not inject a bus timeout. |
| Owner | Message bus maintainers |
| Question | Was the peer eligible for a probe, and did delivery progress resume? |

## Resolve conflicting senior views

The senior's view omits this member. Compare the last join time with
the local member timestamp before concluding that the view excludes it.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.validateSeniorBroadcast and SeniorMemberHeartbeat, Panic and Kill handlers](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java). |
| Initiator | The senior broadcasts `SeniorMemberHeartbeat` (17). A junior seeing an unexpected senior can report the culprit to its own senior with `SeniorMemberPanic` (41). |
| Recipient | The senior can add a broadcast target or report a known dead identity. In a conflict between multi-member groups the larger group, or the older senior on a tie, can ask its juniors to send `SeniorMemberKill` (40). |
| Thread | Cluster service threads verify the senior metadata proof policy before acting. Check the sender against the current oldest member when interpreting panic. |
| Version | The heartbeat includes last receipt, member set, discovery mode and last join time. Check senior metadata extensions and capability readiness. Panic carries the suspect and zombie flag. Kill names its target. |
| Outcome | After successful validation, a heartbeat at or beyond this member's join time that excludes it stops the local cluster service. A joined kill target matches its UID and, if senior, forwards the stop to peers before stopping. |
| Failure | A zombie notice can update the recycle set instead. Check singleton handling, pending capability and proof rejection before assuming a stop occurred. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) pins the three message bindings. It does not create isolated clusters or verify a termination decision. |
| Owner | Cluster membership maintainers |
| Question | Which senior supplied the view, how recent was it and which UID was targeted? |

## Evaluate timeout evidence

Locate the [first observer](../protocols/liveness.md#identify-the-first-observer).
The affected set depends on whether it reports a packet, a connection or an address.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.onNotifyTcmpTimeout and onNotifyIpTimeout](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java), [TransportService.MessageHandler.Connection](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportService.java) and [Cluster.PacketPublisher](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java). |
| Initiator | An overdue packet or bus delivery posts `NotifyTcmpTimeout` (54). IpMonitor posts `NotifyIpTimeout` (55). |
| Recipient | Local ClusterService considers the late members for 54. For 55 it finds all current members at the reported address. |
| Thread | The notification moves the decision from the observing thread to the cluster service thread. |
| Version | These are local objects. Type 54 carries a packet copy and late set, or a null packet for the bus. Type 55 carries an address. |
| Outcome | Type 54 includes already timed-out cases or candidates accepted by `verifyMemberLeft`. Both handlers pass nonempty suspect sets to `onMembersTimedOut`. |
| Failure | Follow [witnesses](#witness-confirmation) and [quorum](#quorum-roll-call) before claiming removal. A confirmed ring departure enters a separate path. |
| Test | [WitnessProtocolTests.testKillBadServer](../../../test/functional/tcmp/src/main/java/tcmp/WitnessProtocolTests.java) checks removal under simulated connection failure. It does not isolate a shared IP timeout. |
| Owner | Cluster liveness maintainers |
| Question | Which members reached quorum control, and what evidence confirmed each departure? |

## Retire a cluster identity

A recycled numeric ID now belongs to a replacement. Follow the UUID
through [a delayed departure](../protocols/member-restart.md#replay-an-old-departure).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.MemberLeaving, MemberLeft and ensureMemberLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java). |
| Initiator | A departing member announces `MemberLeaving` (35). The departing member or a peer can send `MemberLeft` (36). Induction can also supply recent departures. |
| Recipient | At each cluster service, 35 looks up the ID and asserts the UID. Type 36 looks up each live member by UUID. |
| Thread | The cluster service thread marks a known member leaving once. Removal invokes [service notifications](#membership-notifications). The runtime ClusterService also rechecks discovery after a local peer leaves. |
| Version | Type 35 carries ID and UID. Type 36 carries a synchronization flag and ID, death time and UUID per entry. The receiver converts death times to its clock. |
| Outcome | Type 36 removes matching members and can record deaths for absent IDs. A synchronization request elicits missing records. |
| Failure | An occupied ID with a different UUID survives the delayed removal. Distinguish a synchronized history entry from a new failure. |
| Test | [MemberLeftTrace](../examples/MemberLeftTrace.java) checks a late join and replay after ID reuse in memory. It does not send 35. |
| Owner | Cluster membership maintainers |
| Question | Did the reported UUID still own that ID when the notification arrived? |

## Retire a service membership

A cache service stops but its process stays in the cluster. Compare the
service join time with the time recorded for the next incarnation.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.ServiceLeaving and ServiceLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) update the service directory. |
| Initiator | A local departure can forward `ServiceLeaving` (44) to peers. For `ServiceLeft` (45) the departing member or cluster senior can relay removal. |
| Recipient | Peer cluster services resolve the service ID and use the sender for 44 or explicit departing member ID for 45. |
| Thread | The cluster service thread changes the directory before [local service cleanup](#local-service-departure) reaches a running service. |
| Version | Both carry a service join time. Type 44 expects a matching positive time. Type 45 also accepts zero. The forwarding senior can supply the recorded time for a zero value. |
| Outcome | Type 44 marks leaving. Type 45 removes the matching entry and passes the prior state to `onServiceLeft`. The process can still run other services. |
| Failure | An unknown member or mismatched nonzero join time can leave the current membership intact. Check the forwarded time separately from the local check. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies registration and dispatch. It does not inject an old join time after restart. |
| Owner | Service membership maintainers |
| Question | Did the sender leave the cluster, or did one service restart under the same member ID? |

## Coordinate a member drain

A drain command returns but the member still hosts partitions. Distinguish
command admission, placement changes and the latest readiness sample.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.DrainRequest and Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) delegate to [MemberDrainCoordinator.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/MemberDrainCoordinator.java). |
| Initiator | The target sends a command to the senior. The senior can read, install and sample state across members using the same type 58. |
| Recipient | The senior checks the command sender against the target UID. Other phases check the current senior UID and membership snapshot. |
| Thread | ClusterService dispatches the request. Commands run on the coordinator executor. Installation waits for local service barriers before reporting success. |
| Version | The sender checks joined targets and advertised capability 1 before polling. The reader requires wire version 1 before decoding the payload map. |
| Outcome | Installation merges records, publishes local metadata and can reschedule distribution. The poll collects type 2 results by responder UID. Check the current operation and readiness separately. |
| Failure | A legacy target can prevent the send. A changed senior or membership can return `STALE_AUTHORITY`. A failed barrier can return `SERVICE_BARRIER`. None of these removes the member. |
| Test | [MemberDrainRejectedAdmissionTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/MemberDrainRejectedAdmissionTest.java) checks the legacy senior and definitive rejection. [MemberDrainCoordinatorTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/MemberDrainCoordinatorTest.java) checks stale authority before installation. |
| Owner | Member drain and distribution maintainers |
| Question | Which authority and membership snapshot produced the last readiness result? |

## Populate a replica

A new service accepts peer traffic while client calls still wait.
Check [startup](../protocols/replicated-cache.md#check-whether-the-reader-has-joined)
and the last response from each contributor.

Registries · [ReplicatedCache](grid-messages.md#replicatedcache) ·
[Optimistic](grid-messages.md#optimistic)

| Check | Evidence |
| --- | --- |
| Source | [ReplicatedCache.requestCacheUpdate and CacheUpdateRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java), inherited by [Optimistic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java). |
| Initiator | The started service posts `CacheUpdateRequest` (44) to other fully joined members. With none, it admits clients immediately. |
| Recipient | Each peer visits valid handlers and populates `CacheUpdate` (43) messages for the requester. The recipient calls `populateCache` on the indexed handler. |
| Thread | Service threads send intermediate batches and post the last message as the correlated reply. |
| Version | Check the cache index and lease count on each batch. The sender uses a 102400-byte sizing target. Only the final message calls `respondTo`. |
| Outcome | `onResponded` adds that peer to the updating set. Incremental lease handlers check this set. Completion without departures enables clients if the service is still started. |
| Failure | A departed contributor can trigger another round. One received cache batch cannot establish that every peer finished. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the shared handlers and poll bindings. It does not interrupt a transfer. |
| Owner | Replicated cache maintainers |
| Question | Which peer sent its final correlated batch, and did membership change before completion? |

## Choose a lease issuer

A request for a lock or write receives `LeaseIssue`. Check whether it
reports the current lease after rejection.

Registries · [ReplicatedCache](grid-messages.md#replicatedcache) ·
[Optimistic](grid-messages.md#optimistic)

| Check | Evidence |
| --- | --- |
| Source | [ReplicatedCache.requestIssue, onLeaseIssueRequest and notifyLease](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) and [CacheHandler.validateLease](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheHandler.java). |
| Initiator | The applicant can poll the oldest service member with `LeaseIssueRequest` (34). A mobile issue path can avoid this round trip. [Optimistic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java) sets a local issuer for ordinary puts and removes. |
| Recipient | The senior validates the current lease. For an unissued key it selects the applicant under mobile issuance or itself otherwise. |
| Thread | The senior's service thread posts `LeaseIssue` (33) to other replicas on assignment and separately answers the applicant with the current lease. |
| Version | An assignment increments the lease version. Match the cache index and key. A remote issuer in the updating set can supply a copy of the lease. |
| Outcome | `notifyLease` also uses 33 when no specific reply is supplied. Check the holder, issuer and requested operation after the poll. |
| Failure | `requestIssue` checks the left set. On [issuer departure](../protocols/replicated-cache.md#trace-an-issuer-departure), a surviving holder can become issuer. An unlocked retained resource falls back to the oldest service member. |
| Test | [LeaseDepartureTrace](../examples/LeaseDepartureTrace.java) checks both branches and loss of the new holder. It does not run an issue poll. |
| Owner | Replicated cache maintainers |
| Question | Was this an assignment, an existing lease or the response to a rejected mutation? |

## Acquire or release a lease

A lock wait ends without ownership. Inspect the applicant's thread
status as well as the issuer's pending lock queue.

Registries · [ReplicatedCache](grid-messages.md#replicatedcache) ·
[Optimistic](grid-messages.md#optimistic)

| Check | Evidence |
| --- | --- |
| Source | [ReplicatedCache.requestLock, onLeaseLockRequest and onLeaseUnlockRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java). [Optimistic.CacheHandler](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java) rejects `lock(key)`. |
| Initiator | The applicant targets the issuer with `LeaseLockRequest` (36) or `LeaseUnlockRequest` (40). A failed lock poll can send a cleanup unlock without waiting. |
| Recipient | The issuer checks holder and thread for renewal or release. It can queue a competing lock until the wait deadline or lease expiry. |
| Thread | The issuer's service thread reevaluates pending locks after unlock or departure. An unlock from a waiter can remove its pending request. |
| Version | Check wait and lease durations, holder ID and thread ID. Member-level granularity uses thread ID zero. Successful lock and unlock advance the lease version. |
| Outcome | The issuer updates locally, posts `LeaseLock` (35) or `LeaseUnlock` (39) to other peers and correlates a separate reply. Lock copies lease state. Unlock applies a lease update without replacing the value. |
| Failure | Rejection can return [current lease information](#choose-a-lease-issuer). `requestLock` requires an empty left set and local locked status. A shorter renewal can return immediately. |
| Test | [LeaseDepartureTrace](../examples/LeaseDepartureTrace.java) exercises holder loss. [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks inherited bindings. Neither tests queued lock ordering. |
| Owner | Replicated cache maintainers |
| Question | Was the applicant granted the lock, still queued or removed by its cleanup unlock? |

## Apply a replica mutation

A poll closed but replicas disagree. Match the response to the
[write request](#lease-update-request) or removal and compare both counters.

Registries · [ReplicatedCache](grid-messages.md#replicatedcache) ·
[Optimistic](grid-messages.md#optimistic)

| Check | Evidence |
| --- | --- |
| Source | [ReplicatedCache.performRemove and performUpdate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java), [CacheHandler](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheHandler.java) and [Lease.compareTo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Lease.java). |
| Initiator | For removal the applicant sends `LeaseRemoveRequest` (38) to the issuer. [Optimistic.removeResourceOptimistically](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java) chooses itself and returns the previously cached value. |
| Recipient | The issuer validates the lease and checks the holder for locked entries. A successful mutation produces `LeaseRemove` (37) or `LeaseUpdate` (41). |
| Thread | The issuer applies the change, posts to other replicas excluding the applicant and answers the applicant separately. Remote handlers accept senders in the updating set and skip self. |
| Version | Both advance the resource version. Type 41 includes the resource and expiry. Compare lease version, resource version and effective time, accounting for wrap. |
| Outcome | The receiving handler removes the resource or updates the value. The applicant's poll does not collect replica acknowledgments. |
| Failure | Inspect type 33 on rejection. An issuer departure makes `requestRemove` return false and can lead to another lookup. Compare the old value with actual replica state before retrying. |
| Test | [LeaseWrapTrace](../examples/LeaseWrapTrace.java) checks 255 to 2 in both counters. [LeaseDepartureTrace](../examples/LeaseDepartureTrace.java) checks reassignment, without replaying a write. |
| Owner | Replicated cache maintainers |
| Question | Was the old value captured before the issuer changed, and which version reached each replica? |

## Clear an optimistic cache

A clear returns while another replica still shows entries. Identify
the local wakeup and check each member separately.

Registry · [Optimistic](grid-messages.md#optimistic)

| Check | Evidence |
| --- | --- |
| Source | [Optimistic.clearOptimistically, LeaseRemoveAll and onCacheClear](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java). |
| Initiator | `CacheHandler.clear` sends `LeaseRemoveAll` (129) to the service member set, including the caller's member. |
| Recipient | Each recipient finds its local handler by cache index. |
| Thread | The caller sends while synchronized on its handler and waits once for up to 1000 ms. The service thread clears the lease map under its lock and then clears the resource map. |
| Version | The body carries a cache index. There is no per-key resource version or reply poll. |
| Outcome | The receiver calls `notifyAll` on the handler in a finally block. A local wakeup or elapsed wait allows the caller to continue. |
| Failure | An absent handler skips the clear. Interruption restores the interrupt flag. The return gives no proof of remote completion. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks 129 in Optimistic. It does not time concurrent writes and clears. |
| Owner | Optimistic cache maintainers |
| Question | Did the local handler wake the caller before another member applied the clear? |

## Remove a SimpleCache resource

A decoder expects a Grid response at type 2. Check the
[active and rejected declarations](../protocols/replicated-cache.md#distinguish-the-other-cache-services).

Registry · [SimpleCache](grid-messages.md#simplecache)

| Check | Evidence |
| --- | --- |
| Source | [SimpleCache.remove, ResourceRemove and doResourceRemove](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) and [Grid.registerMessageType](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java). |
| Initiator | The caller reads the previous value and removes the key locally before sending `ResourceRemove` (2). |
| Recipient | Other service members extract the key from the message lease and check their local resource map. |
| Thread | The caller returns the old value after sending. The receiver's service thread performs local removal without a request poll. |
| Version | This registry keeps `ResourceRemove` for 2 and rejects `Grid.Response`. The sender constructs a lease with cache index −1 and the key. |
| Outcome | For a present key the active recipient can fire a deletion event with the old value when listener support exists. |
| Failure | A missing key produces no such event. A failed send occurs after the caller's local removal. Check the winning declaration before changing any ID. |
| Test | [GridMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) compares initialized registrations and conflicts. It does not assert listener delivery. |
| Owner | SimpleCache maintainers |
| Question | Which class won registration, and did the receiving map still contain the key? |

## Correlate an invocation reply

A later task finishes first. Compare its sender window slot with its
[original poll](../protocols/invocation.md#distinguish-a-slow-task-from-a-held-response).

Registry · [InvocationService](grid-messages.md#invocationservice)

| Check | Evidence |
| --- | --- |
| Source | [InvocationService.InvocationRequest.proceed, sendResponse and InvocationRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java). |
| Initiator | `query` or `execute` with an observer sends `InvocationRequest` (33). The original poll tracks the target members. |
| Recipient | Each target initializes the task. `proceed` prepares `InvocationResponse` (34) for the original caller. A nonblocking task supplies its result via the continuation. |
| Thread | With a started worker pool, ordered requests enter a per-sender window before submission. Inline execution clears the ordering flag. |
| Version | The request writes the task and order flag. The response writes exception and result. `respondTo` copies the originating poll ID independently of the window position. |
| Outcome | A completed later slot retains its own addressed reply. Finishing the head drains consecutive ready slots. The caller updates its query map or invokes observer callbacks. |
| Failure | On send failure the fallback copies the destination and poll ID. Departure can close the poll with a missing member. Check the [caller outcomes](../protocols/invocation.md#distinguish-a-slow-task-from-a-held-response). |
| Test | [OrderedReplies](../examples/OrderedReplies.java) checks both completion orders. [OrderedInvocationTests](../../../test/functional/util/src/main/java/util/OrderedInvocationTests.java) also covers a deferred serialization failure across members. |
| Owner | Invocation service maintainers |
| Question | Did the held response retain its own destination and caller poll when the head completed? |

## Send a one-way invocation

The caller sees no result. Check whether it supplied an observer before
looking for a missing reply.

Registry · [InvocationService](grid-messages.md#invocationservice)

| Check | Evidence |
| --- | --- |
| Source | [InvocationService.execute, InvocationMessage.onReceived and onInvocationMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java). |
| Initiator | `execute` without an observer sends `InvocationMessage` (35) to the selected members. |
| Recipient | Each receiving service initializes the task and dispatches it for execution. |
| Thread | A started daemon pool runs the work. Otherwise the service invokes it inline, which can delay other messages. |
| Version | The body serializes the task without the request's ordered response flag. Check task availability and serialization policy on each receiver. |
| Outcome | The receiver configures the invocation sender and runs the task. No response or observer callback signals completion. |
| Failure | Look for read, initialization and execution failures on the receiver. A successful send leaves the remote outcome unknown. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks type 35. [OrderedInvocationTests](../../../test/functional/util/src/main/java/util/OrderedInvocationTests.java) exercises the reply path only. |
| Owner | Invocation service maintainers |
| Question | Which receiver actually ran the task, and where would its exception be logged? |

## Redirect a proxy connection

A client opens another socket without another lookup. Follow the
[redirect list](../protocols/extend.md#distinguish-proxy-messages-from-client-frames)
across the failed open response.

Registry · [ProxyService](grid-messages.md#proxyservice)

| Check | Evidence |
| --- | --- |
| Source | [ProxyService.checkConnection and onRedirectRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java). |
| Initiator | After name and action policy checks, the connection filter polls its local proxy with `RedirectRequest` (259). |
| Recipient | For an eligible TCP connection the service consults the balancer, under the channel subject when present. It collects routable choices up to the local member. |
| Thread | The connection check waits while the proxy service thread selects addresses and can update the first candidate's pending load. |
| Version | The request holds a local connection object. Check client redirect support and the already redirected flag before expecting a list. |
| Outcome | The handler stores a Boolean on the local poll and sends a correlated response. A true result makes `checkConnection` throw. The acceptor includes redirect information in its failed open response. |
| Failure | No usable alternative leaves the flag false. The initiator tries fresh sockets for returned addresses and can resume its address provider after exhausting them. |
| Test | [AbstractLoadBalancerTests.testDefault and testGreedy](../../../test/functional/extend/src/main/java/extend/AbstractLoadBalancerTests.java) compare proxy selection across connections. They do not isolate each local poll branch. |
| Owner | Proxy and Extend maintainers |
| Question | Did the initiator follow an address list or perform another name lookup? |

## Update proxy connection load

The client disconnected but the proxy count looks stale. Compare the
connection ID and the service thread's last processed event.

Registry · [ProxyService](grid-messages.md#proxyservice)

| Check | Evidence |
| --- | --- |
| Source | [ProxyService.connectionOpened, connectionClosed and connectionError](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java). |
| Initiator | Acceptor callbacks send `NotifyConnectionOpened` (257) or `NotifyConnectionClosed` (258) to the local proxy. Errors use the close path. |
| Recipient | The receiving proxy registers or unregisters the TCP connection when management is available and adjusts the connection count. |
| Thread | The proxy service thread updates service load and the load balancer. The callback separately dispatches [client membership events](#client-connection-events). |
| Version | Both notifications carry a local connection reference. Keep them separate from Grid −23 and −24 and the negotiated Extend open exchange. |
| Outcome | Opening adds one and closing subtracts one. The callback can return before the service consumes the notification. |
| Failure | A rejected pending handshake can disappear before open. Check the pending and open sets before attributing a count to a lost close. |
| Test | [ProxyServiceLoadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyServiceLoadTest.java) checks load comparison and serialization. It does not send connection notifications. |
| Owner | Proxy service maintainers |
| Question | Which event reached the service for this connection, and did the handshake reach the open set? |

## Increase the channel count

A publisher sees the requested count locally but still waits.
Separate configuration propagation from [owner confirmation](../protocols/topics.md#locate-a-control-request).

Registry · [PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PagedTopic.ensureChannelCount, onChannelCount and onChannelCountConfirmRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java). |
| Initiator | If the configured count falls short, the caller sends `SetChannelCountRequest` (1000) with topic, required minimum and desired count to a compatible senior. |
| Recipient | The senior rechecks under the topic store lock. After the local map catches up, the caller can issue `ChannelCountConfirmRequest` (1003) across ownership members. |
| Thread | A channel count executor coordinates suspension when needed, changes the content configuration and channel allocations and resumes a service it suspended. |
| Version | The increase requires topics API v1 on the senior. Without it the caller reads the existing count. The separate confirmation requires v2 across owners and otherwise returns true without sending. |
| Outcome | An owner with sufficient channels removes its primaries from the rejection mask. The caller merges partial replies for the observed count. |
| Failure | The local configuration wait can time out. The second loop retries a false confirmation. A true partial result can still carry rejected partitions. |
| Test | [AbstractTopicChannelCountTests.shouldIncreaseChannelCountWhileActive](../../../test/functional/topics/src/main/java/topics/AbstractTopicChannelCountTests.java) exercises an increase while active. It does not isolate the mixed-version shortcut. |
| Owner | Paged topic maintainers |
| Question | Which minimum did the caller request, which count did it observe and which partitions still need confirmation? |

## Confirm a subscriber assignment

A subscriber has an ID but receives nothing. Compare group membership
with the [channel allocation](../protocols/topics.md#trace-a-channel-assignment)
before checking the content cache.

Registry · [PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PagedTopic.onSubscriberId, SubscriberIdRequest.Poll and onSubscriberConfirm](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java). |
| Initiator | `ensureSubscription` can poll the local service with `SubscriberIdRequest` (1001). Destroy targets a compatible senior and uses the same type with a different action. |
| Recipient | The senior checks filter and converter, adds the subscriber with requested channels and updates allocations and topic configuration. Destroy can remove a subscriber or the entire group. |
| Thread | The service thread holds the subscription lock for the decision. A forwarding poll relays a long result to the original poll. The caller can then issue `SubscriberConfirmRequest` (1002). |
| Version | Check topic, group, subscription, subscriber IDs, action and allocations. Forwarding checks senior compatibility with 22.6.4 and can return −1 for an older senior. |
| Outcome | Each confirming owner removes its primary partitions from the rejected set when the subscription and requested subscriber are present. This check does not establish ownership of a specific channel. |
| Failure | When a forwarded request completes without a long result, the forwarding member can retry with the current senior. A destroyed subscription in the graveyard yields a policy exception. The confirmation helper returns false on that exception. |
| Test | [TopicSubscriberRaceTests.shouldNotSkipMessages](../../../test/functional/topics/src/main/java/topics/TopicSubscriberRaceTests.java) checks delivery under a race. It does not assert each forwarding attempt. |
| Owner | Paged topic maintainers |
| Question | Was the subscriber present everywhere but assigned no channels, or was a confirmation still outstanding? |

## Count remaining topic messages

A subscriber reports a smaller backlog after reassignment. Check the
group, requested channels and any partial timeout result.

Registry · [PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PagedTopicCaches.getRemainingMessages](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicCaches.java) and [PagedTopic.onGetRemainingMessagesRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java). |
| Initiator | The service uses the subscription binary map to send `GetRemainingMessagesRequest` (1004) across partitions. |
| Recipient | Owners validate subscription and content storage, flush pending out-of-band events and pin owned partitions. |
| Thread | The receiving handler gets rollback positions and counts content. It unpins partitions in cleanup. The calling thread merges channel maps. |
| Version | The cache helper selects this path at topics API v3. Older combinations use the position-based fallback. Type 1004 carries group and channels. |
| Outcome | Partial replies carry counts and rejected partitions. The binary map sums by channel and the service totals the merged counts. |
| Failure | A response exception propagates. When a timeout includes replies the binary map attaches the merged partial map and rethrows the timeout. |
| Test | [AbstractNamedTopicTests.shouldCountRemainingMessages](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java) checks the group count. It does not force a timeout during the merge. |
| Owner | Paged topic maintainers |
| Question | Which channel counts came from successful replies, and was the final result a timeout? |

## Service join request

Type 42 is `ServiceJoinRequest` in [ClusterService](grid-messages.md#clusterservice)
and [ClusterServiceBase](grid-messages.md#clusterservicebase). Follow
[admission](../protocols/service-join.md) before checking client readiness.
Identify the [poll that owns the wait](#service-admission-polls) for 43
or 48. A [directory update](#service-directory-notification) (49) and
the [cache welcome exchange](#cache-welcome-exchange) use different
registries.

| Check | Evidence |
| --- | --- |
| Source | [Cluster.ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) supplies the concrete request and poll. Both inherit their behavior from [ClusterService.ServiceJoinRequest and its Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java). |
| Initiator | [Grid.onServiceState](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) calls the local ClusterService's `doServiceJoining` as the service starts. |
| Recipient | The cluster senior receives the request, even when the joining member is itself the senior. |
| Thread | The joining service thread waits in `poll`. The senior's ClusterService thread records the join and starts validation. The requester's ClusterService processes the reply. |
| Version | The request writes the joining service version as UTF after the service ID. The senior records it in the service directory and forwards it in `ServiceJoining`. |
| Outcome | After validation, the senior coordinates peer replies. On success the request poll copies directory membership into the joining service's own member set. |
| Failure | If the senior leaves before replying, the poll installs no set. With the service ID unchanged, the join loop reinitializes transport and tries again. An exception response aborts the attempt. |
| Test | [AdmissionTrace](../examples/AdmissionTrace.java) observes [two poll targets](../examples/admission-and-versions.md#lose-the-senior-during-a-join) during senior loss. The requester sees the replacement in both roles and reads back its write. |
| Owner | Cluster membership maintainers |
| Question | If the senior leaves during peer validation, does the replacement admit the requester exactly once with the new endpoint? |

## Service admission polls

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), `ServiceJoining`
(43) can both answer [type 42](#service-join-request) and start a new
poll. Match `ServiceUpdateResponse` (48) to the poll it answers. The
[admission sequence](../protocols/service-join.md#trace-the-admission-polls)
shows why the senior can have a poll open after replying to the joiner.

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines `ServiceJoining.onReceived`, `proceed` and `ServiceJoining.Poll`. The concrete [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) classes inherit them. Type 48 carries the result. The receiving poll interprets it. |
| Initiator | After validating 42, the cluster senior sends 43 to the other cluster members except the requester. Inspect `getPendingServiceJoining()` and each poll's remaining members. |
| Recipient | Even a peer without the service owes a 48. After peer approval the senior sends a second 43 to a remote joiner, which owes its own 48. The senior answers 42 directly with 48 on rejection or when joining its own service. |
| Thread | Each ClusterService thread updates its directory. Validation can wait for a local service thread via `NotifyServiceJoining` (−10). The senior's ClusterService thread handles 48 in `ServiceJoining.Poll.onResponse`. |
| Version | Type 43 includes the service version, endpoint, join time and member configuration. Type 48 reads one result object and treats trailing bytes as a configuration error. |
| Outcome | The peer poll completes after replies or departures. The remote joiner's original poll can install membership while the senior waits for the final acknowledgment. Next check the [welcome exchange](#cache-welcome-exchange). |
| Failure | An exception overrides a soft rejection, which overrides permission data. A late 43 for a closed request poll still gets an acknowledgment without installing stale membership. |
| Test | [AdmissionTrace](../examples/AdmissionTrace.java) blocks the senior's cache thread and observes a second request target after senior loss. It does not delay the final acknowledgment independently. |
| Owner | Cluster membership maintainers |
| Question | If the requester departs after receiving 43, when does the senior remove its pending acknowledgment poll? |

## Service directory notification

Type 49, `ServiceJoined`, updates [ClusterService](grid-messages.md#clusterservice)
and [ClusterServiceBase](grid-messages.md#clusterservicebase) directories.
To diagnose a waiting client, check the [target service](#cache-welcome-exchange)
as well.

| Check | Evidence |
| --- | --- |
| Source | [Grid.notifyServiceJoined](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) sends `MemberJoined` (4) to service peers, then calls [ClusterService.doServiceJoined](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java). |
| Initiator | The service completing startup asks its local ClusterService to send 49 to itself for the current service instance. |
| Recipient | `ServiceJoined.onReceived` relays a local sender's update to the other cluster members. A remote recipient updates its directory without relaying again. |
| Thread | The target service initiates the notification. Each ClusterService thread handles its own directory update without a reply poll. |
| Version | The payload contains an unsigned 16-bit service ID. Look up the service version recorded during [type 43](#service-admission-polls). |
| Outcome | `setServiceJoined` marks the sender joined in the directory. [PartitionedService.onFinalizeStartup](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) opens client admission before this notification. Base Grid startup uses the opposite order. |
| Failure | An unknown service ID produces a diagnostic. If the sender is absent from the service member set, the handler ignores the out-of-order update. |
| Test | [JoinTrace](../examples/JoinTrace.java) checks both members' views and the surviving senior. It does not deliver 49 ahead of the directory entry. |
| Owner | Cluster membership maintainers |
| Question | Which later directory update repairs a missed 49 when another member is still joining the cluster? |

## Cache welcome exchange

After [cluster-level admission](#service-admission-polls), look for
`MemberWelcomeRequest` (−1) and `MemberWelcome` (−2) in
[PartitionedCache](grid-messages.md#partitionedcache). The service senior
can start without this poll. Follow [startup](../protocols/service-join.md#welcome-the-member-and-finish-startup)
if no request appears.

| Check | Evidence |
| --- | --- |
| Source | [Grid.MemberWelcomeRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) compares membership snapshots. [PartitionedService.MemberWelcome](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) installs partition configuration. [PartitionedCache.MemberWelcomeRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) posts extra requests from accepted replies locally. |
| Initiator | The joining service's `MemberWelcomeRequestTask` sends a snapshot of its service member set to other members of that service. |
| Recipient | Each peer compares the size and contents with its own view. On agreement it supplies member configuration. The service senior adds service configuration and the partition configuration coordinator supplies its map. |
| Thread | The peer service thread handles −1. On the joiner's service thread, −2 installs configuration before the poll processes the reply. |
| Version | For a recipient older than 12.2.1.1.0 the partition configuration coordinator removes `KEY_QUORUM` from a copy of the map. Rejected replies omit the cache's post-welcome requests. |
| Outcome | On success or promotion to service senior, the poll calls `onServiceStarted`. If `isFinalizing()` remains true, inspect the missing configuration and `finalizeStartup` before looking for [type 49](#service-directory-notification). |
| Failure | A silent peer stays in the remaining set. After poll completion, rejections or departures can trigger a retry against the new membership. Inspect the rejected and departed sets separately. |
| Test | [JoinTrace](../examples/JoinTrace.java) confirms the second member can write and survive the first member's exit. It does not force conflicting welcome snapshots or exercise a legacy peer. |
| Owner | Partitioned service maintainers |
| Question | Does a retry after a coordinator change install the current partition map before admitting clients? |

## Ownership response

[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic) inherit the same type 42
`OwnershipResponse`. Identify the [ownership round](../protocols/recovery.md#follow-the-two-ownership-rounds)
from the [request](#ownership-rounds) (33). If the second round finds
stores, follow the [recovery request](#recover-a-partition) (43) and
[cleanup](#retire-old-stores) (45). A client's
[storage check](#confirm-cache-storage) (83) answers a separate question.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) declares the response codec and `OwnershipRequest.Poll`. The response inherits [Message.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java). |
| Initiator | An ownership member answers `OwnershipRequest` (33) in `onOwnershipRequest` or, after restoring primaries, in `onFinalizeRestorePrimary`. |
| Recipient | `respondTo` directs the reply to the ownership senior's request poll. |
| Thread | On the senior's service thread, [Grid.onMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) calls the receive handler and then the matching poll's `onResponse`. |
| Version | For store lists, `isLazyOpenCompatible` selects store objects or legacy UTF IDs. The quorum bytes have a separate 12.2.1.1.0 compatibility check. |
| Outcome | The query poll collects assignments for conflict resolution. The second poll can collect store inventories and quorum evidence for recovery. |
| Failure | An unsuccessful reply sets the conflict count to −1 and closes the poll. A departure or a change in the expected responders can also invalidate the round. |
| Test | [PartitionedServiceRecoveryTest.shouldOfferBackupWhenFatalOpenCannotMoveActiveStore](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceRecoveryTest.java) checks that the response advertises the alternate store after a fatal open failure. The response is mocked. |
| Owner | Partition ownership and persistence maintainers |
| Question | When a peer can send only store IDs, does the senior still choose a usable copy if an empty store competes with a populated one? |

## Ownership rounds

[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic) use `OwnershipRequest` (33)
twice. Match each [reply](#ownership-response) to its request before
interpreting an empty assignment or a missing store.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) implements `onOwnershipRequest`, `OwnershipRequest.Poll` and `onOwnershipRequestCompleted`. |
| Initiator | The ownership senior queries the ownership members, then sends the reconciled assignments back to them. |
| Recipient | Each member compares the sender's membership view with its own and checks for active transfers. |
| Thread | Service threads handle the request and poll. For the restore round, follow the continuation back to `onFinalizeRestorePrimary` for the reply. |
| Version | Check `isQuery` and the optional snapshot name. The response uses `isLazyOpenCompatible` to choose store descriptions or legacy IDs. |
| Outcome | Query replies identify rows with neither primary nor backup. The restore round can supply store inventories for the [policy decision](../protocols/recovery.md#decide-whether-the-stores-are-sufficient) before a [recovery request](#recover-a-partition). |
| Failure | An incompatible view or transfer can invalidate the round. A policy refusal after inventory collection defers automatic recovery before any store job starts. |
| Test | [RecoveryTrace](../examples/RecoveryTrace.java) withholds one store and observes no primaries and no recovery in progress. It does not cause a membership conflict. |
| Owner | Partition ownership and persistence maintainers |
| Question | Which poll restarts if a storage member leaves between the two rounds? |

## Distribution advice and requests

A plan names a new owner but the partition has not moved. Compare
`PartitionStatsUpdate` (50), `DistributionPlanUpdate` (36) and
`DistributionRequest` (35) before looking for the [transfer](#transfer-fragments).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.CentralDistribution](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) handles statistics, plan changes and requests. Follow `processPendingChanges` to the actual send. |
| Initiator | An ownership member can send a sample to the ownership senior after a storage size change over 10%. The coordinator sends safe suggestions to the other ownership members and applies them locally. |
| Recipient | The proposed primary asks the source for a partition set and count. The source intersects it with current primaries. A draining requester can only receive partitions it already helps own. |
| Thread | The service thread records statistics by partition and schedules analysis. A coordinator change clears pending changes from its predecessor. |
| Version | Type 50 carries counted statistics. For 35 and 36 a negative encoded count indicates a drain version followed by the usual data. Compare that version both on receipt and before dispatch. |
| Outcome | A matching plan can lead to `transferPrimary`. The request poll ignores intermediate 34s and checks ownership eligibility on the last fragment. |
| Failure | A stale plan can be discarded. A plain `Response` to 35 means the requested transfer did not start. A missing result also reports failure to the strategy. |
| Test | [PartitionedServiceBackupStrengthTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceBackupStrengthTest.java) checks a stale plan at receipt, a changed drain version while queued and dispatch of a current plan. |
| Owner | Distribution maintainers |
| Question | Which member issued the plan, and was its drain version still current when work started? |

## Transfer fragments

Data has arrived at the destination. Can the old primary discard its copy?
Check the store index and both final-fragment flags on `TransferRequest`
(34). Then [follow the two polls](../protocols/ownership-change.md#trace-the-two-transfer-polls).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.transferPartition and onTransferRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) wrap [PartitionedService.onTransferRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java). Inspect `isTransferRequestTopologyValid` before decoding the cache addenda. |
| Initiator | The source locks outgoing primary partitions and can wait for backups. A partition can span multiple messages. The last fragment of a partition can carry pending results and events. |
| Recipient | The destination validates partition, slot, membership, ownership shape and sender. Primary transfer also requires distribution in progress. Cache handling materializes addenda and merges pending results before delegating. |
| Thread | The service checks readiness, ownership and lock state. Store zero queues fragments for primary installation. The last in the transfer supplies a continuation to `onReceiveStarted`. A backup finishes each partition on its own final fragment. |
| Version | Distinguish ownership version from partition data version. A receiving primary advances the incoming data version by one. The backup installs the transmitted version. |
| Outcome | Intermediate fragments can return 0. For a primary, follow `onFinalizeReceivePrimary` through receive commit, posting [38](#transfer-response-and-confirmation), synchronizing backups, unlocking and publishing ownership. |
| Failure | A stale topology or a locked destination can reject the request. A copied fragment alone authorizes neither source release nor another move. |
| Test | [PartitionedServiceTopologyTrustTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceTopologyTrustTest.java) checks valid and invalid senders and verifies that deferred metadata stays passive until validation. It does not pause a real transfer. |
| Owner | Partition transfer maintainers |
| Question | Was this the end of a partition, the end of the entire transfer, or neither? |

## Transfer response and confirmation

`TransferResponse` (38) is itself a request. It answers 34 and
asks the old owner for a separate [type 2 reply](#interpret-a-grid-response).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.TransferResponse and both polls](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) separate the release decisions. [PartitionedCache.onTransferCompleted](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) runs transfer event callbacks before sender finalization. |
| Initiator | The new primary prevents another transfer of the affected partitions and posts 38 to the old primary. The local partition set stays with the second poll. |
| Recipient | The old owner posts a `Response` to 38 in `onReceived`. [Grid.onMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) then passes 38 to the original transfer poll. |
| Thread | Posting the reply precedes sender poll processing on the service thread. The sender can defer cleanup through its completion continuation. Never infer an order between finalization on different members from the reply alone. |
| Version | Type 38 serializes a value. Integer results distinguish rejection (−1), incomplete (0) and release (−2). A successful final primary result maps each partition to release or a positive backup slot. |
| Outcome | On the old owner the map drives release or demotion and transmit commit. On the new owner the second poll calls `enableTransfer` for each retained partition on completion. |
| Failure | A missing 34 result becomes rejection. For a failed final primary transfer inspect reclamation and [backup confirmation](#backup-handoff). The second poll can complete on departure without receiving type 2. |
| Test | [TransferPollTrace](../examples/TransferPollTrace.java) checks reply correlation, success and departure with real poll callbacks and substitute service hooks. It performs no partition I/O. |
| Owner | Partition transfer maintainers |
| Question | Which poll completed, and did its target reply or leave? |

## Backup handoff

After a failed transfer, the primary still lists a previous backup.
Follow `BackupConfirmRequest` (40) and `BackupAssignment` (37) by
partition and backup slot.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.TransferControl](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) sends both messages. Compare `onBackupConfirmRequest` with `onBackupAssignment`. |
| Initiator | To reconcile an uncertain slot the primary prevents another transfer and asks the former backup about its ownership. Type 37 can also travel independently during a normal handoff. |
| Recipient | If the departed member still appears locally, the backup defers 40 until service departure completes. It then returns 37 as an announcement if it owns the slot, otherwise as a release with new owner zero. |
| Thread | The service thread applies the assignment before the confirmation poll records the reply. The poll enables transfer again on completion. |
| Version | Match partition, store and departed member on 40. On 37 distinguish the release flag, primary and new backup IDs from the announcing member. |
| Outcome | A retiring backup releases its copy and can notify the primary. The primary compares local and published assignments before updating the partition configuration. |
| Failure | An unsolicited or obsolete announcement can be ignored. A closed confirmation poll alone cannot prove the previous backup retained the data. |
| Test | [PartitionedServiceBackupStrengthTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceBackupStrengthTest.java) checks that a surviving backup commits before further movement. It does not force 40 to arrive before departure. |
| Owner | Backup maintainers |
| Question | Which slot does the old backup still own after it processes the departure? |

## Backup order and version

A backup can hold the right data in the wrong slot, or the right slot
with deferred updates. Inspect `PartitionSwapRequest` (39) and
`PartitionVersionSyncRequest` (41) separately.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.swapBackupIndex and PartitionControl.doSyncBackups](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) start [chained requests](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/ChainedRequest.java). |
| Initiator | The primary prevents transfer while swapping adjacent backup slots. For synchronization it marks the version in sync and sends the current partition counter to the backup list. |
| Recipient | A swap receiver installs the supplied owners and exchanges the two neighboring entries. A sync receiver checks its partition control even if its published backup assignment has yet to arrive. |
| Thread | Both handlers call the chain's `onReceived` first. Inspect local work after forwarding and the original poll's `onRequestCompleted` callback separately. |
| Version | Type 39 carries a partition, promotion index and versioned ownership. Type 41 carries a partition and long data version. |
| Outcome | Swap completion publishes the changed slots and enables transfer. Advancing the counter flushes deferred backups. Chain completion clears the synchronization marker. |
| Failure | A missing control ignores the sync. Equal versions need no change. A lower version logs a warning and returns without moving the counter backward. |
| Test | [PartitionedServiceBackupStrengthTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceBackupStrengthTest.java) checks additional backup slots. It does not inject a delayed synchronization message. |
| Owner | Partition ownership maintainers |
| Question | Did the backup move in the owner list, or is its data version behind? |

## Abandon ownership

A partition has no primary. Separate intentional abandonment from
a failed handoff. `PartitionAbandonRequest` (46) is registered, but
[restoring a snapshot](#snapshot-recovery-and-notification) can call the same cleanup directly.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.onPartitionAbandonRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) calls `abandonPartitions`. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) extends that cleanup. |
| Initiator | The registered request accepts a chain of owners and a partition set. No production send site for 46 was found in this revision. The snapshot ownership query calls `abandonPartitions` directly. |
| Recipient | [ChainedRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/ChainedRequest.java) forwards or replies. The type 46 delivery callback applies the requested set locally. |
| Thread | On the service thread a primary takes the exclusive transfer lock, clears its slot and releases the partition before unlocking. A backup clears its own slot and releases partition control. |
| Version | The chain header precedes the partition set. The former primary increments the ownership version for the empty assignment. |
| Outcome | The service clears pending advice and publishes empty ownership for former primaries. PartitionedCache clears its storage graveyard if it owns no primaries. |
| Failure | An unowned partition is ignored. A missing next hop can advance the chain without proving every former owner ran cleanup. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies the registered chain. It does not establish that a restore sent type 46. |
| Owner | Partition recovery maintainers |
| Question | Did the call stack enter through a delivered chain or directly through the ownership query? |

## Snapshot inventory and creation

A snapshot name appears on the coordinator. Does it include all the
stores needed for recovery? Compare `SnapshotListRequest` (48) with
`SnapshotRequest` (47).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.PersistenceControl](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) contains the snapshot controller and builder. Compare the list and create polls before [restoring](../protocols/recovery.md#restore-a-named-snapshot). |
| Initiator | The controller asks ownership members for names, failed names or stores in one named snapshot. It sends 47 with a create flag to build or remove a local snapshot. |
| Recipient | A valid persistence environment lists names for a null name. A named request opens the snapshot, lists stores and releases the manager. A missing manager can yield an empty store list. |
| Thread | The service handles 48 and starts creation or removal for 47. Follow `SnapshotBuilder.build` into the daemon pool for copying work. |
| Version | The failed-list flag requires `isFailedSnapshotsCompatible` and a null name. A create request checks 12.2.1.2.0 compatibility for a partition mask. An empty mask decodes as absent. |
| Outcome | The list poll combines names in sets or collects store information by member. The create poll subtracts completed partitions and can retry the outstanding mask on current owners. |
| Failure | A name seen by one member does not establish completeness. Check failed and departed members and any remaining mask when attempts run out. |
| Test | [AbstractSnapshotAnalyzerTests.testSnapshotAnalyzer](../../../test/functional/persistence/src/main/java/persistence/AbstractSnapshotAnalyzerTests.java) inspects snapshots with different contents. It does not isolate a retry of 47. |
| Owner | Persistence maintainers |
| Question | Which reported stores satisfy the mask, and is the snapshot marked sparse? |

## Archive or retrieve a snapshot

A snapshot exists locally but the archive operation failed. Follow
`SnapshotArchiveRequest` (49) in the direction selected by its flag.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.SnapshotArchiveRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) delegates to `PersistenceControl.archiveOperation`. Inspect `SnapshotController.onArchiveCompleted` for the final notification. |
| Initiator | The coordinator assigns stores to participating members for archive or retrieval. |
| Recipient | A member with invalid persistence replies with failure. Otherwise the worker selects the store names assigned to that member. |
| Thread | The service thread queues the request on the daemon pool. The worker calls the configured archiver and sends the result. |
| Version | The payload contains a UTF snapshot name, archive Boolean and store map. True copies to the archive. False retrieves into the persistence environment. |
| Outcome | The poll combines failed replies with departures. The controller emits the end notification for the chosen direction and reports the operation result. |
| Failure | Check for a missing archiver, missing store assignment or worker exception. Successful retrieval still requires a separate restore to replace live data. |
| Test | [AbstractSnapshotAnalyzerTests](../../../test/functional/persistence/src/main/java/persistence/AbstractSnapshotAnalyzerTests.java) archives empty and populated snapshots for analysis. It does not simulate a departing archive worker. |
| Owner | Persistence maintainers |
| Question | Which member owned the failed store assignment, and which direction did it run? |

## Snapshot recovery and notification

A listener saw `MEMBER_RECOVERED`. Was the snapshot restored?
Compare `NotifySnapshotRecoverRequest` (44) and `MemberRecovered` (18)
with the [named recovery result](../protocols/recovery.md#restore-a-named-snapshot).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.onNotifySnapshotRecoverRequest and SnapshotController.onRecoveryCompleted](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) drive the operation. [Grid.MemberRecovered](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) dispatches the event. |
| Initiator | After validating the snapshot and arranging suspension, the coordinator posts the name locally in 44. |
| Recipient | With no ownership round outstanding, the service starts the [ownership protocol](#ownership-rounds) with the snapshot name. A concurrent round instead reports the full partition set as failed. |
| Thread | The service thread coordinates the work. [Partition recovery](#recover-a-partition) uses workers. The controller checks whether it must resume the service before reporting completion. |
| Version | Type 44 carries a local name. Type 18 sends the recovered member ID to service members. It carries neither the snapshot name nor the failed partition set. |
| Outcome | Named recovery records success or failure, emits the end notifications, resets the controller and sends 18. The unnamed recovery branch resets and returns earlier. |
| Failure | Even failed named recovery can produce 18. Check `recover.snapshot.end`, failed partitions and actual cache values before accepting the restore. |
| Test | [PartitionedServiceRecoveryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceRecoveryTest.java) checks completion when the status record cannot be written. It does not verify a successful data restore from a listener event. |
| Owner | Recovery maintainers |
| Question | Which named operation produced the event, and what did its end notification report? |

## Single key reads and removal

A missing key, a lost reply and a retry can all leave the caller
without a value. Compare `ContainsKeyRequest` (56), `GetRequest` (59)
and `RemoveRequest` (76) before interpreting [type 2](#put-result).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) targets a key. [DistributedCacheKeyRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java) supplies dispatch and the poll. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) implements the three handlers. |
| Initiator | The caller supplies the cache ID and binary key. A remove can request the previous value. A read policy can select a backup for a get. |
| Recipient | The owner validates storage and access. Contains checks existence. Get distinguishes a backup read, direct read and a path that may write. Remove checks `postPriorResult` before fresh work. |
| Thread | The dispatch path can preprocess an already decoded message. `onReceived` submits the concrete task to the daemon pool. A write-capable get needs invocation state even though the caller requested a read. |
| Version | The shared key header carries cache ID, key, timeouts and priority. For a retried remove compare the request context across attempts and the new poll ID. |
| Outcome | A successful reply carries a Boolean or binary result. Follow the access check even for a direct read. A remove can have changes and backups pending before publication. |
| Failure | Failed ownership checks can return retry. Match the result code before treating null as absence. A backing map exception after a partial commit can return failure despite a change. |
| Test | [PartitionedCacheDirectReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheDirectReadTest.java) checks primary, backup, authorization and write-capable get paths. It does not test a lost remove reply. |
| Owner | Cache request maintainers |
| Question | Was this an authorized miss, a stale target or a request with a saved result? |

## Read keys and count entries

A bulk read is short after redistribution. Compare `ContainsAllRequest`
(55) and `GetAllRequest` (58) with `ContainsValueRequest` (57) and
`SizeRequest` (77). The first pair selects keys, the second partitions.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) pins eligible work. [BinaryMap](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) combines results. Compare the [key set poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/KeySetRequest.java) with the [partition poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/PartialRequest.java). |
| Initiator | The caller groups explicit keys by target or requests a partition mask. Get-all can split primary and backup reads. |
| Recipient | An owner tests pinned keys for contains-all, performs an authorized direct or invocation-based get-all, searches for a value or counts the accepted partitions. |
| Thread | The daemon pool runs the storage task. The caller combines replies after the poll has accounted for rejected work. |
| Version | Type 58 returns key/value pairs in 69. The other three use 70 for a Boolean or count. Keep the rejected partition set alongside the result. |
| Outcome | One missing key defeats contains-all. One matching owner satisfies contains-value. Size adds integer contributions. [Partial replies](#partial-map-and-value-results) guide the next attempt. |
| Failure | A rejected partition differs from a missing key. A size timeout can carry the count so far as its partial result. Check the exception before using it as a complete count. |
| Test | [PartitionedCacheDirectReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheDirectReadTest.java) checks get-all authorization and direct versus write-capable paths. It does not force a timeout during size. |
| Owner | Cache request maintainers |
| Question | Which keys or partitions remain after each reply? |

## Bulk writes and removals

A caller loses part of a bulk reply. Compare `PutAllRequest` (71)
and `RemoveAllRequest` (75) against the [single write](#a-put-with-a-missing-reply).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) issues the operation. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) checks previous work and processes the remaining entries. See the [map](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/MapRequest.java) and [key set](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/KeySetRequest.java) polls. |
| Initiator | The caller registers a request context and groups entries or keys by owner. A single-key shortcut can bypass the bulk request. |
| Recipient | The owner checks stored results for this request, pins eligible partitions and processes the remaining entries using storage invocation state. |
| Thread | Type 71 queues the request on the daemon pool. Type 75 shares the [split decision](#invoke-and-aggregate-explicit-keys) with type 61. For a whole request on a concurrent service, check that the worker acquires locks in binary key order. Follow `processChanges` through backup and response publication. |
| Version | The map request carries values as well as keys. The key set request names removals. Both can answer with [70](#partial-map-and-value-results), including rejected partitions. |
| Outcome | The polls retain keys from rejected partitions for another attempt. A non-null removal marker can establish that at least one key was removed. |
| Failure | A partial commit can leave changes and return an exception. Compare the SUID, saved results and failed keys before rerunning the entire batch. |
| Test | [ScheduledBackupTests.testBackupFromPutAll](../../../test/functional/partition/src/main/java/partition/ScheduledBackupTests.java) checks scheduled copies. It does not prove replay of the original bulk result. [PartitionedCacheBulkLockOrderTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheBulkLockOrderTest.java) checks that a change in worker count preserves the dispatch decision for removals. |
| Owner | Cache and backup maintainers |
| Question | Which keys were rejected before processing and which already have results? |

## Clear or truncate

A cache became empty without the expected per-entry callbacks.
Read the truncate flag on `ClearRequest` (54) before tracing events.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap.clear and truncate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) share [PartitionedCache.ClearRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java). Compare `onClearRequest` and [Storage.truncate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java). |
| Initiator | The requester selects partitions and indicates whether to truncate. The recipient validates the cache before touching storage. |
| Recipient | The owner pins the eligible partition mask, locks storage through its invocation context and checks write access. |
| Thread | Ordinary clear uses the task path. Truncate disables preprocessing and calls the handler directly on the service thread. |
| Version | The truncate Boolean follows the inherited request fields. Check the storage instance as well as the cache ID across the change. |
| Outcome | Clear calls `storage.clear` for the mask. Truncate replaces the storage in the array. The ownership senior advances the truncation attribute in the service configuration. |
| Failure | The handler records rejected partitions and tags failures in a partial value response. Follow change processing and cleanup even after an exception. |
| Test | [MapListenerTests.testNearTruncate](../../../test/functional/cache/src/main/java/cache/MapListenerTests.java) exercises a near cache across truncation. It does not assert which thread ran 54. |
| Owner | Storage maintainers |
| Question | Are you observing the new storage instance or registrations on the old one? |

## Topic storage messages

A trace names `PagedTopic` and a cache operation. First identify the
[internal cache](../protocols/topics.md). These are storage messages.
A publisher receipt and a subscriber commit have their own paths.

Registry · [PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PagedTopic.ensureStorageInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) sets up the cache views. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) supplies the put (72), single backup (80), batched backup (53) and event (68) handlers. |
| Initiator | A client of the underlying binary map can send a `PutRequest`. Topic operations also use entry processors. Check the initiating request before attributing a publish to 72. |
| Recipient | The primary handles the put by key and cache ID. The backup service applies versioned changes. The service that holds the listener registration receives the map event. |
| Thread | Workers handle key requests. Follow the [single backup chain](#single-entry-backup) or [scheduled batch](#scheduled-backup) separately from [event dispatch](#cache-event-delivery). |
| Version | Match partition version and cache ID for backups, request SUID for retries and event SUID for duplicate suppression. Subscriber position belongs to the topic protocol. |
| Outcome | A [put result](#put-result) can release the cache caller. Neither the backup acknowledgment nor a `MapEvent` records a subscriber commit. |
| Failure | A scheduled copy can lack a saved result. On channel reassignment compare the subscription's committed position before treating a repeated element as a repeated cache operation. |
| Test | [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) checks committed and pending elements across reassignment. It does not capture the underlying message IDs. |
| Owner | Topic and storage maintainers |
| Question | Which internal cache and partition did this operation address? |

## Key locks and backup leases

A lock request waits after promotion. Match `LockRequest` (67) and
`UnlockRequest` (79) to the holder and `BackupLockRequest` (81).
The short-lived internal key lock serves a different purpose from the lease.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap.lock](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) selects the target. Compare [PartitionedCache.onLockRequest, onUnlockRequest and onBackupLockRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) with [Storage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java). |
| Initiator | The caller sends the key and holder information. The primary validates write access and tries to lock or unlock the lease. |
| Recipient | After success the primary increments the partition version. With backup targets it posts 81 with the lock flag, lease and key, retaining the primary response locally. |
| Thread | The request worker can park a contended request in the pending list while the holder is a member and time remains. Finite waits schedule evaluation. Unlock can trigger pending locks. |
| Version | Compare the cluster-time wait deadline and variance with the lease identity. Backup persistence records service join time and holder thread. Check the partition version on the backup chain. |
| Outcome | The backup inserts a lease only for a current member and removes it on unlock. With persistent backups it also updates the store. The primary can defer the Boolean result to backup completion. |
| Failure | A false result, a queued waiter and a routing retry are different outcomes. Check primary and backup lease state after promotion before assuming a caller still holds the lock. |
| Test | [PartitionedCacheLockKeyTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheLockKeyTest.java) checks pin and resource lock cleanup on failures. It does not certify replicated lease survival during promotion. |
| Owner | Locking and storage maintainers |
| Question | Which holder and service incarnation does the promoted copy record? |

## Key listener registration and backups

A listener misses the first event after promotion. Follow
`KeyListenerRequest` (65) or `KeyListenerAllRequest` (85), then
`BackupListenerRequest` (82) or `BackupListenerAllRequest` (86).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) separates primary registration, backup application and [event dispatch](#cache-event-delivery). Inspect [Storage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java) for key listener state. |
| Initiator | A registering member supplies one key or a key set with add/remove and lite flags. A request can also ask for priming or earlier events. |
| Recipient | The primary updates its registration and can persist it. Single-key replication follows the backup owners. A batched backup skips partitions already excluded by version processing. |
| Thread | Key work runs through the daemon pool. Type 85 can schedule jobs. For a synchronous single-key backup, follow the deferred primary response separately from the listener callback. |
| Version | Compare the registering member and requested event version. Type 85 reads optional partition versions when there are bytes left. A persistent backup uses the member's join time. |
| Outcome | The backup changes the backup registration for existing storage and a live member. Promotion can make that state relevant even if the original registration reply arrived long ago. |
| Failure | A departed member can leave no registration to restore. Check rejected keys and the event SUID before mistaking replay suppression for a lost listener. |
| Test | [EventPromotionTrace](../examples/EventPromotionTrace.java) checks event replay after promotion. It does not exercise every combination of lite, priming and batched registration. |
| Owner | Event and storage maintainers |
| Question | Did the promoted member have the correct key registration when the event was published? |

## Filter listeners and triggers

Type 66 (`ListenerRequest`) can install a filter listener or a map trigger.
Check the trigger field before looking for [key listener backups](#key-listener-registration-and-backups).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.onListenerRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) selects the branch. [Storage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java) manages filters, previous events and triggers. |
| Initiator | A client service requests addition or removal and supplies the target partitions. The filter ID associates later events with the registering member. |
| Recipient | The receiver intersects the mask with owned partitions, excludes previously processed partitions and pins the remaining work. |
| Thread | The worker checks read access for the listener path and write access for a trigger. Trigger changes can persist. Listener registration can post previous events. |
| Version | Inspect member ID, filter ID, lite flag, trigger and requested versions. A filter decoding failure can stop the rest of the request from being read. |
| Outcome | A response can carry processed partitions. Listener removal uses the filter and ID. A trigger follows the partition mask instead of the per-member key registration path. |
| Failure | If the registering member already left, inspect the ignored request before following the event queue. An exception in the handler can yield a failure response. |
| Test | [PartitionedCacheRequestReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheRequestReadTest.java) checks that a failed filter read stops listener decoding. It does not test trigger recovery. |
| Owner | Listener maintainers |
| Question | Does the requested filter ID still identify a live member, or is this a persistent trigger? |

## Read-only entry processors

An invocation reaches its owner without taking the usual entry lock.
First identify the request in the [PartitionedCache registry](grid-messages.md#partitionedcache).
Type 90 targets one key, 91 a collection of keys and 92 a filter. Compare
[ordinary invocation](#invoke-and-aggregate-explicit-keys) and the
[filter decoder](#filter-requests) before interpreting the stack.

| Check | Evidence |
| --- | --- |
| Source | [ViewMap.invokeAll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/ViewMap.java) checks the processor. [BinaryMap](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) selects the request. Follow [PartitionedCache.onReadOnlyInvoke or prepareReadOnlyBatch](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) on the owner. |
| Initiator | Check the [EntryProcessor.READ_ONLY characteristic](../../../coherence-core/src/main/java/com/tangosol/util/InvocableMap.java) on the actual processor. Extend and gRPC pass the processor to the server, which checks its declaration after deserialization. |
| Recipient | The owner checks the processor and version again. A direct read uses a snapshot. A backing map that can load a value may require write quorum and coordinated access. A filter can inspect entries beyond the result set, so check read access before selection. |
| Thread | Type 91 inherits the [type 61 dispatch path](#invoke-and-aggregate-explicit-keys). Automatic asynchronous invocations stay whole. An EXECUTING interceptor can require a lock even on the direct path. The lock does not grant the processor write access. |
| Version | Explicit read-only invocation requires cluster members at 27.01 or later. Check `isReadOnlyInvocationCompatible` during an upgrade. The new types inherit the payloads of 63, 61 and 62 respectively. Type 92 has its own entry in the [worker decode check](../protocols/transport.md#decide-whether-the-body-moves). |
| Outcome | For 90, look for a saved result before the ownership pin. For 91, check the rejected partitions and any results recovered for completed work. For 92, inspect the query selection and the processor results separately. |
| Failure | A failed ownership pin can request a retry before the processor runs. An invalid processor declaration or incompatible member can reject execution. A read-through can enlist other entries, so inspect pending changes before concluding that the invocation published nothing. |
| Test | [PartitionedCacheReadOnlyInvokeTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheReadOnlyInvokeTest.java) checks direct execution, mixed versions, coordinated reads and replay of a completed partition. Its simulated ownership change does not exercise live transfer. |
| Owner | Partitioned storage maintainers |
| Question | Was the lock required by the backing map or an interceptor, and had the owner already saved a result for this attempt? |

## Invoke and aggregate explicit keys

A second attempt arrives at a new owner. Compare `InvokeRequest` (63)
and `InvokeAllRequest` (61) with `AggregateAllRequest` (51) before
deciding whether to execute again.

For types 61, 75 and 91, check when `SplittableKeySetRequest` first
decides whether to split the work. A remote request can make that
decision while decoding the keys. A local request can make it at
dispatch, before a worker copies the keys. The key count must exceed
the split threshold and the pool must have more than one worker.
Automatic asynchronous invocations stay whole.

The request keeps that decision even if the worker count changes.
A whole request on a concurrent service uses binary key order to
acquire locks. Partition jobs order the keys in their own maps.
A retry clone makes a fresh decision.

In a 27.01 cluster, `EntryProcessor.characteristics()` can override
automatic batching. Types 93 and 94 keep the selected keys together on
each owner (`BY_MEMBER`). Types 95 and 96 schedule a job for each
partition (`BY_PARTITION`) before taking entry locks. Types 94 and 96
also enforce [read-only access](#read-only-entry-processors).

Each job has a separate working set and commit boundary. An exception
in one partition can leave other partitions committed. An asynchronous
key invocation uses type 99 to identify each completed partition, even
when its result map is empty. The poll streams results and waits for
the remaining partitions before completion or retry. See
[ProcessorCharacteristicsTests](../../../test/functional/processor/src/main/java/processor/ProcessorCharacteristicsTests.java).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) implements the three handlers. Compare [BinaryMap.invokeAll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) and [Storage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java) with the [filter path](#filter-requests). |
| Initiator | The caller targets one key or groups explicit keys by owner. The invoke requests carry a processor. Aggregation supplies an aggregator and a key set. |
| Recipient | Type 63 checks `postPriorResult` first. Type 61 extracts saved results for the requested partitions, processes remaining keys and combines prior and new results. Type 51 aggregates pinned keys. |
| Thread | `SplittableKeySetRequest.onReceived` dispatches type 61. For a streaming 51, inspect granularity. The partition path supplies an aggregator per partition and combines partials until the aggregator asks to stop. |
| Version | For asynchronous invocation check the ownership versions read with the processor. Single invocation returns 2, bulk invocation [69 and aggregation 70](#partial-map-and-value-results). |
| Outcome | An entirely saved invocation can reply without rerunning the processor. For aggregation, distinguish a member's partial value from the caller's combined result. |
| Failure | Inspect prior keys even if the remaining invocation failed. Check rejected partitions separately from partial commit exceptions and final unpin failures. |
| Test | [PartitionedCacheFinalFollowupTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheFinalFollowupTest.java) preserves prior results when remaining work fails. [PartitionedCacheStreamingQueryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheStreamingQueryTest.java) checks explicit key aggregation by partition. [PartitionedCacheBulkLockOrderTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheBulkLockOrderTest.java) varies the worker count, checks the split threshold and verifies that a retry decides independently. |
| Owner | Invocation and aggregation maintainers |
| Question | Which keys actually ran the processor again, and which results came from the first attempt? |

## Partial map and value results

A response has a result and work remains. Use `PartialMapResponse` (69)
or `PartialValueResponse` (70) with its originating poll.

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) defines both codecs. [DistributedCacheRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheRequest.java) collects replies after the request-specific poll updates the outstanding work. |
| Initiator | Get-all and invoke-all return pairs. Contains, size, bulk mutations and aggregation can return a Boolean, count, marker or aggregate through 70. |
| Recipient | The [key set](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/KeySetRequest.java) and [map](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/MapRequest.java) polls remove successful keys. The [partition poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/PartialRequest.java) accounts for partitions instead. |
| Thread | The response handler itself is empty. Normal Grid dispatch calls the poll. Eligible decoded responses can preprocess. Asynchronous completion goes through the request coordinator. |
| Version | Read the inherited exception and rejection fields first. Type 69 reads counted pairs on success. Type 70 uses a packed size to distinguish a collection from one object. Error paths can carry failed keys. |
| Outcome | The caller combines accepted results according to the request. A fully rejected request can contribute no result to the shared list. Rejected work can target a new owner. |
| Failure | A rejected partition identifies unfinished work. A failed key can accompany an exception after processing began. A transport timeout alone identifies neither. When the exception crosses another boundary, [ViewMap.processRequestIncomplete](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/ViewMap.java) snapshots converted keys or entries so the converter need not travel with them. |
| Test | [PartitionedCacheFinalFollowupTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheFinalFollowupTest.java) checks preserved invocation results on failure. [PartitionedCacheDirectReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheDirectReadTest.java) exercises bulk reads. [ViewMapPartialResultTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/cache/ViewMapPartialResultTest.java) checks the exception type, cause and partial payload after Java and POF round trips. |
| Owner | Cache response maintainers |
| Question | Which part of the caller's work set did this reply actually remove? |

## Query fragments and retries

The owner replied but the query is incomplete. Compare `KeyIteratorRequest`
(64), `QueryResponse` (74) and `PartitionedQueryResponse` (88).
[Trace a rejection between two fragments](../protocols/ownership-change.md#trace-a-partial-query).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) checks `isPartitionedQueryCompatible`. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) produces batches. [PartialRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/PartialRequest.java) updates the masks before [DistributedCacheRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheRequest.java) counts the member. |
| Initiator | An iterator requests keys from a partition mask. A filtered query selects type 73 or 87 according to service compatibility. |
| Recipient | Type 64 runs a keys-only query and replies with 74. Query results can contain keys or entries. The partitioned path can emit several type 88 replies from one member. |
| Thread | Workers run the storage query. The streaming path serializes batch publication under a response lock and checks terminal state before posting. |
| Version | Type 74 carries a count, keys-only flag, results and availability. Type 88 adds an optional response partition set. Absent means the accepted request mask. Explicitly empty can report only rejection. |
| Outcome | Remove rejected partitions from this attempt and its expected replies. Remove reported successes from the caller's work. A partitioned query can count a member as responded when the replies mask drains. |
| Failure | An exception can end the member's wait early. A closed poll can leave rejected partitions to retry. Check for intersecting partial responses before blaming duplicate keys on storage. |
| Test | [QueryPollTrace](../examples/QueryPollTrace.java) feeds three fragments directly to the poll. [PartitionedCacheStreamingQueryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheStreamingQueryTest.java) checks rejection, terminal failure and pin release. |
| Owner | Query maintainers |
| Question | Which partitions are still owed by this owner, and which must the caller retarget? |

## Index definition and rebuild

An index definition exists, yet work waits on one partition.
Separate `IndexRequest` (60) from `UpdateIndexRequest` (84).

Registries · [PartitionedCache](grid-messages.md#partitionedcache) ·
[PagedTopic](grid-messages.md#pagedtopic)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.onIndexRequest and onUpdateIndexRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) separate the distributed definition from queued work. Inspect the [storage request relay](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/StorageRequest.java). |
| Initiator | A caller requests an add or removal. The ownership senior applies the definition and relays it. Local code calls `scheduleIndexUpdate` for partition work. |
| Recipient | Each receiver calculates its primary mask and adds or removes the extractor. An ordered index without a supplied comparator uses the safe comparator. |
| Thread | The service thread handles 60. Local 84 dispatches to the daemon pool. Follow pending and processing counts for the partition through `processIndexRequest`. |
| Version | Type 60 carries add and ordered flags, extractor and comparator. Type 84 uses local partition, event and update state. Its inherited request codec does not transport the work map. |
| Outcome | The definition response carries covered partitions. Completed local work clears counts and wakes waiters. A worker can drain more queued work before replying. |
| Failure | A deferred rebuild can leave the partition pending after processing stops. A failed extractor read can prevent the comparator from being read. |
| Test | [PartitionedCacheRequestReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheRequestReadTest.java) checks extractor failure. [StoragePartitionedQueryExecutionTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/StoragePartitionedQueryExecutionTest.java) checks index version reuse during query work, not completion of every rebuild. |
| Owner | Index maintainers |
| Question | Is the caller waiting for the definition relay or for a particular partition to finish rebuilding? |

## Continuous aggregation definitions

A caller tries to register a maintained aggregation. Verify the actual
service registry before looking up `ContinuousAggregationRequest` (89).

Registries · [PartitionedCache](grid-messages.md#partitionedcache)

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.onContinuousAggregationRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) applies a filter and streaming aggregator definition through [Storage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java) and the [storage request relay](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/StorageRequest.java). |
| Initiator | A cache member requests addition or removal of a maintained definition. An ordinary aggregate call uses a separate request. |
| Recipient | Each receiver validates storage, checks compatibility and computes its primary partition mask. The ownership senior relays the request. |
| Thread | The receiver processes the definition on the service thread. Follow the storage implementation for partition-local results. |
| Version | Read the add flag, filter and streaming aggregator. `ensureContinuousAggregationCompatible` checks all ownership members' configuration. PagedTopic has no type 89 registration. |
| Outcome | The receiver returns the covered mask. A key-associated definition can limit the maintained results to associated partitions. This reply carries no final aggregate. |
| Failure | An incompatible ownership member can fail the operation. Inspect the filter read exception before interpreting a missing aggregator. |
| Test | [StorageContinuousAggregationAffinityTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/StorageContinuousAggregationAffinityTest.java) checks partition affinity. [PartitionedCacheRequestReadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCacheRequestReadTest.java) checks that a failed filter read stops decoding. |
| Owner | Aggregation maintainers |
| Question | Which ownership member failed compatibility, or which partitions does the definition select? |

## Recover a partition

For `PartitionRecoverRequest` (43) in
[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic), compare the partitions to
read with those to assign without a store.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) schedules jobs and publishes ownership. [PartitionedCache.recoverPartitions](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) rebuilds cache storage. |
| Initiator | The senior's `CentralDistribution.recoverOrphans` groups work by selected member after [ownership reconciliation](#ownership-rounds). |
| Recipient | On a [remote member](../protocols/recovery.md#follow-a-store-onto-a-worker), inspect `getGUIDs()` for stores to read and `getPartsAssign()` for fresh assignments. Only the senior has the recovery set returned by `getPartsRecover()`. |
| Thread | On the service thread `scheduleRecoveryJobs` locks partitions for recovery. Workers open stores and rebuild entries. `onFinalizeRecoverPrimary` returns to the service thread. |
| Version | Peers compatible with 21.06 return separate data and event failure sets. Older replies contain only data failures. The poll also recognizes an array after a concurrent departure. |
| Outcome | The member discards failed provisional owners and publishes successful changes. The last poll schedules [cleanup](#retire-old-stores) for eligible automatic recovery work. |
| Failure | After an open fails, check for an alternate store. Despite its name, `getPartsRecovered()` on the senior accumulates **data failures**. Check remaining orphans separately. |
| Test | [PartitionedServiceRecoveryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceRecoveryTest.java) checks an alternate store in a mocked reply. [RecoveryTrace](../examples/RecoveryTrace.java) verifies 17 values after restart without injecting a second failure during open. |
| Owner | Partition ownership and persistence maintainers |
| Question | Does a failed open on the selected member leave a usable copy for the next recovery attempt? |

## Retire old stores

In [PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic), `PartitionRecoverCleanup` (45)
is a one-way request. Inspect the cleanup mask and the store directory
separately.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) defines `PartitionRecoverRequest.Poll.onCompletion` and `onPartitionRecoverCleanup`. |
| Initiator | After automatic active recovery the senior subtracts reported data failures from requested partitions and posts a nonempty remainder. Restoring from surviving backups can also trigger cleanup. |
| Recipient | The senior targets ownership members. A member can also request a local primary-only scan. |
| Thread | `PartitionRecoverCleanup.onReceived` queues the message in the daemon pool. Its `run` performs the scan without a reply poll. |
| Version | Readers check sender compatibility with 22.06.10 before reading the primary-only flag following the partition set. |
| Outcome | Both scans restrict deletion to the cleanup mask. Primary-only cleanup skips backups. For a selected store, inspect ownership and join times before predicting deletion. |
| Failure | A failed partition stays outside the automatic cleanup mask. Its backup survives this scan. A retry still needs a readable store and a member able to recover it. |
| Test | [RecoveryCleanupTrace](../examples/RecoveryCleanupTrace.java) reopens the excluded backup after a [mixed result](../protocols/recovery.md#inspect-backup-cleanup-after-a-mixed-result). [PartitionRecoverCleanupTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionRecoverCleanupTest.java) checks the mask and ownership. [JournalRecoveryCleanupTests](../../../test/functional/persistence/src/main/java/persistence/JournalRecoveryCleanupTests.java) verifies the old value on a write after retry and reads back the new value. |
| Owner | Persistence maintainers |
| Question | Was the missing partition excluded by the senior, and could the next owner reopen its backup? |

## Confirm cache storage

`StorageConfirmRequest` (83) in
[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic) checks cache visibility.
Inspect it separately from the [recovery poll](#recover-a-partition).

| Check | Evidence |
| --- | --- |
| Source | [BinaryMap.confirmCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) sends the request. [PartitionedCache.onStorageConfirmRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) builds a `PartialValueResponse`. |
| Initiator | A client that has yet to confirm its binary map sends the cache ID with a partition mask. |
| Recipient | Owners check the cache ID against known storage and the storage graveyard. |
| Thread | The client waits for the partitioned request. `preprocess` returns false and the recipient handles confirmation on its service thread. |
| Version | The request appends tracing data to its inherited format. [Message.readTracing](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java) reads it only when bytes remain. |
| Outcome | An owner with known storage removes its primaries from the rejection mask. Unknown storage causes a retry unless the graveyard records destruction. |
| Failure | `confirmCache` can mark an active map confirmed after `RequestPolicyException`. An inactive map returns false so the caller can retry. Check ownership and a permitted write separately. |
| Test | [RecoveryTrace](../examples/RecoveryTrace.java) reads all recovered keys and updates partition 1 after restoring its missing store. It never requests the map in the refusal case and does not exercise the exception branch. |
| Owner | Partitioned cache maintainers |
| Question | What does a client observe when the cache is destroyed while confirmation waits for ownership? |

## Lease update request

[ReplicatedCache](grid-messages.md#replicatedcache) and
[Optimistic](grid-messages.md#optimistic) share type 42,
`LeaseUpdateRequest`. The [issuer choice](../protocols/replicated-cache.md#follow-an-existing-lease)
changes the route.

| Check | Evidence |
| --- | --- |
| Source | [ReplicatedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) declares the request, codec and handler. [Optimistic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java) changes the put path and inherits the request. |
| Initiator | A put on an existing lease calls `requestUpdate`. With multiple service members, the caller serializes the value before polling. |
| Recipient | The applicant targets the issuer. `updateResourceOptimistically` sets the local member as issuer. |
| Thread | The issuer's service thread calls `onLeaseUpdateRequest` and checks the current lease before applying the update. |
| Version | [Lease.compareTo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Lease.java) compares the lease version, then resource version, then effective time. Both counters wrap from 255 to 2. |
| Outcome | `performUpdate` increments the resource version, applies the value and posts `LeaseUpdate` (41) to other replicas. A separate correlated update answers the applicant's [poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java). |
| Failure | A different holder can block the write. [CacheHandler.onLeaseUpdate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheHandler.java) also rejects an update that is no newer. The issuer can reply with the current lease. |
| Test | [GridMessageCatalogTest.shouldResolveServiceSpecificAndInheritedTypes](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the ReplicatedCache type 42 class. [LeaseWrapTrace](../examples/LeaseWrapTrace.java) compares both counters across wrap. Neither exercise checks replica convergence. |
| Owner | Replicated and optimistic cache maintainers |
| Question | If an old update arrives just after the resource counter wraps, do both cache schemes retain the newer value on every replica? |

## A put with a missing reply

In [PartitionedCache](grid-messages.md#partitionedcache), type 72 is a
`PutRequest`. Compare the [first write](../protocols/single-key-put.md)
with [replay](../protocols/ownership-change.md#what-can-be-replayed).
Check the [backup](#single-entry-backup) (80) before interpreting the
[result](#put-result) (2). Track the [event](#cache-event-delivery) (68)
separately if the caller returned before the listener ran.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.onPutRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) checks `postPriorResult` before pinning the partition. |
| Initiator | `BinaryMap.put` registers the single-key request context. Match the SUID across attempts and the poll ID within one attempt. |
| Recipient | The caller targets the current primary. After promotion the former backup can answer from its saved result. |
| Thread | [DistributedCacheKeyRequest.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java) submits associated work to the pool. Inspect `PutRequest.run` on a concurrent service. |
| Version | Both peers ran 27.1 with immediate or scheduled backup. Check `PutRequest.read` and `write` and the backup result fields before extrapolating to a mixed cluster. |
| Outcome | The returned previous value can be null. A saved result avoids another write and listener update. |
| Failure | Data can outlive the result with scheduled backup. A new application call also loses the original SUID. |
| Test | [LostReplyTrace](../examples/LostReplyTrace.java) checks [transfer and crash](../examples/put-trace.md#drop-the-reply-after-apply) with a present or absent key. Compare [EventPromotionTrace](../examples/EventPromotionTrace.java) for an unpublished eviction. |
| Owner | Partitioned cache maintainers |
| Question | What happens if ownership changes before the [scheduled backup](#scheduled-backup) reaches the next owner? |

## Scheduled backup

For [PartitionedCache](grid-messages.md#partitionedcache) type 53, identify
the sender first. These observations cover `BackupAllRequest` from the
scheduled flush. Other callers can populate additional fields.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) defines `onSendBackups`, `BackupAllRequest` and `onBackupAllRequest`. |
| Initiator | The primary selects owned partitions with scheduled backups, pins them and groups them by backup owners. |
| Recipient | The request carries the member list for the backup chain and versions for the partitions in that group. |
| Thread | The service posts the request with `setSyncMsg(false)`. The receiver's `doBackup` passes the partitions to skip to `onBackupAllRequest`. |
| Version | After reading tracing information, `BackupAllRequest.read` reads the optional map event versions only if bytes remain. |
| Outcome | The scheduled path sends data without request results, event replay state or durable event versions. A [live transfer](../protocols/ownership-change.md#what-can-be-replayed) can carry pending results separately. |
| Failure | If the primary dies after the data arrives, a retry can write the same value again and return it as the old value. |
| Test | [LostReplyTrace](../examples/LostReplyTrace.java) checks [both handoffs](../examples/put-trace.md#compare-scheduled-backup-with-transfer) with the same request SUID. Only the crash produced an extra `green` to `green` event in the scheduled runs. [Transfer before the flush](../examples/put-trace.md#transfer-before-the-scheduled-flush) preserves the saved answer even when the backup lacks the value. |
| Owner | Partitioned cache maintainers |
| Question | What survives abrupt loss before the flush or while type 53 is in flight? |

## Single entry backup

In [PartitionedCache](grid-messages.md#partitionedcache), compare
`BackupSingleRequest` (80) with the primary's outstanding operation
count. For a [synchronous put](../protocols/single-key-put.md#what-releases-the-response),
local publication and backup completion can arrive in either order.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.prepareBackupSingleRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) builds the request. [BackupSingleRequest.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupSingleRequest.java) checks ownership before [PartitionedService.processBackup](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) orders updates. |
| Initiator | The primary publishes a single entry with its partition version, delta, request context and any saved result and event state. |
| Recipient | The backup chain forwards or replies before applying an expected update. [BackupRequest.Poll.prepareDispatch](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/BackupRequest.java) can let delivery on the last bus hop close the poll. |
| Thread | The receiving service thread orders the backup. On the primary, `onRequestCompleted` contributes to `onOperationCompleted` for synchronous backups. Delivery can be processed on a transport thread. |
| Version | Compare the incoming partition version with the local counter plus one. The separate `MapEventVersion` preserves listener continuity. The reader consumes that field only if bytes remain after tracing. |
| Outcome | `onBackupSingleRequest` applies the delta and restores available result and event state. At the primary a zero count releases [events](#cache-event-delivery) and the [response](#put-result). A chain reply alone cannot establish durable storage. |
| Failure | A version gap defers the request. An older version forwards or replies without reapplying it. For an unexpected owner, check for a ping to the originator before concluding that the update was discarded. |
| Test | [LostReplyTrace](../examples/LostReplyTrace.java) checks replay after transfer and a crash with immediate backup. It does not measure the interval between acknowledgment and application. |
| Owner | Partitioned cache maintainers |
| Question | If a backup departs after the last delivery notification, which surviving owner has the result needed for replay? |

## Put result

Type 2, `Response`, in [PartitionedCache](grid-messages.md#partitionedcache)
serves several requests. First match `ToPollId` to the attempt. The
following decisions apply to the [type 72 put](#a-put-with-a-missing-reply).

| Check | Evidence |
| --- | --- |
| Source | [ResponseMessage.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/ResponseMessage.java) leaves interpretation to the poll. [DistributedCacheKeyRequest.Poll.onResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java) handles the put result. |
| Initiator | The primary can answer from `postPriorResult` before a new write. For a fresh synchronous update, check [backup completion](#single-entry-backup) and `publishToClients`. |
| Recipient | The caller's current put poll receives the response. A retry keeps the request SUID but opens a different poll. |
| Thread | The requester normally dispatches on its service thread. [PutRequest.Poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) permits [preprocessing](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java) of a decoded response on the transport thread when the queue is empty and the service is waiting. |
| Version | [SimpleResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/responseMessage/SimpleResponse.java) reads a short result code followed by an object. This format carries no separate result version. |
| Outcome | Success (0) returns the previous value, including a valid null. Retry (1) sets `RESPONSE_UNKNOWN`. Failure (2) gives the poll an exception. |
| Failure | A decoded reply can be dropped when the poll is closed or missing. Compare the retry target, SUID and stored result before inferring whether the write ran twice. |
| Test | [LostReplyTrace](../examples/LostReplyTrace.java) suppresses a reply and checks distinct polls, one SUID and the result for present and absent keys. After a [scheduled backup and crash](../examples/put-trace.md#compare-scheduled-backup-with-transfer), the retry returned the newly stored value. |
| Owner | Partitioned cache maintainers |
| Question | If a late success races a retry, which poll accepts a response and which attempt supplies the returned value? |

## Cache event delivery

In [PartitionedCache](grid-messages.md#partitionedcache), type 68,
`MapEvent`, can reach a listener after the [put returns](#put-result).
Separate [publication and dispatch](../protocols/single-key-put.md#separate-event-delivery-from-the-return-value).

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache.MapEvent.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) calls `onMapEvent`, which checks event identity before [BinaryMap.dispatch](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java). |
| Initiator | For a successful update, `publishToClients` posts prepared events before the response. A promoted backup can also resend an outstanding event. |
| Recipient | On the listener member, check the event SUID, originator, oldest pending ID and local binary map for the cache ID. The event SUID is distinct from the put's request SUID. |
| Thread | The receiving service thread calls `onMapEvent`. [CacheEvent.dispatchSafe](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheEvent.java) invokes synchronous listeners inline and queues ordinary callbacks. |
| Version | [MapEventMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/MapEventMessage.java) checks for remaining bytes before reading the change version and again before reading the partition. Compare these fields separately from the backup counter. |
| Outcome | A processed event has a null entry in the processed array. A non-null marker keeps an older pending event eligible for delivery. Posting the response need not wait for the callback. |
| Failure | Duplicate events can be suppressed after promotion. For a missing callback, check the local map, registration, filter and dispatch queue before changing replay logic. |
| Test | [PutTrace](../examples/PutTrace.java) checks the old and new values. [LostReplyTrace](../examples/LostReplyTrace.java) counts updates through a marker event after promotion, including the extra update after a scheduled backup and crash. Neither requires the ordinary callback to precede return. [Transfer during eviction](../protocols/event-fabric.md#transfer-a-partition-during-unpublished-eviction) compares the index and queued events on both members. |
| Owner | Partitioned cache and event maintainers |
| Question | After promotion, can a delayed original event and a backup resend both reach a listener while an older event remains pending? |

## Filter requests

[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic) share the first four classes below. Only PartitionedCache registers type 92.
A topic registry entry alone cannot tell you whether a particular topic
operation issues the request.

| Type | Request | What to inspect after the filter |
| --- | --- | --- |
| 52 | `AggregateFilterRequest` | Aggregator binary and the partial result the caller combines |
| 62 | `InvokeFilterRequest` | Processor binary, async ownership versions and entry mutations |
| 73 | `QueryRequest` | Keys-only flag and matching keys or entries |
| 87 | `PartitionedQueryRequest` | Inherited query fields, additional tracing and result fragments |
| 92 | `ReadOnlyInvokeFilterRequest` | Inherited processor payload and the [owner’s read-only checks](#read-only-entry-processors) |
| 97, 98 | `PartitionedInvokeFilterRequest`, `ReadOnlyPartitionedInvokeFilterRequest` | Apply type 62 or 92 to one partition per job. Each `PartitionedQueryResponse` identifies the partition for completion or retry. |

| Check | Evidence |
| --- | --- |
| Source | [FilterRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/partialRequest/FilterRequest.java) declares `read`. Follow the concrete [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) override in the catalog's [readBody field](catalog.md#find-the-filter-decoder). |
| Initiator | The requesting cache member selects storage owners for the partitions in a filtered query, invocation or aggregation. |
| Recipient | An owner reads the partition mask. Recheck ownership before treating a partial result as complete. |
| Thread | The receiver reads the header. For an [eligible request](../protocols/transport.md#decide-whether-the-body-moves) a worker reads the body. Ordered requests stay inline for decoding. Operation execution is a separate dispatch. |
| Version | The split preserves the wire prefix. The 8 KiB default controls local scheduling. Check tracing and ownership fields in each reader and writer before changing the layout. |
| Outcome | The receiver runs the selected operation. Check both accepted and rejected partitions when assembling results. |
| Failure | A queued worker can find the sender gone. Follow [input release](../components/workers.md#find-who-releases-the-input) before treating a missing reply as an operation failure. |
| Test | [GridDeserializationOffloadTest.shouldOptInOnlyAuditedFilterTypes](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/GridDeserializationOffloadTest.java) checks all five classes. [RequestDeserializationTests.shouldPreserveProcessorAndAggregatorOrder](../../../test/functional/processor/src/main/java/processor/RequestDeserializationTests.java) expects the count to reflect the preceding write. |
| Owner | Partitioned storage maintainers |
| Question | If ownership changes during worker decoding, which partitions does the caller retry, and which result fragments survive? |

## Delivery receipts

The sender has a receipt, but the caller still waits. Start at
`NotifyMessageReceipt` (−7) and check the **original message**. A receipt
can trigger a callback without adding a single member to the responded set.
[Run the two-recipient example](../concepts/messaging.md#trace-two-recipients).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Message.notifyDelivery](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java) clears the notification flag and calls [Grid.onMessageReceipt](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java). [RequestMessage.onDelivery](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/RequestMessage.java) passes the request to its poll. |
| Initiator | The sender requests delivery notification. On the bus, [MessageHandler.processReceipt](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java) releases the outgoing buffer with a suspect flag if a disconnect might affect the receipt. |
| Recipient | The sending service invokes the original message's `onDelivery`. The base message does nothing. A request calls [Poll.onDelivery](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java). |
| Thread | With preprocessing enabled, [BackupRequest.preprocessSentNotification](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/BackupRequest.java) can run the callback on the notifying thread and skip −7 entirely. Otherwise follow the posted notification to the service thread. |
| Version | The local notification holds a message reference. For an optimized last backup hop, check the bus endpoint, delivery flag and [single](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupSingleRequest.java) or [multiple](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupMultiRequest.java) partition versions. |
| Outcome | On this path an open poll closes only if `isCloseableOnDelivery` permits it. The backup checks reject suspect delivery and require each local backup version to be exactly one behind the requested version. |
| Failure | A departed destination can disappear from transport accounting. Look for a reply or [departure](#poll-closure) before treating the receipt as an operation result. |
| Test | [PollClosureTrace](../examples/PollClosureTrace.java) drives the same callback with the poll flag off and on. It supplies the flag directly and bypasses the backup checks and transport. |
| Owner | Grid and backup maintainers |
| Question | Did the service process −7, or did the backup callback run during preprocessing? |

## Poll closure

`NotifyPollClosed` (−8) can leave a poll open. Check whether the
notification names a member before interpreting its name.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid.doPollClose and doPollMemberLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) create the notification. Compare [Poll.prepareDispatch, onLeft and close](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java). |
| Initiator | An empty target set requests closure. A missing target at dispatch requests a member update. A failed [RequestMessage.post](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/RequestMessage.java) can also supply an exception. |
| Recipient | The originating service receives the poll reference. It calls `onException` first if a cause is present. With no member it calls `close`. With a member it calls `onLeft`. |
| Thread | The service thread handles −8. The base poll runs its completion hook under its lock, marks itself closed and signals the waiter. Normal cleanup then calls `Grid.onPollClosed` to unregister it. |
| Version | The poll, optional member and exception stay local. A remote reply instead carries a [poll ID](../concepts/messaging.md#how-a-reply-finds-its-request). |
| Outcome | The base poll moves only an outstanding member to the left set. It closes on the last outstanding member. A repeated departure has no further effect. |
| Failure | Explicit closure can preserve outstanding members. Inspect the remaining, left and responded sets and the request's completion code before deciding whether to retry. |
| Test | [PollClosureTrace](../examples/PollClosureTrace.java) checks a duplicate departure, final response bookkeeping, final departure and forced close. It bypasses the queue and poll array. |
| Owner | Grid service maintainers |
| Question | Which recipients were still outstanding when the waiter woke? |

## Client connection events

A membership listener reports a member leaving, but the storage owners
have not changed. Compare the client identity in `NotifyConnectionOpen`
(−23) or `NotifyConnectionClose` (−24) with the proxy's own identity.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ProxyService.doNotifyConnectionEvent](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) selects the services. [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) dispatches the client event. |
| Initiator | The proxy receives an open, close or connection error. Its local `NotifyConnectionOpened` and `NotifyConnectionClosed` messages use different IDs (257 and 258). |
| Recipient | The proxy skips ClusterService, services named `TransportService` or `Management` and itself. It sends to each selected service's members. A registry can contain the types even when this loop skips it. |
| Thread | The connection callback starts the fan-out. The receiving service dispatches `MEMBER_JOINED` or `MEMBER_LEFT` to listeners. The proxy also dispatches locally. |
| Version | Both the fan-out and local proxy dispatch require ClusterService's membership to pass the 22.6.0 compatibility check. Both messages serialize a member through the service's object codec. |
| Outcome | The event identifies the client. Neither handler edits the service member set or calls `closePolls`. |
| Failure | A connection error takes the close path. If all listener events are missing, check versions. If only one service misses them, check service selection. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies the two receiving classes. It does not open an Extend connection or count listener calls. |
| Owner | Proxy and Grid maintainers |
| Question | Which client and which proxy connection generated the listener event? |

## Bus events on the service thread

A disconnect appears in the bus log while a service still lists
a departing member. Look for `BusEventMessage` (−21) and the later
release of the same endpoint.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [MessageHandler.EventCollector.add](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java) selects the path. [BusEventMessage.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/BusEventMessage.java) calls the saved handler's `onBusEvent`. |
| Initiator | The bus collector increments the disconnect count for a disconnect and decrements it for a release. It posts both events through `postEventMessage`. |
| Recipient | The handler targets the local service member. A registration alone does not establish that the service uses a bus. |
| Thread | The service thread dispatches queued events. The collector handles receipts and backlog changes directly and gives incoming data to `processMessage`. |
| Version | The message holds local handler and event references. Inspect the [bus layout](#socket-bus-message-layout) for peer framing. |
| Outcome | `onBusEvent` selects the endpoint callback and disposes the event in a `finally` block. Release can resume [service departure](#service-departure-and-pending-polls). |
| Failure | A disconnect can make a receipt suspect. It does not by itself run the service-left continuation. Compare the endpoint and connection state at release. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) resolves −21 to the bus handler. It does not force disconnect and release to straddle a receipt. |
| Owner | Transport maintainers |
| Question | Was the event processed directly or posted, and who still owns the release continuation? |

## Roll call acknowledgment

Type 1 (`Acknowledgement`) has no result body. The [quorum roll call](#quorum-roll-call)
is a concrete sender. A packet ACK follows a [different path](#a-gap-in-a-multipart-reply).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.QuorumRollCall](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) creates the acknowledgment. [Grid.onMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) finds its poll after the empty [Message.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java). |
| Initiator | A member receiving a roll call calls `respondTo` and sends type 1 to the requester. |
| Recipient | The sender of the roll call matches `ToPollId`. Other services register the same empty message. Do not infer that they run a cluster roll call. |
| Thread | On the service thread the roll-call poll calls `onRollCallResponse` before the base response and `onRollCallResponded` after base member bookkeeping. |
| Version | The reply uses the common message header and carries no result code, value or quorum decision. |
| Outcome | The poll records the responder. Completion calls `onRollCallCompleted`. Follow quorum control for the decision. |
| Failure | A member can leave without answering. Compare responded and left members before counting votes. A stale poll ID cannot supply a response to the original caller. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the type binding. [PollClosureTrace](../examples/PollClosureTrace.java) distinguishes a final reply from a departure without exercising quorum control. |
| Owner | Cluster maintainers |
| Question | Which peers actually answered the current roll call? |

## Interpret a Grid response

For type 2, start with the request identified by `ToPollId`.
[PartitionedCache puts](#put-result) have their own result rules.
[SimpleCache](grid-messages.md#simplecache) assigns 2 to `ResourceRemove`.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid.PingRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) and [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) both create `Response`. [ResponseMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/ResponseMessage.java) leaves interpretation to the poll. |
| Initiator | A ping receiver posts an empty result after `respondTo`. A [witness](#witness-confirmation) sets a result code. A quiescence request can reply after its pending work drains. |
| Recipient | The requester's poll chooses the meaning. [ProxyService.onRedirectRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) stores the redirect Boolean directly on its local poll before sending the signaling reply. |
| Thread | Normal dispatch calls `poll.onResponse` on the service thread. A decoded response can instead let the poll preprocess it. An absent or closed poll can discard it. |
| Version | [SimpleResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/responseMessage/SimpleResponse.java) reads a short code and an object. [PagedTopic.onSubscriberId](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) checks 22.6.4 before forwarding to a coordinator. An older coordinator can produce a successful reply with value −1. |
| Outcome | A [ping](#grid-ping-completion) tests whether anyone responded. The subscriber ID poll reads the value. When forwarding, a `Long` goes back to the waiting requester. |
| Failure | A forwarded subscriber request without a `Long` can retry against the current senior while the service is running. Inspect the original poll before interpreting a success code. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) distinguishes type 2 across registries. It does not test subscriber forwarding or proxy redirect decisions. |
| Owner | Grid and requesting service maintainers |
| Question | Does this poll use the result code, the value, a locally stored result or just the responder set? |

## Startup and client readiness

A thread dump shows `SERVICE_STARTED` while the caller still waits in
`start`. Follow `NotifyStartup` (−14) to the service-specific readiness
check in the [lifecycle guide](../components/services.md).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid.onEnter](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) sets `SERVICE_STARTING` and posts −14 after initializing transport. The receiver calls `setServiceState(SERVICE_STARTED)`. |
| Initiator | The service queues the notification to itself. Only an advance in state invokes the next state hook. |
| Recipient | For [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java), `onServiceStarted` is empty. Follow [cluster induction](../protocols/cluster-join.md). Other Grid services call `doServiceJoining` on ClusterService. |
| Thread | The service thread joins, attaches its member configuration listener and connects the bus if present. The service senior runs the startup hook directly. A junior normally reaches it through [welcome](#service-welcome-variants). |
| Version | The startup signal stays local and has no payload. Check the remote service version during [admission](#local-service-admission-and-replies). |
| Outcome | Base Grid validates configuration and enables clients. [InvocationService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java) starts configured workers, [ProxyService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) sets up addresses and [SimpleCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) initializes its manager before delegating. [ReplicatedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) and Optimistic request a cache update first. |
| Failure | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) can disable ownership and post shutdown on validation failure. Follow `onFinalizeStartup` for client acceptance. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) prepares storage state and [PagedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) attaches its topic configuration listener before delegating. |
| Test | [JoinTrace](../examples/JoinTrace.java) observes membership and senior changes after startup. It does not time the interval between −14 and client acceptance. |
| Owner | Service lifecycle maintainers |
| Question | Which startup hook has yet to call `setAcceptingClients(true)`? |

## Local membership announcements

ClusterService reports a new member, but a cache still has no record
of it. Distinguish `NotifyMemberJoined` (−4), `NotifyMemberLeaving` (−5)
and `NotifyServiceAnnounced` (−9) from the [service join](#membership-notifications).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.onMemberJoined, onMemberLeaving and onServiceAnnounced](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) send the notifications. [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) defines the holders. The registered handlers inherit [Message.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java). |
| Initiator | The cluster thread announces a cluster join or impending departure. It also announces a newly known service by name. |
| Recipient | Join and leaving iterate non-null local services starting at index zero. Service announcements start at index one, skipping ClusterService. |
| Thread | The local service thread receives the notification. The cluster's own listener dispatch runs separately from these empty receive methods. |
| Version | The local messages hold a member (−4, −5) or service name (−9). There is no peer codec or request poll for this step. |
| Outcome | These handlers neither add a service member nor mark one leaving. Look for `MemberJoined` (4) or [`NotifyServiceLeaving`](#local-service-departure) (−11) in the target service. |
| Failure | A service can be known before a particular member joins it. For a stale recipient, check [service departure](#service-departure-and-pending-polls) before blaming the announcement. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the effective receive declarations. [JoinTrace](../examples/JoinTrace.java) compares the cluster and service seniors without intercepting these notifications. |
| Owner | Cluster membership maintainers |
| Question | Has the member joined this service, or has the cluster only announced its presence? |

## Service departure and pending polls

A service peer has left, but a request still lists it as outstanding.
Trace `NotifyServiceLeft` (−12) through endpoint release before checking
the [poll sets](#poll-closure).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.onServiceLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) selects the local service. [Grid.NotifyServiceLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) separates release from `proceed`. |
| Initiator | For another member's departure, ClusterService looks up the nonzero service ID and requires a local service with a member set. |
| Recipient | The affected service resolves the departing member's endpoint. Without an endpoint or handler it proceeds immediately. Otherwise it records the departure and calls `release`. |
| Thread | The continuation runs on the service thread, possibly synchronously. It calls `onNotifyServiceLeft` before processing deferred service-left actions. |
| Version | The message carries a local member reference. Match the endpoint to the same member and service before following a [bus release](#bus-events-on-the-service-thread). |
| Outcome | Grid removes the member, updates polls and informs the configuration map. It suppresses the left event for an aborted join. [InvocationService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java) drops pending work for the peer, [ProxyService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) revises routing and [ReplicatedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) revisits leases and locks. |
| Failure | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) checks ownership and transfer state. [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) can validate storage and repost pending events. [PagedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) also asks the coordinator to clean up subscribers. Poll completion alone does not establish that cleanup finished. |
| Test | [JoinTrace](../examples/JoinTrace.java) observes a senior change. [PollClosureTrace](../examples/PollClosureTrace.java) checks remaining recipients directly. Neither stalls an endpoint release. |
| Owner | Grid and service membership maintainers |
| Question | Is the service waiting for release, another recipient or work scheduled after removal? |

## Configuration request and retry

After a coordinator change, a local value is visible but its update
has no acknowledgment. Follow `ConfigRequest` (−15) and `ConfigResponse`
(−16) by **map, key and pending poll**, then compare [`ConfigUpdate`](#shared-and-member-configuration).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ServiceConfig.Map](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/ServiceConfig.java) registers the pending poll. [Grid.ConfigRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) checks the coordinator. Its poll handles the reply. |
| Initiator | For a put, the caller holds the local map lock, installs the poll by key, sends to the coordinator and updates its own map. The base missing-coordinator hook throws `IllegalStateException`. |
| Recipient | The coordinator applies remote changes. For its own request it reconciles the entries with current values. It posts −18 to update members excluding the requester and sends acceptance to the requester. A noncoordinator answers false. |
| Thread | The coordinator processes −15 on its service thread. The requester's poll copies the acknowledgment before base response processing can close it. Completion synchronizes on the local map. |
| Version | The request carries map type, removal flag, count and key/value pairs using the map codec. The reply carries a Boolean. Check the concrete map selected by the type, including [topic configuration](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java). |
| Outcome | A completing poll removes a pending entry only if it still owns that key. A positive reply ends that attempt. Other members can still be applying the change. |
| Failure | Without acceptance, the current poll resends one key to the current coordinator only if both removal state and value still match. A newer poll supersedes the old one. A stopped service skips completion work. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies request, poll and response bindings. It does not replace a pending write while the coordinator departs. |
| Owner | Service configuration maintainers |
| Question | Does the old poll still own the pending entry, and does the local value still match? |

## Configuration snapshot after departure

A service has elected a new senior but an old key remains.
`ConfigSync` (−17) carries a map snapshot. Compare the coordinator
of that specific map with the sender.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ServiceConfig.Map.onServiceLeft and publishConfig](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/ServiceConfig.java) select the audience. [Grid.ConfigSync.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) decides whether to apply the snapshot. |
| Initiator | When the former coordinator departs and this member takes over, it publishes to the other members. The same method can target one member. |
| Recipient | When accepting others with a known different coordinator, the receiver defers a live sender's snapshot and ignores a departed sender. It also checks welcome state before applying a snapshot. |
| Thread | The service thread revisits deferred messages on departure. It processes a current coordinator's message, drops a stale sender and stops at a live sender that is not yet coordinator. |
| Version | The map type and entry count precede the encoded keys and values. There is no per-key request poll in this exchange. |
| Outcome | The receiver retains only keys present in the snapshot, then applies its entries. An accepted empty snapshot can clear the map. |
| Failure | A premature snapshot from an unwelcomed sender is ignored. Check the deferred list and [pending changes](#configuration-request-and-retry) separately. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the registered codec and handler. It does not reproduce the order of a welcome, a snapshot and a departure. |
| Owner | Service configuration maintainers |
| Question | Was this snapshot applied, deferred behind another live sender or ignored? |

## Grid shutdown

`NotifyShutdown` (-13) uses the same handler in
[ReplicatedCache](grid-messages.md#replicatedcache),
[TransportService](grid-messages.md#transportservice),
[InvocationService](grid-messages.md#invocationservice),
[ProxyService](grid-messages.md#proxyservice),
[Optimistic](grid-messages.md#optimistic) and
[SimpleCache](grid-messages.md#simplecache).

| Check | Evidence |
| --- | --- |
| Source | [Grid.NotifyShutdown.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) handles all six. [Cluster.TransportService.NotifyShutdown](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherits it. |
| Initiator | `Grid.shutdown` checks permission and sends the message if the service has started and has yet to enter `SERVICE_STOPPING`. |
| Recipient | The local service that sent the notification. A direct `stop()` bypasses this message. |
| Thread | The service thread handles the message. A caller on another thread waits for shutdown, then allows time for the event dispatcher to drain. |
| Version | [Message](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java) treats a negative type with no destination set as local. No peer version is negotiated. |
| Outcome | The handler enters `SERVICE_STOPPING` and calls `stop()`. Check the service hook too. [ProxyService.onServiceStopping](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) shuts down the acceptor. |
| Failure | If the waiting caller is interrupted, `Grid.shutdown` restores its interrupt flag and throws. The queued shutdown can still proceed. |
| Test | [CQCProxyTests.testEvents](../../../test/functional/extend/src/main/java/extend/CQCProxyTests.java) observes the proxy disconnect and checks the event count after reconnect. It does not assert the service's stop sequence. |
| Owner | Grid service lifecycle maintainers |
| Question | If the caller is interrupted after enqueueing shutdown, does the proxy finish closing its channels and unregister its name? |

## Cluster service shutdown

[ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase) use
`NotifyShutdown` (-13) to announce departure before stopping.

| Check | Evidence |
| --- | --- |
| Source | [Cluster.ClusterService.NotifyShutdown](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherits [ClusterService.NotifyShutdown.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java), which replaces the Grid handler. |
| Initiator | `Cluster.shutdown` enters `STATE_LEAVING` and shuts down services in descending ID order, reaching service 0 last. |
| Recipient | The local ClusterService receives `-13`. If it has a local member, it sends separate `MemberLeaving` (35) and `MemberLeft` (36) messages to peers. |
| Thread | The ClusterService thread runs `doMemberLeaving`, `waitHeuristicDelivery(500)`, then `doMemberLeft`. |
| Version | The local notification has no wire version. For the peer exchange, check the member ID and UID in 35 and the ID, UID and timestamp arrays in 36. |
| Outcome | After the departure sends, the service reaches `STATE_LEFT` and calls `stop()`. The 500 ms queue check between sends cannot confirm peer processing. |
| Failure | Calling `ClusterService.shutdown` before the cluster enters `STATE_LEAVING` throws `IllegalStateException` before sending `-13`. |
| Test | [ClusterTests.testShutdownStopsNameService](../../../test/functional/cache/src/main/java/cache/ClusterTests.java) checks that the naming acceptor thread has exited when shutdown returns. It does not inspect either departure message. |
| Owner | Cluster membership maintainers |
| Question | When the resend queue stays busy past the delivery check, which departure messages reach the surviving members? |

## Partitioned service shutdown

[PartitionedCache](grid-messages.md#partitionedcache) and
[PagedTopic](grid-messages.md#pagedtopic) share `NotifyShutdown` (-13).
A storage member can still hold partitions after the handler returns.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedService.NotifyShutdown.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) calls `onNotifyShutdown` and skips the Grid handler. |
| Initiator | `PartitionedService.shutdown` normally delegates to [Grid.shutdown](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java). Failed startup validation can also disable ownership and post `-13` directly. |
| Recipient | The local service. Other owners learn about the departure through service membership changes. |
| Thread | The service thread handles `-13` and revisits `checkDistribution` from `onNotify` as transfers progress. |
| Version | No wire version applies to `-13`. Trace the primary and backup sets separately from [transfer versions](../protocols/ownership-change.md). |
| Outcome | The handler enters `SERVICE_STOPPING`. It stops immediately if ownership is disabled. Otherwise it disables ownership and lets peers redistribute. Check both primary and backup counts before assuming handoff finished. |
| Failure | `checkDistribution` can stop with partitions remaining if all owners are leaving or policy disallows distribution or restoration. |
| Test | [TransferEventTests.testTransferEventsNewPrimary](../../../test/functional/events/src/main/java/events/TransferEventTests.java) checks that the survivor owns all 257 partitions and the cache still contains 100 entries after graceful shutdown. |
| Owner | Partition distribution maintainers |
| Question | If distribution is denied mid-shutdown, which primaries and backups remain on the departing member when it stops? |

## A gap in a multipart reply

For a single recipient, follow `TYPE_DIRECTED_ONE`, `TYPE_SEQUEL_ONE`
and `TYPE_ACK` in the [packet inventory](transport-formats.md).

| Check | Evidence |
| --- | --- |
| Source | [Message.packetize](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java) creates the first packet and its continuations. [PacketReceiver](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java) confirms receipt and tracks missing parts. |
| Initiator | The responding member sends the directed packet and sequels. The receiving member returns ACKs identifying message and part. |
| Recipient | The original caller reassembles the response. Its peer can see an ACK before the caller has a complete reply. |
| Thread | Separate the packet receiver and ACK publisher from the service processing the response. The fixture drives them sequentially. |
| Version | This checks the 27.1 datagram codecs with three-byte message IDs. SocketMessageBus version negotiation is separate. |
| Outcome | Receiving parts 0 and 2 leaves the contiguous prefix at 0. Part 1 completes the message. The poll closes on dispatch. |
| Failure | Removing the partial message on departure leaves the poll open until it also processes the member loss. Check the poll's responded and left sets. |
| Test | [MultipartTrace](../examples/MultipartTrace.java) runs [both endings](../protocols/transport.md#interrupt-a-multipart-reply) without sockets. It explicitly closes each ACK. [LiveMultipartTrace](../examples/LiveMultipartTrace.java) drops a part of a [live request](../protocols/transport.md#observe-a-live-tcmp-retransmission) and checks the retry, poll and data. |
| Owner | TCMP transport maintainers |
| Question | With live ACK batching and resend timers, which parts are retransmitted before the sender leaves? |

## Start and stop an Extend peer

A peer thread exists but connection admission still waits. Check the
peer's own channel 0 before inspecting any client connection.

Factories · [initiator](extend-messages.md#messagingprotocol-initiator) ·
[acceptor](extend-messages.md#messagingprotocol-acceptor) ·
[name-service](extend-messages.md#messagingprotocol-name-service) ·
[cluster-name-service](extend-messages.md#messagingprotocol-cluster-name-service)

| Check | Evidence |
| --- | --- |
| Source | [Peer.onEnter, shutdown and onExit](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) and the two notification handlers in `Peer.MessageFactory`. |
| Initiator | Entry opens the internal connection, sets STARTING and queues `NotifyStartup` (−6). A running peer can queue `NotifyShutdown` (−5) before STOPPING. |
| Recipient | The peer receives both messages on its internal channel, even before an external connection exists. |
| Thread | The service thread runs the notifications. An external shutdown caller can wait until the peer stops. The peer thread avoids waiting for itself. |
| Version | These are local messages in initiator, acceptor and standalone naming factories 2–4 and cluster naming 2–3. No remote version negotiation occurs here. |
| Outcome | Startup sets STARTED. Shutdown sets STOPPING and calls `stop` in finally. Exit shuts down proxy decode lanes and closes the internal connection. |
| Failure | If the queue stops draining, inspect the service thread before waiting for a remote acknowledgment. Interruption while waiting for shutdown restores the interrupt flag and throws. |
| Test | [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) instantiates all four factories. It does not test a stalled startup or shutdown. |
| Owner | Extend peer maintainers |
| Question | Is the caller waiting for the peer itself or for a connection handshake? |

## Dispatch an encoded frame

A complete frame reached TCP but no request handler ran. Check the
[decode thread](../protocols/extend.md#find-the-thread-that-owns-the-wait)
and whether the destination channel survived decoding.

Factories · [initiator](extend-messages.md#messagingprotocol-initiator) ·
[acceptor](extend-messages.md#messagingprotocol-acceptor) ·
[name-service](extend-messages.md#messagingprotocol-name-service) ·
[cluster-name-service](extend-messages.md#messagingprotocol-cluster-name-service)

| Check | Evidence |
| --- | --- |
| Source | [Peer.receive, onNotify and decodeAndDispatchProxyMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java), [Codec.decode](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Codec.java) and [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java). |
| Initiator | `receive` wraps the connection and read buffer in a local `EncodedMessage` (−10). |
| Recipient | The peer queue or an enabled TCP proxy pipeline lane consumes the wrapper. Its empty `run` does not decode the payload. |
| Thread | The consumer decodes and releases the buffer in finally. It dispatches inline for a peer receiver, an ordered message or a stopped pool. Otherwise it submits to the pool. |
| Version | The local wrapper exists in versions 2–4 and cluster naming 2–3. Decode the enclosed type and data version with the destination channel's factory. |
| Outcome | Only an open channel and connection proceed to dispatch. The local wrapper ID never selects the application operation. |
| Failure | Decode failure can close a known open application channel. An unknown or closed channel or channel 0 can cause connection closure. A stopping lane can discard its buffer. |
| Test | [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks the wrapper binding. [TcpConnectionCloseTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/extend/TcpConnectionCloseTest.java) checks deferred close with workers. Neither forces a decode failure. |
| Owner | Extend transport maintainers |
| Question | Which lane consumed this buffer, and which channel did the decoder resolve? |

## Open a named receiver

The connection is open but the service receiver is unavailable.
Follow [both waits](../protocols/extend.md#distinguish-the-channel-handshakes).

Factories · [initiator](extend-messages.md#messagingprotocol-initiator) ·
[acceptor](extend-messages.md#messagingprotocol-acceptor) ·
[name-service](extend-messages.md#messagingprotocol-name-service) ·
[cluster-name-service](extend-messages.md#messagingprotocol-cluster-name-service)

| Check | Evidence |
| --- | --- |
| Source | [Peer.openChannel and OpenChannelResponse.run](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java), [Connection.openChannelInternal, openChannelRequest and openChannelResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java). |
| Initiator | The caller posts local `OpenChannel` (−7). Its [local response](#local-peer-responses) returns the status of `OpenChannelRequest` (11) sent on the external connection's channel 0. |
| Recipient | The receiving peer checks the identity token, resolves the receiver by name and checks protocol compatibility. It opens and registers a new channel and returns its ID in `OpenChannelResponse` (12). |
| Thread | The peer receiver runs inline on the dispatching thread. The caller waits for the external status after the local request returns. |
| Version | Request fields 1–3 carry protocol name, receiver name and token. Tracing at 4 requires implementation version 4. Cluster naming stops at 3, the other factories support 2–4. |
| Outcome | The matched response uses the original factory, serializer, receiver and subject to open the caller's channel. The local result becomes a channel object. |
| Failure | Unknown names or incompatible protocols fail the exchange. [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) skips an absent status. If the handler runs but can no longer find the request, it sends `NotifyChannelClosed` for the returned ID. |
| Test | [NameServicePofContextTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/internal/NameServicePofContextTest.java) checks naming token handling. [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks 11 and 12, without simulating a late reply. |
| Owner | Extend channel maintainers |
| Question | Was the remote receiver registered, and did its reply still have a waiting local request? |

## Create a pending channel

The service returned a URI. Check which connection holds the pending
receiver before trying to use its channel ID.

Factories · [initiator](extend-messages.md#messagingprotocol-initiator) ·
[acceptor](extend-messages.md#messagingprotocol-acceptor) ·
[name-service](extend-messages.md#messagingprotocol-name-service) ·
[cluster-name-service](extend-messages.md#messagingprotocol-cluster-name-service)

| Check | Evidence |
| --- | --- |
| Source | [Connection.createChannel and createChannelInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java) and [Peer.MessageFactory.CreateChannel](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java). |
| Initiator | A cache or topic service handler supplies a protocol and receiver. Creation can run directly on the service thread or use local `CreateChannel` (−4). |
| Recipient | The creating side looks up the negotiated factory, generates an ID, attaches the receiver and serializer and inserts the channel into its pending array. |
| Thread | Local control work runs on the peer thread. A concurrent pipeline lane can claim another pending entry. |
| Version | Versions 2–4 and cluster naming 2–3 share this local handler. The URI encodes `channel:<id>#<protocol>`. The service reply transports its string form. |
| Outcome | The ID is pending until the peer [accepts it](#accept-a-pending-channel). A large pending count triggers a warning. |
| Failure | An unsupported protocol fails before allocation. URI construction failure removes the new entry. Closing the connection clears outstanding entries. |
| Test | [ConnectionPendingChannelTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/extend/ConnectionPendingChannelTest.java) interleaves creation with acceptance, checks per-connection isolation and checks cleanup on close. |
| Owner | Extend channel maintainers |
| Question | Is the ID still pending on the connection that returned the URI? |

## Accept a pending channel

A cache exists on the proxy but the client cannot use it.
Match the URI to the connection, then the response to the request.

Factories · [initiator](extend-messages.md#messagingprotocol-initiator) ·
[acceptor](extend-messages.md#messagingprotocol-acceptor) ·
[name-service](extend-messages.md#messagingprotocol-name-service) ·
[cluster-name-service](extend-messages.md#messagingprotocol-cluster-name-service)

| Check | Evidence |
| --- | --- |
| Source | [Peer.acceptChannel and AcceptChannelRequest.onRun](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java), [Connection.acceptChannelInternal, acceptChannelRequest and acceptChannelResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java). |
| Initiator | Local `AcceptChannel` (−1) resolves the ID and protocol from the URI. It returns the status of `AcceptChannelRequest` (13) on the external channel 0. |
| Recipient | The creating peer validates the token, removes the pending entry, attaches subject and access adapter, opens the channel and registers it. |
| Thread | Control work runs inline. The caller waits for `AcceptChannelResponse` (14) through the status returned by the local request. |
| Version | Type 13 carries ID and token, plus tracing above implementation version 3. The handler checks the negotiated messaging factory in the connection map before echoing the ID at version 3 or later. Cluster naming supports 2–3, other peers 2–4. |
| Outcome | The waiting side uses the ID saved in its request even if version 2 supplies no response ID in the result. The separate request ID correlates the response. |
| Failure | Zero, absent and duplicate channel IDs fail. A missing status skips execution. If the request vanishes inside the response path, the handler can notify closure only when the result includes the channel ID. |
| Test | [ConnectionPendingChannelTest.shouldRejectAbsentAndDuplicateChannels](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/extend/ConnectionPendingChannelTest.java) checks all three invalid IDs. It does not test version 2 late replies. |
| Owner | Extend channel maintainers |
| Question | Was the URI claimed once on its original connection, and did the accepting side install the local channel? |

## Resolve or bind a name

A lookup returned null after reconnect. Check which naming channel
owned the binding and whether the [reply](#name-and-invocation-results) reported failure.

Registry · [NameServiceProtocol](extend-messages.md#nameserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNameService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteNameService.java), [NameServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NameServiceFactory.java) and [NameService.bind and unregisterChannel](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/NameService.java). |
| Initiator | The remote naming client sends `LookupRequest` (1) or `BindRequest` (2) on the naming channel. Multicast discovery follows a separate path. |
| Recipient | The naming service builds a lookup context from the member and socket endpoints. A bind associates the resource with the requesting channel. |
| Thread | The receiving peer dispatches to the naming receiver, which runs the request. The caller waits for type 0 on that channel. |
| Version | Version 1 carries the lookup name or a name and resource. Check the naming POF context and value policy before applying expectations from a cache channel. |
| Outcome | Lookup can return a value or no binding. A successful remote bind records the name by channel. Unregistration removes that channel's names and attempts to unbind them. |
| Failure | A duplicate name, nonlocal bind, unsupported port sharing or disallowed resource can fail. The handler marks failure and uses `NameServiceValuePolicy.failureResult`. |
| Test | [NameServiceValuePolicyTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/internal/NameServiceValuePolicyTest.java) checks binding and lookup restrictions. [NameServicePofContextTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/internal/NameServicePofContextTest.java) round-trips values and failures. Neither races unbind with reconnect. |
| Owner | Name service maintainers |
| Question | Did the lookup miss, fail validation or run after the binding channel closed? |

## Ensure or destroy a remote cache

A cache handle stopped working. Check whether the client released the
handle or sent a destruction request on the service channel.

Registry · [CacheServiceProtocol](extend-messages.md#cacheserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteCacheService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteCacheService.java), [CacheServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/CacheServiceFactory.java) and [NamedCacheProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | The client sends `EnsureCacheRequest` (1) by name. Destruction releases the local handle and cache channel before sending `DestroyCacheRequest` (2). |
| Recipient | The cache service ensures the named cache. For 1 it configures a per-cache proxy with lock, read-only and transfer settings. For 2 it calls `destroyCache` on the ensured cache. |
| Thread | The service handler creates a pending channel. The caller must still [accept the URI](#accept-a-pending-channel) before using the cache. |
| Version | CacheService versions 1–2 use a type 0 service reply with tracing above 1. Check NamedCache 2–13 separately after acceptance. |
| Outcome | Ensure returns a URI string. Destroy returns true after service destruction. Releasing a remote handle alone closes its channel. |
| Failure | On a failed destroy the old handle can already be gone. Recheck the service result and cache contents. A lost ensure reply can leave a pending entry until connection cleanup. |
| Test | [ReadOnlyExtendTests.destroyReadOnly](../../../test/functional/extend/src/main/java/extend/ReadOnlyExtendTests.java) checks a refused destruction. [ConnectionPendingChannelTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/extend/ConnectionPendingChannelTest.java) checks pending entries on close. |
| Owner | Extend cache maintainers |
| Question | Did the service process destruction, or did only the client's cache channel close? |

## Run a remote invocation

The client receives a singleton map. Identify the service that executed
the task before looking for a [Grid invocation poll](#correlate-an-invocation-reply).

Registry · [InvocationServiceProtocol](extend-messages.md#invocationserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteInvocationService.query](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteInvocationService.java), [InvocationServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/InvocationServiceFactory.java) and [InvocationServiceProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/serviceProxy/InvocationServiceProxy.java). |
| Initiator | The client rejects a null task or a directed member set and sends `InvocationRequest` (1) for an undirected query. |
| Recipient | On an enabled proxy, the request checks task eligibility before calling `query(task, null)`. Check the proxy configuration and executable policy independently. |
| Thread | The default proxy initializes and runs the task locally on the request execution path. A configured delegate can supply its own query behavior. |
| Version | Version 1 carries the invocable. Its [response](#name-and-invocation-results) is type 0. Keep it separate from Grid types 33 and 34. |
| Outcome | The handler extracts the first value. The remote service wraps that value in a singleton map keyed by its local member. |
| Failure | Hardened deployments can disable the proxy. A rejected task can fail before execution. A timeout alone cannot establish whether the task ran. |
| Test | [InvocationServiceEnforcementTest](../../../test/functional/extend/src/main/java/extend/InvocationServiceEnforcementTest.java) checks eligibility before priority callbacks. [InvocationExtendTests](../../../test/functional/extend/src/main/java/extend/InvocationExtendTests.java) checks a result and timeout. |
| Owner | Extend invocation maintainers |
| Question | Which delegate ran the task, and did it complete before the waiting status expired? |

## Read through a cache channel

A lookup returned null. Compare membership, size and readiness on the
same cache channel before diagnosing a missing entry.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [NamedCacheProxy.onMessage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | The client requests `Size` (1), `ContainsKey` (2), `ContainsValue` (3), `Get` (4), `ContainsAll` (9), `GetAll` (21) or `Ready` (61) using the corresponding request class. |
| Recipient | The per-cache proxy supplies the cache and transfer threshold. Type 9 tests the key set. Type 21 retrieves a map for the supplied keys. |
| Thread | The receiving peer dispatches the request inline or through the worker pool. The caller waits for a [cache response](#cache-service-and-cache-results). |
| Version | The factory covers 2–13. The client rejects `isReady` before sending below version 11. The ordinary request tracing fields start at 12. |
| Outcome | Size returns an integer. Readiness and membership return booleans. Use a presence check to interpret a null value, allowing for intervening writes. |
| Failure | A closed channel cancels outstanding statuses. A new connection has its own requests and the underlying cache may have changed. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) checks values on negotiated cache channels. [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks registrations, without calling every read. |
| Owner | Extend cache maintainers |
| Question | Did the proxy return a missing key, a null value or a failed status? |

## Change entries through a cache channel

A client retries after losing a reply. First check the stored value,
the previous-value flag and any listener side effects.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [NamedCacheProxy.assertWriteable](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | The client sends `PutRequest` (5), `RemoveRequest` (6), `PutAllRequest` (7), `ClearRequest` (8) or `RemoveAllRequest` (10). |
| Recipient | The proxy delegates puts with expiry or a supplied map. A remove that needs no old value uses the key set. Bulk removal also uses the key set. |
| Thread | The proxy runs the operation before answering. Follow the [storage write](../protocols/single-key-put.md) separately from channel status completion. |
| Version | NamedCache 2–13 shares these IDs. Type 8 carries the truncate flag from version 6. Earlier clients cannot request truncate through this path. Tracing starts at 12. |
| Outcome | Single changes return the old value when requested. Bulk removal returns whether the set changed. Clear and truncate have different [event paths](#dispatch-cache-events). |
| Failure | Read-only checks can reject mutations. A timeout can follow a completed change. A second put may return a different old value or reset expiry. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) checks previous and stored values. [ReadOnlyExtendTests](../../../test/functional/extend/src/main/java/extend/ReadOnlyExtendTests.java) checks rejected writes. |
| Owner | Extend cache maintainers |
| Question | Which return value and events would a retry reproduce or change? |

## Register a filter listener

A listener misses updates after reconnect. Check its filter ID against
the listener proxy attached to the current channel.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java) and [NamedCacheFactory.ListenerFilterRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java). See [channel cleanup](#delayed-cache-proxy-cleanup). |
| Initiator | The client sends type 12 with add or remove, filter, ID, lite choice and optional trigger or priming. |
| Recipient | The handler checks the filter against the channel subject and updates the channel listener proxy. A trigger uses a checked `MapTriggerListener` on the cache instead. |
| Thread | The request handler changes registration. Later [events](#dispatch-cache-events) reach the client independently of this operation's response. |
| Version | In 2–13 the priming field starts at 6. The client rejects a lite `InKeySetFilter` registration through version 5. The event priming flag has its own threshold. |
| Outcome | Matching events can refer to filter IDs. Relate each ID to this client's listener support before comparing old and new values. |
| Failure | Close can schedule cleanup after a new channel registers. Inspect both channel identities and check explicit trigger removal separately. |
| Test | [InKeySetListenerTests](../../../test/functional/extend/src/main/java/extend/InKeySetListenerTests.java) covers removal and registration. [NamedCacheProxyCleanupTest](../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/util/NamedCacheProxyCleanupTest.java) isolates cleanup of the channel listener. |
| Owner | Extend event maintainers |
| Question | Did cleanup remove an old registration or did the new client never register this filter ID? |

## Dispatch cache events

A client sees a deletion with no key. Compare cache deactivation
notifications with ordinary key and filter events.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java), [NamedCacheFactory.MapEvent and NoStorageMembers](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [RemoteNamedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java). |
| Initiator | A cache change can send `MapEvent` (13). The proxy's member departure hook checks both partition zero and the ownership senior before sending `NoStorageMembers` (56). |
| Recipient | The receiving cache dispatches ordinary changes via its binary cache. Truncate sends an update to deactivation listeners. Type 56 sends those listeners a deletion. |
| Thread | These are unsolicited messages. The client's event path dispatches to listeners independently of any pending put. |
| Version | Across 2–13, filter IDs become an array at 4. Transformation, truncate, priming, expiry and tracing start at 5, 6, 7, 9 and 12. The storage-loss branch checks the protocol's current version against 10. |
| Outcome | A truncate or storage-loss notification describes the cache. It carries no per-key deletion result. |
| Failure | The older storage-loss branch closes the channel. Check event field availability before interpreting a missing flag as false at the source. |
| Test | [ExtendCodecTrace](../examples/ExtendCodecTrace.java) checks the ID form and three flag boundaries. [InKeySetListenerTests](../../../test/functional/extend/src/main/java/extend/InKeySetListenerTests.java) exercises ordinary delivery. |
| Owner | Extend event maintainers |
| Question | Which listener set received the notification and which fields could its version represent? |

## Resume a cache query

A page ends before the client has all the results. Inspect both cookies
in the [decoded reply](../protocols/extend.md#compare-event-fields-and-continuation-cookies).

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory.QueryRequest and PartialResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and the [partial reply base](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/response/PartialResponse.java). |
| Initiator | `QueryRequest` (41) selects keys or entries. The client substitutes an always filter when the caller supplies none. |
| Recipient | The proxy handles a `LimitFilter`, `KeyAssociatedFilter` or `PartitionedFilter` directly. For a general filter it can sample a partition, estimate the batch size from the transfer threshold and encode the remaining work. |
| Thread | The waiting client merges sets and sends another request while `PartialResponse` (1000) carries a non-null binary cookie. |
| Version | In 2–13 field 6 carries the partition cookie. From 3, fields 7 and 8 can carry the filter and its page cookie. Tracing starts at 12. |
| Outcome | A null partition cookie ends this request loop. A limit filter can still hold anchors and a cookie for the next user page. |
| Failure | Disconnect can interrupt the loop after a partial set. Starting over can see changed entries. Never use a page cookie as a partition cursor. |
| Test | [LimitFilterTests.testLimitFilter](../../../test/functional/extend/src/main/java/extend/LimitFilterTests.java) exercises paging. [ExtendCodecTrace](../examples/ExtendCodecTrace.java) checks both cookie fields. |
| Owner | Extend query maintainers |
| Question | Which cookie is non-null and who issues the next request? |

## Change a remote index

An index request fails before a query uses the extractor. Check the
install policy and the proxy's read-only setting.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory.IndexRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [NamedCacheProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | The client sends `IndexRequest` (42) with an extractor and an add flag. Add also specifies ordering and an optional comparator. |
| Recipient | The handler checks the extractor for either operation and the comparator on add. The cache proxy delegates the requested change. |
| Thread | The caller waits on the cache channel for the handler to return. |
| Version | The add flag selects the operation throughout 2–13. |
| Outcome | Removal identifies the index by extractor. The reply carries no query results. |
| Failure | Policy rejection and a read-only proxy can each prevent the change. On a lost reply check the actual index before retrying. |
| Test | [ReadOnlyExtendTests](../../../test/functional/extend/src/main/java/extend/ReadOnlyExtendTests.java) covers both changes. [ExtendNamedCacheInstallModeMatrixIntegrationTest](../../../test/functional/extend/src/main/java/extend/ExtendNamedCacheInstallModeMatrixIntegrationTest.java) covers nested extractors in index comparators. |
| Owner | Extend query maintainers |
| Question | Did the handler admit the extractor and comparator before calling the cache? |

## Select a remote aggregation

A one-shot aggregation works but a continuous query fails.
Check the negotiated version and the backing cache's capabilities.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [NamedCacheProxy.getContinuousAggregationSupport](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | `AggregateAllRequest` (51) sends keys and an aggregator. `AggregateFilterRequest` (52) supplies a filter instead. `ContinuousAggregationRequest` (62) includes an operation. |
| Recipient | Check executable admission for the aggregator and any filter. The continuous path builds a definition from the filter and streaming aggregator and delegates through the proxy. |
| Thread | The client waits for a response to each operation. Registration does not keep a request open for results. |
| Version | The registry covers 2–13. The Java client rejects continuous aggregation below 13 before sending type 62. |
| Outcome | One-shot requests return the aggregate. For 62, register and remove change the definition's lifetime. Only query returns its value. |
| Failure | Check the operation code, streaming aggregator and backing `ContinuousAggregationSupport`. A registered message class alone guarantees none of them. |
| Test | [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks the registrations. Exercise register, query and remove separately on a supporting cache when changing 62. |
| Owner | Extend aggregation maintainers |
| Question | Was this definition installed or did the caller only execute a one-shot query? |

## Track partial processor results

A filtered processor changed entries before the client lost its reply.
Determine which work completed before replaying anything.

Registry · [NamedCacheProtocol](extend-messages.md#namedcacheprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java), [NamedCacheFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) and [NamedCacheProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | `InvokeRequest` (53) targets one key, `InvokeAllRequest` (54) a key collection and `InvokeFilterRequest` (55) matching entries. |
| Recipient | The handler checks the processor and any filter. Type 55 can split general filters by partition using the transfer threshold. Limit, associated-key and partition filters take the direct path. |
| Thread | The client processes each type 55 reply and merges its map before requesting another batch. |
| Version | Across 2–13, type 55 uses the binary continuation cookie of [type 1000](#resume-a-cache-query). |
| Outcome | Type 53 returns a single result. Types 54 and 55 return results keyed by entry. A null cookie ends the filtered loop. |
| Failure | A read-only proxy can reject execution. A later timeout can leave applied side effects even when the caller has no complete map. |
| Test | [ReadOnlyExtendTests](../../../test/functional/extend/src/main/java/extend/ReadOnlyExtendTests.java) checks `invokeReadOnly`, `invokeAllReadOnly` and `invokeAllFilterReadOnly`. |
| Owner | Extend processor maintainers |
| Question | Can earlier partitions tolerate running this processor twice? |

## Inspect a remote topic

First establish the service's view of the topic. Its channel count
does not tell you how many channels a subscriber owns.

Registry · [TopicServiceProtocol](extend-messages.md#topicserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteTopicService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteTopicService.java) and [TopicServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java). |
| Initiator | The service client sends `ChannelCountRequest` (1), `EnsureChannelCountRequest` (4) or `GetSubscriberGroupsRequest` (6) for a topic name. |
| Recipient | The service reads the count, ensures a count using the required and desired values, or lists subscriber groups. |
| Thread | The client waits on the service channel. Subscriber allocation events can arrive separately. |
| Version | TopicService version 1 uses type 1 here. NamedTopic type 1 counts remaining messages. |
| Outcome | Check the returned count after an increase. Group lookup returns group identifiers, with no channel assignments. |
| Failure | If a reply is lost after an increase, read the count again before diagnosing a stalled allocation. |
| Test | [AbstractTopicChannelCountTests.shouldIncreaseChannelCountWhileActive](../../../test/functional/topics/src/main/java/topics/AbstractTopicChannelCountTests.java) and [AbstractNamedTopicTests.shouldListSubscriberGroups](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java) cover service semantics. |
| Owner | Extend topic maintainers |
| Question | Did the count change before the subscriber received its new assignment? |

## Open or destroy a topic

A remote handle closed. Check whether a client requested destruction
or just lost the channel.

Registry · [TopicServiceProtocol](extend-messages.md#topicserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteTopicService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteTopicService.java), [TopicServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) and [NamedTopicProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedTopicProxy.java). |
| Initiator | The client names a topic in `EnsureTopicRequest` (5) or `DestroyTopicRequest` (3). |
| Recipient | Ensure rejects a null or empty name, obtains the topic and binds a proxy to a pending channel. Destroy obtains the topic and calls `destroy`. |
| Thread | The service handles the request. The client must [accept the returned URI](#accept-a-pending-channel) before using the topic channel. |
| Version | TopicService version 1 uses type 3 for the entire topic. NamedTopic type 3 destroys a subscriber group. |
| Outcome | Ensure returns a URI string. Destroy returns true after the call. [Destruction events](#recognize-topic-destruction) follow their own path. |
| Failure | A failed accept can leave the topic present. A missing destroy reply does not establish whether destruction ran. |
| Test | [AbstractNamedTopicTests.shouldCreateAndDestroyTopic](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java) checks topic lifetime. [ConnectionPendingChannelTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/extend/ConnectionPendingChannelTest.java) covers pending entries. |
| Owner | Extend topic maintainers |
| Question | Did a destroy request reach the service before the channel closed? |

## Create a remote publisher

A publisher cannot offer a batch. Check what the service returned
before following the first publish.

Registry · [TopicServiceProtocol](extend-messages.md#topicserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteTopicService.createPublisherConnector](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteTopicService.java), [TopicServiceFactory.EnsurePublisherRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) and [TopicPublisherProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicPublisherProxy.java). |
| Initiator | The service client sends `EnsurePublisherRequest` (8) with the topic name and requested channel count. |
| Recipient | The handler ensures the topic and creates a publisher proxy with its own connector. |
| Thread | The service reply lets the client accept the publisher channel before sending [an offer](#publish-a-topic-batch). |
| Version | TopicService version 1 returns an array ordered by URI, publisher ID, maximum batch bytes and channel count. |
| Outcome | Use the URI to identify the pending channel. The connector supplies the other three values. |
| Failure | An empty name fails before proxy creation. If acceptance fails later, inspect the pending channel and connection close path. |
| Test | [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) creates the publisher and targets channel zero. [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks registration. |
| Owner | Extend topic maintainers |
| Question | Did the offer use a valid topic channel within the connector's returned count? |

## Create a remote subscriber

A subscriber exists but a channel-specific receive fails. Check the
mode chosen when the proxy created it.

Registry · [TopicServiceProtocol](extend-messages.md#topicserviceprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteTopicService.createSubscriberConnector](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteTopicService.java), [TopicServiceFactory.BaseEnsureSubscriberRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) and [TopicSubscriberProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java). |
| Initiator | The Java Extend connector requests `EnsureSubscriberRequest` (9). The factory also registers `EnsureSimpleSubscriberRequest` (12). |
| Recipient | The handler ensures the topic, checks filter and converter admission with the channel subject and creates the subscriber with the requested group and channels. |
| Thread | The service returns a pending URI. After acceptance the subscriber proxy handles subsequent requests. Unregistering its channel closes the subscriber. |
| Version | TopicService version 1 returns URI, subscriber ID and group ID in that order. Type 12 selects simple mode and completion on empty. |
| Outcome | Use [the matching receive](#receive-or-peek-at-an-element). A factory entry for 12 alone does not show that a Java client sent it. |
| Failure | Admission can fail after the topic exists but before the subscriber channel does. Verify the subject and both executable arguments. |
| Test | [TopicsSubscriberInstallGateTest](../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/util/TopicsSubscriberInstallGateTest.java) covers admission. [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) opens two ordinary group subscribers. |
| Owner | Extend topic maintainers |
| Question | Which mode did the receiver record and which group ID did the client get? |

## Manage a subscriber group

One group disappeared while the topic remained usable.
Start with the topic receiver and the group name.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedTopic.java) and [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java). |
| Initiator | `GetRemainingMessagesRequest` (1) names a group and optionally channels. `EnsureSubscriberGroupRequest` (2) supplies group options. `DestroySubscriberGroupRequest` (3) names the group to remove. |
| Recipient | The topic handler counts outstanding messages, checks filter and converter admission before ensuring the group or destroys that group. |
| Thread | The request runs on the topic proxy path. Receives already waiting on subscriber channels complete independently. |
| Version | NamedTopic version 1 distinguishes a null channel array from a supplied selection. |
| Outcome | Only the count returns a number. Destruction targets group state and leaves the topic available. |
| Failure | Check admission if group creation fails. After destruction inspect any outstanding receive future separately. |
| Test | [RemoteTopicTests.shouldDestroy](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java) destroys a group with a second receive outstanding. It does not assert that future's final outcome. |
| Owner | Extend topic maintainers |
| Question | Was the count scoped to the expected group and channel selection? |

## Recognize topic destruction

A listener reports destruction. Distinguish an explicit event from
the client's interpretation of a channel close.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [NamedTopicProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedTopicProxy.java), [NamedTopicFactory.DestroyEvent](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) and [RemoteNamedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedTopic.java). |
| Initiator | The proxy observes topic destruction and attempts to send `DestroyEvent` (4) when running. |
| Recipient | Inspect the client receiver's `onChannelClosed` callback as well as the message handler. |
| Thread | The proxy deactivates and closes the channel. The close callback can dispatch a destroyed event to listeners. |
| Version | NamedTopic version 1 registers type 4. Its `run` method throws `UnsupportedOperationException`. |
| Outcome | The client checks whether the topic channel closed while the connection remained open when inferring destruction. |
| Failure | A listener callback alone cannot prove that type 4 ran successfully. Compare the channel and connection lifetimes. |
| Test | [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) verifies registration. [AbstractNamedTopicTests.shouldCreateAndDestroyTopic](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java) exercises the API, without isolating type 4. |
| Owner | Extend topic maintainers |
| Question | Which callback delivered the notification and was the connection still open? |

## Publish a topic batch

An event arrived while a publish was outstanding. Match the batch to
its request before interpreting the event.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java), [TopicPublisherProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicPublisherProxy.java) and [RemotePublisher](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemotePublisher.java). |
| Initiator | The publisher sends `PublishRequest` (7) with the topic channel, binary elements and notification identifier. The proxy can send `PublisherEvent` (6) in the other direction. |
| Recipient | The proxy selects the channel connector and offers the batch. The remote publisher dispatches an event by type with optional channel numbers. |
| Thread | The offer callback completes a future. The request handler joins that future before populating the response. |
| Version | NamedTopic version 1 carries the event separately from the correlated reply. |
| Outcome | Inspect the `PublishResult` for the batch. An event can concern multiple channels. |
| Failure | An offer error completes the future exceptionally. If the reply is lost, an event alone cannot tell you which elements were accepted. |
| Test | [RemoteTopicTests.shouldReceiveSpecifiedNumberOfMessages](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java) exercises delivery. [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) waits for each publish. |
| Owner | Extend topic maintainers |
| Question | Did the offer callback finish or did the client only see a publisher event? |

## Initialize a remote subscription

After reconnect, compare the subscription ID and connection timestamp
with the state held by the subscriber.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteSubscriber](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriber.java), [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) and [TopicSubscriberProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java). |
| Initiator | `InitializeSubscriptionRequest` (10) carries force, reconnect and disconnected flags. `EnsureSubscriptionRequest` (11) supplies the ID and force flag. `GetSubscriptionRequest` (12) looks up an ID. |
| Recipient | The subscriber proxy obtains its connected subscriber and delegates to the connector. |
| Thread | The client waits for the connector operation through the subscriber channel. Allocation notifications have a separate path. |
| Version | NamedTopic version 1 reserves these three handlers for non-simple subscribers. |
| Outcome | Initialization returns subscription ID, connection timestamp and channel heads. Ensure returns a boolean. Lookup returns the subscription. |
| Failure | A simple proxy rejects these operations. The remote connector can reject initialization and ensure locally before a send. |
| Test | [NamedTopicSubscriberGenerationTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/net/topic/NamedTopicSubscriberGenerationTest.java) checks stale callbacks. [ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks type registration. |
| Owner | Extend topic maintainers |
| Question | Does the callback belong to the connection that returned these heads? |

## Follow remote channel ownership

A receive has just completed and the client loses its allocation.
Compare a current ownership query with the last event.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java), [TopicSubscriberProxy.onEvent](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java) and [RemoteSubscriberChannel](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriberChannel.java). |
| Initiator | The subscriber sends `GetOwnedChannelsRequest` (13) or `HeartbeatRequest` (24). The proxy sends `SubscriberEvent` (25). |
| Recipient | The connector supplies owned channels or processes a subscriber heartbeat. The client channel receiver finds the subscriber and dispatches the event. |
| Thread | Heartbeat forwards the async flag. An allocation event can race a pending commit or arrive from an earlier connection. |
| Version | NamedTopic version 1 registers type 25 as `SubscriberEvent` and implements it with `SubscriberChannelEvent`. It carries an event ordinal and populated and allocated channels. |
| Outcome | Type 13 returns a sorted set. A subscriber heartbeat maintains the subscription independently of a connection ping. |
| Failure | A healthy connection can outlive an allocation. Check the connection generation before applying a late loss or allocation. |
| Test | [NamedTopicSubscriberGenerationTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/net/topic/NamedTopicSubscriberGenerationTest.java) covers old and current events. [Move a topic channel](../protocols/extend.md#move-a-topic-channel-through-extend) exercises live reassignment. |
| Owner | Extend topic maintainers |
| Question | Which subscriber owned this topic channel at commit time? |

## Receive or peek at an element

A receive returns a head that looks empty. Check the proxy mode
before using it to infer a backlog.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteSubscriber](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriber.java), [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) and [TopicSubscriberProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java). |
| Initiator | `ReceiveRequest` (14) names a channel and limit. `SimpleReceiveRequest` (26) supplies a limit. `PeekRequest` (16) targets a channel and position. |
| Recipient | The ordinary handler captures the head and adapts the receive result. Simple mode extracts raw binary elements. Peek delegates to the connector. |
| Thread | Both receive handlers join asynchronous work. The ordinary callback calls the continuation before completing the response. |
| Version | NamedTopic version 1 requires a non-simple proxy for 14 and a simple proxy for 26. |
| Outcome | Simple success sets remaining to zero and head to `EMPTY_POSITION`. A peek returns the element. None of these operations commits it. |
| Failure | A mode mismatch is unsupported. Inspect the failure flag on a receive error before reading the result. |
| Test | [RemoteTopicTests](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java) checks receive counts. [NamedTopicSubscriberReceiveRecoveryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/net/topic/NamedTopicSubscriberReceiveRecoveryTest.java) covers rearming after failure. |
| Owner | Extend topic maintainers |
| Question | Is this a connector head or the placeholder in a simple result? |

## Commit after remote reassignment

A delivered element appears twice. Compare the group position before
and after the [ownership change](../protocols/extend.md#move-a-topic-channel-through-extend).

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [RemoteSubscriber](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriber.java) and [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java). |
| Initiator | `CommitRequest` (17) supplies a channel and position. `IsCommitedRequest` (19) checks that pair. `GetLastCommitedRequest` (20) reads positions across the group. |
| Recipient | The proxy uses its connected subscriber for commit and takes the group ID from that subscriber for both checks. |
| Thread | The handler joins `commitAsync` and then reads the channel head. Another subscriber may have gained ownership since receive. |
| Version | NamedTopic version 1 uses the single-t spellings `Commited` in the lookup names for 19 and 20. |
| Outcome | Type 17 returns the commit result and head. Inspect the result status. Type 19 returns a boolean and 20 a channel-to-position map. |
| Failure | With owned-only commits, the former owner's commit can be rejected. The next owner can receive the same position and advance the group. |
| Test | [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) asserts the rejection, replay and final committed position. [NamedTopicSubscriberGenerationTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/net/topic/NamedTopicSubscriberGenerationTest.java) isolates event ordering. [Disconnect the owner](../protocols/extend.md#disconnect-a-subscriber-with-a-receive-pending) before and after a successful commit and compare the next position. |
| Owner | Extend topic maintainers |
| Question | If the commit reply disappears with the connection, which position does the survivor read back? |

## Seek on a remote topic

A seek returns the expected position but the next receive skips a value.
Compare the reply, the group commit and the next element.

Registry · [NamedTopicProtocol](extend-messages.md#namedtopicprotocol)

| Check | Evidence |
| --- | --- |
| Source | [NamedTopicFactory.SeekRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java), [Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Response.java) and [RemoteSubscriber](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriber.java). |
| Initiator | `GetHeadsRequest` (21) selects channels. `GetTailsRequest` (22) asks for topic tails. `SeekRequest` (23) supplies positions or timestamps by channel. |
| Recipient | The handler prefers a nonempty position map, then a nonempty timestamp map. It rejects a request with neither. |
| Thread | The connector performs the seek before the proxy encodes the result and the waiting client decodes it. |
| Version | NamedTopic version 1 uses `setResultAsEntrySet` for both seek variants. Heads and tails use ordinary map results. |
| Outcome | `RemoteSubscriber.sendSeek` collects the returned entries into a map for either target. A seek just before the last element can roll the commit back and replay that element. At or beyond its timestamp, expect the next publication. |
| Failure | A stale empty indication can suppress a receive even with the right head. Compare [the three timestamp probes](../protocols/extend.md#compare-position-and-timestamp-seeks) and [the stored commit](../protocols/topics.md#check-what-a-timestamp-seek-changed). |
| Test | [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java) checks both seek forms and the next delivery after reassignment. [RemoteTopicTests](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java) also covers an empty channel and a drained subscriber with Java serialization and POF. |
| Owner | Extend topic maintainers |
| Question | Did the decoded position, the stored commit or the next receive first diverge from the expected sequence? |

## Local peer responses

The [initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[standalone NameService](extend-messages.md#messagingprotocol-name-service)
and [cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
share the local `MessagingProtocol` response (`-9`). On the wire, type 0
in this protocol means `OpenConnectionResponse`.

| Check | Evidence |
| --- | --- |
| Source | [Peer.MessageFactory.Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) declares the empty `run`. The [NameService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/NameService.java) and [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) factory subclasses inherit it. [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) completes the request. |
| Initiator | A local control request such as `CreateChannel` selects `-9` in `instantiateResponse`. Its handler supplies the result and the channel copies the request ID. |
| Recipient | The matching request status on the peer's own channel 0. Check `Peer.get_Channel()` before following a network connection. |
| Thread | `Peer.post` queues the negative type locally. `Peer.onNotify` calls `Channel.receive` on the service thread because the peer is the receiver. |
| Version | Factory versions 2–4 for the first three peers, 2–3 for cluster NameService. `Peer.onInit` uses the current local version. Type `-9` stays local. |
| Outcome | `createChannel` returns a pending channel URI. For `openChannel`, the local result is another request status. Follow its remote handshake separately. |
| Failure | A failed response cancels the matching status. A local timeout can remove that status before the response reaches the queue consumer. |
| Test | [ExtendMessageCatalogTest.shouldMatchCheckedInCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java) checks the class, ID and implementation version from each factory. It does not execute the local reply. |
| Owner | Extend peer lifecycle maintainer |
| Question | If `createChannel` times out after the URI is allocated, when does the peer reclaim that pending channel? |

## Name and invocation results

[NameServiceProtocol](extend-messages.md#nameserviceprotocol) and
[InvocationServiceProtocol](extend-messages.md#invocationserviceprotocol)
use distinct type 0 classes with the same response codec and empty `run`.

| Check | Evidence |
| --- | --- |
| Source | [NameServiceFactory.Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NameServiceFactory.java) and [InvocationServiceFactory.Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/InvocationServiceFactory.java) inherit [Response.readExternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Response.java). Follow [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) to [Request.Status](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Request.java). |
| Initiator | The naming peer answers a bind or lookup. The invocation proxy returns the first value from `query(task, null)`. |
| Recipient | The request ID selects a status on the originating channel. Multicast lookup takes a separate path. |
| Thread | On receipt, `Peer.onNotify` dispatches to the pool if started for this application channel, otherwise it calls `Channel.receive` inline. Status completion wakes the caller. |
| Version | Both use version 1. POF indexes 0–2 hold the request ID, failure flag and format. The format selects an object, collection or map at 3, 4 or 5 respectively. |
| Outcome | Inspect the failure flag before interpreting a null lookup result. The invocation caller receives a single remote result through the channel. |
| Failure | Check `NameServiceValuePolicy.failureResult` for a naming error. The channel cancels the status with the returned exception or wraps a different result in `RuntimeException`. |
| Test | [InvocationExtendTests.query](../../../test/functional/extend/src/main/java/extend/InvocationExtendTests.java) checks a single result of 7. `queryTimeout` expects a timeout but does not establish whether the task finished remotely. |
| Owner | Extend naming and invocation maintainers |
| Question | Can a failed bind and an absent lookup be distinguished on the same channel after a naming error crosses the codec? |

## Cache service and cache results

[CacheServiceProtocol](extend-messages.md#cacheserviceprotocol) and
[NamedCacheProtocol](extend-messages.md#namedcacheprotocol) share type 0
completion rules. Their tracing fields have different version gates.

| Check | Evidence |
| --- | --- |
| Source | [CacheServiceFactory.Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/CacheServiceFactory.java) and [NamedCacheFactory.Response](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) extend the [base response codec](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Response.java). Both leave `run` empty. |
| Initiator | The proxy handles `EnsureCacheRequest` on the service channel. After the client accepts the cache channel, a `PutRequest` there produces a separate response. |
| Recipient | Match the connection, channel and request ID at [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java). A Grid poll inside the proxy has a different ID space. |
| Thread | The proxy replies inside the active channel. The client peer dispatches the decoded response inline or through its running pool. |
| Version | CacheService versions 1–2 read and write tracing at POF index 6 only above version 1. NamedCache versions 2–13 use that field only above version 11. Check `getImplVersion()` on the response. |
| Outcome | The service returns a pending channel URI as a string. A put can successfully return null for an absent key. |
| Failure | A failed response cancels the status. A reply with no matching status is ignored. After a timeout, check the stored value before retrying the put. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) checks the [negotiated cache factory](../examples/admission-and-versions.md#compare-negotiated-cache-versions), null and non-null returns at version 11, and replacement at version 13. It does not inspect tracing fields. |
| Owner | Extend cache protocol maintainer |
| Question | When a version 12 client negotiates NamedCache 11, do null and non-null results survive with tracing enabled? |

## Delayed cache proxy cleanup

[NamedCacheProtocol](extend-messages.md#namedcacheprotocol) uses type 11
for `ListenerKeyRequest` and 31 for `LockRequest`. Follow both resources
through [channel removal](../protocols/extend.md#check-delayed-proxy-cleanup).
A client can [unlock a key](#unlock-a-key) (32) explicitly. For a
disconnect, identify the [negotiated peer](#open-a-peer-connection)
and distinguish [local closure](#close-a-local-channel-or-connection)
from [notification](#notify-the-other-peer) on channel 0.

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) creates the requests. [NamedCacheProxy.unregisterChannel](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java) initiates cleanup. |
| Initiator | A client adds a key listener or asks for a lock on its cache channel. The example enables locking explicitly. |
| Recipient | `CleanupTask.setProxy` saves the closing channel's listener and lock map before detachment. |
| Thread | The unregistering thread runs cleanup inline unless a running daemon pool takes the task. A queued task can finish after detachment. |
| Version | Both requests are registered in versions 2–13. The component check uses the current factory at 13 and bypasses the wire codec. |
| Outcome | `CleanupTask.run` removes this channel's listener and unlocks the saved keys. Another listener on the same key must survive. |
| Failure | A detached proxy does not prove completion. Check both effects because a caught exception during listener removal skips the unlock loop. Older code looked up the detached channel and left both resources in place. |
| Test | [ProxyCleanupTrace](../examples/ProxyCleanupTrace.java) sends both requests. [NamedCacheProxyCleanupTest](../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/util/NamedCacheProxyCleanupTest.java) checks listener isolation and competing lock acquisition inline and after detachment. Both use thread-bound local locks. |
| Owner | Extend cache proxy maintainers |
| Question | How long do both resources survive a live disconnect under worker backlog or during a request? |

## Unlock a key

On [NamedCacheProtocol](extend-messages.md#namedcacheprotocol),
`UnlockRequest` (32) explicitly releases a lock. Compare it with
[cleanup after detachment](#delayed-cache-proxy-cleanup).

| Check | Evidence |
| --- | --- |
| Source | [RemoteNamedCache.BinaryCache.unlock](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java) sends the key. [NamedCacheFactory.UnlockRequest.onRun](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java) calls [NamedCacheProxy.unlock](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java). |
| Initiator | The client uses its cache channel's factory and waits for a Boolean result. |
| Recipient | The proxy locks the key in that channel's `ATTR_LOCK_MAP` while attempting the cache unlock. It also attempts the unlock for an untracked key. |
| Thread | Ordinary proxy requests can use a daemon worker. With no running pool the [peer](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) dispatches inline. |
| Version | Factory versions 2–13 register type 32. Implementation versions above 11 also encode tracing at POF index 2. |
| Outcome | Successful unlock removes a tracked key. The handler releases the bookkeeping lock in `finally`. |
| Failure | A false result leaves an existing registration in the map. If locking is disabled, the proxy's lock check can raise an exception instead. |
| Test | [AbstractExtendTests.lock](../../../test/functional/extend/src/main/java/extend/AbstractExtendTests.java) checks both lock and unlock for participating caches. It skips the direct local case and does not race a close. |
| Owner | Extend cache proxy maintainers |
| Question | Which keys remain in the captured map if the connection drops while the client awaits the unlock result? |

## Open a peer connection

Compare `MessagingProtocol` type 1 in the
[initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[standalone NameService](extend-messages.md#messagingprotocol-name-service)
and [cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
factories. Identify the socket endpoint before tracing `OpenConnectionRequest`.

| Check | Evidence |
| --- | --- |
| Source | [Initiator.MessageFactory.OpenConnection](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java) creates the request. [TcpInitiator](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/initiator/TcpInitiator.java) writes the redirect flags. [TcpAcceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/TcpAcceptor.java) reads them and delegates admission to [Acceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java). |
| Initiator | The initiator opens channel 0 and sends the required protocols and versions. Its own request handler only asserts channel 0. |
| Recipient | The TCP acceptor and both naming acceptors run the TCP handler. It records the requested cluster, service and redirect flags before the connection filter and acceptance check. |
| Thread | Channel 0 runs inline on the peer service thread or the proxy's assigned decode lane. |
| Version | [Connection.openInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java) starts with the local current factory. Registry ranges are 2–4 except cluster NameService at 2–3. `negotiateProtocols` checks exact requirements or selects the highest common version per protocol. |
| Outcome | `OpenConnectionResponse` (0) reports downgrades. The initiator installs the resulting factory map before opening application channels. |
| Failure | Check filtering, capacity and incompatible versions on rejection. A failed response with [redirect addresses](../protocols/extend.md#distinguish-proxy-messages-from-client-frames) can lead to a new socket. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) checks the negotiated cache factory. [AbstractLoadBalancerTests.testConnectionLimitExceeded](../../../test/functional/extend/src/main/java/extend/AbstractLoadBalancerTests.java) expects a refusal. Neither records each redirect attempt. |
| Owner | Extend connection maintainers |
| Question | Which pending connection disappears first when a client follows a redirect and the next endpoint refuses admission? |

## Close a local channel or connection

`CloseChannel` (−2) and `CloseConnection` (−3) are local to the
[initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[standalone NameService](extend-messages.md#messagingprotocol-name-service)
and [cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
peers. Look for [positive IDs](#notify-the-other-peer) on the wire.

| Check | Evidence |
| --- | --- |
| Source | [Peer.closeChannel and closeConnection](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) dispatch requests to [Channel.closeInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) and [Connection.closeInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java). |
| Initiator | A caller without service-thread authority can ask the local manager to close a nonzero channel or the connection, passing the cause and notification flag. |
| Recipient | `Peer.get_Channel()` supplies the manager's internal channel 0. The request holds the actual object to close. |
| Thread | The peer service thread runs the queued request. A caller with authority for this connection can enter the internal close directly, including on its assigned decode lane. |
| Version | Local factories cover 2–4 and cluster NameService 2–3. Neither negative ID crosses a connection. |
| Outcome | Channel close cancels pending requests and unregisters the receiver. Connection close attempts the nonzero channels before closing channel 0 and clearing pending channels. |
| Failure | A busy gate can defer teardown until `gateExit`. Cancellation can precede [proxy cleanup](#delayed-cache-proxy-cleanup). |
| Test | [ProxyCleanupTrace](../examples/ProxyCleanupTrace.java) exercises receiver detachment directly. It bypasses the manager queue and gate contention. |
| Owner | Extend peer lifecycle maintainers |
| Question | Which thread leaves the gate last if a request is still running when the socket fails? |

## Notify the other peer

The [initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[standalone NameService](extend-messages.md#messagingprotocol-name-service)
and [cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
factories register `NotifyChannelClosed` (20) and `NotifyConnectionClosed` (10).
Trace the [local close](#close-a-local-channel-or-connection) separately.

| Check | Evidence |
| --- | --- |
| Source | [Channel.closeInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) and [Connection.closeInternal](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java) send the messages. [Peer.MessageFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) defines both `run` methods. |
| Initiator | When notification is requested, the closing side sends the cause on the connection's channel 0. Type 20 also identifies the nonzero channel. |
| Recipient | The remote peer looks up that channel for type 20. Type 10 targets the receiving connection itself. |
| Thread | The peer processes control traffic inline on the service thread or the connection's proxy decode lane. |
| Version | Use the receiving `MessagingProtocol` factory, versions 2–4 or 2–3 for cluster NameService. Grid proxy departure events use a separate registry. |
| Outcome | Both handlers call `close(false, cause)` on the target to avoid echoing the notification. An absent channel needs no further close. |
| Failure | Both senders catch runtime exceptions. A broken socket can suppress notification. Inspect the remote peer's own close cause before inferring delivery. |
| Test | [CQCProxyTests.testEvents](../../../test/functional/extend/src/main/java/extend/CQCProxyTests.java) observes departure and repopulation after restart. It does not assert delivery of either control message. |
| Owner | Extend peer lifecycle maintainers |
| Question | Which side detects the disconnect first when a peer loses the socket before receiving type 10? |

## Topic service and topic results

[TopicServiceProtocol](extend-messages.md#topicserviceprotocol) and
[NamedTopicProtocol](extend-messages.md#namedtopicprotocol) both register
the same `TopicsResponse` class as `Response` (0).

| Check | Evidence |
| --- | --- |
| Source | [BaseTopicMessageFactory.TopicsResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/BaseTopicMessageFactory.java) inherits the [response codec](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Response.java). Its `run` is empty. See [TopicServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) and [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) for result construction. |
| Initiator | `EnsureTopicRequest` creates a topic channel. For a channel-specific receive, `ReceiveRequest` asks the connected subscriber for elements. |
| Recipient | [Channel.receive](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java) completes the status on the requesting Extend channel. The topic channel number identifies an element stream and cannot identify the waiting request. |
| Thread | `ReceiveRequest.onRun` waits in `join()` while `Handler.onReceive` fills the response. The receiving peer dispatches the reply inline or through its worker pool. |
| Version | Both registries use version 1. The request selects the meaning of the common result field. |
| Outcome | Ensuring a topic returns a URI string. Receiving returns elements, remaining count, status and the subscriber's channel head. |
| Failure | A simple subscriber rejects a channel-specific receive. The handler also marks errors as failures, which cancel the client's matching status. |
| Test | [RemoteTopicTests.shouldReceiveSpecifiedNumberOfMessages](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java) checks that receiving two elements and then one grows the collection from two to three. It does not assert head position. |
| Owner | Extend topic protocol maintainer |
| Question | If a subscriber disconnects after the handler advances the continuation, which head does the first receive after reconnect observe? |

[Internals guide](../README.md) · [Choose a catalog](catalog.md)

## Service welcome variants

Look for `MemberWelcomeRequest` (−1) and `MemberWelcome` (−2) in
[InvocationService](grid-messages.md#invocationservice),
[ReplicatedCache](grid-messages.md#replicatedcache),
[Optimistic](grid-messages.md#optimistic),
[SimpleCache](grid-messages.md#simplecache),
[ProxyService](grid-messages.md#proxyservice),
[TransportService](grid-messages.md#transportservice).
Compare the [cache](#cache-welcome-exchange) and [topic](#topic-welcome-exchange)
extensions. For service 0, check the [cluster exchange](#cluster-welcome-exchange).

| Check | Evidence |
| --- | --- |
| Source | [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) defines both handlers, codecs and the request poll. The transport poll in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) subclasses that poll without replacing its response or completion logic. |
| Initiator | A joining service that is not the senior sends its service membership snapshot to its peers after [admission](../protocols/service-join.md#welcome-the-member-and-finish-startup). |
| Recipient | Every peer compares the size and contents with its own set. On agreement it supplies its member configuration. The service senior also supplies the service map. |
| Thread | The peer service thread answers −1. The joining service thread installs each accepted map in −2 before the poll processes that reply. |
| Version | The request writes a `MemberSet` after the request header. The reply starts with a rejection flag. Only accepted replies carry member entries and a flag for the optional service map. |
| Outcome | Completion calls `onServiceStarted` on success or promotion to senior while the service remains started. Concrete services control their own final admission. |
| Failure | A departure prompts a retry to all remaining peers. With only rejections, inspect the rejected and newly added members. An unanswered request can keep the poll open. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks handler, codec and poll registrations. Its join walkthrough checks IDs on replicated and partitioned caches. It does not force a membership disagreement. |
| Owner | Grid service maintainers |
| Question | Which peers still owe configuration after a rejection followed by a concurrent departure? |

## Topic welcome exchange

In [PagedTopic](grid-messages.md#pagedtopic), the request (−1) and reply (−2)
extend the [cache handshake](#cache-welcome-exchange). A missing topic
map calls for a different check from a missing partition map.

| Check | Evidence |
| --- | --- |
| Source | [PagedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) overrides `MemberWelcomeRequest.populateWelcomeMessage` and the reply handler and codec. It inherits `MemberWelcomeRequest.onReceived` and the poll from [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java). |
| Initiator | The joining topic service sends the standard service membership snapshot. The request uses the Grid codec. |
| Recipient | After the cache checks succeed, the topic configuration coordinator attaches its map. Other responders can legitimately omit that map. |
| Thread | The responding service thread calls the overridden populate method. The joining service thread runs the inherited receive path before applying a supplied topic map with `updateInternal`. |
| Version | After the cache fields, `MemberWelcome.read` checks for remaining bytes and a true presence flag before reading topic entries. A rejected reply stops before this extension. |
| Outcome | The inherited poll posts any post-welcome requests locally. Check the topic configuration separately from the cache and partition state. |
| Failure | For a rejection inspect the service member sets. For an accepted reply without topic data, identify the coordinator and check whether its reply contained the extension. |
| Test | [AbstractTopicsStorageRecoveryTests.shouldRecoverAfterCleanStorageRestart](../../../test/functional/topics/src/main/java/topics/AbstractTopicsStorageRecoveryTests.java) exercises restart. [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the declarations. Neither isolates a reply with a missing extension. |
| Owner | Topic service maintainers |
| Question | If the topic coordinator changes during welcome, which update installs the new map? |

## Cluster welcome exchange

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), a joiner
uses `NewMemberInduct` (6), `NewMemberWelcomeRequest` (39) and
`NewMemberWelcome` (37). The registry also lists −1 and −2, but
`Grid.onServiceState` skips the [named service handshake](#service-welcome-variants)
for ClusterService. Its inherited −1 handler asserts a positive service ID.
The −2 handler uses the base Grid map codec. Neither registration
establishes an alternate path for cluster admission.

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) implements induction and the welcome poll. [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) adds discovery setup after the base induction handler and subclasses the type 39 poll without changing completion. [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) registers the separate −1 and −2 behavior inherited by both registries. |
| Initiator | The cluster senior sends 6 with membership and the service directory. The newcomer enters `STATE_JOINED` and sends 39 to every other member, including the senior. |
| Recipient | Peers record packet preferences, send 37 with service details and mark the newcomer joined. The joiner applies directory data before advancing service states. |
| Thread | ClusterService threads handle these messages. The joining member can be waiting for welcome replies even after its ClusterService reports started. |
| Version | Induction uses `VERSION_BARRIER` for member versions. Type 39 supplies the actual service version after packet length and port. An unreadable trailing version falls back to the barrier in the handler. |
| Outcome | After replies or departures, the poll admits clients if the service is still started. The concrete induction handler also ensures multicast discovery when WKA is absent, then calls `ensureDiscovery`. |
| Failure | An incompatible induction version aborts that event. While waiting, the timer sends `NewMemberWelcomeAnnounce` (38) or admits clients if the joiner has become senior. Check the [remaining set](../protocols/cluster-join.md#trace-a-wait-rejection-or-restart). |
| Test | [JoinTrace](../examples/JoinTrace.java) observes membership and senior changes. [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the registered IDs. Neither forces a missing 37 or treats the inherited −1 and −2 as observed cluster traffic. |
| Owner | Cluster membership maintainers |
| Question | When a peer leaves during induction, does poll completion or the timer first release waiting clients? |

## Local connection open

`OpenConnection` (−8) runs locally in the
[initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[NameService](extend-messages.md#messagingprotocol-name-service) and
[cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
factories. Distinguish it from [the wire request](#open-a-peer-connection) (1).

| Check | Evidence |
| --- | --- |
| Source | [Peer](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) and [Initiator](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java) implement `openConnection`. Compare the initiator and [Acceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java) implementations of `MessageFactory.OpenConnection.onRun`. |
| Initiator | The client opens a connection with the current subject. On the server the TCP accept loop opens the connection before enabling socket reads. |
| Recipient | Each local manager receives the connection object on its internal channel 0. The initiator also retains the identity token and subject. |
| Thread | The peer service thread processes −8. The calling thread can wait separately for the status returned by the local request. |
| Version | MessagingProtocol covers 2–4 except cluster NameService at 2–3. The inherited Peer codec gates tracing at implementation version 4. The connection reference stays local. |
| Outcome | Both call `openInternal`. The acceptor adds the connection to its pending set. The initiator sends type 1 on the new connection and passes its status back to the caller. |
| Failure | The initiator closes on a connect timeout. If an accepted socket stays pending, check for type 1 and admission before expecting `onConnectionOpened`. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) opens a proxy connection and checks the negotiated cache version. It does not stall the accept loop or count pending sockets. |
| Owner | Extend connection maintainers |
| Question | When a client leaves before sending type 1, which callback removes the pending connection? |

## Connection open result

For `OpenConnectionResponse` (0), compare the
[initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[NameService](extend-messages.md#messagingprotocol-name-service) and
[cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
factories. Match the request ID on channel 0 to [type 1](#open-a-peer-connection).

| Check | Evidence |
| --- | --- |
| Source | [TcpAcceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/TcpAcceptor.java) and [TcpInitiator](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/initiator/TcpInitiator.java) supply the TCP codecs. The acceptor inherits the channel check from [Acceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java). The initiator records redirect state before calling [Initiator](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java) to install the result. |
| Initiator | The accepting peer answers the open request with a failure or a pair of connection and peer IDs plus any negotiated protocol versions. |
| Recipient | The initiating peer looks up the original request for the member and subject. The acceptor-side `run` only asserts channel 0. |
| Thread | The peer processes the control response inline. The initiating caller can wait on the returned request status. |
| Version | Peer writes the protocol version map at POF index 6 and tracing at 7 above implementation version 3. Both TCP codecs use index 10 for redirect and 11 for its optional list. Cluster NameService stops at version 3. |
| Outcome | The initiator selects the reported factory versions, fills omissions with local current versions, installs the map and announces the open connection. |
| Failure | Failure closes the connection. On a late success with no matching request the handler returns without installing factories. Check the caller timeout and redirect state. |
| Test | [ClientVersionTrace](../examples/ClientVersionTrace.java) compares negotiated versions. [AbstractLoadBalancerTests.testConnectionLimitExceeded](../../../test/functional/extend/src/main/java/extend/AbstractLoadBalancerTests.java) checks refusal. Neither forces a late successful reply. |
| Owner | Extend connection maintainers |
| Question | Does a redirect racing the connect timeout leave another open attempt pending? |

## Connection ping

On channel 0, `PingRequest` (3) expects `PingResponse` (4). Check the
[initiator](extend-messages.md#messagingprotocol-initiator),
[acceptor](extend-messages.md#messagingprotocol-acceptor),
[NameService](extend-messages.md#messagingprotocol-name-service) and
[cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service)
registries before interpreting the reply.

| Check | Evidence |
| --- | --- |
| Source | [Connection](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java) tracks `PingLastMillis`. [Peer](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java) defines both codecs and checks timeouts. [TcpAcceptor](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/TcpAcceptor.java) extends the request handler. |
| Initiator | `Connection.ping` records the send time before sending and suppresses another request while that time is nonzero. |
| Recipient | The base handler asserts channel 0. For request ID 1 the TCP handler also returns routable addresses if the parent service is a ProxyService. A naming acceptor inherits the handler without guaranteeing that parent. |
| Thread | The peer processes control messages inline. The manager checks outstanding pings during its timeout processing. |
| Version | Both requests and replies use the Peer codecs. Above implementation version 3 they carry tracing at POF index 1 and 6 respectively. The cluster NameService factory stops at 3. |
| Outcome | The shared reply handler resets the outstanding timestamp. Check the request ID separately from message type 3. |
| Failure | A send exception clears the timestamp and returns false. Expiration of a positive ping timeout closes the connection without notifying the other side. |
| Test | [LoadBalancerTests.testPing](../../../test/functional/extend/src/main/java/extend/LoadBalancerTests.java) checks exact bytes on a raw socket. It does not verify the ID 1 address list or timeout handling. |
| Owner | Extend transport maintainers |
| Question | If the response arrives at the timeout boundary, does the manager still see an outstanding ping? |

## Register a service name

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), match
`ServiceRegisterRequest` (47) to `ServiceRegister` (46) before inspecting
[service admission](#service-join-request).

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines `ensureService`, both handlers and both polls. The concrete poll classes in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherit those decisions. |
| Initiator | `Grid.start` registers a new local service on the calling thread. The caller polls the cluster senior for its name and type. |
| Recipient | For an existing name the senior returns 46 directly. For a new one it allocates an ID and, if there are other peers besides the requester, sends them 46 first. |
| Thread | ClusterService threads install directory entries and acknowledge 46 with 48. The senior's propagation poll sends the final 46 to the requester on completion. |
| Version | Type 47 writes UTF name and type. Type 46 precedes those fields with an unsigned 16-bit service ID. |
| Outcome | The original request poll returns the ID. A member can hold the directory entry without running the service. |
| Failure | On a missing result `ensureService` polls again unless the cluster has stopped. An incompatible registered service type raises `IllegalArgumentException`. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks the registration IDs. [JoinTrace](../examples/JoinTrace.java) starts the same service twice on different members without forcing a type conflict. |
| Owner | Cluster membership maintainers |
| Question | If the senior leaves before the last propagation reply, which member already has the new ID? |

## Licensed client count

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), `NewMemberTimestampRequest`
(51) and `NewMemberTimestampResponse` (52) concern a licensed client
limit. For clock synchronization follow [discovery](../protocols/cluster-join.md#discover-the-senior-and-agree-on-time).

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines the calculation, reply and request poll. The concrete poll in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherits `onResponse`. |
| Initiator | The registered request asks for the client limit. No live sender was established in this checkout. Check the originating stack before attributing it to startup. |
| Recipient | The recipient walks the license entries returned by `getWkaMap` and sends 52 to the requesting member. |
| Thread | The receiving ClusterService thread computes the integer. The requester's ClusterService delivers it to the poll. |
| Version | The request inherits the request header. The response reads and writes a single integer through `ExternalizableHelper`. |
| Outcome | The poll records the returned integer. Compare the handler's initial sentinel with a computed count before interpreting a trace. |
| Failure | `onResponse` sets zero if it finds the poll already closed. A zero result alone cannot establish which branch ran. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies the registered implementations and codecs. It does not establish that a running member sends 51. |
| Owner | Cluster membership maintainers |
| Question | Which supported peer still sends this request, and what history establishes its compatibility requirements? |

## Witness confirmation

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), `WitnessRequest` (56)
asks other members to assess a suspect. Follow the
[quorum decision](#quorum-roll-call) separately.

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) implements `verifyMemberLeft` and `WitnessRequest.Poll`. [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) registers the derived poll with the same response and completion logic. |
| Initiator | When witness confirmation is needed, the observer marks the suspect deaf and sends its UUID to selected witnesses. Without witnesses the observer can report its own timeout. |
| Recipient | A witness confirms an absent suspect, or one recently considered dead or slow when the requester looks healthy. It rejects a conflicting identity. |
| Thread | The witness ClusterService thread replies with `Response` (2). The observer's service thread can close the poll on the first confirmation. |
| Version | The request writes the UUID after the inherited request fields. Compare the full identity when a numeric member ID has been reused. |
| Outcome | If the suspect is still present, one confirmation sends it to `onMembersTimedOut`. A witness vote alone cannot establish removal. |
| Failure | Without confirmation, a departed witness causes the deaf flag to be cleared. Otherwise the importance comparison can implicate the observer itself. |
| Test | [QuorumTests.testMemberQuorum](../../../test/functional/quorum/src/main/java/quorum/QuorumTests.java) checks survivor policy during an artificial pause. It does not isolate a particular witness vote or a reused ID. |
| Owner | Cluster liveness maintainers |
| Question | What happens when the only confirming witness leaves before its reply arrives? |

## Quorum roll call

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), `QuorumRollCall` (53)
tests reachability during a [timeout incident](../protocols/liveness.md#follow-confirmation-and-departure).

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines `QuorumControl.doRollCall` and the three poll callbacks. The concrete poll in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherits them. |
| Initiator | Quorum control sets the poll expiry from the presence proof interval, records the pending roll call and sends 53 to the other cluster members. |
| Recipient | Each recipient returns `Acknowledgement` (1). The requesting member checks whether a responding suspect still appears dead. |
| Thread | The ClusterService thread processes `onRollCallResponse` before the base poll records the response. `onRollCallResponded` then attempts a policy decision. |
| Version | The roll call inherits the request codec. The expiry belongs to the local poll. No additional message-specific version field carries it. |
| Outcome | A responsive suspect can leave the convicted set. Completion clears the pending request. During suspected local isolation a response can close the incident. |
| Failure | When disconnection is still disallowed and suspects remain, completion can start another roll call. Inspect the policy and remaining members before inferring packet loss. |
| Test | [QuorumTests.testMemberQuorum](../../../test/functional/quorum/src/main/java/quorum/QuorumTests.java) checks that the survivor policy prevents departure during a pause. It does not assert a particular number of roll calls. |
| Owner | Cluster quorum maintainers |
| Question | Does a late acknowledgment clear a suspect before the next policy evaluation? |

## Suspend or resume a service

In [ClusterService](grid-messages.md#clusterservice) and
[ClusterServiceBase](grid-messages.md#clusterservicebase), `ServiceQuiescenceRequest`
(57) coordinates the cluster decision. Track the senior's relay poll
and its local service continuations separately.

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) defines `doServiceQueiscence`, `ServiceQuiescenceRequest.onReceived` and `proceed`. [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) supplies the concrete poll subclass. |
| Initiator | The caller polls the cluster senior with the relay flag set. The senior forwards the request to its peers with relay cleared. |
| Recipient | Each recipient records suspension in the directory for future starts and notifies each running target via `NotifyServiceQuiescence` (−22). Service ID zero selects all services. |
| Thread | ClusterService counts local completions and the relay poll. The local service threads return through `NotifyResponse` (−20). |
| Version | After the request header the codec writes the numeric service ID and three flags for resume, resume on failover and relay. |
| Outcome | The recipient sends `Response` (2) immediately if there is no work, or when the pending count reaches zero. |
| Failure | If no member responded, the caller retries against the current senior. An unknown service name fails before sending. |
| Test | [ServiceSuspendTests.shouldSuspendServices](../../../test/functional/cache/src/main/java/cache/ServiceSuspendTests.java) checks suspended state before and after each call. It does not force a senior change. |
| Owner | Cluster and service lifecycle maintainers |
| Question | Which continuation remains outstanding when a running target stops during suspension? |

## Resolve a storage ID

`StorageIdRequest` (78) in [PartitionedCache](grid-messages.md#partitionedcache)
and [PagedTopic](grid-messages.md#pagedtopic) can use the same poll and
codec while changing different configuration maps. See
[storage visibility](#confirm-cache-storage) for the later client check.

| Check | Evidence |
| --- | --- |
| Source | [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) implements `ensureCache`, `destroyCache` and `StorageIdRequest.Poll`. [PagedTopic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) overrides the receive handler and calls its superclass first. |
| Initiator | A missing binary map initiates a local create request. Destroy targets the service senior. Other callers can request IDs without creating a binary map. |
| Recipient | For unknown names a non-senior forwards a create to the service senior. The senior creates cache configuration. For topics the senior also creates or removes topic metadata based on the underlying cache names. |
| Thread | The service thread handles the request. On a forwarded create the intermediate poll can build local maps and return the saved response to the original caller. |
| Version | The shared codec carries cache names and action. A packed count and long IDs are gated at 12.2.1.1.0. Check tracing after the optional IDs. |
| Outcome | Create returns cache IDs through `Response` (2). Destroy removes cache configuration. The topic handler additionally calls `PagedTopicConfigMap.removeTopic` on destroy. |
| Failure | A forwarded create with no result can retry against the current senior while the service is running. Compare the cache and topic maps independently. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) checks dispatch and poll identity. [JoinTrace](../examples/JoinTrace.java) exercises cache access without interrupting ID allocation or checking topic metadata. |
| Owner | Cache storage and topic maintainers |
| Question | Does senior loss during forwarded creation leave one configuration map ahead of the other? |

## Shared and member configuration

Identify the map before diagnosing a missing update. `ConfigUpdate` (−18) changes a coordinated map. `MemberConfigUpdate` (−3) changes one member's entry.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) defines both codecs. Compare [PagedTopic.ConfigUpdate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) with [PartitionedService.MemberConfigUpdate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java). |
| Initiator | After accepting a `ConfigRequest`, the coordinator posts −18 to update members except the requester. The local member configuration listener sends −3 to other service members. |
| Recipient | Grid checks the map coordinator and welcome state before applying −18. PagedTopic also runs a post-processing pass for a welcomed sender. For −3, use the sender's ID to find its configuration. |
| Thread | Each receiver updates its view on the service thread. Pending requests for a key can suppress remote changes to that key. |
| Version | Both negative IDs travel between members. Type −18 carries map type, remove flag, count and key/value pairs. Type −3 carries the key and value before the remove flag. Use the respective map and service readers. |
| Outcome | PartitionedCache and PagedTopic also inspect `ownership-enabled` on −3. A newly enabled owner can trigger distribution and persistence membership callbacks. |
| Failure | Grid can defer −18 from a surviving noncoordinator or ignore a departed sender. In PagedTopic follow the override after the base method returns before deciding that the update was ignored. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) compares dispatch and codecs. It does not race a coordinator change with a pending key. |
| Owner | Service configuration and topic maintainers |
| Question | Can an update from a former coordinator run in the topic override while the base handler has deferred it? |

## Membership notifications

Decode `MemberJoined` (4) in its service. A departed cluster member also generates local `NotifyMemberLeft` (−6) work.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) implements both cluster handlers. [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) supplies the service member notification. Inspect the concrete [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) registry before setting a breakpoint. |
| Initiator | Cluster admission announces a new member. After service startup, `Grid.notifyServiceJoined` separately posts 4 to service peers. ClusterService fans out −6 when handling a departure. |
| Recipient | ClusterService calls `ensureMember`. Other Grid registries resolve the member ID in the service member set and call `onNotifyServiceJoined`. Only the cluster registrations specialize the −6 receiver. |
| Thread | ClusterService sends −6 locally to each running service. Follow the receiving service thread and then the event dispatcher for callbacks. |
| Version | The cluster codec adds an externalized member, TCP ring port and UTF service version to the inherited member ID. The ordinary Grid form reads the ID alone. Type −6 stays local. |
| Outcome | The ClusterService handler for −6 calls `closePolls` for the departed member. Other registrations inherit the empty `Message.onReceived` step. |
| Failure | An outstanding service poll needs its own departure processing. Seeing −6 in that service's registry does not establish that the poll closed. |
| Test | [JoinTrace](../examples/JoinTrace.java) observes both membership views during join and departure. It does not count notifications or prove their order. |
| Owner | Cluster membership maintainers |
| Question | Which service poll still lists the member after the cluster has processed its departure? |

## Local service admission and replies

For `NotifyServiceJoining` (−10) and `NotifyResponse` (−20), identify the service that owns the local poll before following [cluster approval](#service-admission-polls).

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) installs a continuation. [Grid.NotifyServiceJoining](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) validates membership. [SimpleCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) adds `doWelcome` after the base handler. |
| Initiator | ClusterService asks a running local service to validate the prospective member. The request carries the member, configuration and permission information. |
| Recipient | The service posts a −20 to its request poll. The poll can then send a separate −20 to ClusterService, whose override calls `proceed` on the saved continuation. |
| Thread | The target service thread handles −10 and its poll. The ClusterService thread resumes the cluster-level decision. The ordinary −20 inherits the empty receive method and lets the poll handle the result. |
| Version | These are local component references. Inspect the remote member's version on `ServiceJoining` (43), outside this local exchange. |
| Outcome | Validation can return permission data or a rejection. SimpleCache also invokes its own welcome path. A −20 can carry a quiescence result as well. |
| Failure | A member still present during departure can yield a retryable rejection. Check the action policy and security response for an exception before retrying. |
| Test | [AdmissionTrace](../examples/AdmissionTrace.java) stalls the cache service while the cluster senior changes. It exercises retry without injecting a security denial. |
| Owner | Grid and cluster membership maintainers |
| Question | Which pending continuation can still run after the requesting member leaves? |

## Local service departure

Use `NotifyServiceLeaving` (−11) to distinguish a member preparing to leave from one already removed.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [ClusterService.onServiceLeaving](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) sends the local notification. [Grid](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) changes membership state. [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) adds ownership handling. |
| Initiator | ClusterService finds the local service by nonzero service ID and checks that it has a service member set. |
| Recipient | Grid marks the specified member as leaving and dispatches a leaving event. PartitionedCache and PagedTopic also call `onNotifyServiceLeaving` on their service. |
| Thread | The receiving service thread updates membership. A listener can observe the event later on the dispatcher. |
| Version | The local message holds a member reference. Inspect the registration for the target service, even when the class appears in a cluster registry. |
| Outcome | If the service accepts clients and both members participate in ownership, distribution and persistence receive a leaving notification. |
| Failure | An abrupt loss may preclude advance notice. Trace the separate service-left path and pending polls before assuming a transfer completed. |
| Test | [LostReplyTrace](../examples/LostReplyTrace.java) compares graceful transfer with a crash. It checks the transfer commit independently of the leaving event. |
| Owner | Grid and partition distribution maintainers |
| Question | Which partitions still lack a replacement backup if the member stops during transfer? |

## Local quiescence

After a [cluster suspend request](#suspend-or-resume-a-service), follow `NotifyServiceQuiescence` (−22) on the target service.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid.NotifyServiceQuiescence](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) defines the receiver and poll completion. [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) supplies separate ClusterService and TransportService poll subclasses that inherit completion. |
| Initiator | ClusterService passes the resume and resume-on-failover flags to the local service and can attach a continuation message. |
| Recipient | The target calls `onNotifyServiceQuiescence`. Inspect client admission and `isSuspendedFully` before expecting a reply. |
| Thread | The service thread handles the request and poll. Completion sends the result to the continuation's service if a continuation was supplied. |
| Version | Local dispatch uses object references. The concrete poll class varies by registry even when its inherited completion code is identical. |
| Outcome | Suspension replies immediately if the service is already fully suspended or has yet to accept clients. Otherwise the service can retain the reply until work drains. |
| Failure | Resume also releases retained responses. Inspect `getPendingQuiescenceResponses` and outstanding operations when the cluster caller waits. |
| Test | [ServiceSuspendTests](../../../test/functional/cache/src/main/java/cache/ServiceSuspendTests.java) checks suspension and resumption. It does not hold a specific operation across both calls. |
| Owner | Service lifecycle maintainers |
| Question | Does resume release every retained continuation when a member leaves during suspension? |

## Grid ping completion

Grid `PingRequest` (3) answers a different question from a [connection ping](#connection-ping). Follow the responding member set.

Registries · [ClusterService](grid-messages.md#clusterservice) ·
[ClusterServiceBase](grid-messages.md#clusterservicebase) ·
[InvocationService](grid-messages.md#invocationservice) ·
[Optimistic](grid-messages.md#optimistic) ·
[PagedTopic](grid-messages.md#pagedtopic) ·
[PartitionedCache](grid-messages.md#partitionedcache) ·
[ProxyService](grid-messages.md#proxyservice) ·
[ReplicatedCache](grid-messages.md#replicatedcache) ·
[SimpleCache](grid-messages.md#simplecache) ·
[TransportService](grid-messages.md#transportservice)

| Check | Evidence |
| --- | --- |
| Source | [Grid.sendPingRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) posts the request. The ClusterService and TransportService subclasses in [Cluster](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) inherit the receiver and poll completion. |
| Initiator | The service posts to a single member and retains a local continuation. The backup path can use a ping to order work relative to the originator. |
| Recipient | The receiving service constructs its registered `Response`, calls `respondTo` and posts it to the requester. |
| Thread | The service handles the request. Poll completion calls the continuation, when present, with the result of checking the responded set. |
| Version | The request inherits the Grid request codec. The local continuation stays with the caller. Use the service ID to identify the concrete poll. |
| Outcome | A nonempty responded set yields true. This establishes a response to this poll, without proving a separate write was applied. |
| Failure | A departure can complete the poll with an empty set and false. Check the recipient and poll state separately from transport receipts. |
| Test | [GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java) verifies the poll class bindings. It does not exercise a departure during a ping. |
| Owner | Grid transport maintainers |
| Question | Which backup work remains deferred after a false continuation result? |

## Route a gRPC cache operation

A valid stream rejects a cache request. Reconstruct the
[ensure exchange](../protocols/grpc.md#trace-an-ensure-and-put) on that stream.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheClientChannel_V1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java), [ProxyServiceChannel](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) and [NamedCacheProxyProtocol.onRequestInternal](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java). |
| Initiator | The channel sends `NamedCacheRequest` with type (1), optional cache ID (2) and optional inner `Any` (3). `EnsureCache` (1) carries `EnsureCacheRequest.cache` (1). |
| Recipient | The proxy allocates a nonzero ID, binds the cache proxy, channel stub and deactivation listener and records the handle. Other operations resolve that handle before dispatch. |
| Thread | The proxy runs inline or on its executor. Ensure holds the protocol lock through registration and the reply. |
| Version | [CacheService](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/NamedCacheProtocol.java) negotiates 1–4. The enum uses 1–32 for operations. `Unknown` (0) and unrecognized numbers fail. Continuous aggregation (29) requires at least version 2, ordered query pages (30) at least 3 and capability requests (31–32) at least 4. |
| Outcome | Ensure sends the cache ID then completion. `Clear` (3) and `Truncate` (28) change contents. `Destroy` (7) removes the proxy and retires its ID. |
| Failure | Zero, destroyed and missing IDs can fail a later request. A new stream needs its own ensure. A dispatch exception can end just the affected request. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks a missing ID, destruction and truncation. [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) checks operation numbers. |
| Owner | gRPC cache maintainers |
| Question | Was the handle issued on this stream and still registered when dispatch began? |

## Check a gRPC cache capability

A proxy accepts a version 4 stream while storage owners are upgrading.
Before a bulk write with expiry, check support on the ensured cache.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol.onRequestInternal](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java) invokes [CacheCapabilities](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/CacheCapabilities.java) on the cache channel. |
| Initiator | Send `CacheCapabilities` (31) with a `CacheCapabilitiesRequest` listing 1 to 32 distinct, nonzero operation IDs. Use 1 for ordered query pages, 2 for bulk put with expiry, 3 for put-if-absent with expiry, 4 for maintained aggregation and 5 for managed triggers. |
| Recipient | The proxy checks the service, partition coverage and each primary owner's advertised support. The read-only probe does not access cache entries. |
| Thread | The proxy samples the route during discovery. On `ExecuteGuarded` (32) it validates the operation, payload and guard against current evidence before invoking the original handler. |
| Version | Both requests require CacheService 4. On versions 1–3 the requests fail and the stream remains usable. Keep existing deployment checks. |
| Outcome | Match one `CacheCapabilitiesResponse` and a clean completion to the request. Check the cache ID and one `CacheCapability` per requested ID in order. Only `SUPPORTED` supplies a 16-byte guard. Send it with the operation ID and original payload in `GuardedCacheRequest` on that cache and stream. The handler preserves the operation's reply format. |
| Failure | `UNKNOWN` indicates incomplete evidence, `UNSUPPORTED` indicates an explicit incompatibility and `UNAVAILABLE` indicates a temporary condition. Managed triggers are unsupported. A stale guard fails before dispatch. Obtain a fresh result after a reconnect, ownership change or truncate. A lost reply after dispatch leaves the outcome uncertain. Never replay that write automatically. |
| Test | [CacheCapabilitiesTest](../../../coherence-grpc-proxy-common/src/test/java/com/oracle/coherence/grpc/proxy/common/cache/CacheCapabilitiesTest.java) checks guard isolation. [NamedCacheProxyProtocolIT.shouldInvalidateGuardsDuringRollingOwnershipChanges](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks ownership changes and recovery. |
| Owner | gRPC cache maintainers |
| Question | Did this stream receive a complete result for the same cache and operation before the route changed? |

## Correlate a gRPC cache reply

Two operations share a cache and one result has cache ID zero.
Use the outer ID to find the waiting observer.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol.response and CacheListener](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java), [BaseProxyProtocol.complete](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java) and [GrpcConnectionV1.onNext](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java). |
| Initiator | Operation handlers write to the request observer. The cache listener and channel stub use the event observer. |
| Recipient | The forwarding observer preserves the request ID for results. Outer zero routes unsolicited messages through client listeners that filter by cache ID. |
| Thread | A response callback delivers each value. An outer completion or request error releases that operation. See [stream cancellation](#grpc-stream-cancellation). |
| Version | In versions 1–4 `NamedCacheResponse` carries cache ID (1), response type (2) and optional `Any` (3). Types are `Message` (0), `MapEvent` (1), `Destroyed` (2) and `Truncated` (3). |
| Outcome | The two-argument `response(int, Any)` leaves the ID at zero. The one-argument builder sets it. Lifecycle notifications carry the affected cache ID and no value. |
| Failure | A missing inner ID on an ordinary result does not identify an event. If an event fails to reach a listener, inspect the outer ID and the listener's resource predicate. |
| Test | [GrpcAggregateTrace](../examples/GrpcAggregateTrace.java) compares inner IDs. [NamedCacheProxyProtocolIT.shouldReceiveTruncateEvent](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks deactivation. |
| Owner | gRPC cache maintainers |
| Question | Which response builder ran and which observer should consume this message? |

## Select a gRPC aggregation target

A caller expects a scalar but receives a key/value pair. Inspect the
[selector and result type](../protocols/grpc.md#compare-aggregation-replies).

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheClientChannel_V1.aggregate and invoke](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java), [NamedCacheProxyProtocol.onAggregate and onInvoke](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java) and [BaseProxyProtocol](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java). |
| Initiator | `Aggregate` (2) and `Invoke` (13) carry `ExecuteRequest` with serialized agent (1) and optional `KeysOrFilter` (3). Its oneof chooses key (1), key collection (2) or filter (3). |
| Recipient | The handler checks admission for the aggregator or processor and any filter. Without a selector it aggregates the cache or invokes with an always filter. A present empty key collection explicitly selects no keys. |
| Thread | The proxy waits for the cache call. For multi-key invoke it iterates the returned map. A forwarding client can see entries before completion. |
| Version | Versions 1–4 support these operations. The Java aggregate overloads send a key collection or filter. The handler also supports a single key. |
| Outcome | Single-key dispatch returns `BinaryKeyAndValue`. Other aggregations return one `BytesValue` even for a map result. Bulk invocation sends one pair per result, then completion. |
| Failure | A missing processor can fail before execution. After a partial reply or [stream loss](#grpc-stream-cancellation), check for applied processor effects before repeating the call. |
| Test | [GrpcAggregateTrace](../examples/GrpcAggregateTrace.java) checks both key selectors. [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) exercises filter, key and unscoped aggregation and missing processors. |
| Owner | gRPC cache maintainers |
| Question | Which oneof case selected the result shape and which callback ended the request? |

## Manage a continuous gRPC aggregate

An ordinary aggregate succeeds while registration fails. Inspect
the negotiated CacheService version in the init reply.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheClientChannel_V1.continuousAggregation](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) and [NamedCacheProxyProtocol.onContinuousAggregation](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java). |
| Initiator | `ContinuousAggregation` (29) carries operation (1), filter bytes (2) and aggregator bytes (3). |
| Recipient | The proxy requires a streaming aggregator, checks filter and aggregator admission and builds the definition for the cache. |
| Thread | The dispatch thread waits for register, remove or query. Registration finishes its own request. |
| Version | Version 2 or later is required. The Java client checks before polling and the proxy checks before unpacking the payload. The protobuf package stays at v1. |
| Outcome | `Register` (1) and `Remove` (2) send completion alone. `Query` (3) sends the aggregate as bytes followed by completion. |
| Failure | Version 1 rejects the operation. `Unknown` (0), an unrecognized operation or the wrong aggregator type also fails. Check backing cache support separately. |
| Test | [GrpcAggregateTrace](../examples/GrpcAggregateTrace.java) checks the version 1 rejection. [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) verifies the enum. Neither exercises a live definition. |
| Owner | gRPC cache maintainers |
| Question | Did an earlier register complete for the same definition on a supporting service? |

## Decode gRPC cache reads

A bulk read returns fewer pairs than requested. Compare the actual
keys with the selected set and check the terminal callback.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol.onGet and onGetAll](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java), [NamedCacheClientChannel_V1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) and [BinaryHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/BinaryHelper.java). |
| Initiator | `Get` (10) supplies one binary key. `GetAll` (11) carries `CollectionOfBytesValues.values` (1). `ContainsEntry` (4) sends a `BinaryKeyAndValue` with key (1) and value (2). |
| Recipient | A compatible get reads through the proxy. For different serializers the proxy converts the key and value around a pass-through processor. Bulk get iterates the result map. |
| Thread | The server sends each pair before completion. The Java get-all observer buffers responses until the request completes. |
| Version | Versions 1–4 use `OptionalValue.present` (1) and `value` (2) for get. Queue reads also use this wrapper. `ContainsKey` (5) and `ContainsValue` (6) accept single byte wrappers. |
| Outcome | Inspect presence before decoding a value. Bulk reads return matching entries. Containment, `IsEmpty` (8) and `IsReady` (9) return booleans and `Size` (27) returns an integer. |
| Failure | A missing key can produce no pair. A terminal error after some pairs leaves the caller without a complete result. Check the outer ID. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks absent keys, empty collections and partial matches. [GrpcAggregateTrace](../examples/GrpcAggregateTrace.java) counts two matching entries. |
| Owner | gRPC cache maintainers |
| Question | Did the server omit an absent key or did the stream end before completion? |

## Interpret gRPC cache writes

A write returned an empty value or the caller timed out.
Identify the operation before retrying it.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheClientChannel_V1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) and [NamedCacheProxyProtocol.onPut through onReplaceMapping](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java). |
| Initiator | `Put` (17) and `PutIfAbsent` (19) send `PutRequest` with key (1), value (2) and optional TTL (3). `PutAll` (18) sends repeated entries (1) and an optional TTL (2). |
| Recipient | Put uses the supplied expiry or the cache default. Put-if-absent uses the default path even though the schema shares the TTL field. Put-all collapses duplicate keys in a map. |
| Thread | Bulk writes use `putAll` for default expiry or join the asynchronous TTL operation. Empty batches complete directly. |
| Version | In versions 1–4 `Remove` (23) uses key bytes. `RemoveMapping` (24) and `Replace` (25) use a pair. `ReplaceMapping` (26) supplies key (1), expected value (2) and replacement (3). |
| Outcome | Ordinary single-key changes return the previous value as bytes. The conditional remove and compare-and-replace return booleans. Bulk put returns only completion. |
| Failure | A false comparison completes normally. Losing the stream after dispatch can hide a completed write. Repeating a put can reset expiry or change the previous value returned. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) covers expiry, empty batches and matching and nonmatching replacement values. |
| Owner | gRPC cache maintainers |
| Question | Did the proxy reject the write, return a false condition or lose the reply after mutation? |

## Trace a gRPC query or page

The first result looks like opaque bytes. Check whether the caller
asked for a page or a filtered query.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java), [BaseProxyProtocol](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java) and [NamedCacheClientChannel_V1.PageResultObserver](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java). |
| Initiator | `QueryEntries` (20), `QueryKeys` (21) and `QueryValues` (22) take `QueryRequest` with optional filter (1) and comparator (2). `Index` (12) supplies add (1), extractor (2), sorted (3) and comparator (4). |
| Recipient | Queries default to an always filter. Entry and value handlers can sort. The key path only uses the filter. Index admission checks the extractor on both paths and comparator on add. |
| Thread | The handler iterates the cache result and completes the observer. Page requests run an [Extend query](#resume-a-cache-query) locally and can skip empty batches with a continuation. |
| Version | Versions 1–4 use `PageOfEntries` (15) and `PageOfKeys` (16) with a byte cookie. The proxy sends the next cookie first, even on the final page. |
| Outcome | Entry results are pairs, keys and values are byte wrappers. Index changes finish without a value. Consume the final page even when its leading cookie is empty. |
| Failure | Check admission before blaming a missing index. If a page ends in error, advancing to its next cookie can lose undelivered entries. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks sorted index creation, key selection and value ordering. Exercise interrupted pages separately. |
| Owner | gRPC query maintainers |
| Question | Did the client mistake the cookie for data or advance it before successful completion? |

## Traverse ordered gRPC query pages

Keep the page rows provisional until the matching successful completion.
A continuation resumes the ordering on the same connection; it is not a
snapshot or a reconnect token.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol.onQueryPage](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java) dispatches the request through [QueryPageRegistry](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/QueryPageRegistry.java). |
| Initiator | `QueryPage` (30) carries `QueryPageRequest` with exactly one operation: open (1), continuation (2), or releaseQueryId (3). `QueryPageDefinition` fixes a 16-byte query ID, optional filter and comparator, ordering target, direction, row and byte limits, and per-fetch timeout. |
| Recipient | The registry binds the query to its connection, cache ID and cache incarnation. `OrderingTarget` selects Key (1), Value (2), or Entry (3); UnknownTarget (0) is invalid. Key and value ordering default to null-first natural ordering; entry ordering requires a comparator. Equal comparisons use ascending stored key binary identity, even for descending pages. |
| Thread | Selection runs outside the registry monitor. The registry commits a complete staged page only after rechecking query state, so release or cache invalidation can discard an in-flight result. |
| Version | CacheService versions 3–4 admit operation 30. Versions 1–2 retain the existing query and byte-cookie page operations and reject ordered query pages. |
| Outcome | Open and continuation return one `QueryPageResponse` followed by successful completion. It contains the query ID, ordinal, entries, continuation, end flag, limits and fixed expiry. The latest completed fetch can be replayed until its next token is used, the query is released, or it expires. Release completes without a page. |
| Failure | Changed open controls, stale or foreign continuations, invalid limits and invalidated cache incarnations fail. A selection failure does not advance the page. Concurrent data changes can cause misses or revisits; reconnect and failover do not resume a query. Never advance using a response that did not complete successfully. |
| Test | [QueryPageRegistryTest](../../../coherence-grpc-proxy-common/src/test/java/com/oracle/coherence/grpc/proxy/common/cache/QueryPageRegistryTest.java) covers replay, fixed expiry, release, invalidation and failed selection. [NamedCacheProxyProtocolIT.shouldTraverseOrderedQueryPagesAndReplay](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks page ordering, limits, replay and serialized null values. |
| Owner | gRPC query maintainers |
| Question | Is this the latest completed page on the same connection and cache incarnation, or has the query advanced, expired or been invalidated? |

## Register a gRPC cache listener

An add completed but no matching update arrives. Inspect the selector
and the channel that owns the registration.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheClientChannel_V1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) and [NamedCacheProxyProtocol.onMapListener](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java). |
| Initiator | `MapListener` (14) carries subscribe (1), `KeyOrFilter` (2), filter ID (3), lite (4), synchronous (5), priming (6) and trigger bytes (7). |
| Recipient | The key arm (1) builds a listener key request. Otherwise the handler builds a filter request, unpacks the filter arm (2) when present and converts keys for an in-key-set filter. |
| Thread | The handler runs the corresponding Extend request on the proxy channel. Later [events](#decode-a-grpc-cache-event) use the stream's event observer. |
| Version | Versions 1–4 copy lite and priming. The filter builder also sets the filter ID and trigger. Neither builder here copies the synchronous flag. |
| Outcome | A successful completion acknowledges the listener operation. Match the filter ID and resource on delivery. A priming event can arrive during registration. |
| Failure | Check the underlying request failure and whether the channel survived. After reconnect, a new handle needs its own listener state. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) exercises priming for present and absent keys and a filter. |
| Owner | gRPC listener maintainers |
| Question | Which fields made it into the underlying listener request? |

## Decode a gRPC cache event

An event arrived without values. Inspect the event flags before
treating it as an ordinary update.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [NamedCacheProxyProtocol.ChannelStub.send](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java), [GrpcConnectionV1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java) and [NamedCacheClientChannel_V1.EventObserver](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java). |
| Initiator | The proxy converts an Extend event into `MapEventMessage` with event ID (1), key (2), new value (3), old value (4), transformation state (5) and filter IDs (6). |
| Recipient | The client matches the cache ID and dispatches the event to its listener support. Destroyed and truncated responses have separate callbacks. |
| Thread | The stream event observer handles this unsolicited message independently of request completion. |
| Version | In versions 1–4 the state is `NON_TRANSFORMABLE` (0), `TRANSFORMABLE` (1) or `TRANSFORMED` (2). Tags 7–10 carry synthetic, priming, expired and version-update flags. |
| Outcome | The proxy identifies a version update by a synthetic priming update with null key and both values null. Check the wire flags directly. This Java dispatch call passes synthetic, priming and transformation state but omits expired and version-update. |
| Failure | Unknown transformation numbers can fail conversion. A listener seeing no value may have requested lite delivery. |
| Test | [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) checks priming delivery and truncation. [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) checks the state numbers. |
| Owner | gRPC listener maintainers |
| Question | Which flags were encoded and which did the client forward to its dispatcher? |

## Read gRPC topic collections

A group list or channel set appears incomplete. Check whether
the adapter filters names or normalizes the collection.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java), [GrpcRemoteTopicService](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java), [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) and [MessageHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/MessageHelper.java). |
| Initiator | `GetSubscriberGroups` sends a topic name. `GetOwnedChannels` uses the subscriber handle. `GetSubscriberHeads` can send a channel selection. |
| Recipient | The group adapter retains durable group names. The subscriber adapter converts channel numbers between Java integers and the protobuf list. |
| Thread | The Java service joins the group lookup. The connector waits with its request timeout for the owned set. |
| Version | The v1 common wrappers `CollectionOfStringValues` and `CollectionOfInt32` each use repeated values at field 1. The operation determines the element type. |
| Outcome | The client builds named group IDs in a set and owned channels in a sorted set. A group list omits anonymous subscribers. |
| Failure | An interrupted or timed-out ownership lookup cancels the local future. An empty list from a successful call has a different meaning. |
| Test | [TopicSubscriberProxyIT.shouldEnsureSubscriberInGroup](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/TopicSubscriberProxyIT.java) checks group creation. [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) checks the wrapper types. Neither establishes the assignment after a transfer. |
| Owner | gRPC topic maintainers |
| Question | Was this a list of durable names, a current assignment or the caller's channel selection? |

## Identify the gRPC long collection

The [common schema](../../../coherence-grpc/src/main/proto/common_messages_v1.proto)
declares a collection of longs. Check for a sender before inferring
where it appears in a trace.

[Catalog](grpc-messages.md) · [Cache payloads](grpc-messages.md#cache_service_messages_v1proto) · [Common values](grpc-messages.md#common_messages_v1proto)

| Check | Evidence |
| --- | --- |
| Source | [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) indexes the descriptor. Compare [NamedCacheProxyProtocol.ChannelStub](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java) and [MessageHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/MessageHelper.java) for the actual event and channel representations. |
| Initiator | No Coherence client in the inspected Java sources constructs `CollectionOfInt64` for an operation. The descriptor is independently addressable. |
| Recipient | No dispatch branch in the inspected proxy modules unpacks this wrapper. Filter IDs are repeated int64 fields directly on the event. |
| Thread | The declaration alone creates no dispatch work, wait or observer. |
| Version | The v1 common message declares repeated `int64 values` at tag 1. An empty collection has no elements. |
| Outcome | The generated type is available for serialization. The current Java paths use a different wrapper for topic channel numbers. |
| Failure | A matching scalar width cannot identify an `Any` payload. Check its type URL and the receiving operation before unpacking. |
| Test | [GrpcMessageCatalogTest.shouldMatchCheckedInCatalog](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) checks the compiled declaration. It cannot prove that a third-party peer uses it. |
| Owner | gRPC schema maintainers |
| Question | Has a new operation started packing or unpacking this wrapper since the catalog was checked? |

## Ensure a gRPC queue

When the same queue name returns an existing ID or fails with a type
error, compare the requested type with the handle already bound to that
name on this stream. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [NamedQueueProxyProtocol.initInternal and onEnsureQueue](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/concurrent/queue/NamedQueueProxyProtocol.java) select the session and create or reuse the queue. |
| Initiator | The client sends `EnsureQueue` (3) with no resource ID. The inner `Any` holds `EnsureQueueRequest`, with the queue name in field 1 and type in field 2. |
| Recipient | The queue protocol keeps name-to-ID and ID-to-handle mappings on the stream. System scope selects the Concurrent session and maps queue names to backing cache names. Other scopes use a cache factory session for the requested scope. |
| Thread | The request runs on the proxy executor when asynchronous dispatch is configured and inline otherwise. `onEnsureQueue` holds the protocol lock while checking the name, registering the handle, and sending the response. |
| Version | `QueueService` advertises current and minimum version 1. `NamedQueueType` is `Queue` (0, also the default), `Deque` (1) or `PagedQueue` (3). |
| Outcome | A new handle gets a nonzero ID. A compatible repeat ensure returns the same ID. A repeat request for `Queue` accepts any existing queue type. The reply carries the ID in `NamedQueueResponse` with no inner payload and then sends outer `Complete`. |
| Failure | Requesting `Deque` or `PagedQueue` for a different existing type throws, as does an unrecognized type. A different stream has its own mappings and needs its own ensure exchange. |
| Test | [NamedQueueProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedQueueProxyProtocolIT.java) checks ID reuse, rejects a deque request after a plain queue and accepts a plain queue request after a deque. `shouldEnsureConcurrentQueue` checks backing cache creation. |
| Owner | gRPC protocol maintainers |
| Question | After a Concurrent queue is destroyed, does an ensure using its original name on the same stream allocate a usable ID? |

## Dispatch a gRPC queue request

A request with a valid outer ID can still fail when the proxy resolves
the queue. Use the queue ID returned by ensure, then check the request
enum and the packed message type. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [ProxyServiceChannel.onNext](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) unpacks `NamedQueueRequest`. [NamedQueueProxyProtocol.onRequestInternal, assertQueue and assertDeque](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/concurrent/queue/NamedQueueProxyProtocol.java) dispatch and check the handle. |
| Initiator | The sender packs `NamedQueueRequest` in the outer message. Fields 1, 2 and 3 carry `type`, optional `queueId` and an optional inner `Any`. Use `EnsureQueueRequest` for ensure, `BytesValue` for ordinary offers and `OfferRequest` for extended offers. The other operations read only the queue ID. |
| Recipient | `EnsureQueue` (3) takes the name path. For a nonzero ID, the switch routes `Clear` (1), `Destroy` (2), `IsEmpty` (4), `IsReady` (5), `OfferTail` (6), `OfferHead` (7), `PollHead` (8), `PeekHead` (9), `PollTail` (10), `PeekTail` (11), `Size` (12), `ExtendedOfferTail` (13) and `ExtendedOfferHead` (14) to their corresponding handlers. |
| Thread | [BaseProxyProtocol.onRequest](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java) enters the initialized subject and the container context when present. The handler calls the queue API from that dispatch. |
| Version | All listed operations are dispatched at negotiated version 1 in this checkout. The schema requires preserving assigned enum numbers and raising the current protocol version when adding a new request. |
| Outcome | Head reads call `poll` or `peek`. Tail reads call `pollLast` or `peekLast` on a deque. All four return `OptionalValue` with `present=false` for an empty queue. `IsEmpty` and `IsReady` return `BoolValue`. `Size` returns `Int32Value`. `Clear` and `Destroy` send only request completion. `Destroy` records the ID as destroyed even if no handle was present. |
| Failure | For operations other than ensure, ID zero fails before the switch. With a nonzero ID, `Unknown` (0) and unrecognized enum numbers fail in the switch. A handler that calls `assertQueue` rejects absent and destroyed IDs. Head offers and tail polls or peeks also require a deque. Dispatch failures take the outer per-request error path. |
| Test | [NamedQueueProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedQueueProxyProtocolIT.java) checks a zero-ID failure, poll and peek results on empty and populated queues, and the replies or queue state after clear, readiness and size operations. |
| Owner | gRPC protocol maintainers |
| Question | Which error envelope does an unrecognized enum number produce with a valid queue ID, and can a following request still complete on the stream? |

## Read a gRPC queue response

A destroy notification and a completion can arrive on the same stream.
Use the outer ID to find the operation and the inner queue ID to find the
affected handle. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [NamedQueueProxyProtocol.response and QueueCacheListener](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/concurrent/queue/NamedQueueProxyProtocol.java) build results and notifications. [ProxyServiceChannel.ForwardingStreamObserver](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) wraps them. |
| Initiator | A queue handler sends its operation result to the request observer. The backing map's deactivation listener sends truncate and destroy notifications through the event observer. |
| Recipient | Results use the request's outer ID. The [event observer](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseCacheServiceProxyProtocol.java) uses outer ID zero, with the affected ID in the inner response. The client can route the two cases independently. |
| Thread | Operation results are forwarded during request dispatch. Lifecycle notifications are forwarded from the backing map listener callback. |
| Version | `NamedQueueResponse` uses field 1 for `queueId`, field 2 for type and field 3 for the optional payload. The enum declares `Message` (0), `QueueEvent` (1), `Destroyed` (2) and `Truncated` (3). |
| Outcome | The proxy sends `Message` for results and uses the outer `Complete` to finish a request. The listener sends `Destroyed` on delete or `Truncated` on update, with no inner payload. `QueueEvent` is declared in the schema and has no emitter in this queue protocol. |
| Failure | A thrown operation error is sent as an outer `ErrorMessage` for that request. A lifecycle notification carries the affected handle's ID and leaves request completion to the request observer. |
| Test | [NamedQueueProxyProtocolIT.shouldDestroyQueue](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedQueueProxyProtocolIT.java) checks that the queue is destroyed and the observer sees a `Destroyed` response with the ensured queue ID. |
| Owner | gRPC protocol maintainers |
| Question | When another stream destroys the backing queue, which event and which error appear on the original stream's next request? |

## Interpret a gRPC queue offer

If an offer fails or an inserted element disappears, inspect the offer
result and the time to live. Follow [the queue offer
trace](../protocols/grpc.md#check-a-queue-offer) to correlate the request,
reply and queue state. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [NamedQueueProxyProtocol offer handlers](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/concurrent/queue/NamedQueueProxyProtocol.java) unpack the request and map the insertion result. [NamedQueue](../../../coherence-core/src/main/java/com/tangosol/net/NamedQueue.java) and [NamedDeque](../../../coherence-core/src/main/java/com/tangosol/net/NamedDeque.java) define the insertion return value. |
| Initiator | `OfferTail` (6) and `OfferHead` (7) carry serialized bytes in `BytesValue` and use default expiry. `ExtendedOfferTail` (13) and `ExtendedOfferHead` (14) carry `OfferRequest`, with bytes in field 1 and the millisecond TTL in field 2. |
| Recipient | The proxy calls `append` for a tail offer or `prepend` on a deque for a head offer. A handle with a serializer converter translates the value to the backing map's format before insertion. |
| Thread | The proxy handler calls the queue synchronously on the dispatch thread. It builds the reply after the queue API returns. |
| Version | Both forms are handled by `QueueService` version 1 here. `OfferRequest.ttl` defaults to zero for the queue default. Minus one means no expiry, and the proxy clamps any smaller value to minus one. |
| Outcome | `QueueOfferResult` carries `succeeded` in field 1 and the returned 64-bit `index` in field 2. For `Long.MIN_VALUE`, the proxy sets `succeeded=false` and sends the result followed by `Complete`. Any other returned index sets `succeeded=true`. |
| Failure | An invalid payload, invalid handle or exception from the queue produces a per-request error. If the stream closes after insertion but before the reply, the caller needs queue evidence to determine the effect of a retry. |
| Test | [NamedQueueProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedQueueProxyProtocolIT.java) checks success and insertion order for ordinary head and tail offers. Its extended offer cases check that a finite TTL expires and a no-expiry entry remains. |
| Owner | gRPC protocol maintainers |
| Question | When a full queue returns `Long.MIN_VALUE`, does the client report the unsuccessful result and keep the stream available for a later offer? |

## gRPC topic routing

A reply reaches the wrong listener. Match the stream and outer request ID first, then the resource ID inside the topic envelope. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [TopicServiceGrpcConnection](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/TopicServiceGrpcConnection.java) builds requests. [NamedTopicProxyProtocol](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/topic/NamedTopicProxyProtocol.java) uses [BaseExtendProxyProtocol.onRequestInternal](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseExtendProxyProtocol.java) to select [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java) or [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). |
| Initiator | The client sends a `TopicServiceRequest` with `TopicServiceRequestType` in field 1, optional `proxyId` in 2 and an optional `Any` in 3. The typed send and poll helpers pack `Empty` for a null payload. |
| Recipient | Zero or absent ID selects the service. A nonzero ID selects a channel on this connection. The factory translates the protobuf operation to an internal Extend request. The gRPC peer sends no Extend type ID. |
| Thread | The proxy handles the request inline or on its configured executor. [GrpcChannel.post](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/grpcAcceptor/GrpcChannel.java) forwards a result and completion to the request observer or sends an unsolicited event to the connection observer. |
| Version | [NamedTopicProtocol](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/NamedTopicProtocol.java) sets both `TopicService` versions to 1. Preserve request numbers and bump the version for new requests as directed by the [schema](../../../coherence-grpc/src/main/proto/topic_service_messages_v1.proto). |
| Outcome | `TopicServiceResponse` carries `proxyId` (1), `ResponseType` (2) and optional `Any` (3). Replies default to `Message` (0). Events set `Event` (1). [GrpcConnectionV1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java) routes by outer ID, using listeners for zero, without switching on the inner response enum. |
| Failure | Both factories reject `RequestUnknown` (0), unrecognized values and operations outside their switch. A missing subchannel also fails the request. Inspect the matching outer error. |
| Test | [NamedTopicServiceProxyProtocolIT.shouldDestroyTopic](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/NamedTopicServiceProxyProtocolIT.java) separates the event by resource ID and response type. It does not inject unknown enum values. |
| Owner | gRPC protocol maintainers |
| Question | Can another request on the same stream complete after a valid operation targets a stale proxy ID? |

## gRPC topic lifecycle

A destroyed topic still appears active. Compare the destroy reply with the event on the stream that ensured the topic. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcNamedTopicConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcNamedTopicConnector.java) sends the request. [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java) enables automatic acceptance in [TopicServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) and returns a [ChannelUriResponse](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/message/response/ChannelUriResponse.java). |
| Initiator | `EnsureTopic` (1) packs `EnsureTopicRequest.topic` (1) with no proxy ID. The connector uses `DestroyTopic` (2) with ID zero and a `StringValue` name on destroy. Release alone closes the connection. |
| Recipient | The service ensures the topic and creates a [NamedTopicProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedTopicProxy.java). Its destruction listener sends an internal destroy event that [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java) converts to `NamedTopicEvent`. |
| Thread | The constructor waits for the reply and registers an ID-filtered listener. The response callback dispatches destruction to the attached view. |
| Version | At version 1, the ensure adapter returns the channel number in both `TopicServiceResponse.proxyId` and a packed `Int32Value`. The Java connector reads `proxyId`. |
| Outcome | The destroy adapter returns `Empty`. A separate event has `TopicEventType` in field 1. Only `TopicDestroyed` (1) dispatches to the view. |
| Failure | An empty name fails ensure. The callback skips an unattached view and ignores `EventUnknown` (0) and unrecognized values. |
| Test | [NamedTopicServiceProxyProtocolIT.shouldDestroyTopic](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/NamedTopicServiceProxyProtocolIT.java) checks the event and server state. [LocalGrpcTopicTests.shouldReleaseTopic](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/LocalGrpcTopicTests.java) checks that release leaves the server topic active. |
| Owner | gRPC protocol maintainers |
| Question | If the connector closes immediately after the reply, which other views still observe destruction? |

## gRPC topic counts

The topic shows fewer channels than expected. Check both counts in the request and the value returned by the service. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcRemoteTopicService](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java) calls [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java) through the service connection. [TopicServiceFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java) delegates to the topic service. |
| Initiator | `GetChannelCount` (3) sends a `StringValue` name. `EnsureChannelCount` (5) sends `EnsureChannelCountRequest` with topic (1), required count (2) and target channel count (3). |
| Recipient | The service factory routes both at proxy ID zero. The ensure handler passes the name, required count and target to `ensureChannelCount`. |
| Thread | The caller joins the poll future after conversion to `Int32Value`. |
| Version | At version 1, Java sets both optional fields. The adapter reads the getters directly, so omission gives an empty name or a zero target. |
| Outcome | Compare the returned integer with a fresh count on the named topic. A publisher also has its own returned channel count. |
| Failure | The named topic factory lacks both cases. Supplying a live topic ID for a count query reaches its unsupported request branch. |
| Test | [NamedTopicServiceProxyProtocolIT.shouldEnsureChannelCount](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/NamedTopicServiceProxyProtocolIT.java) compares the reply with the server count. [LocalGrpcTopicTests.shouldGetChannelCount](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/LocalGrpcTopicTests.java) checks the read. |
| Owner | gRPC protocol maintainers |
| Question | What count does the service report when another publisher increases it before the reply? |

## gRPC topic groups

A durable group exists but its backlog looks wrong. Compare the requested group name and channels with the topic that handled the count. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcRemoteTopicService](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java) lists groups through [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java). [GrpcNamedTopicConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcNamedTopicConnector.java) sends group changes and backlog queries through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). |
| Initiator | `GetSubscriberGroups` (4) sends a topic name to ID zero. On the topic ID, `EnsureSubscriberGroup` (6) packs `EnsureSubscriberGroupRequest` with group (2), optional filter (3) and extractor (4). `DestroySubscriberGroup` (7) takes a `StringValue` group. |
| Recipient | [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) checks the remote install policy before ensuring the group. `GetRemainingMessages` (8) reads `GetRemainingMessagesRequest` group (2) and repeated channels (3) against the bound topic. |
| Thread | The connector joins the poll future. A subscriber delegates the count to the topic connector. |
| Version | At version 1, the count adapter ignores optional topic (1). An omitted channel list becomes an empty array. |
| Outcome | The service returns durable names in `CollectionOfStringValues`. Group changes return `Empty` and the count returns `Int32Value`. |
| Failure | Inspect the bytes for an extractor mismatch. In this checkout `ensureSubscriberGroup` calls `setExtractor(toByteString(filter))` when an extractor is present. Subscriber creation has a separate builder. |
| Test | [LocalGrpcTopicTests.shouldGetRemainingMessages](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/LocalGrpcTopicTests.java) checks total and restricted counts. Its group tests exercise creation and removal by name. |
| Owner | gRPC protocol maintainers |
| Question | What reaches the install check when the group request includes both a filter and a different extractor? |

## gRPC topic publisher

A publisher opens but its first offer fails. Compare the two IDs in the ensure result with the stream used for the offer. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcRemoteTopicService.ensurePublisher](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java) opens the connection. [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java) adapts the result of [TopicServiceFactory.EnsurePublisherRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java). |
| Initiator | `EnsurePublisher` (10) sends `EnsurePublisherRequest` with topic (1) and channel count (2) on a new service stream. |
| Recipient | The service applies a positive channel count as an option when creating the publisher connector, then accepts an internal channel for its proxy. |
| Thread | The caller waits for ensure within the configured request timeout. The retry loop handles root causes of gRPC `UNAVAILABLE` and `TimeoutException`. |
| Version | Version 1 uses a 32-bit proxy ID and a 64-bit publisher ID. Zero channel count leaves the connector options empty. |
| Outcome | `EnsurePublisherResponse` returns proxy ID (1), publisher ID (2), channel count (3) and maximum batch size in bytes (4). [GrpcPublisherConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcPublisherConnector.java) addresses offers with the proxy ID. |
| Failure | An empty topic name fails creation. Reusing the ID on another stream can select a different resource or fail lookup. |
| Test | [TopicPublisherProxyProtocolIT.shouldEnsurePublisher](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/TopicPublisherProxyProtocolIT.java) unpacks the response and checks the envelope proxy ID is nonzero. It does not compare the batch limit. |
| Owner | gRPC protocol maintainers |
| Question | After an unavailable response, which stream owns the publisher that accepted the first offer? |

## gRPC topic publish

An offer reports success but some futures remain unresolved. Compare the submitted count with the accepted count and each per-value result. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcPublisherConnector.ChannelConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcPublisherConnector.java) sends the batch. [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java) delegates to [NamedTopicFactory.PublishRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java). [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts the result in both directions. |
| Initiator | `Publish` (12) sends `PublishRequest` to the publisher proxy with channel (2), ordered binary values (3) and optional notification identifier (4). |
| Recipient | [TopicPublisherProxy](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicPublisherProxy.java) initializes the channel connector and calls offer. For an internal retry it prepares the retry cookie before passing the result to the handler. |
| Thread | The proxy request joins the offer callback future. The Java connector joins the poll future before attaching the result conversion. |
| Version | Version 1 has two `PublishStatus` values. Internal success and retry both encode as `Success` (0). `TopicFull` (1) survives conversion. The decoder rejects unknown status values. |
| Outcome | `PublishResult` carries channel (1), status (3), accepted count (5), remaining capacity (6) and a `valueStatus` list (7). For each accepted index, `PublishedValueStatus` carries a position (1) or an error (2). |
| Failure | A failed offer callback completes the proxy future exceptionally. A per-value error within a successful reply populates the client error array at that index, subject to the proxy disclosure policy. |
| Test | [TopicPublisherProxyProtocolIT.shouldPublishMessage](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/TopicPublisherProxyProtocolIT.java) checks delivery on channel 2. [TopicHelperTest.shouldCreateSafePublishErrorWithoutSerializedThrowable](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/TopicHelperTest.java) checks the safe per-value error. |
| Owner | gRPC protocol maintainers |
| Question | When a page fills during a batch, which accepted positions can the client confirm before it submits the remaining values? |

## gRPC topic publisher events

A publisher stops sending after the topic fills. Match the notification to the publisher proxy and the blocked channel. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [TopicPublisherProxy.onEvent](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicPublisherProxy.java) sends through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts the event for [GrpcPublisherConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcPublisherConnector.java). |
| Initiator | The server connector signals a change. Client close separately sends `DestroyPublisher` (11) to ID zero with the publisher proxy ID in `Int32Value`. |
| Recipient | The service closes the addressed channel if present. For events the client filters by proxy ID and unpacks `PublisherEvent` with type (1) and repeated channels (2). |
| Thread | The stream callback dispatches to connector listeners. [NamedTopicPublisher.ConnectorListener](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicPublisher.java) invokes `onNotification` for freed channels and closes on release or destruction. |
| Version | Version 1 maps `PublisherEventType` values `PublisherConnected` (1), `PublisherDisconnected` (2), `PublisherChannelsFreed` (3), `PublisherDestroyed` (4) and `PublisherReleased` (5). |
| Outcome | The proxy copies channel numbers when capacity becomes available. The client also generates a disconnected event locally when its connection drops. |
| Failure | The converter rejects `PublisherEventUnknown` (0) and unrecognized values. A destroy reply can arrive separately from the resource event. |
| Test | [TopicPublisherProxyProtocolIT.shouldDestroyPublisher](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/TopicPublisherProxyProtocolIT.java) finds the destruction event by ID. It leaves the capacity notification path untested. |
| Owner | gRPC protocol maintainers |
| Question | Which blocked channel receives the first notification after storage becomes available? |

## gRPC topic subscriber identity

Two consumers share a group but only one receives data. Start the [subscriber trace](../protocols/grpc.md#follow-a-topic-subscriber) by separating the proxy, subscriber and group IDs. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcRemoteTopicService.ensureSubscriber](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java) selects a builder. [GrpcTopicServiceFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcTopicServiceFactory.java) adapts the request to [TopicServiceFactory.BaseEnsureSubscriberRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java). |
| Initiator | On a new stream, ID zero receives `EnsureSubscriber` (13) with `EnsureSubscriberRequest` or `EnsureSimpleSubscriber` (26) with `EnsureSimpleSubscriberRequest`. |
| Recipient | Both carry topic (1), optional group (2), serialized filter (3), extractor (4), `completeOnEmpty` (5) and repeated channels (6). The proxy checks the install policy and creates the server subscriber. |
| Thread | The caller waits for the ensure reply before constructing [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) and registering its listener. |
| Version | Both version 1 Java builders omit field 5. The service reads its false default and always enables completion on empty for simple subscribers. |
| Outcome | `EnsureSubscriberResponse` returns proxy ID (1), `SubscriberId` (2) and `SubscriberGroupId` (3). [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts subscriber ID (1) and UUID bytes (4), and group name (1) and member ID (2). |
| Failure | A conflicting group filter can fail creation. On close, `DestroySubscriber` (14) targets ID zero with the positive proxy ID in `Int32Value`. The service looks up a channel by that number. |
| Test | [TopicSubscriberProxyIT.shouldEnsureSubscriberInGroupWithDifferentFilter](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/TopicSubscriberProxyIT.java) checks rejection and the retained filter. [TopicSubscriberInstallGateGrpcIT.unannotatedExtractorRejectedInProdOverGrpc](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/TopicSubscriberInstallGateGrpcIT.java) checks policy rejection. |
| Owner | gRPC protocol maintainers |
| Question | After a member leaves, which subscriber UUID and channel set belong to the surviving group member? |

## gRPC topic subscription

A reconnect succeeds but reads start at unexpected offsets. Compare the ordered heads with the [ownership snapshot](#grpc-topic-ownership). [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) and [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java) translate initialization. [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) invokes the server subscriber connector. |
| Initiator | `InitializeSubscription` (15) sends `InitializeSubscriptionRequest` on the subscriber proxy, with disconnected (1), reconnect (2) and force reconnect (3). |
| Recipient | [PagedTopicSubscriberConnector](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicSubscriberConnector.java) creates or rechecks a durable subscription, heartbeats it and initializes heads. Its internal recheck can run without a separate gRPC request. |
| Thread | The caller waits for the reply. [NamedTopicSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java) installs heads by channel index before obtaining the group allocation. |
| Version | Version 1 also supports `EnsureSubscription` (16). `EnsureSubscriptionRequest` supplies the subscription ID (1) and force flag (2). The explicit check returns `BoolValue`. |
| Outcome | `InitializeSubscriptionResponse` supplies subscription ID (1), timestamp (2) converted from milliseconds and repeated heads (3). The Java connector stores the ID and timestamp and returns the positions. |
| Failure | A destroyed durable subscription can fail the server recheck. The client and proxy reject initialization and explicit ensure for a simple subscriber. |
| Test | [LocalGrpcTopicSubscriberTests.shouldEnsureSubscribersInGroup](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/LocalGrpcTopicSubscriberTests.java) checks the resulting channel counts. It does not force an explicit ensure or a destroyed subscription during reconnect. |
| Owner | gRPC protocol maintainers |
| Question | If the group is recreated under the same name, which subscription ID did the failing check use? |

## gRPC topic ownership

A channel moves twice during reconnect. Match the events to the [subscriber trace](../protocols/grpc.md#follow-a-topic-subscriber) before interpreting the next receive. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [TopicSubscriberProxy.onEvent](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java) sends through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts the event for [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java). |
| Initiator | The server connector signals a change. The proxy copies allocated and populated channels. Conversion prefers nonempty allocations, then populated channels. |
| Recipient | The client filters by proxy ID. `SubscriberEvent` carries `SubscriberEventType` (1) and repeated channels (2), reconstructed as both a sorted set and an array. |
| Thread | [NamedTopicSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java) queues allocation, loss and unsubscribe on its channel daemon with a local generation. The update must match the current and accepted generations. Population work runs on the channel executor. |
| Version | Version 1 defines `SubscriberGroupDestroyed` (1), `SubscriberChannelAllocation` (2), `SubscriberChannelsLost` (3), `SubscriberChannelPopulated` (4), `SubscriberChannelHead` (5), `SubscriberUnsubscribed` (6), `SubscriberDestroyed` (7), `SubscriberReleased` (8) and `SubscriberDisconnected` (9). |
| Outcome | Group initialization requests `GetOwnedChannels` (19) and reads `CollectionOfInt32`. A loss queues an empty allocation. Durable subscriber heartbeats use `SubscriberHeartbeat` (20) with a Boolean async flag and an empty reply. |
| Failure | The converter rejects `SubscriberEventUnknown` (0) and unknown numbers. It maps value 5, but the active subscriber listener has no channel-head case and its default throws. |
| Test | [LocalGrpcTopicSubscriberTests.shouldEnsureAndCloseSubscriber](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/LocalGrpcTopicSubscriberTests.java) waits for the second subscriber to own all channels after the first closes. It does not inject late events. |
| Owner | gRPC protocol maintainers |
| Question | When did the client capture the generation of an allocation queued across reconnect? |

## gRPC topic receive

A receive returns no values after reassignment. Read the status and remaining count together, then check [channel ownership](#grpc-topic-ownership). [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector.receiveInternal](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) polls through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [NamedTopicFactory.ReceiveRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) handles the server callback. |
| Initiator | `Receive` (23) sends `ReceiveRequest` with channel (1) and optional maximum messages (2). The Java connector sets both. The local head and poll version stay off the wire. |
| Recipient | The proxy rejects a simple subscriber. The connected subscriber receives on the specified channel and the callback samples its head before continuing the poll. |
| Thread | The proxy joins the receive future. The client waits with its request timeout and cancels the conversion future on timeout or interruption. |
| Version | Version 1 `ReceiveStatus` maps `ReceiveSuccess` (0), `ChannelExhausted` (1), `ChannelNotAllocatedChannel` (2) and `UnknownSubscriber` (3). Both Java receive decoders reject unknown numbers. |
| Outcome | `ReceiveResponse` returns status (1), binary values (2), head position (3) and remaining values (4). [BaseRemoteSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/BaseRemoteSubscriber.java) delivers the result and then offers the head to `setChannelHeadIfHigher`. |
| Failure | [NamedTopicSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java) switches on exhaustion, tries another channel for zero remaining or lost allocation, and disconnects for an unknown subscriber if the earlier branches did not match. A failed proxy callback takes the request error path. |
| Test | [GrpcTopicTests.shouldReceiveSpecifiedNumberOfMessages](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/GrpcTopicTests.java) requests two values and then one on the same channel and checks both cumulative counts. |
| Owner | gRPC protocol maintainers |
| Question | Which status and head reach the client when ownership moves between poll submission and completion? |

## gRPC topic simple receive

A simple subscriber receives an unexpected timestamp. Compare the protobuf timestamp with the reconstructed page element. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector.receive](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) sends to [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [NamedTopicFactory.SimpleReceiveRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) collects raw binary elements. [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts each one. |
| Initiator | `SimpleReceive` (27) submits `SimpleReceiveRequest` with optional `maxMessages` (2). The proxy clamps it to at least one and lets the server subscriber choose channels. |
| Recipient | The simple subscriber returns a list. The adapter converts each page element to a `TopicElement` with channel (1), value bytes (2), position (3) and timestamp (4). |
| Thread | The proxy joins the list handler. The client converts the reply on its poll future and waits with the request timeout. |
| Version | Version 1 `SimpleReceiveResponse` contains status (1) and repeated elements (2). The successful list handler sets `ReceiveSuccess` even for an empty list. Both receive forms follow the same [status conversion rules](#grpc-topic-receive). |
| Outcome | Java rebuilds page binaries and sets the result’s remaining count to zero. `PeekAtPosition` (22) also returns a `TopicElement`, but the Java peek callback passes only its value and channel to `createElement`. |
| Failure | The proxy rejects a simple receive on an ordinary subscriber. For an incorrect timestamp, compare [ConverterSubscriberElement.getRawBinary](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/ConverterSubscriberElement.java) on the proxy conversion path with `TopicHelper` on the client. Both must supply epoch milliseconds to [PageElement](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/model/PageElement.java). |
| Test | [GrpcTopicElementTrace](../examples/GrpcTopicElementTrace.java) and [TopicHelperTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/TopicHelperTest.java) isolate the client conversion. [SimpleSubscriberTests](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/SimpleSubscriberTests.java) inherits [shouldPreserveElementTimestamp](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/AbstractSimpleSubscriberTests.java) to [compare both paths](../protocols/grpc.md#check-a-simple-receive-timestamp) on the same publication. |
| Owner | gRPC protocol maintainers |
| Question | Does a known timestamp survive a simple receive with millisecond precision? |

## gRPC topic positions

A reported head differs from the last commit. Identify the query and the subscriber that owns the channel. [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) issues the queries. [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java) unpacks them and [TopicHelper](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java) converts positions. |
| Initiator | `GetSubscriberHeads` (17) takes `CollectionOfInt32`. `GetTails` (9) and `GetLastCommited` (18) use the subscriber proxy with an empty payload. Preserve the enum spelling in traces. |
| Recipient | [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) asks the server connector for topic heads, tails or the group's last commits. `MapOfChannelAndPosition.positions` (1) maps channel numbers to positions. |
| Thread | The Java query methods wait for the poll and conversion. [NamedTopicSubscriber.getHeadsInternal](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java) can compute heads locally, adjusting for prefetched elements. |
| Version | Version 1 packs `PagedPosition` with page (1) and offset (2) into `TopicPosition.position` (1), an `Any`. `ChannelAndPosition` pairs channel (1) with position (2). |
| Outcome | The pair addresses a peek, a [commit](#grpc-topic-commit) or `IsPositionCommitted` (21). The last returns `BoolValue` for the bound group. A [seek](#grpc-topic-seek) can use the position map. |
| Failure | An absent inner position decodes to null. An unsupported position type URL throws. Check the channel before comparing two page and offset pairs. |
| Test | [GrpcTopicTests](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/GrpcTopicTests.java) inherits [AbstractNamedTopicTests.shouldGetHeadsAndTails](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java), which compares per-channel positions. Public head reads alone do not prove a type 17 request. |
| Owner | gRPC protocol maintainers |
| Question | Did the trace capture a server head, a local prefetched value or the group's commit point? |

## gRPC topic seek

The first value after a seek seems one position late. Compare both positions in the reply before inspecting the [next receive](#grpc-topic-receive). [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) sends through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [PagedTopicSubscriberConnector](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicSubscriberConnector.java) applies the seek to the channel's subscription entries. |
| Initiator | `SeekSubscriber` (24) sends `SeekRequest` with one of `byPosition` (1) or `byTimestamp` (2). The former uses the [position map](#grpc-topic-positions). `MapOfChannelAndTimestamp.timestamps` (1) maps channels to seconds and nanos. |
| Recipient | For a timestamp the paged connector looks for the lowest position strictly after that instant and seeks to its predecessor. If there is no later element, it uses the tail captured before the search. An empty channel can have no position to return. |
| Thread | [NamedTopicSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java) checks ownership and pauses receives while seeking. It resets the receive trigger and resumes recovery in the cleanup path. |
| Version | Version 1 `SeekResponse.positions` (1) maps channel to `SeekedPositions`. The adapter sets `head` (2) and `seekedTo` (3) independently when present. |
| Outcome | The subscriber installs the new head, clears the previous empty indication and removes prefetched values for that channel. A commit at or beyond the next read must roll back to allow replay. |
| Failure | [NamedTopicFactory](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) rejects an empty selection. [PagedTopicPartition.seekPosition](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicPartition.java) checks the owning subscriber again and throws if assignment changed. |
| Test | [GrpcTopicTests](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/GrpcTopicTests.java) inherits [AbstractNamedTopicTests.shouldSeekGroupSubscriberForwards](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java). On a retained topic it compares the returned position and the next value with a second reader. |
| Owner | gRPC protocol maintainers |
| Question | Which channels applied a multi-channel seek before the first ownership failure? |

## gRPC topic commit

A commit completes after the channel changes hands. Check the status and [group commit point](#grpc-topic-positions) before resuming the [subscriber trace](../protocols/grpc.md#follow-a-topic-subscriber). [Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | [GrpcSubscriberConnector.commitInternal](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java) sends through [GrpcNamedTopicFactory](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java). [NamedTopicFactory.CommitRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java) obtains the result and the subscriber head separately. |
| Initiator | `CommitPosition` (25) sends `ChannelAndPosition` on the subscriber proxy. Match the request with the owner at storage processing time. |
| Recipient | [PagedTopicPartition.commitPosition](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicPartition.java) checks the group, position and ownership. With owned-only commits enabled it rejects a commit from a nonowner. If allowed, a successful commit by a former owner can return `Unowned`. |
| Thread | The proxy joins `commitAsync` before sampling the head. The Java connector waits for the response and calls the [BaseRemoteSubscriber](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/BaseRemoteSubscriber.java) commit handler. |
| Version | Version 1 `CommitResponseStatus` distinguishes `Committed` (0), `AlreadyCommitted` (1), `Rejected` (2), `Unowned` (3) and `NothingToCommit` (4). The Java decoder throws for unknown values. |
| Outcome | `CommitResponse` contains channel (1), position (2), head (3), status (4) and optional error (5). Java constructs the result using the requested channel and position plus the decoded status and error. |
| Failure | The connector passes `response.getPosition()` as the head to `setChannelHeadIfHigher`. Compare fields 2 and 3 directly. A completed future can still carry a rejection. |
| Test | [GrpcTopicTests](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/GrpcTopicTests.java) inherits [AbstractNamedTopicTests.shouldRejectUnownedCommits](../../../test/functional/topics/src/main/java/topics/AbstractNamedTopicTests.java), which checks a cross-owner rejection. It does not force reassignment during an outstanding commit. |
| Owner | gRPC protocol maintainers |
| Question | When fields 2 and 3 differ across reassignment, which head drives the next receive and what position did the group retain? |

## Read a legacy cache entry

A lookup returns null and the caller needs to know whether the key exists.
Check the presence flag before decoding the bytes.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Follow [the v0 client](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java) through [the RPC adapter](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/NamedCacheServiceGrpcImpl.java) to [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) or [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | `get` and `containsKey` take a serialized key. `containsEntry` adds the expected value. `containsValue` searches by value alone. |
| Recipient | Netty invokes `BinaryProcessors.get()` or `BinaryContainsValueProcessor` for a single entry. It tests key membership directly and counts matches for a value search. |
| Thread | Netty chains asynchronous cache operations and executor callbacks. Helidon calls `get`, `invoke`, `containsKey` or `containsValue` synchronously. |
| Version | v0 `GetRequest`, `ContainsKeyRequest`, `ContainsEntryRequest` and `ContainsValueRequest` carry scope 1, cache 2 and format 3. Field 4 is the key or the standalone value. The entry test uses value 5. |
| Outcome | `get` returns `OptionalValue` with `present` 1 and `value` 2. A mapped null can have `present=true`. Each membership test returns one `BoolValue`. |
| Failure | A conversion or cache error ends that RPC through `onError`. Record the status separately from a successful miss. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) compares `shouldGetExistingKeyMappedToNull` with `shouldGetNonExistentKey` and checks a different value in `shouldNotContainEntryWhenMappingHasDifferentValue`. |
| Owner | gRPC protocol maintainers |
| Question | Did the client preserve `present` through deserialization? |

## Check legacy cache readiness

The application reports an unavailable cache even though a size lookup
succeeded. First establish whether the client sent a readiness probe.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Trace [AsyncNamedCacheClient.isReady](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/AsyncNamedCacheClient.java), [the v0 stub calls](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheGrpcClient.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | An inactive Java client returns false locally. An active client can send `isReady`, `isEmpty` or `size` separately. |
| Recipient | The proxy resolves the scoped cache and checks readiness, emptiness or entry count at the time of each call. |
| Thread | Netty uses asynchronous size and emptiness operations and wraps the readiness check in `supplyAsync`. Helidon calls the cache directly. |
| Version | v0 `IsReadyRequest`, `IsEmptyRequest` and `SizeRequest` each carry scope 1 and cache 2. |
| Outcome | `isReady` and `isEmpty` return `BoolValue`. `size` returns `Int32Value`. An empty cache can be ready. |
| Failure | A failed lookup or probe ends its own call. Check for a terminal status before treating a reading as zero or false. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) covers `shouldBeEmpty` and `shouldGetSizeOfPopulatedCache`. [AbstractGrpcClientIT.shouldBeReady](../../../test/functional/grpc-client-tck/src/main/java/grpc/client/AbstractGrpcClientIT.java) compares client and cache readiness. Check the protocol selected by the test fixture. |
| Owner | gRPC protocol maintainers |
| Question | Did `isReady` reach the proxy for the same scope and cache? |

## Interpret a legacy write result

A conditional change appears to have failed. Identify the method before
interpreting an empty result or deciding to repeat the write.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Compare [request construction](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/v0/Requests.java), [the client channel](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | `put` writes a value, `putIfAbsent` can fill a missing or null mapping, `replace` updates an existing entry and `remove` deletes it. Supplying an expected value selects `replaceMapping` or `removeMapping`. |
| Recipient | The proxy converts the key and applies the operation at the cache. `replaceMapping` compares with `previousValue` before installing `newValue`. |
| Thread | Netty chains asynchronous invocations or conditional removal. Helidon uses synchronous cache operations, including entry processors. |
| Version | v0 uses scope 1, cache 2, format 3 and key 4. `PutRequest` and `PutIfAbsentRequest` add value 5 and `ttl` 6. The Java `putIfAbsent` builder leaves `ttl` at zero. `RemoveRequest` ends at the key. `RemoveMappingRequest` and `ReplaceRequest` add value 5. `ReplaceMappingRequest` uses `previousValue` 5 and `newValue` 6. |
| Outcome | The two mapping checks return `BoolValue`. The other four return the previous value in `BytesValue`, with no presence flag. |
| Failure | A false comparison completes normally. A missed reply can leave the write outcome unknown. Check the mapping and concurrent updates before retrying. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) covers `shouldPutIfAbsentForExistingKeyMappedToNull`, `shouldReturnFalseForReplaceMappingOnNonMatchingMapping` and `shouldReturnTrueForRemoveMappingOnMatchingMapping`. |
| Owner | gRPC protocol maintainers |
| Question | Would replaying the operation overwrite a later write or return a different previous value? |

## Empty or destroy a legacy cache

The cache is empty and another client still has a listener. Match the
unary call to the [lifecycle callback](#observe-legacy-cache-deactivation).
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | See [the client destroy path](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [shared clear and destroy handlers](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/BaseNamedCacheServiceImpl.java) and [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java) truncation. |
| Initiator | The Java client sends `clear` or `truncate` to empty the cache. For `destroy` it calls the local event observer's `onCompleted` before sending the RPC. |
| Recipient | `clear` calls the pass-through cache. `truncate` calls the cache's truncate operation. `destroy` obtains the scoped cache factory, ensures the named cache and calls `destroyCache`. |
| Thread | The shared handlers run clear and destroy directly. Netty schedules truncation after cache lookup. Helidon truncates synchronously. |
| Version | v0 `ClearRequest`, `TruncateRequest` and `DestroyRequest` each carry scope 1 and cache 2. |
| Outcome | Each successful call sends one `Empty` and completes. Other subscribers can separately observe truncation or destruction. |
| Failure | A blank destroy name raises `INVALID_ARGUMENT`. A failed RPC does not reopen the Java client's local event observer. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) exercises `shouldClearPopulatedCache`, `shouldTruncate` and `shouldDestroyCache`. |
| Owner | gRPC protocol maintainers |
| Question | Which client initiated destruction and which client observed the lifecycle change? |

## Change a legacy cache index

A sorted query still runs slowly after an index request. Compare the
extractor and ordering installed on the cache with the requested ones.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Follow [index request construction](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java) to [the shared index handlers](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/BaseNamedCacheServiceImpl.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | `addIndex` sends the extractor, sorted flag and optional comparator. `removeIndex` identifies the index by extractor. |
| Recipient | The shared handlers deserialize and check the extractor with `RemoteInstallGate`. Addition also checks the comparator before calling `cache.addIndex`. |
| Thread | Netty schedules the handler on its executor after asynchronous holder creation. Helidon builds the holder and calls the handler directly. |
| Version | v0 `AddIndexRequest` and `RemoveIndexRequest` use scope 1, cache 2, format 3 and extractor 4. Addition uses `sorted` 5 and `comparator` 6. |
| Outcome | Both methods return `Empty` and complete. Check the index map for ordering and comparator identity. |
| Failure | An empty extractor raises `INVALID_ARGUMENT`. A rejected installation fails that call. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) checks `shouldAddSortedIndexWithComparator` and `shouldRemoveIndexWhenIndexDoesNotExist`. [NamedCacheServiceImplTest](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/NamedCacheServiceImplTest.java) checks `shouldEnsureValueExtractorWhenByteStringIsEmpty`. |
| Owner | gRPC protocol maintainers |
| Question | Does the query use the same extractor as the installed index? |

## Collect legacy bulk reads

Only some requested keys came back. Check whether the server finished
sending results before comparing the returned keys with the request.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Trace [NamedCacheGrpcClient.getAll](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheGrpcClient.java), [the collecting observer](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/StreamStreamObserver.java), [its error handler](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/BaseFutureStreamObserver.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | The client sends one `getAll` with a list of serialized keys. An empty list completes immediately without a cache lookup. |
| Recipient | The service converts the keys and calls `invokeAll` with `BinaryProcessors.get()` and an entry callback. |
| Thread | Netty chains conversion, invocation and terminal handling asynchronously. Helidon joins the asynchronous invocation. The Java stub wrapper waits for the observer's list before returning a Java stream. |
| Version | v0 `GetAllRequest` uses scope 1, cache 2, format 3 and repeated `key` 4. `Entry` carries key 1 and value 2. [Bulk writes](#apply-a-legacy-bulk-write), entry queries and processor results reuse that pair. |
| Outcome | Each returned mapping produces an `Entry`. Missing keys can reduce the count. The RPC ends with `onCompleted` even for zero matches. |
| Failure | An error ends that result stream. A raw observer can see earlier entries while the Java wrapper fails waiting for the list. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) checks `shouldGetAllForEmptyKeyCollection` and `shouldGetAllWhenAllSomeKeysMatch` against the expected mappings. |
| Owner | gRPC protocol maintainers |
| Question | Which requested keys were missing when the result stream completed? |

## Apply a legacy bulk write

A batch failed and some entries already have new values. Group the
requested keys by storage owner before considering a retry.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | See [the client batch](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [partitionedPutAll](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/BaseNamedCacheServiceImpl.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | The client packs key and value bytes into repeated [entries](#collect-legacy-bulk-reads) and sends one `putAll` with a common expiry. |
| Recipient | The proxy converts entries into a map. A later duplicate key replaces its earlier value. For a partitioned service it groups by `getKeyOwner` and invokes `BinaryProcessors.putAll` per group. |
| Thread | Netty composes the partitioned `allOf` stage. Helidon joins it. For other services Netty invokes asynchronously and Helidon invokes directly. |
| Version | v0 `PutAllRequest` carries scope 1, cache 2, format 3, repeated `entry` 4 and `ttl` 6. |
| Outcome | The unary reply is one `Empty` after successful completion. A valid empty batch also succeeds. |
| Failure | A failed group can fail the RPC after another group applied its changes. The join provides no rollback or per-key receipt. |
| Test | [NamedCacheServiceImplIT.shouldPutAllWithExpiry](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) checks eventual expiry. [NamedCacheServiceImplTest.shouldHandlePartitionedPutAllAsyncError](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/NamedCacheServiceImplTest.java) checks a failed invocation with one entry. |
| Owner | gRPC protocol maintainers |
| Question | Which groups applied their changes before the error, and would replay reset their expiry? |

## Trace a legacy entry processor

A processor callback ran and the operation later failed. Determine which
keys the request selected and which results reached the caller.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Follow [the client overloads](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [FutureStreamObserver](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/FutureStreamObserver.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) and [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java). |
| Initiator | `invoke` sends one key. For `invokeAll`, a nonempty key list takes precedence. Without keys the proxy uses the filter, defaulting to all entries when filter bytes are empty. |
| Recipient | The proxy deserializes the processor and invokes it on the selected entries. Netty checks the processor with `RemoteInstallGate` before invocation. |
| Thread | Netty chains asynchronous cache work. Helidon invokes a single key synchronously and joins the callback-based bulk invocation. |
| Version | v0 `InvokeRequest` and `InvokeAllRequest` use scope 1, cache 2, format 3 and processor 4. Field 5 is a single key or repeated keys. Bulk requests also carry filter 6. |
| Outcome | `invoke` returns one `BytesValue`. `invokeAll` streams `Entry` pairs of key and processor result. Java can accumulate a map or run each callback as a result arrives. |
| Failure | Missing processor bytes produce `INVALID_ARGUMENT`. A later stream error ends `invokeAll` and can leave earlier callback effects visible. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) covers `shouldCallInvokeWithMissingEntryProcessor`, `shouldCallInvokeAllWithKeys` and `shouldCallInvokeAllWithNoFilterOrKeys`. |
| Owner | gRPC protocol maintainers |
| Question | Which callbacks ran before the terminal status and which processor effects can be verified in the cache? |

## Select a legacy aggregation target

An aggregation over an apparently empty selection returns a total for
the whole cache. Check the encoded key count and filter together.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Compare [the Java overloads](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java) with [the shared aggregation paths](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/BaseNamedCacheServiceImpl.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java), [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java) and [unary response handling](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/ResponseHandlers.java). |
| Initiator | The client sends `aggregate` with a serialized aggregator and either keys or a filter. |
| Recipient | Nonempty keys select `aggregateWithKeys`. Otherwise `aggregateWithFilter` substitutes `Filters.always()` for empty filter bytes. Both paths check aggregator installation. |
| Thread | Both use the asynchronous cache. Netty attaches the unary reply handler and returns. Helidon joins the completion stage. |
| Version | v0 `AggregateRequest` carries scope 1, cache 2, format 3, aggregator 4, repeated `keys` 5 and filter 6. |
| Outcome | One `BytesValue` carries the serialized aggregate, including when the result itself is a map. |
| Failure | An empty aggregator raises `INVALID_ARGUMENT`. A cache or serialization failure ends this unary call. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) contrasts `shouldCallAggregateWithNoKeysOrFilterExpectingSingleResult` with `shouldCallAggregateWithKeysMatchingNoEntriesExpectingSingleResult`. |
| Owner | gRPC protocol maintainers |
| Question | Was the key list empty on the wire or did a nonempty list select zero stored entries? |

## Collect legacy query results

The first result arrives late or an ordered result loses its order.
Identify the RPC and check where the proxy and client collect results.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | See [the RPC adapter](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/NamedCacheServiceGrpcImpl.java), [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java), [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java) and [the Java v0 channel](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java). |
| Initiator | A stub caller can request `entrySet`, `keySet` or `values`. The Java v0 channel's filtered `entrySet` sends that RPC and collects a map. Its [key iterator](#resume-a-legacy-cache-page) uses a page RPC. |
| Recipient | The proxy defaults an empty filter to all entries. It uses callbacks for keys and unsorted entries or values. With a comparator it obtains the ordered collection first. |
| Thread | Netty attaches completion handlers. Helidon joins callback queries and runs ordered queries directly. |
| Version | v0 `EntrySetRequest`, `KeySetRequest` and `ValuesRequest` carry scope 1, cache 2, format 3 and filter 4. Entry and value queries can add comparator 5. |
| Outcome | `entrySet` streams `Entry` pairs. `keySet` and `values` stream `BytesValue` items. All can complete with no results. Java's `Collectors.toMap` gives no iteration order guarantee. |
| Failure | A conversion error can terminate a query after earlier results. Check the terminal status before using the count. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) exercises `shouldCallEntrySetWithFilterAndComparatorWhenSomeEntriesMatch`, `shouldCallKeySetWithFilterWhenNoEntriesMatch` and `shouldCallValuesWithFilterAndComparatorWhenAllEntriesMatch`. |
| Owner | gRPC protocol maintainers |
| Question | Did the ordering change during the query, on the wire or when the client collected a map? |

## Resume a legacy cache page

A page appears to start with a blank entry. Inspect the first item for
a continuation cookie before decoding any keys or values.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Compare [PagedQueryHelper](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/PagedQueryHelper.java), [the Java entry page reader](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [RemoteKeySet.KeysAdvancer](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/RemoteKeySet.java) and [the stub wrapper](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheGrpcClient.java). |
| Initiator | Start `nextEntrySetPage` or `nextKeySetPage` with an empty cookie. Send the returned nonempty cookie in the next call for the same cache. |
| Recipient | The helper samples one partition to size the batch against the transfer threshold. The cookie records the remaining partitions and batch size. |
| Thread | [Netty](../../../coherence-grpc-proxy/src/main/java/com/oracle/coherence/grpc/proxy/NettyNamedCacheService.java) schedules page construction and streaming. [Helidon](../../../coherence-grpc-proxy-helidon/src/main/java/com/oracle/coherence/grpc/proxy/helidon/HelidonNamedCacheService.java) calls the helper directly. Java waits for each page's terminal callback. |
| Version | v0 `PageRequest` uses scope 1, cache 2, format 3 and cookie 4. The first `EntryResult` carries cookie 3. Later items carry key 1 and value 2. The key RPC uses a leading `BytesValue` cookie followed by key wrappers. |
| Outcome | An empty reply cookie marks the final page. Consume its remaining items. Successful completion with a nonempty cookie ends only the current call. |
| Failure | Starting on a nonpartitioned service raises `FAILED_PRECONDITION`. If a page fails after its header, advancing with that cookie could skip unseen rows. |
| Test | [EntrySetIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/EntrySetIT.java) and [KeySetIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/KeySetIT.java) check the header and one entry or key. [PagedQueryHelperTest](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/PagedQueryHelperTest.java) checks cookie round trips and rejects an empty starting cookie on a nonpartitioned service. |
| Owner | gRPC protocol maintainers |
| Question | Did the caller advance only after consuming the entire successful page? |

## Open the legacy event stream

Heartbeats arrive while the Java client waits for initialization. Match
the subscription UID and [separate a call from an event stream](../protocols/grpc.md#separate-a-call-from-an-event-stream).
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Trace [the stub](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheGrpcClient.java), [EventStreamObserver](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java), [the service](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/BaseNamedCacheServiceImpl.java) and [MapListenerProxy.onNext](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/MapListenerProxy.java). |
| Initiator | The Java client opens bidirectional `events` without a stub deadline. It sends `INIT` with a fresh UID and waits locally up to the configured deadline for the matching subscription. |
| Recipient | The first request binds a cache holder and installs a deactivation listener. Java sends `INIT` first. The proxy also accepts a first key or filter request. `INIT` takes the larger of the server and requested heartbeat intervals. |
| Thread | The service registers a proxy under lock. With a positive interval `heartbeat()` sends immediately, then reschedules on `Daemons.commonPool()` while the response observer remains open. |
| Version | v0 `MapListenerRequest` has scope 1, cache 2, format 3, `uid` 4, `type` 5 and `heartbeatMillis` 13. `RequestType` selects `INIT` 0, `KEY` 1 or `FILTER` 2. `MapListenerResponse` selects one response arm. |
| Outcome | `INIT` forces a subscribed reply. A `heartbeat` 7 can arrive first. `HeartbeatMessage` declares optional `uuid` 1, which the proxy omits. Java ignores this arm. |
| Failure | A closed service rejects a new stream with `UNAVAILABLE`. An unrecognized request type on an open stream takes the [UID error path](#match-a-legacy-listener-reply). A local wait timeout alone gives no server cleanup evidence. |
| Test | [MapListenerProxyTest](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/MapListenerProxyTest.java) checks `shouldAddDeactivationListenerOnInit` and `shouldAddMapListenerForKey`. These cases leave heartbeat timing untested. |
| Owner | gRPC protocol maintainers |
| Question | Did the matching `subscribed` reply arrive before the local deadline? |

## Match a legacy listener reply

An add or remove future completed as the proxy disconnected. Look for a
reply with its UID on the [event stream](#open-the-legacy-event-stream).
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Compare [request builders](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/v0/Requests.java), [MapListenerProxy](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/MapListenerProxy.java) and [EventStreamObserver.send and onNext](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java). |
| Initiator | The client records a future by UID and sends `KEY` or `FILTER`. `MapListenerRequest` carries filter 6 or key 7, `lite` 8, `subscribe` 9, `priming` 10, trigger 11 and `filterId` 12. |
| Recipient | The proxy adds or removes a listener. A trigger selects `MapTriggerListener`. Ordinary filter subscriptions require a positive ID. Priming a filter requires `InKeySetFilter`. |
| Thread | The proxy serializes request handling under its lock. The client keeps the initialization future separate from the map of pending subscription changes. |
| Version | v0 `subscribed` 1 and `unsubscribed` 2 carry `MapListenerSubscribedResponse` and `MapListenerUnsubscribedResponse`, each with `uid` 1. `error` 4 carries `MapListenerErrorResponse` with UID 1, message 2, code 3 and repeated stack 4. |
| Outcome | A matching acknowledgment resolves the future. A caught request error, such as changing cache names, sends a UID error on the open stream. Safe disclosure limits the message and omits the stack. |
| Failure | Java fails the matching future on a UID error. A failed initialization also marks the local observer done. Terminal `onError(Throwable)` or `onCompleted()` fails unfinished initialization and completes pending change futures normally. Once done, `send` returns a completed future without sending. |
| Test | [MapListenerProxyTest.shouldNotAddMapListenerForDifferentCache](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/MapListenerProxyTest.java) checks the UID and `INVALID_ARGUMENT` on an open stream. [GrpcErrorDisclosureRoutingTest](../../../coherence-grpc-proxy-common/src/test/java/com/oracle/coherence/grpc/proxy/common/GrpcErrorDisclosureRoutingTest.java) checks safe and diagnostic error payloads. |
| Owner | gRPC protocol maintainers |
| Question | Was there an acknowledgment for this UID before the terminal callback completed pending futures? |

## Dispatch a legacy map event

A filter listener sees a change while a key listener sees nothing.
Inspect the transformation state and the filter IDs in the same event.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | Follow [MapListenerProxy.createMapEventResponse](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/MapListenerProxy.java) through [the client observer](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java) to [AsyncNamedCacheClient.dispatch](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/AsyncNamedCacheClient.java). |
| Initiator | Insert, update and delete callbacks send the `event` arm 3 of the [listener response](#open-the-legacy-event-stream). A second priming request for a registered key can also produce a synthetic update. |
| Recipient | The proxy gathers matching filter IDs and writes the [cache transformation state](../../../coherence-core/src/main/java/com/tangosol/net/cache/CacheEvent.java) by ordinal. Events without an underlying `CacheEvent` default to `TRANSFORMABLE`. |
| Thread | Java calls synchronous listeners inline and submits other event tasks to the client executor. |
| Version | v0 `MapEventResponse` carries event ID 1, key 2, new value 3, old value 4, `transformationState` 5, repeated `filterIds` 6, `synthetic` 7 and `priming` 8. `TransformationState` assigns `NON_TRANSFORMABLE` 0, `TRANSFORMABLE` 1 and `TRANSFORMED` 2. |
| Outcome | Java skips key listeners for transformed events and resolves known filter IDs. Lite-only matches can omit both values. A priming key registration requests the new value and suppresses the old one in the proxy builder. |
| Failure | The proxy logs exceptions caught during event construction. Java maps the received enum by name with `valueOf`. An unknown value has no fallback in that dispatch path. |
| Test | [MapListenerProxyTest.shouldPublishCacheEvent](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/MapListenerProxyTest.java) checks values and flags. [NamedCacheServiceImplIT.shouldSubscribeToEventsForKeyAndFilter](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) exercises overlapping registrations. |
| Owner | gRPC protocol maintainers |
| Question | Which local listeners remained eligible after the state and filter IDs were applied? |

## Observe legacy cache deactivation

A listener stopped receiving changes after the cache emptied. Compare
the lifecycle arm with the terminal callbacks on that client's stream.
[Catalog](grpc-messages.md)

| Check | Evidence |
| --- | --- |
| Source | See [MapListenerProxy.DeactivationListener and removeAllListeners](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/MapListenerProxy.java), [the client observer](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v0/NamedCacheClientChannel_V0.java) and [client lifecycle handling](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/AsyncNamedCacheClient.java). |
| Initiator | The proxy's deactivation listener receives an update for truncation and a deletion for destruction. These notifications travel independently of [the unary operation](#empty-or-destroy-a-legacy-cache). |
| Recipient | The Java observer compares the response cache name with its own before dispatching `onTruncate` or `onDestroy`. |
| Thread | The deactivation callback writes to the stream observer. Proxy completion and error handling take the proxy lock for cleanup. |
| Version | v0 `MapListenerResponse` uses `destroyed` 5 for `CacheDestroyedResponse` and `truncated` 6 for `CacheTruncatedResponse`. Both contain optional `cache` 1. |
| Outcome | Truncation leaves the stream open. Destruction sends the cache name and calls `onCompleted`. An active Java client marks itself destroyed and starts release. |
| Failure | Cancellation reaches the proxy's `onError` cleanup path. Cleanup skips an inactive cache and attempts to unregister tracked listeners on an active one. A transport failure alone gives no evidence of destruction. |
| Test | [NamedCacheServiceImplIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_0/NamedCacheServiceImplIT.java) checks that `shouldReceiveDeactivationEvent` sees completion and `shouldReceiveTruncateEvent` sees an open stream. [ProxyV0RestartIT](../../../test/functional/grpc-client-tck/src/main/java/grpc/client/ProxyV0RestartIT.java) checks listener counts after a proxy restart. |
| Owner | gRPC protocol maintainers |
| Question | Did a cache lifecycle message arrive, or did a transport failure trigger listener cleanup? |

## gRPC initialization

On [the streaming proxy](grpc-messages.md), match `InitRequest`
and `InitResponse` by outer ID. The client sends a `ClientMemberIdentity`
inside the request. Check [the negotiated protocol](../protocols/grpc.md#initialize-the-stream)
before interpreting the first cache operation.

| Check | Evidence |
| --- | --- |
| Source | [GrpcConnectionV1.ensureConnected](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java) sends the request. [ProxyServiceChannel.init](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) configures the client member through [WrapperMemberIdentity](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/WrapperMemberIdentity.java). |
| Initiator | The caller opens `subChannel` with scope, format and protocol. The Java client copies machine ID, priority and available names from its local member into optional identity field 9. |
| Recipient | The proxy loads the named protocol, creates the internal connection and assigns the client UUID. Distinguish it from the proxy member UUID in reply field 6. |
| Thread | The connecting caller waits on a future. An asynchronous proxy runs the request on its executor. A synchronous proxy handles it inline. |
| Version | Compare current and minimum versions in request fields 5 and 6 with the server range. The selected version is response field 4. The proxy's Coherence version and the RPC path version are separate. |
| Outcome | The client consumes the init reply, removes the observer and completes its future. No separate `Complete` follows initialization. |
| Failure | A repeated init, missing provider or incompatible version can terminate the stream. Inspect the server exception before diagnosing a later fallback to a legacy RPC. |
| Test | [ProxyServiceIT.shouldInitialize](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/ProxyServiceIT.java) checks the selected version, IDs and proxy member. It omits client identity and does not force incompatible ranges. |
| Owner | gRPC proxy and client maintainers |
| Question | Which initialization error reaches the caller when the named protocol ranges do not overlap and fallback is disabled? |

## gRPC stream cancellation

The [bidirectional RPC](grpc-messages.md)
`/coherence.proxy.v1.ProxyService/subChannel` multiplexes requests.
Separate the end of a request from the end of the stream. Compare
[initialization](#grpc-initialization) and [heartbeats](#grpc-heartbeats)
before counting outstanding operations.

| Check | Evidence |
| --- | --- |
| Source | [ProxyServiceGrpcImpl.subChannel](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceGrpcImpl.java) creates a [ProxyServiceChannel](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java). Follow the reply to [GrpcConnectionV1.onNext and closeInternal](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java). |
| Initiator | For a service operation, `poll` registers the observer before sending `ProxyRequest`. Field 1 holds its ID. Field 4 carries a protocol-specific `Any` after initialization. |
| Recipient | The proxy dispatches the unpacked operation. Its forwarding observer sends `ProxyResponse` with the same ID. The client routes ordinary messages with ID zero to event listeners. |
| Thread | The server can submit requests to its executor. Client replies run under `f_observerLock`. Close claims pending entries under `f_lock`, releases it and waits for any current reply callback before reporting errors. |
| Version | For the v1 envelopes, response field 5 carries a result, 6 an `ErrorMessage` and 7 an empty `Complete`. The negotiated protocol determines the payload type. |
| Outcome | A result keeps the observer registered. `Complete` removes it and signals completion. A request error removes it and reports `RequestIncompleteException` with an optional deserialized cause. Both leave other requests active. |
| Failure | A final reply removes the ID. Close removes only a matching ID and pending request. Whichever removes the entry claims the terminal signal. A partial value leaves the request eligible for one cancellation. |
| Test | [GrpcCancellationTrace](../examples/GrpcCancellationTrace.java) [cancels an in-process stream](../protocols/grpc.md#cancel-a-stream-with-a-pending-observer) after a partial result. Count one cancellation for that request and none for completed or rejected requests. [GrpcConnectionCancellationIT](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/GrpcConnectionCancellationIT.java) checks terminal delivery over Netty. [Cancel a live put](../protocols/grpc.md#cancel-a-put-during-storage-processing) and check the member after the observer terminates. |
| Owner | gRPC client maintainers |
| Question | When a final reply races cancellation on different executors, which path claims the observer and prevents a second terminal signal? |

## gRPC heartbeats

Use [`coherence.common.v1.HeartbeatMessage`](grpc-messages.md)
for `subChannel`. The legacy cache service has a different heartbeat
descriptor.

| Check | Evidence |
| --- | --- |
| Source | [GrpcConnectionV1.HeartbeatTask](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java) calls `sendRequest` directly without registering an observer. [ProxyServiceChannel.onNext](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) checks the acknowledgment flag. |
| Initiator | A connected client with a positive heartbeat interval schedules the next heartbeat after sending. The message can carry the client's UUID. |
| Recipient | The proxy accepts heartbeats even before initialization. With `ack` set it echoes the outer ID and sends an empty heartbeat. |
| Thread | The scheduled task runs on the common pool. The client's response callback increments the acknowledgment counter under its observer lock. |
| Version | The v1 heartbeat carries optional UUID bytes at tag 1 and the acknowledgment flag at tag 2. Its envelope tags are 5 for a request and 8 for a response. |
| Outcome | An acknowledgment advances the counter. For an explicit poll it also removes the matching heartbeat request, delivers the acknowledgment and completes the observer. A no-ack poll completes locally after send. |
| Failure | Cancellation can still claim an explicit heartbeat waiting for acknowledgment. An acknowledged poll and a no-ack send have no pending entry left to cancel. |
| Test | [ProxyServiceIT.shouldAcceptHeartbeatBeforeInit](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/ProxyServiceIT.java) checks early acknowledgment. [GrpcConnectionV1CancellationTest](../../../coherence-grpc-client-common/src/test/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1CancellationTest.java) also checks pending, completed and periodic heartbeats with and without acknowledgment. |
| Owner | gRPC client maintainers |
| Question | Was the heartbeat a periodic send or an explicit poll still awaiting acknowledgment? |

## TCMP group delivery

For [Directed and Sequel](transport-formats.md) packets, compare the
recipient lists on **each part**. Types `0x0DDF00D3` and `0x0DDF00D4`
start the message. Types `0x0DDF00D7` and `0x0DDF00D8` continue it.

| Check | Evidence |
| --- | --- |
| Source | [Directed.selectType](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Directed.java) and [Sequel.selectType](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Sequel.java) choose the encoding independently. [Packet.isForMember](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Packet.java) checks the list or the local bit before decoding. |
| Initiator | The publisher sends a message to multiple members. A directed header includes a destination message ID per recipient. A sequel identifies the sender message and part index. |
| Recipient | Each addressed member confirms its own pieces. [PacketReceiver](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java) stores an early sequel until it can attach it to the first packet. |
| Thread | The sending path writes each packet. The receiving daemon confirms and reassembles it before service dispatch. |
| Version | The packet type selects the layout. `FEW` carries a byte count and 16-bit IDs. `MANY` carries a byte count of 32-bit masks. Above 255 recipients only the latter fits. Below that limit packing cost can favor masks. |
| Outcome | Three densely numbered members can get a `FEW` first packet and a `MANY` sequel. Correlate by sender and message ID even when the layout changes. |
| Failure | An ACK from one member cannot release another member’s outstanding confirmation. For a gap, inspect its [receive window](#a-gap-in-a-multipart-reply). |
| Test | [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java) decodes synthetic headers for both layouts. [MultipartTrace](../examples/MultipartTrace.java) checks reassembly for one destination only. |
| Owner | TCMP transport maintainers |
| Question | Which recipients remain on a retransmitted sequel after a partial group acknowledgment? |

## TCMP diagnostic exchange

A [diagnostic packet](transport-formats.md) (`0x0DDF00D0`) probes the
path while another packet approaches its delivery timeout.

| Check | Evidence |
| --- | --- |
| Source | [PacketPublisher.ResendQueue.onPacketLost](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketPublisher.java) schedules the probe. [PacketReceiver.onPacketDiagnostic](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java) handles it. |
| Initiator | The publisher limits probes per member in the diagnostic window. It can test the preferred port as well as the advertised port. |
| Recipient | The peer logs the packet and responds to the sender with a reduced TTL when the incoming TTL is positive. |
| Thread | The resend queue runs on the publisher thread. The receiving daemon asks its own publisher to send a response. |
| Version | [DiagnosticPacket.read](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/DiagnosticPacket.java) reads two member IDs, a TTL byte, a send timestamp and the preferred-port flag. This TTL limits the exchange between members. |
| Outcome | A returned probe establishes traffic in both directions at that moment. Check the original data packet’s ACK separately. |
| Failure | At zero TTL the exchange stops. A missing response by itself cannot distinguish the failed direction. |
| Test | [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java) checks the decoder with synthetic bytes. It does not drive a timeout or test both ports. |
| Owner | TCMP transport maintainers |
| Question | When only one port responds, which socket did the original data packet use? |

## TCMP request decoder

[Request](transport-formats.md) (`0x0DDF00D6`) has a decoder and an
unsupported receive path. Keep it in the inventory.

| Check | Evidence |
| --- | --- |
| Source | [Packet.instantiate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Packet.java) selects [Request](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/notifyPacket/Request.java). [PacketReceiver.onPacketRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java) throws `UnsupportedOperationException`. |
| Initiator | No active sender was identified in this checkout. For an actual resend, start at [PacketPublisher.onConfirmation](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketPublisher.java) and `doEarlyLossDetection` or inspect the resend timer. |
| Recipient | The packet addresses one member. The receiver can discard an unknown sender before dispatch. |
| Thread | The unsupported handler runs on the packet receiver thread if dispatch reaches it. |
| Version | [NotifyPacket.read](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/NotifyPacket.java) reads the two member IDs and count, then pairs of three-byte message IDs and part indexes. A readable header does not establish version support. |
| Outcome | The receiver has no implemented request action. Do not interpret an ordinary resend as evidence that this type was sent. |
| Failure | An exception at this handler calls for checking the decoded packet type and peer version before investigating application polls. |
| Test | [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java) checks construction and decoding only. It never dispatches the request. |
| Owner | TCMP transport maintainers |
| Question | Which older senders, if any, used this code and what compatibility assumption preserves it? |

## Cluster broadcast and binding probe

Distinguish [broadcast data and the multicast test marker](transport-formats.md)
by type and length. A listener can receive a unicast probe on a group port.

| Check | Evidence |
| --- | --- |
| Source | [Cluster.onBroadcastPacket and PacketListenerBU.onPacket](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) check different headers. [Broadcast.read](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Broadcast.java) decodes a matching discovery packet. |
| Initiator | A discovery sender emits a single broadcast packet. `PacketListenerBU.ensureBinding` sends a four-byte test marker to its own socket when checking the binding. |
| Recipient | The cluster queues matching broadcasts with the source address. The binding check inspects the marker locally and still delegates to `Cluster.onPacket`. |
| Thread | The listener checks the binding and cluster name. [PacketReceiver.onPacketBroadcast](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java) instantiates a message for a queued broadcast. |
| Version | `0x0DDF00D2` precedes the encoded cluster name, sender ID, message type and body length. `0x74657374` alone is the four-byte test marker. |
| Outcome | The broadcast needs no packet ACK. In group mode the exact marker can clear the suspect-binding flag without a service reply. |
| Failure | A different cluster name follows `onForeignPacket`. A successful self-probe does not prove that a different member received a multicast. |
| Test | [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java) decodes the broadcast and records the marker handler. It does not recreate a contested socket binding. |
| Owner | Cluster discovery maintainers |
| Question | After a port rebind, do remote broadcasts arrive as well as the local test marker? |

## Datagram name lookup

The [name lookup datagram](transport-formats.md) (`0x0DDF00DA`) bypasses
Grid message decoding. Check the attempt byte before looking for a reply.

| Check | Evidence |
| --- | --- |
| Source | [NSLookup.datagramLookupRaw](../../../coherence-discovery/src/main/java/com/tangosol/discovery/NSLookup.java) sends the query. [Cluster.NameService.onDatagramLookup](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) handles a matching name or wildcard. |
| Initiator | The client sends a nonzero attempt number, return address information, lookup key and optional member information. |
| Recipient | An accepting cluster can respond from the senior first. Other members become eligible at the attempt threshold derived from the retry limit. |
| Thread | The receiving packet listener calls the lookup directly. The client reads replies on its datagram socket. |
| Version | The same type identifies the reply with attempt zero. A zero result length represents a missing binding. A length of −1 indicates a result larger than 1,024 bytes. |
| Outcome | The client checks cluster and key, deduplicates responding clusters and follows the large-result indication with a TCP lookup. |
| Failure | An unready cluster can stay silent. Check the attempt count and matching name before treating silence as a missing key. |
| Test | [NSLookupTests.testLookupProxy](../../../test/functional/discovery/src/main/java/discovery/NSLookupTests.java) checks the returned proxy address. It does not force the datagram size limit or a missing reply. |
| Owner | Discovery and NameService maintainers |
| Question | Can the lookup complete over TCP when only the large-result indication returns over UDP? |

## Socket bus message layout

Follow the negotiated [socket bus layout](transport-formats.md) before decoding payloads.

| Check | Evidence |
| --- | --- |
| Source | [AbstractSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java) negotiates the highest common version. [SocketMessageBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/SocketMessageBus.java) uses `MessageConnection.prepareHeader` and `ReadBatch` to frame and decode messages. |
| Initiator | The sending application supplies a buffer sequence. The bus prepares a header and writes or queues the buffers. |
| Recipient | The reader waits for a complete body. A negative length selects `onControlMessage`. Other lengths describe application messages. |
| Thread | Header preparation can run on the producer thread. The receiving selection service drives the read batch. |
| Version | Versions 0–4 use a signed four-byte length. Versions 5–6 use an eight-byte length followed by four-byte body and header CRCs. Version 6 requires a driver that opts in to bus identity. |
| Outcome | The reader delivers one complete message to the collector even if several reads were needed. |
| Failure | A nonzero CRC mismatch with checking enabled fails the read. A zero CRC field suppresses that check. |
| Test | [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java) checks layout sizes. [SocketBusPeerIdentityTest.shouldFallBackToEndpointIdentityWithALegacyPeer](../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/internal/net/socketbus/SocketBusPeerIdentityTest.java) exchanges messages with legacy versions 0–5. Neither forces CRC corruption. |
| Owner | Socket bus framing and driver negotiation. |
| Question | Which version did the two endpoints actually negotiate, and how many body bytes were still outstanding? |

## Socket bus connection selection

Read the [connection codes](transport-formats.md) during the handshake, before normal framing.

| Check | Evidence |
| --- | --- |
| Source | [AbstractSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java) handles the introduction and distinguishes `CONNECT_NEW` (0) from `CONNECT_MIGRATE` (1). |
| Initiator | The opening peer requests a new logical connection or a replacement socket for an existing connection. |
| Recipient | The accepting bus matches the introduction to its connection and checks the supplied identities. |
| Thread | Selection callbacks belong to a transport epoch. A stale callback cannot install its old socket over a newer transport. |
| Version | Version 0 assumes a new connection. Version 1 adds the code. Versions 2–3 send the local identity for a new connection or expected peer identity on migration. Version 4 adds both identities and version 6 adds bus identity. |
| Outcome | A successful migration retains the logical connection and begins stream synchronization. |
| Failure | A different bus at the same contact address cannot take over a migration bound to the original bus identity. |
| Test | [SocketBusPeerIdentityTest](../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/internal/net/socketbus/SocketBusPeerIdentityTest.java) exercises `shouldMigrateThroughAnAdvertisedContactAlias` and `shouldRejectMigrationToADifferentBusIdentity`. These cases exercise identity checks, without forcing a lost receipt. |
| Owner | Socket bus connection lifecycle. |
| Question | Does the address identify the original peer, an alias, or another bus now listening at that address? |

## Socket bus receipt exchange

Use the [receipt frame](transport-formats.md) to distinguish a transport acknowledgment from a service response.

| Check | Evidence |
| --- | --- |
| Source | [BufferedSocketBus.writeMsgReceipt and processReceipt](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) encode and apply receipt counts. [MessageHandler.processReceipt](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java) handles returned tokens. |
| Initiator | The writer requests receipts and can return receipts owed to the peer in the same frame. |
| Recipient | The peer reads `MSG_RECEIPT` (1) and two signed integers for requested and returned counts. |
| Thread | The receiving connection advances the resend queue through `WriteBatch.ack` and passes tokens to the collector outside the lock. |
| Version | The signed length is −9. The frame occupies 13 bytes through version 4 and 25 bytes from version 5. |
| Outcome | A negative request count or zero maximum delay prompts an immediate flush of pending receipts. |
| Failure | A missing receipt can keep a batch available for replay. A returned token does not establish successful application processing. |
| Test | [SocketBusCommandOwnershipTest.shouldPreserveReceiptDrainBatching](../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/internal/net/socketbus/SocketBusCommandOwnershipTest.java) checks a three-token drain on release. It does not check completion of a remote service request. [Pause a worker after a partial write](../protocols/transport.md#pause-a-worker-after-a-partial-write) to check the released buffer and open poll together. |
| Owner | Socket bus receipt accounting and the consuming collector. |
| Question | Was the missing item a transport token or a response to a service request? |

## Socket bus stream synchronization

Compare both peers’ counters in the [synchronization frame](transport-formats.md) before interpreting a replay.

| Check | Evidence |
| --- | --- |
| Source | [BufferedSocketBus.onMigration and processSync](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) rewind unacknowledged batches and reconcile stream positions. |
| Initiator | Each migrating writer prepends `MSG_SYNC` (2) with two longs for outbound deliveries acknowledged and inbound messages received. |
| Recipient | The receiving connection compares the peer’s counters with its own. Command 0 requests no action. Bit 1 requests a diagnostic dump after repeated stalls, subject to local settings. |
| Thread | The connection processes synchronization before replayed application frames on the replacement socket. |
| Version | Versions 1–2 have a 17-byte body. Version 3 adds the command byte for 18 bytes. Version 0 has no migration. |
| Outcome | The reader skips incoming duplicates equal to its received count minus the peer’s acknowledged count. The synchronization frame itself is excluded from replay accounting. |
| Failure | If either side reports more acknowledged deliveries than the other side received, the connection schedules a disconnect. |
| Test | [SocketBusPeerIdentityTest.shouldMigrateThroughAnAdvertisedContactAlias](../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/internal/net/socketbus/SocketBusPeerIdentityTest.java) sends after migration. It does not force duplicate replay or trigger a dump. |
| Owner | Socket bus migration and replay. |
| Question | Do the two counter pairs describe a replayable gap or an impossible acknowledgment? |
