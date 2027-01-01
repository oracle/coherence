<!--
  Copyright (c) 2000, 2027, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# What does this Grid message do?

Find the name below, then open the [registry for the receiving service](grid-messages.md)
for the exact type, implementation, handler and poll. Each name appears once here.
Inherited messages can add work in a subclass. Check the sender before concluding
that a registered message crosses the network or still has a caller.

For type 42 compare [service join](behavior.md#service-join-request),
[ownership](behavior.md#ownership-response) and [lease updates](behavior.md#lease-update-request).
For types 52, 62, 73, 87 and 92 follow [filter requests](behavior.md#filter-requests).

## Service threads and configuration

Follow the [service lifecycle](../components/services.md) and [poll](../concepts/messaging.md) in the receiving service.

| Message | Purpose and next check |
| --- | --- |
| `NotifyStartup`, `NotifyShutdown` | [Advance local startup](behavior.md#startup-and-client-readiness) or initiate shutdown. Compare [Grid](behavior.md#grid-shutdown), [cluster departure](behavior.md#cluster-service-shutdown) and [ownership handoff](behavior.md#partitioned-service-shutdown). |
| `NotifyMemberJoined`, `NotifyMemberLeaving`, `NotifyMemberLeft` | [Signal cluster membership changes](behavior.md#local-membership-announcements) to local services. Check the receiver for a specialized handler before expecting any action. |
| `NotifyServiceAnnounced`, `NotifyServiceJoining` | Announce a previously unavailable service or ask a local service to validate admission. Only the latter needs a joining decision. |
| `NotifyServiceLeaving`, `NotifyServiceLeft` | Process an impending or completed service departure locally. Check [endpoint release and outstanding polls](behavior.md#service-departure-and-pending-polls). |
| `NotifyResponse` | Return an internal result. ClusterService resumes the saved continuation if present. |
| `MemberWelcomeRequest`, `MemberWelcome` | Compare service membership and supply configuration. Inspect rejection and any partition or topic configuration in the reply. |
| `MemberConfigUpdate` | Publish one member's configuration change. Partitioned services also inspect `ownership-enabled`. |
| `ConfigRequest`, `ConfigResponse` | Ask the configuration coordinator to change the shared map. Check [acceptance and retries](behavior.md#configuration-request-and-retry). |
| `ConfigUpdate`, `ConfigSync` | Distribute a change or [synchronize map contents](behavior.md#configuration-snapshot-after-departure). Check which member coordinates this map and whether the recipient has synchronized. |
| `Acknowledgement`, `Response` | Satisfy a poll with a [simple acknowledgment](behavior.md#roll-call-acknowledgment) or a [result code and value](behavior.md#interpret-a-grid-response). Find the originating request before interpreting success. |
| `PingRequest` | Obtain a reply after flushing in-flight traffic between two service members. Check the destination and response poll. |
| `NotifyPollClosed` | [Close a poll or report a departed target](behavior.md#poll-closure). Other targets can still be outstanding. |
| `BusEventMessage`, `NotifyMessageReceipt` | Pass a [bus event](behavior.md#bus-events-on-the-service-thread) to the service thread or invoke the original message's [delivery callback](behavior.md#delivery-receipts). Distinguish [delivery](../protocols/transport.md) from a result. |

## Cluster membership and service admission

Start in [ClusterService](grid-messages.md#clusterservice). The [join lookup](message-types.md) lists the IDs and links both walkthroughs.

| Message | Purpose and next check |
| --- | --- |
| `NewMemberAnnounce`, `NewMemberAnnounceReply`, `NewMemberAnnounceWait` | Discover the cluster. Distinguish the senior's timing reply from a peer asking the applicant to wait. |
| `NewMemberRequestId`, `NewMemberRequestIdReply` | Ask the senior for a member ID and learn the assignment. Check the applicant's identity. |
| `NewMemberRequestIdWait`, `NewMemberRequestIdReject` | Defer or refuse the ID request. Inspect the rejection reason before predicting a restart. |
| `NewMemberTimestampRequest`, `NewMemberTimestampResponse` | Exchange the licensed client count. Despite the names, the handler computes a limit from license entries. |
| `NewMemberInduct`, `MemberJoined` | Give the joiner its initial view and tell existing peers about admission. On other Grid services, `MemberJoined` reports completed service startup. |
| `NewMemberWelcomeRequest`, `NewMemberWelcome`, `NewMemberWelcomeAnnounce` | Collect peers' running service details. An announcement during this phase points to outstanding welcome replies. |
| `MemberLeaving`, `MemberLeft` | Announce departure or report departed identities. Check for recent departures supplied during induction. |
| `ServiceRegisterRequest`, `ServiceRegister` | Obtain a service ID and propagate or return the name, type and ID association. |
| `ServiceJoinRequest`, `ServiceJoining`, `ServiceUpdateResponse` | Request admission, collect peer decisions and acknowledge updates. Match the response to the right [admission poll](../protocols/service-join.md). |
| `ServiceJoined`, `ServiceLeaving`, `ServiceLeft` | Record startup, impending departure or removal of a service member in the cluster's service directory. |
| `ServiceQuiescenceRequest`, `NotifyServiceQuiescence` | Coordinate suspension or resumption across the cluster and notify local services. Check the service scope and pending responses. |
| `DrainRequest` | [Route a member drain command](behavior.md#coordinate-a-member-drain) to `MemberDrainCoordinator.receive`. Check the command and current senior if authority changed. |
| `MemberHeartbeat`, `SeniorMemberHeartbeat` | Compare the [three heartbeat paths](../protocols/liveness.md#distinguish-the-heartbeats). Check senior identity when views diverge. |
| `SeniorMemberPanic`, `SeniorMemberKill` | Report conflicting senior claims or direct a member to stop. Inspect the suspected member and senior validation first. |
| `NotifyTcmpTimeout`, `NotifyIpTimeout` | Hand undeliverable packet or address timeout evidence to ClusterService. Follow the [liveness decision](../protocols/liveness.md). |
| `WitnessRequest`, `QuorumRollCall` | Seek another member's assessment of a suspect or poll for reachable members. Check replies before inferring eviction. |
| `Heartbeat` | [TransportService](grid-messages.md#transportservice) sends this on idle connections. Check the peer version and idle window. |

## Ownership, recovery and storage

Follow [ownership changes](../protocols/ownership-change.md) and
[recovery from persistent stores](../protocols/recovery.md) in [PartitionedCache](grid-messages.md#partitionedcache) and [PagedTopic](grid-messages.md#pagedtopic).

| Message | Purpose and next check |
| --- | --- |
| `OwnershipRequest`, `OwnershipResponse` | Compare assignments and resolve orphaned partitions. Check the senior's query flag and any conflicting views. |
| `DistributionRequest`, `DistributionPlanUpdate`, `PartitionStatsUpdate` | [Suggest a redistribution, publish a plan or feed statistics to the strategy](behavior.md#distribution-advice-and-requests). Check actual transfers separately. |
| `TransferRequest`, `TransferResponse` | [Transfer partition data and report acceptance](behavior.md#transfer-fragments). Check [both transfer polls](../protocols/ownership-change.md#trace-the-two-transfer-polls). |
| `BackupAssignment`, `BackupConfirmRequest` | [Coordinate the backup handoff or confirm the old owner's state after a failed transfer](behavior.md#backup-handoff). Identify both owners. |
| `PartitionSwapRequest`, `PartitionVersionSyncRequest` | [Exchange adjacent ownership slots or synchronize partition versions with backups](behavior.md#backup-order-and-version). Compare owner order and version separately. |
| `PartitionAbandonRequest` | Follow the registered [abandonment chain](behavior.md#abandon-ownership). Snapshot recovery can abandon partitions directly. |
| `NotifySnapshotRecoverRequest`, `PartitionRecoverRequest` | [Start snapshot recovery locally or schedule partition recovery jobs from persistent storage](behavior.md#snapshot-recovery-and-notification). Compare the [recovery and assignment sets](../protocols/recovery.md#follow-a-store-onto-a-worker). |
| `PartitionRecoverCleanup`, `MemberRecovered` | Remove obsolete persisted partitions or announce recovery completion. Distinguish cleanup work from the recovery event. |
| `SnapshotRequest`, `SnapshotArchiveRequest`, `SnapshotListRequest` | [Create, remove or enumerate snapshots and stores](behavior.md#snapshot-inventory-and-creation). Check [archive direction](behavior.md#archive-or-retrieve-a-snapshot) separately. |
| `StorageIdRequest`, `StorageConfirmRequest` | Ask the senior to create or destroy named storage, or confirm its presence on storage members. Check the assigned ID. |

## Cache operations and results

Start with the [write path](../protocols/single-key-put.md). For partial results, compare the original targets with rejected partitions before retrying.

| Message | Purpose and next check |
| --- | --- |
| `ContainsKeyRequest`, `ContainsAllRequest`, `ContainsValueRequest` | Check [one key](behavior.md#single-key-reads-and-removal) or [combine owner results](behavior.md#read-keys-and-count-entries) for a key set or value. |
| `GetRequest`, `GetAllRequest`, `SizeRequest` | Compare [one read](behavior.md#single-key-reads-and-removal) with [bulk reads and counts](behavior.md#read-keys-and-count-entries). |
| `PutRequest`, `PutAllRequest`, `RemoveRequest`, `RemoveAllRequest` | Compare a [put](behavior.md#a-put-with-a-missing-reply), [remove](behavior.md#single-key-reads-and-removal) and [bulk changes](behavior.md#bulk-writes-and-removals). |
| `ClearRequest` | Check [clear versus truncate](behavior.md#clear-or-truncate) before choosing the worker or service thread. |
| `InvokeRequest`, `InvokeAllRequest`, `InvokeFilterRequest` | Run an entry processor on [explicit keys](behavior.md#invoke-and-aggregate-explicit-keys) or a [filter selection](behavior.md#filter-requests). |
| `ReadOnlyInvokeRequest`, `ReadOnlyInvokeAllRequest`, `ReadOnlyInvokeFilterRequest` | Trace [read-only execution](behavior.md#read-only-entry-processors) for one key, a key collection or a filter. |
| `MemberInvokeAllRequest`, `ReadOnlyMemberInvokeAllRequest` | Keep [all local keys together](behavior.md#invoke-and-aggregate-explicit-keys) even above the split threshold. |
| `PartitionedInvokeAllRequest`, `ReadOnlyPartitionedInvokeAllRequest`, `PartitionedInvokeResponse` | Schedule [one job per partition](behavior.md#invoke-and-aggregate-explicit-keys) and track asynchronous replies by partition. |
| `PartitionedInvokeFilterRequest`, `ReadOnlyPartitionedInvokeFilterRequest` | Apply the [filter](behavior.md#filter-requests) to each partition independently. |
| `AggregateAllRequest`, `AggregateFilterRequest` | Compare aggregation for [explicit keys](behavior.md#invoke-and-aggregate-explicit-keys) and [filters](behavior.md#filter-requests). |
| `ContinuousAggregationRequest` | [Register or unregister a maintained aggregation definition](behavior.md#continuous-aggregation-definitions). Check the registry first. PagedTopic omits this type. |
| `IndexRequest`, `UpdateIndexRequest` | [Handle index changes on the service thread or defer local index work after transfer or restore](behavior.md#index-definition-and-rebuild). Check rebuild completion separately. |
| `KeyIteratorRequest`, `QueryRequest`, `QueryResponse` | [Iterate member keys or return matching keys or entries for a filter](behavior.md#query-fragments-and-retries). Inspect rejected partitions in the response. |
| `PartitionedQueryRequest`, `PartitionedQueryResponse` | [Stream large query results](behavior.md#query-fragments-and-retries). Check which result fragments the request poll has received. |
| `PartialMapResponse`, `PartialValueResponse` | [Return a partial map or value together with rejected partitions](behavior.md#partial-map-and-value-results). Match each result to the requesting operation. |
| `LockRequest`, `UnlockRequest`, `BackupLockRequest` | [Acquire or release a key lock and replicate the change](behavior.md#key-locks-and-backup-leases). Check the holder and the backup response. |
| `KeyListenerRequest`, `KeyListenerAllRequest`, `ListenerRequest` | [Add or remove listeners by key, key set or filter](behavior.md#key-listener-registration-and-backups). Compare [filter listeners and triggers](behavior.md#filter-listeners-and-triggers). |
| `BackupListenerRequest`, `BackupListenerAllRequest` | [Back up key listener state individually or in batches](behavior.md#key-listener-registration-and-backups). Check the target partitions during failover. |
| `MapEvent` | Deliver a remote change notification. Follow `onMapEvent` to the listener separately from the caller's response. |
| `BackupSingleRequest`, `BackupAllRequest` | Apply single-key or batched backup work. Check ownership, version and any deferred completion. |

## Replicas, invocations, proxies and topics

Compare [lease reassignment](../protocols/replicated-cache.md#trace-an-issuer-departure),
[ordered invocation](behavior.md#correlate-an-invocation-reply),
[proxy redirection](behavior.md#redirect-a-proxy-connection) and
[subscriber assignment](../protocols/topics.md#trace-a-channel-assignment).

| Message | Purpose and next check |
| --- | --- |
| `CacheUpdateRequest`, `CacheUpdate` | Populate [replicas](../protocols/replicated-cache.md) with each sender's resources. Check the cache index and missing contributors. |
| `LeaseIssueRequest`, `LeaseIssue` | Request a lease and distribute its identity. Identify the issuer before tracing a lock or update. |
| `LeaseLockRequest`, `LeaseLock`, `LeaseUnlockRequest`, `LeaseUnlock` | Request and propagate lease assignment or release. Check holder and expiry. |
| `LeaseUpdateRequest`, `LeaseUpdate`, `LeaseRemoveRequest`, `LeaseRemove` | Ask the issuer to update or remove a resource and distribute the decision. Compare lease and resource versions. |
| `LeaseRemoveAll`, `ResourceRemove` | [Optimistic](grid-messages.md#optimistic) clears a cache by index. [SimpleCache](grid-messages.md#simplecache) removes a resource using type 2, which other services use for a response. |
| `InvocationRequest`, `InvocationResponse`, `InvocationMessage` | Run an [invocable](../protocols/invocation.md) with a result exchange or a one-way send. Check for an observer when tracing `execute`. |
| `RedirectRequest`, `NotifyConnectionOpened`, `NotifyConnectionClosed` | The acceptor asks [ProxyService](grid-messages.md#proxyservice) about redirection or reports connection lifecycle changes. Check the chosen proxy. |
| `NotifyConnectionOpen`, `NotifyConnectionClose` | Dispatch [Extend client](../protocols/extend.md) membership events on member-aware services. Check the [client identity and version gate](behavior.md#client-connection-events). |
| `SetChannelCountRequest`, `ChannelCountConfirmRequest` | Request a [topic](../protocols/topics.md) channel count and confirm the required minimum. Compare the configured and effective counts. |
| `SubscriberIdRequest`, `SubscriberConfirmRequest` | Coordinate subscription and subscriber changes with the senior or confirm subscriber presence on a member. Check both identities. |
| `GetRemainingMessagesRequest` | Calculate remaining messages. Verify both subscription and content storage before interpreting the partial count. |

[Grid catalog](grid-messages.md) · [Catalog selection](catalog.md) · [Internals guide](../README.md)
