<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Interpret an Extend operation

[Trace a TCP request](../protocols/extend.md) or use the [catalog](extend-messages.md)
to find the class for the receiving peer, protocol, negotiated version and type.
Match responses by connection, channel and request ID. A topic channel number
selects a stream of elements within a topic. An Extend channel ID selects a receiver.

Follow a [channel handshake](../protocols/extend.md#distinguish-the-channel-handshakes),
compare [event fields and cookies](../protocols/extend.md#compare-event-fields-and-continuation-cookies)
or trace a [remote commit after reassignment](../protocols/extend.md#move-a-topic-channel-through-extend).
For a specific type use the [behavior lookup](behavior.md#look-up-a-mapping).

## MessagingProtocol

Check the [initiator](extend-messages.md#messagingprotocol-initiator),
[proxy acceptor](extend-messages.md#messagingprotocol-acceptor),
[standalone NameService](extend-messages.md#messagingprotocol-name-service) or
[cluster NameService](extend-messages.md#messagingprotocol-cluster-name-service).
Negative types here represent local work. Channel 0 carries the peer exchanges.

| Name | What to follow |
| --- | --- |
| `NotifyStartup`, `NotifyShutdown` | The local peer enters the started state or begins stopping. Check the service thread. |
| `EncodedMessage` | The peer queues received bytes for decoding. Check the connection and decode lane before looking for a request handler. |
| `OpenConnection` | Open the local connection internally. On the initiator, follow the subsequent handshake. |
| `OpenConnectionRequest`, `OpenConnectionResponse` | Negotiate protocol versions. Check the requested service, identity, rejection and TCP redirect result. |
| `PingRequest`, `PingResponse` | Probe the connection. The reply clears the outstanding ping timestamp. |
| `OpenChannel`, `OpenChannelRequest`, `OpenChannelResponse` | Start locally, resolve a named receiver on the peer, then install the returned channel ID. |
| `CreateChannel` | Create a pending channel locally and return a URI that the other side can accept. |
| `AcceptChannel`, `AcceptChannelRequest`, `AcceptChannelResponse` | Use the URI locally, claim the pending channel by ID on the peer, then complete the local association. |
| `CloseChannel`, `CloseConnection` | Close locally. Check the cause and whether the caller requested peer notification. |
| `NotifyChannelClosed`, `NotifyConnectionClosed` | Close the corresponding resource on receipt without echoing another notification. |
| `Response` | Complete [local messaging work](behavior.md#local-peer-responses) (−9). Type 0 carries [name and invocation](behavior.md#name-and-invocation-results), [cache](behavior.md#cache-service-and-cache-results) or [topic](behavior.md#topic-service-and-topic-results) results on application channels. |

## Name, cache and invocation services

| Name | What to follow |
| --- | --- |
| `BindRequest`, `LookupRequest` | [NameServiceProtocol](extend-messages.md#nameserviceprotocol) binds a resource with the channel or resolves a name using the request context. Distinguish a missing binding from a failed lookup. |
| `EnsureCacheRequest`, `DestroyCacheRequest` | [CacheServiceProtocol](extend-messages.md#cacheserviceprotocol) returns a pending cache channel URI or destroys the named cache through the service. Closing a channel alone does not request destruction. |
| `InvocationRequest` | [InvocationServiceProtocol](extend-messages.md#invocationserviceprotocol) checks the task and calls `query(task, null)`. The [default proxy][invocation] runs it locally and returns one result. |

## NamedCacheProtocol

Use the [cache channel](extend-messages.md#namedcacheprotocol) for these operations.

| Name | What to follow |
| --- | --- |
| `SizeRequest`, `ReadyRequest` | Check the entry count or the cache's `isReady()` result independently. |
| `ContainsKeyRequest`, `ContainsValueRequest`, `ContainsAllRequest` | Test one key, one value or whether the key set contains all requested keys. |
| `GetRequest`, `GetAllRequest` | Fetch one value or a map for the supplied keys. Check key presence when a value is null. |
| `PutRequest`, `PutAllRequest` | The single write takes an expiry and a previous-value flag. The bulk write passes the supplied map to `putAll`. |
| `RemoveRequest`, `RemoveAllRequest` | Request the previous value or remove through the key set. Bulk removal returns whether the key set changed. |
| `ClearRequest` | Check the truncate flag before expecting per-entry events. |
| `LockRequest`, `UnlockRequest` | Check the key, lock timeout and lock map attached to this channel. |
| `ListenerKeyRequest`, `ListenerFilterRequest` | Add or remove a listener by key or filter. Check for a trigger, lite delivery or priming. |
| `MapEvent`, `NoStorageMembers` | Follow ordinary events into the remote cache. Truncation and loss of storage take separate deactivation-listener paths. |
| `QueryRequest`, `PartialResponse` | Select keys or entries. Follow the continuation cookie across partition batches and check any returned limit filter. Filtered invocations can also return partial results. |
| `IndexRequest` | Add or remove an index by extractor. Check ordering and comparator on addition. |
| `AggregateAllRequest`, `AggregateFilterRequest` | Run an aggregator on supplied keys or entries matching a filter. |
| `ContinuousAggregationRequest` | Register, remove or query a definition. Check for a streaming aggregator and cache support. |
| `InvokeRequest`, `InvokeAllRequest`, `InvokeFilterRequest` | Execute an entry processor on one key, a key set or a filtered selection. Verify that the proxy accepted the processor before tracing storage execution. |

## TopicServiceProtocol and NamedTopicProtocol

Start on the [topic service channel](extend-messages.md#topicserviceprotocol).
After accepting a resource URI, select the [topic, publisher or subscriber receiver](extend-messages.md#namedtopicprotocol).
Follow [paged topic delivery](../protocols/topics.md) for storage behavior.

| Name | What to follow |
| --- | --- |
| `ChannelCountRequest`, `EnsureChannelCountRequest` | Read the count or pass the required and desired counts to the service. Check the returned count. |
| `EnsureTopicRequest`, `DestroyTopicRequest` | Create a topic proxy and return its channel URI, or destroy the topic by name. |
| `GetSubscriberGroupsRequest` | List groups through the service for the given topic name. |
| `EnsurePublisherRequest` | Inspect the channel URI, publisher ID, maximum batch bytes and topic channel count. |
| `EnsureSubscriberRequest`, `EnsureSimpleSubscriberRequest` | Check the proxy's simple flag and the returned URI, subscriber ID and group ID. |
| `GetRemainingMessagesRequest` | Count remaining messages for a group, optionally restricting topic channels. |
| `EnsureSubscriberGroupRequest`, `DestroySubscriberGroupRequest` | Ensure a group with its filter and extractor, or destroy the named group. |
| `DestroyEvent` | The [proxy][topicproxy] creates this event on destruction. Its registered `run()` throws `UnsupportedOperationException`. Check [channel closure][remote] separately for listener dispatch. |
| `PublishRequest`, `PublisherEvent` | Offer a binary batch to a channel connector. Distinguish the publish result from an event delivered to the remote publisher. |
| `InitializeSubscriptionRequest`, `EnsureSubscriptionRequest`, `GetSubscriptionRequest` | Initialize and obtain heads, verify a subscription or fetch it by ID. These operations reject simple subscribers. |
| `GetOwnedChannelsRequest`, `SubscriberEvent` | Query the current assignment or follow a notification through `SubscriberChannelEvent` into the remote subscriber. |
| `ReceiveRequest`, `SimpleReceiveRequest`, `PeekRequest` | Receive from a specific channel, request a batch from a simple subscriber or inspect the element at a position. |
| `CommitRequest`, `IsCommitedRequest`, `GetLastCommitedRequest` | Inspect the commit result and head, check one position or fetch the group's committed positions. The names use the registry spelling. |
| `GetHeadsRequest`, `GetTailsRequest`, `SeekRequest` | Read topic boundaries or seek by position or timestamp. Compare the [seek reply, group commit and next delivery](../protocols/extend.md#compare-position-and-timestamp-seeks) for the same channel. |
| `HeartbeatRequest` | Follow the subscriber connector heartbeat and its asynchronous flag independently of the connection ping. |

[invocation]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/serviceProxy/InvocationServiceProxy.java
[topicproxy]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedTopicProxy.java
[remote]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedTopic.java
