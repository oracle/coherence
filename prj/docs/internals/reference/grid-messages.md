<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Grid message catalog

These tables come from initialized service registries. [Check or regenerate the catalog](catalog.md).

[ClusterService](#clusterservice) · [PartitionedCache](#partitionedcache) · [ReplicatedCache](#replicatedcache) · [TransportService](#transportservice) · [InvocationService](#invocationservice) · [ProxyService](#proxyservice) · [PagedTopic](#pagedtopic) · [Optimistic](#optimistic) · [SimpleCache](#simplecache) · [ClusterServiceBase](#clusterservicebase) · [JSON](grid-messages.json)

Choose the dispatching service first. Each class links to its outer Java file.
Search that file for the nested class. The last part of the message class
name is its registered name unless the row lists an alias. If the class
inherits `onReceived()`, follow the link to the class that declares it.
A dash means the message does not extend `RequestMessage`. The default
`Message.onReceived()` does nothing. For a reply, follow the originating poll.
Compare [type 42 across services](behavior.md#service-join-request),
[shutdown handlers](behavior.md#grid-shutdown) and
[filter requests](behavior.md#filter-requests).
For filter requests, the JSON links the inherited reader and the
[body decoder](catalog.md#find-the-filter-decoder) separately.
See [join message semantics](message-types.md) and [reply correlation](../concepts/messaging.md#how-a-reply-finds-its-request).

## ClusterService

Registry for [`Cluster.ClusterService`][com.tangosol.coherence.component.net.Cluster] (60 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Cluster.ClusterService.NotifyConnectionClose`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -23 | [`Cluster.ClusterService.NotifyConnectionOpen`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -22 | [`Cluster.ClusterService.NotifyServiceQuiescence`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.ClusterService.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.net.Cluster] |
| -21 | [`Cluster.ClusterService.BusEventMessage`][com.tangosol.coherence.component.net.Cluster] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Cluster.ClusterService.NotifyResponse`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| -18 | [`Cluster.ClusterService.ConfigUpdate`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -17 | [`Cluster.ClusterService.ConfigSync`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -16 | [`Cluster.ClusterService.ConfigResponse`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Cluster.ClusterService.ConfigRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Cluster.ClusterService.NotifyStartup`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -13 | [`Cluster.ClusterService.NotifyShutdown`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| -12 | [`Cluster.ClusterService.NotifyServiceLeft`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -11 | [`Cluster.ClusterService.NotifyServiceLeaving`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -10 | [`Cluster.ClusterService.NotifyServiceJoining`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Cluster.ClusterService.NotifyServiceAnnounced`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Cluster.ClusterService.NotifyPollClosed`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -7 | [`Cluster.ClusterService.NotifyMessageReceipt`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -6 | [`Cluster.ClusterService.NotifyMemberLeft`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| -5 | [`Cluster.ClusterService.NotifyMemberLeaving`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Cluster.ClusterService.NotifyMemberJoined`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Cluster.ClusterService.MemberConfigUpdate`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -2 | [`Cluster.ClusterService.MemberWelcome`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -1 | [`Cluster.ClusterService.MemberWelcomeRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.ClusterService.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 1 | [`Cluster.ClusterService.Acknowledgement`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Cluster.ClusterService.Response`][com.tangosol.coherence.component.net.Cluster] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Cluster.ClusterService.PingRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.ClusterService.PingRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 4 | [`Cluster.ClusterService.MemberJoined`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 6 | [`Cluster.ClusterService.NewMemberInduct`][com.tangosol.coherence.component.net.Cluster] | Same class | — |
| 7 | [`Cluster.ClusterService.NewMemberAnnounce`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberAnnounce`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 8 | [`Cluster.ClusterService.NewMemberAnnounceReply`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberAnnounceReply`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 9 | [`Cluster.ClusterService.NewMemberAnnounceWait`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberAnnounceWait`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 10 | [`Cluster.ClusterService.NewMemberRequestId`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberRequestId`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 11 | [`Cluster.ClusterService.NewMemberRequestIdReject`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberRequestIdReject`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 12 | [`Cluster.ClusterService.NewMemberRequestIdReply`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberRequestIdReply`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 13 | [`Cluster.ClusterService.NewMemberRequestIdWait`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberRequestIdWait`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 17 | [`Cluster.ClusterService.SeniorMemberHeartbeat`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.SeniorMemberHeartbeat`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 33 | [`Cluster.ClusterService.MemberHeartbeat`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.MemberHeartbeat`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 35 | [`Cluster.ClusterService.MemberLeaving`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.MemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 36 | [`Cluster.ClusterService.MemberLeft`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.MemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 37 | [`Cluster.ClusterService.NewMemberWelcome`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 38 | [`Cluster.ClusterService.NewMemberWelcomeAnnounce`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberWelcomeAnnounce`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 39 | [`Cluster.ClusterService.NewMemberWelcomeRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.NewMemberWelcomeRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 40 | [`Cluster.ClusterService.SeniorMemberKill`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.SeniorMemberKill`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 41 | [`Cluster.ClusterService.SeniorMemberPanic`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.SeniorMemberPanic`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 42 | [`Cluster.ClusterService.ServiceJoinRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceJoinRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.ServiceJoinRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 43 | [`Cluster.ClusterService.ServiceJoining`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.ServiceJoining.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 44 | [`Cluster.ClusterService.ServiceLeaving`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 45 | [`Cluster.ClusterService.ServiceLeft`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 46 | [`Cluster.ClusterService.ServiceRegister`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceRegister`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.ServiceRegister.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 47 | [`Cluster.ClusterService.ServiceRegisterRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceRegisterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.ServiceRegisterRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 48 | [`Cluster.ClusterService.ServiceUpdateResponse`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 49 | [`Cluster.ClusterService.ServiceJoined`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 51 | [`Cluster.ClusterService.NewMemberTimestampRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NewMemberTimestampRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.NewMemberTimestampRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 52 | [`Cluster.ClusterService.NewMemberTimestampResponse`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 53 | [`Cluster.ClusterService.QuorumRollCall`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.QuorumRollCall`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.QuorumRollCall.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 54 | [`Cluster.ClusterService.NotifyTcmpTimeout`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NotifyTcmpTimeout`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 55 | [`Cluster.ClusterService.NotifyIpTimeout`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.NotifyIpTimeout`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | — |
| 56 | [`Cluster.ClusterService.WitnessRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.WitnessRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.WitnessRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 57 | [`Cluster.ClusterService.ServiceQuiescenceRequest`][com.tangosol.coherence.component.net.Cluster] | [`ClusterService.ServiceQuiescenceRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Cluster.ClusterService.ServiceQuiescenceRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 58 | [`ClusterService.DrainRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.DrainRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |

## PartitionedCache

Registry for [`PartitionedCache`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] (88 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`PartitionedService.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`PartitionedService.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`PartitionedService.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`PartitionedService.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -2 | [`PartitionedCache.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | — |
| -1 | [`PartitionedCache.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 18 | [`Grid.MemberRecovered`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 33 | [`PartitionedCache.OwnershipRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.OwnershipRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.OwnershipRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 34 | [`PartitionedCache.TransferRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.TransferRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.TransferRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 35 | [`PartitionedCache.DistributionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.DistributionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.DistributionRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 36 | [`PartitionedService.DistributionPlanUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 37 | [`PartitionedService.BackupAssignment`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 38 | [`PartitionedService.TransferResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | [`PartitionedService.TransferResponse.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 39 | [`PartitionedCache.PartitionSwapRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionSwapRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionSwapRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 40 | [`PartitionedCache.BackupConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.BackupConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.BackupConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 41 | [`PartitionedCache.PartitionVersionSyncRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionVersionSyncRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionVersionSyncRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 42 | [`PartitionedService.OwnershipResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 43 | [`PartitionedCache.PartitionRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionRecoverRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 44 | [`PartitionedService.NotifySnapshotRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 45 | [`PartitionedService.PartitionRecoverCleanup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 46 | [`PartitionedCache.PartitionAbandonRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ChainedRequest`][com.tangosol.coherence.component.net.message.requestMessage.ChainedRequest] | [`PartitionedService.PartitionAbandonRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 47 | [`PartitionedCache.SnapshotRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.SnapshotRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.SnapshotRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 48 | [`PartitionedCache.SnapshotListRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.SnapshotListRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.SnapshotListRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 49 | [`PartitionedService.SnapshotArchiveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | [`PartitionedService.SnapshotArchiveRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 50 | [`PartitionedService.PartitionStatsUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 51 | [`PartitionedCache.AggregateAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.AggregateAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 52 | [`PartitionedCache.AggregateFilterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.AggregateFilterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 53 | [`PartitionedCache.BackupAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupMultiRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest] | [`PartitionedCache.BackupAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 54 | [`PartitionedCache.ClearRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.ClearRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 55 | [`PartitionedCache.ContainsAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ContainsAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 56 | [`PartitionedCache.ContainsKeyRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.ContainsKeyRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 57 | [`PartitionedCache.ContainsValueRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ContainsValueRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 58 | [`PartitionedCache.GetAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.GetAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 59 | [`PartitionedCache.GetRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.GetRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 60 | [`PartitionedCache.IndexRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.IndexRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 61 | [`PartitionedCache.InvokeAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.InvokeAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 62 | [`PartitionedCache.InvokeFilterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.InvokeFilterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 63 | [`PartitionedCache.InvokeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.InvokeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 64 | [`PartitionedCache.KeyIteratorRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.KeyIteratorRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 65 | [`PartitionedCache.KeyListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.KeyListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 66 | [`PartitionedCache.ListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 67 | [`PartitionedCache.LockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.LockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 68 | [`PartitionedCache.MapEvent`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | — |
| 69 | [`PartitionedCache.PartialMapResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 70 | [`PartitionedCache.PartialValueResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 71 | [`PartitionedCache.PutAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.PutAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 72 | [`PartitionedCache.PutRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.PutRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 73 | [`PartitionedCache.QueryRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.QueryRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 74 | [`PartitionedCache.QueryResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 75 | [`PartitionedCache.RemoveAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.RemoveAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 76 | [`PartitionedCache.RemoveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.RemoveRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 77 | [`PartitionedCache.SizeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.SizeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 78 | [`PartitionedCache.StorageIdRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.StorageIdRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 79 | [`PartitionedCache.UnlockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.UnlockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 80 | [`PartitionedCache.BackupSingleRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupSingleRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 81 | [`PartitionedCache.BackupLockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupLockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 82 | [`PartitionedCache.BackupListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 83 | [`PartitionedCache.StorageConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.StorageConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 84 | [`PartitionedCache.UpdateIndexRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.UpdateIndexRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 85 | [`PartitionedCache.KeyListenerAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.KeyListenerAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 86 | [`PartitionedCache.BackupListenerAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupMultiRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest] | [`PartitionedCache.BackupListenerAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 87 | [`PartitionedCache.PartitionedQueryRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.PartitionedQueryRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 88 | [`PartitionedCache.PartitionedQueryResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 89 | [`PartitionedCache.ContinuousAggregationRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.ContinuousAggregationRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 90 | [`PartitionedCache.ReadOnlyInvokeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.InvokeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 91 | [`PartitionedCache.ReadOnlyInvokeAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedCache.InvokeAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedCache.InvokeAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 92 | [`PartitionedCache.ReadOnlyInvokeFilterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.InvokeFilterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |

## ReplicatedCache

Registry for [`ReplicatedCache`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] (39 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 33 | [`ReplicatedCache.LeaseIssue`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 34 | [`ReplicatedCache.LeaseIssueRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 35 | [`ReplicatedCache.LeaseLock`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 36 | [`ReplicatedCache.LeaseLockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 37 | [`ReplicatedCache.LeaseRemove`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 38 | [`ReplicatedCache.LeaseRemoveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 39 | [`ReplicatedCache.LeaseUnlock`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 40 | [`ReplicatedCache.LeaseUnlockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 41 | [`ReplicatedCache.LeaseUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 42 | [`ReplicatedCache.LeaseUpdateRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 43 | [`ReplicatedCache.CacheUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 44 | [`ReplicatedCache.CacheUpdateRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`ReplicatedCache.CacheUpdateRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] |

## TransportService

Registry for [`Cluster.TransportService`][com.tangosol.coherence.component.net.Cluster] (28 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Cluster.TransportService.NotifyConnectionClose`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -23 | [`Cluster.TransportService.NotifyConnectionOpen`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -22 | [`Cluster.TransportService.NotifyServiceQuiescence`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.TransportService.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.net.Cluster] |
| -21 | [`Cluster.TransportService.BusEventMessage`][com.tangosol.coherence.component.net.Cluster] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Cluster.TransportService.NotifyResponse`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Cluster.TransportService.ConfigUpdate`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -17 | [`Cluster.TransportService.ConfigSync`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -16 | [`Cluster.TransportService.ConfigResponse`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Cluster.TransportService.ConfigRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Cluster.TransportService.NotifyStartup`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -13 | [`Cluster.TransportService.NotifyShutdown`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -12 | [`Cluster.TransportService.NotifyServiceLeft`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -11 | [`Cluster.TransportService.NotifyServiceLeaving`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -10 | [`Cluster.TransportService.NotifyServiceJoining`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Cluster.TransportService.NotifyServiceAnnounced`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Cluster.TransportService.NotifyPollClosed`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -7 | [`Cluster.TransportService.NotifyMessageReceipt`][com.tangosol.coherence.component.net.Cluster] | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -6 | [`Cluster.TransportService.NotifyMemberLeft`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Cluster.TransportService.NotifyMemberLeaving`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Cluster.TransportService.NotifyMemberJoined`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Cluster.TransportService.MemberConfigUpdate`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -2 | [`Cluster.TransportService.MemberWelcome`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| -1 | [`Cluster.TransportService.MemberWelcomeRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.TransportService.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 1 | [`Cluster.TransportService.Acknowledgement`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Cluster.TransportService.Response`][com.tangosol.coherence.component.net.Cluster] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Cluster.TransportService.PingRequest`][com.tangosol.coherence.component.net.Cluster] | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Cluster.TransportService.PingRequest.Poll`][com.tangosol.coherence.component.net.Cluster] |
| 4 | [`Cluster.TransportService.MemberJoined`][com.tangosol.coherence.component.net.Cluster] | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | — |
| 33 | [`Cluster.TransportService.Heartbeat`][com.tangosol.coherence.component.net.Cluster] | [`Message`][com.tangosol.coherence.component.net.Message] | — |

## InvocationService

Registry for [`InvocationService`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService] (30 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 33 | [`InvocationService.InvocationRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService] | Same class | [`InvocationService.InvocationRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService] |
| 34 | [`InvocationService.InvocationResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 35 | [`InvocationService.InvocationMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService] | Same class | — |

## ProxyService

Registry for [`ProxyService`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService] (30 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 257 | [`ProxyService.NotifyConnectionOpened`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService] | Same class | — |
| 258 | [`ProxyService.NotifyConnectionClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService] | Same class | — |
| 259 | [`ProxyService.RedirectRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |

## PagedTopic

Registry for [`PagedTopic`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] (89 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`PartitionedService.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`PagedTopic.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`PartitionedService.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`PartitionedService.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`PartitionedService.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| -2 | [`PagedTopic.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | — |
| -1 | [`PagedTopic.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | [`PartitionedCache.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedCache.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 18 | [`Grid.MemberRecovered`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 33 | [`PartitionedCache.OwnershipRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.OwnershipRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.OwnershipRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 34 | [`PartitionedCache.TransferRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.TransferRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.TransferRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 35 | [`PartitionedCache.DistributionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.DistributionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.DistributionRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 36 | [`PartitionedService.DistributionPlanUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 37 | [`PartitionedService.BackupAssignment`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 38 | [`PartitionedService.TransferResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | [`PartitionedService.TransferResponse.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 39 | [`PartitionedCache.PartitionSwapRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionSwapRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionSwapRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 40 | [`PartitionedCache.BackupConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.BackupConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.BackupConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 41 | [`PartitionedCache.PartitionVersionSyncRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionVersionSyncRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionVersionSyncRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 42 | [`PartitionedService.OwnershipResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 43 | [`PartitionedCache.PartitionRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.PartitionRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.PartitionRecoverRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 44 | [`PartitionedService.NotifySnapshotRecoverRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 45 | [`PartitionedService.PartitionRecoverCleanup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 46 | [`PartitionedCache.PartitionAbandonRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ChainedRequest`][com.tangosol.coherence.component.net.message.requestMessage.ChainedRequest] | [`PartitionedService.PartitionAbandonRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 47 | [`PartitionedCache.SnapshotRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.SnapshotRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.SnapshotRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 48 | [`PartitionedCache.SnapshotListRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`PartitionedService.SnapshotListRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | [`PartitionedService.SnapshotListRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 49 | [`PartitionedService.SnapshotArchiveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | [`PartitionedService.SnapshotArchiveRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] |
| 50 | [`PartitionedService.PartitionStatsUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService] | Same class | — |
| 51 | [`PartitionedCache.AggregateAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.AggregateAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 52 | [`PartitionedCache.AggregateFilterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.AggregateFilterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 53 | [`PartitionedCache.BackupAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupMultiRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest] | [`PartitionedCache.BackupAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 54 | [`PartitionedCache.ClearRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.ClearRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 55 | [`PartitionedCache.ContainsAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ContainsAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 56 | [`PartitionedCache.ContainsKeyRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.ContainsKeyRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 57 | [`PartitionedCache.ContainsValueRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ContainsValueRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 58 | [`PartitionedCache.GetAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.GetAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 59 | [`PartitionedCache.GetRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.GetRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 60 | [`PartitionedCache.IndexRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.IndexRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 61 | [`PartitionedCache.InvokeAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.InvokeAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 62 | [`PartitionedCache.InvokeFilterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.InvokeFilterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 63 | [`PartitionedCache.InvokeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.InvokeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 64 | [`PartitionedCache.KeyIteratorRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.KeyIteratorRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 65 | [`PartitionedCache.KeyListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.KeyListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 66 | [`PartitionedCache.ListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.ListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 67 | [`PartitionedCache.LockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.LockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 68 | [`PartitionedCache.MapEvent`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | — |
| 69 | [`PartitionedCache.PartialMapResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 70 | [`PartitionedCache.PartialValueResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 71 | [`PartitionedCache.PutAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.PutAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 72 | [`PartitionedCache.PutRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.PutRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 73 | [`PartitionedCache.QueryRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.QueryRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 74 | [`PartitionedCache.QueryResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 75 | [`PartitionedCache.RemoveAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.RemoveAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 76 | [`PartitionedCache.RemoveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.RemoveRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 77 | [`PartitionedCache.SizeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.SizeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 78 | [`PagedTopic.StorageIdRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | [`PartitionedCache.StorageIdRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 79 | [`PartitionedCache.UnlockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheKeyRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest] | [`PartitionedCache.UnlockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 80 | [`PartitionedCache.BackupSingleRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupSingleRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 81 | [`PartitionedCache.BackupLockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupLockRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 82 | [`PartitionedCache.BackupListenerRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupSingleRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest] | [`PartitionedCache.BackupListenerRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 83 | [`PartitionedCache.StorageConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.StorageConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 84 | [`PartitionedCache.UpdateIndexRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.UpdateIndexRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 85 | [`PartitionedCache.KeyListenerAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | Same class | [`PartitionedCache.KeyListenerAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 86 | [`PartitionedCache.BackupListenerAllRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`BackupMultiRequest`][com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest] | [`PartitionedCache.BackupListenerAllRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 87 | [`PartitionedCache.PartitionedQueryRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartitionedCache.PartitionedQueryRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] |
| 88 | [`PartitionedCache.PartitionedQueryResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 1000 | [`PagedTopic.SetChannelCountRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 1001 | [`PagedTopic.SubscriberIdRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | [`PagedTopic.SubscriberIdRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] |
| 1002 | [`PagedTopic.SubscriberConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | [`PagedTopic.SubscriberConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] |
| 1003 | [`PagedTopic.ChannelCountConfirmRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | Same class | [`PagedTopic.ChannelCountConfirmRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] |
| 1004 | [`PagedTopic.GetRemainingMessagesRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic] | [`DistributedCacheRequest`][com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest] | [`PartialRequest.Poll`][com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.PartialRequest] |

## Optimistic

Registry for [`Optimistic`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic] (40 types).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| 33 | [`ReplicatedCache.LeaseIssue`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 34 | [`ReplicatedCache.LeaseIssueRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 35 | [`ReplicatedCache.LeaseLock`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 36 | [`ReplicatedCache.LeaseLockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 37 | [`ReplicatedCache.LeaseRemove`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 38 | [`ReplicatedCache.LeaseRemoveRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 39 | [`ReplicatedCache.LeaseUnlock`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 40 | [`ReplicatedCache.LeaseUnlockRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 41 | [`ReplicatedCache.LeaseUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 42 | [`ReplicatedCache.LeaseUpdateRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`Poll`][com.tangosol.coherence.component.net.Poll] |
| 43 | [`ReplicatedCache.CacheUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | — |
| 44 | [`ReplicatedCache.CacheUpdateRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] | Same class | [`ReplicatedCache.CacheUpdateRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache] |
| 129 | [`Optimistic.LeaseRemoveAll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic] | Same class | — |

## SimpleCache

Registry for [`SimpleCache`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache] (27 types).

Registration rejected for [`SimpleCache.ResourceUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache] at ID 1. See the active mapping below.

Registration rejected for [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] at ID 2. See the active mapping below.

Registration rejected for [`SimpleCache.ResourceRemoveAll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache] at ID 3. See the active mapping below.

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`Grid.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`Grid.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`SimpleCache.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`Grid.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`SimpleCache.ResourceRemove`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache] | Same class | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`Grid.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |

## ClusterServiceBase

Registry for [`ClusterService`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] (60 types).

This standalone base is for comparison. The cluster installs [ClusterService](#clusterservice).

| ID | Message class | onReceived owner | Request poll |
| ---: | --- | --- | --- |
| -24 | [`Grid.NotifyConnectionClose`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -23 | [`Grid.NotifyConnectionOpen`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -22 | [`Grid.NotifyServiceQuiescence`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceQuiescence.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -21 | [`Grid.BusEventMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`BusEventMessage`][com.tangosol.coherence.component.net.message.BusEventMessage] | — |
| -20 | [`ClusterService.NotifyResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| -18 | [`Grid.ConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -17 | [`Grid.ConfigSync`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -16 | [`Grid.ConfigResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -15 | [`Grid.ConfigRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.ConfigRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -14 | [`Grid.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -13 | [`ClusterService.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| -12 | [`Grid.NotifyServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -11 | [`Grid.NotifyServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -10 | [`Grid.NotifyServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.NotifyServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| -9 | [`Grid.NotifyServiceAnnounced`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -8 | [`Grid.NotifyPollClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -7 | [`Grid.NotifyMessageReceipt`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -6 | [`ClusterService.NotifyMemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| -5 | [`Grid.NotifyMemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -4 | [`Grid.NotifyMemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| -3 | [`Grid.MemberConfigUpdate`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -2 | [`Grid.MemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | — |
| -1 | [`Grid.MemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.MemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 1 | [`Grid.Acknowledgement`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 2 | [`Grid.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | [`ResponseMessage`][com.tangosol.coherence.component.net.message.ResponseMessage] | — |
| 3 | [`Grid.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] | Same class | [`Grid.PingRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid] |
| 4 | [`ClusterService.MemberJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 6 | [`ClusterService.NewMemberInduct`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 7 | [`ClusterService.NewMemberAnnounce`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 8 | [`ClusterService.NewMemberAnnounceReply`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 9 | [`ClusterService.NewMemberAnnounceWait`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 10 | [`ClusterService.NewMemberRequestId`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 11 | [`ClusterService.NewMemberRequestIdReject`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 12 | [`ClusterService.NewMemberRequestIdReply`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 13 | [`ClusterService.NewMemberRequestIdWait`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 17 | [`ClusterService.SeniorMemberHeartbeat`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 33 | [`ClusterService.MemberHeartbeat`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 35 | [`ClusterService.MemberLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 36 | [`ClusterService.MemberLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 37 | [`ClusterService.NewMemberWelcome`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 38 | [`ClusterService.NewMemberWelcomeAnnounce`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 39 | [`ClusterService.NewMemberWelcomeRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.NewMemberWelcomeRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 40 | [`ClusterService.SeniorMemberKill`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 41 | [`ClusterService.SeniorMemberPanic`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 42 | [`ClusterService.ServiceJoinRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.ServiceJoinRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 43 | [`ClusterService.ServiceJoining`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.ServiceJoining.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 44 | [`ClusterService.ServiceLeaving`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 45 | [`ClusterService.ServiceLeft`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 46 | [`ClusterService.ServiceRegister`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.ServiceRegister.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 47 | [`ClusterService.ServiceRegisterRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.ServiceRegisterRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 48 | [`ClusterService.ServiceUpdateResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 49 | [`ClusterService.ServiceJoined`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 51 | [`ClusterService.NewMemberTimestampRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.NewMemberTimestampRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 52 | [`ClusterService.NewMemberTimestampResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | [`Message`][com.tangosol.coherence.component.net.Message] | — |
| 53 | [`ClusterService.QuorumRollCall`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.QuorumRollCall.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 54 | [`ClusterService.NotifyTcmpTimeout`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 55 | [`ClusterService.NotifyIpTimeout`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | — |
| 56 | [`ClusterService.WitnessRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.WitnessRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 57 | [`ClusterService.ServiceQuiescenceRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.ServiceQuiescenceRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |
| 58 | [`ClusterService.DrainRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] | Same class | [`ClusterService.DrainRequest.Poll`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService] |

[com.tangosol.coherence.component.net.Cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java
[com.tangosol.coherence.component.net.Message]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java
[com.tangosol.coherence.component.net.Poll]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java
[com.tangosol.coherence.component.net.message.BusEventMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/BusEventMessage.java
[com.tangosol.coherence.component.net.message.CacheMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/CacheMessage.java
[com.tangosol.coherence.component.net.message.LeaseMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/LeaseMessage.java
[com.tangosol.coherence.component.net.message.RequestMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/RequestMessage.java
[com.tangosol.coherence.component.net.message.ResponseMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/ResponseMessage.java
[com.tangosol.coherence.component.net.message.leaseMessage.ResourceMessage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/leaseMessage/ResourceMessage.java
[com.tangosol.coherence.component.net.message.requestMessage.ChainedRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/ChainedRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheKeyRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.DistributedCacheRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.LeaseRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/LeaseRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupMultiRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupMultiRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.chainedRequest.backupRequest.BackupSingleRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupSingleRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.KeySetRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/KeySetRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.PartialRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/PartialRequest.java
[com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.partialRequest.FilterRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/partialRequest/FilterRequest.java
[com.tangosol.coherence.component.net.message.responseMessage.SimpleResponse]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/responseMessage/SimpleResponse.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.SimpleCache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java
