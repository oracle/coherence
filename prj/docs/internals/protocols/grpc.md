<!--
  Copyright (c) 2000, 2027, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow a gRPC request

A Java gRPC client reaches a proxy member over a gRPC channel. The proxy
dispatches the request to a server-side cache handle. If the cache is
partitioned, that handle routes the operation to the storage owner. The
proxy can run on a member that has no local storage. Follow the
[single-key put](single-key-put.md) for the part of the operation inside
the cluster.

| What you see | Start here |
| --- | --- |
| A result arrives without a terminal callback | [Aggregate and bulk replies](#compare-aggregation-replies) · [Stream cancellation](#cancel-a-stream-with-a-pending-observer) |
| An offer completes but there is no element | [Queue type, insertion result and expiry](#check-a-queue-offer) |
| The subscriber sees an unexpected position or time | [Topic ownership and commits](#follow-a-topic-subscriber) · [Simple receive conversion](#check-a-simple-receive-timestamp) |
| A legacy listener future completes during disconnect | [Event stream and subscription UID](#separate-a-call-from-an-event-stream) |

## Find the RPC and protocol

Check the full RPC method path first. Both services can appear on the same
server. Use the [gRPC message catalog](../reference/grpc-messages.md)
for exact protobuf names, field tags, enum values and method shapes.

| RPC | How the proxy identifies the operation |
| --- | --- |
| `/coherence.proxy.v1.ProxyService/subChannel` | One bidirectional stream carries a single negotiated protocol. A protocol-specific enum in the payload identifies the operation. See [proxy service](../../../coherence-grpc/src/main/proto/proxy_service_v1.proto). |
| `/coherence.NamedCacheService/put` and other legacy cache RPCs | The RPC method identifies the operation. For example, `put` receives a `coherence.PutRequest` with scope, cache and serializer fields and returns `google.protobuf.BytesValue`. The legacy service also has streaming methods, including `events`. See [legacy service](../../../coherence-grpc/src/main/proto/services.proto) and [legacy messages](../../../coherence-grpc/src/main/proto/messages.proto). |

The Java cache client tries `subChannel` first. When connection setup
throws and the required service version permits zero,
`GrpcRemoteService.connect()` returns a legacy connection.
`NamedCacheClientChannel.createProtocol()` then selects the legacy
client channel. Trace the first setup failure when a later legacy RPC
obscures it. The Java topic client requires the streaming service.
[Client connection](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/GrpcRemoteService.java) · [Cache channel selection](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/NamedCacheClientChannel.java) · [Topic client startup](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcRemoteTopicService.java) · [Legacy RPC implementation](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/v0/NamedCacheServiceGrpcImpl.java)

## Initialize the stream

For a field-by-field investigation, follow [the initialization evidence](../reference/behavior.md#grpc-initialization).

1. `GrpcConnectionV1.ensureConnected()` opens `subChannel` and sends
   a `ProxyRequest.init`. The `InitRequest` carries a protocol name,
   current and minimum supported versions, scope, and serializer format.
   Wait for the matching `InitResponse` before sending an operation.
   The server also accepts heartbeats before initialization and answers
   a heartbeat with the same ID when it requests an acknowledgment.
   [Client stream](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java) · [Envelope schema](../../../coherence-grpc/src/main/proto/proxy_service_messages_v1.proto)
2. `ProxyServiceChannel.init()` selects a `GrpcServiceProtocol` by
   name from the service loader, preferring the highest-priority match.
   `getSupportedVersion()` picks the lower advertised current version
   when the other peer supports it. Two peers advertising the same
   current version select that version. An unknown protocol or
   incompatible ranges fail initialization.
   The protocol initializes the server scope, serializer and internal
   proxy connection. The reply includes the negotiated version, the
   Coherence version, and client and proxy identifiers.
   [Server stream](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) · [Protocol providers](../../../coherence-grpc-proxy-common/src/main/resources/META-INF/services/com.oracle.coherence.grpc.GrpcServiceProtocol) · [Protocol initialization](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java)

The `v1` in the RPC path names the protobuf service. The negotiated
integer comes from the named protocol. In this checkout, `CacheService`
supports versions 1 through 4. `QueueService` and `TopicService` each
support version 1. A cache stream negotiated at 1 accepts `Put`.
`ContinuousAggregation` requires at least 2 and `QueryPage` requires
at least 3. Version 4 adds `CacheCapabilities` and `ExecuteGuarded`.

On a version 4 cache stream, send `CacheCapabilities` (31) with the
ensured cache ID and the operation IDs you need. Wait for the matching
`Complete`. Only a `SUPPORTED` result supplies a 16-byte guard. Send
the operation ID, guard and original payload in `ExecuteGuarded` (32)
on the same stream and cache. The proxy checks the current service and
storage owners again before dispatch. Discard the guard if the cache is
truncated or destroyed, or if the connection changes. Keep the existing
deployment checks. Never replay a write whose outcome is uncertain.
[Capability requests](../../../coherence-grpc/src/main/proto/cache_service_messages_v1.proto) · [Guard checks](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/CacheCapabilities.java)

Use the protobuf field assignments and request enum numbers as wire
identifiers. Append new enum numbers and follow the version-bump rule
in the schema when adding a request.
[Version declarations](../reference/grpc-messages.md#negotiated-protocols) · [Cache schema and version rule](../../../coherence-grpc/src/main/proto/cache_service_messages_v1.proto) · [Client version gate](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) · [Server version gate](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java)

## Trace an ensure and put

```mermaid
sequenceDiagram
    participant C as Java gRPC cache client
    participant S as Proxy service stream
    participant P as Cache proxy protocol
    participant K as Server-side cache
    C->>S: InitRequest (id 1, CacheService)
    S->>P: Initialize scope and serializer
    S-->>C: InitResponse (id 1, negotiated version)
    C->>S: EnsureCache (id 2, cache name)
    S->>P: Dispatch NamedCacheRequest
    P->>K: Ensure named cache
    S-->>C: NamedCacheResponse (id 2, cacheId)
    S-->>C: Complete (id 2)
    C->>S: Put (id 3, cacheId, key, value, TTL)
    S->>P: Dispatch NamedCacheRequest
    P->>K: put(key, value, ttl)
    K-->>P: Previous value
    S-->>C: NamedCacheResponse (id 3, previous value)
    S-->>C: Complete (id 3)
```

1. **Ensure the cache.** `GrpcRemoteCacheService.ensureAsyncCache()`
   connects and creates a `NamedCacheClientChannel_V1`.
   Its constructor sends a `NamedCacheRequest` with `EnsureCache`
   (1) and the cache name in an `EnsureCacheRequest`.
   `NamedCacheProxyProtocol.onEnsureCache()` allocates a nonzero
   `cacheId` on the stream, registers the cache proxy and its listener,
   and returns the ID. A later operation on that cache carries this ID.
   A new stream needs a new ensure exchange.
   [Cache creation](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/GrpcRemoteCacheService.java) · [Client channel](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/NamedCacheClientChannel_V1.java) · [Proxy cache registration](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java)
2. **Send the put.** `NamedCacheClient.put()` waits for
   `AsyncNamedCacheClient.putInternal()`, which serializes the key and
   value and calls the protocol channel. The outer `ProxyRequest` carries a new
   request ID and an `Any` containing `NamedCacheRequest`. Its `type`
   is `Put` (17), and its own `message` field contains a second `Any`
   with the `PutRequest`, which holds the serialized key and value and an optional TTL. On the server,
   `ProxyServiceChannel.onNext()` unpacks the protocol envelope.
   `NamedCacheProxyProtocol.onRequestInternal()` resolves the cache ID
   and calls `onPut()`, which unpacks the payload and invokes
   `NamedCacheProxy.put()`. An absent TTL selects `CacheMap.EXPIRY_DEFAULT`.
   [Synchronous put](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/NamedCacheClient.java) · [Serialization and result conversion](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/AsyncNamedCacheClient.java) · [Cache operation enum](../reference/grpc-messages.md#coherencecachev1namedcacherequesttype) · [Cache dispatch](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/cache/NamedCacheProxyProtocol.java) · [Server-side cache handle](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java)
3. **Complete the operation.** `BaseProxyProtocol.complete()` wraps
   the previous value in `google.protobuf.BytesValue` in the
   `NamedCacheResponse`. The forwarding observer sends a
   `ProxyResponse.message` and then a `ProxyResponse.complete` with
   the same outer ID. `GrpcConnectionV1.onNext()` keeps the observer
   after each result, then removes it and completes the future on
   `complete`. A query may send several results. An operation without
   a result can send `complete` alone.
   [Response construction](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java) · [Forwarding observer](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) · [Client response dispatch](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java)

The outer request ID correlates replies with a client observer. A
`cacheId` identifies the server-side proxy resource. An unsolicited
cache event normally has outer ID zero and carries its `cacheId` in
the protocol response. The client delivers it through the listener path
and processes `complete` through the request path. The server's
`ProxyServiceGrpcImpl.subChannel()` creates one channel per stream.
For asynchronous server dependencies the channel submits requests to
the configured executor and restores the gRPC context and subject there.
The synchronous variant calls the channel directly. The proxy protocol
dispatches under the subject established at initialization.
[Server entry point](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceGrpcImpl.java) · [Async wrapper and observers](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java) · [Protocol dispatch context](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/BaseProxyProtocol.java)

The other streaming protocols use the same outer envelopes. Queue
operations use `NamedQueueRequest`, `NamedQueueResponse` and a
`queueId` from `EnsureQueue`. Topic operations use
`TopicServiceRequest`, `TopicServiceResponse` and a `proxyId`.
Follow topic, publisher and subscriber creation to identify which
resource owns that ID.
[Queue dispatch](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/concurrent/queue/NamedQueueProxyProtocol.java) · [Topic dispatch](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/topic/NamedTopicProxyProtocol.java) · [Topic service internals](topics.md)

## Compare aggregation replies

Start with `NamedCacheRequest.type`, then unpack its inner `Any`.
[Aggregate](../reference/behavior.md#select-a-grpc-aggregation-target)
and `Invoke` both carry `ExecuteRequest`. A single key and a collection
containing one key select different branches. The Java aggregate API
uses a collection or a filter. A peer can also send a single key.

| Request | Selector | Inner messages before completion |
| --- | --- | --- |
| `Aggregate` (2) | `key` | One `BinaryKeyAndValue` with the selected key and aggregate |
| `Aggregate` (2) | `keys`, `filter` or absent | One `BytesValue` holding the aggregate, even when the aggregate is a map |
| `Invoke` (13) | Explicit keys or a filter | One `BinaryKeyAndValue` for each processor result |
| [GetAll](../reference/behavior.md#decode-grpc-cache-reads) (11) | A collection of key bytes | One pair for each matching entry |

Run [GrpcAggregateTrace](../examples/GrpcAggregateTrace.java) from `prj/`
with JDK 25. Set `revision` and install the core artifacts as described
in the [catalog instructions](#check-or-regenerate-the-grpc-catalog).
Keep `out` and `cp` for the topic diagnostic below.

```sh
out=$(mktemp -d)
mvn -Pmodules,-coherence -nsu -Drevision="$revision" -pl coherence-grpc-proxy-common -am -DskipTests install
mvn -Pmodules,-coherence -nsu -Drevision="$revision" -pl coherence-grpc-proxy-common \
  dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile="$out/classpath"
cp="coherence-grpc-proxy-common/target/classes:$(cat "$out/classpath")"
java -Dcoherence.cluster="grpc-aggregate-$(uuidgen)" -cp "$cp" docs/internals/examples/GrpcAggregateTrace.java
```

The example installs an in-memory cache at ID 7 and calls the real
dispatcher. Its adapter serializes the local count result. It bypasses
negotiation, transport and storage routing. Compare the message types,
inner IDs and callbacks on the tested implementation.

```text
Aggregate cacheId=0 type.googleapis.com/coherence.common.v1.BinaryKeyAndValue
complete
Aggregate cacheId=0 type.googleapis.com/google.protobuf.BytesValue
complete
GetAll cacheId=7 type.googleapis.com/coherence.common.v1.BinaryKeyAndValue
GetAll cacheId=7 type.googleapis.com/coherence.common.v1.BinaryKeyAndValue
complete
```

The first count is 1 and the second is 2. Both aggregate replies use
a [builder that leaves the inner ID at zero](../reference/behavior.md#correlate-a-grpc-cache-reply).
On a real stream the **outer** ID still selects the request observer.
A result leaves the observer waiting. Completion releases it. A request
error ends only that request, even after some entries arrived. Check
the [cancellation example](#cancel-a-stream-with-a-pending-observer)
for the effect of losing the entire stream.

The final probe selects [continuous aggregation](../reference/behavior.md#manage-a-continuous-grpc-aggregate)
(29). The version 1 handler rejects it before decoding the missing
payload. A negotiated CacheService version of 2 supports register,
remove and query in the same `coherence.cache.v1` package.

## Check a queue offer

1. Find [EnsureQueue](../reference/behavior.md#ensure-a-grpc-queue) on
   this stream. A plain queue can accept a tail offer. A head offer
   requires a deque. Check the returned `queueId` before decoding a
   subsequent failure.
2. Compare [ordinary and extended offers](../reference/behavior.md#interpret-a-grpc-queue-offer).
   A tail offer (6) carries bytes. An extended tail offer (13) also
   carries a millisecond TTL. An entry can expire before a later poll.
3. Match `QueueOfferResult` by outer ID. A returned index of
   `Long.MIN_VALUE` means `succeeded=false`. The operation can still
   complete normally. A [destroy notification](../reference/behavior.md#read-a-grpc-queue-response)
   uses a separate event path. After a lost reply, check for an existing
   element before repeating an insertion.

## Follow a topic subscriber

The Java client opens separate streams for the topic, publisher and
subscriber. Keep each [proxy ID](../reference/behavior.md#grpc-topic-routing)
with the stream that issued it. A topic channel number selects a sequence
of elements and can move between subscribers.

1. [EnsureSubscriber](../reference/behavior.md#grpc-topic-subscriber-identity)
   returns a proxy ID, subscriber ID and group ID. [InitializeSubscription](../reference/behavior.md#grpc-topic-subscription)
   returns a subscription ID, connection timestamp and heads. For a group,
   compare [owned channels](../reference/behavior.md#grpc-topic-ownership)
   with later allocation and loss events.
2. Match the publisher's [accepted count and per-element positions](../reference/behavior.md#grpc-topic-publish)
   to the submitted batch. On [receive](../reference/behavior.md#grpc-topic-receive),
   record the channel and position before handing the value to the caller.
   The group can still be behind that position.
3. If the owner changed, read the [commit status](../reference/behavior.md#grpc-topic-commit).
   The owned-only policy can reject the former owner. Inspect the group's
   committed position before diagnosing a duplicate. The reply carries
   position and head separately. Check which field the client passed to
   its commit callback.
4. On [seek](../reference/behavior.md#grpc-topic-seek), compare `head` with
   `seekedTo` and then read the next element. The gRPC adapter returns
   a typed map. The [Extend diagnostic](extend.md#compare-position-and-timestamp-seeks)
   follows a different reply conversion.

## Check a simple receive timestamp

A [simple receive](../reference/behavior.md#grpc-topic-simple-receive)
rebuilds a page element from a protobuf `TopicElement`. To isolate this
conversion, reuse the [aggregate classpath](#compare-aggregation-replies)
and run [GrpcTopicElementTrace](../examples/GrpcTopicElementTrace.java).

```sh
java -Dcoherence.cluster="grpc-element-$(uuidgen)" -cp "$cp" docs/internals/examples/GrpcTopicElementTrace.java
```

Expect both times to be `2023-11-14T22:13:20.123Z`. If the decoded
time is `1970-01-20T16:13:20Z`, the converter treated epoch seconds as
milliseconds. This example checks the client conversion without a proxy
or subscriber. A passing result still leaves the proxy path to check.

For a live comparison, run
[SimpleSubscriberTests](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/SimpleSubscriberTests.java)
with Java serialization and POF. The inherited
[shouldPreserveElementTimestamp](../../../test/functional/grpc-client-netty/src/main/java/netty/grpc/client/topics/AbstractSimpleSubscriberTests.java)
test publishes once, matches the ordinary and simple receives by channel,
position and value, then compares their timestamps. Ordinary receive
forwards the stored binary. Simple receive can rebuild it twice.

1. **Before encoding the reply.** [SimpleReceiveRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java)
   collects raw elements. When the proxy converts serializers, check
   [ConverterSubscriberElement.getRawBinary](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/ConverterSubscriberElement.java).
   Compare the time on the original element with the binary that
   [GrpcSimpleReceiveResponse](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/internal/extend/messageFactory/GrpcNamedTopicFactory.java)
   reads to construct the protobuf timestamp.
2. **After decoding the reply.** [GrpcSubscriberConnector.onSimpleReceiveResponse](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/topics/GrpcSubscriberConnector.java)
   uses [TopicHelper.fromProtobufTopicElement](../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/TopicHelper.java).
   Reconstruct the instant from seconds and nanos. Compare it with the
   timestamp on the resulting [PageElement](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/model/PageElement.java).

Both calls to `PageElement.toBinary` need `Instant.toEpochMilli()`.
On older branches look for `getEpochSecond()` at either call. Fixing
only the client can leave a failure when the proxy converts serializers.
Check these times before investigating a seek.

## Separate a call from an event stream

For legacy `NamedCacheService`, start with the method path. A unary
[get](../reference/behavior.md#read-a-legacy-cache-entry) can return an
absent value successfully. A [page](../reference/behavior.md#resume-a-legacy-cache-page)
starts with a cookie. Read the remaining entries and verify successful
completion before using that cookie. A terminal RPC error can follow
partial results.

The bidirectional [events call](../reference/behavior.md#open-the-legacy-event-stream)
hosts multiple listener changes. Write down each subscription UID.
A heartbeat can arrive before the initial acknowledgment. A
[UID error](../reference/behavior.md#match-a-legacy-listener-reply)
can reject one change while leaving the stream open. The Java v0
terminal callback can complete outstanding change futures normally
during disconnect. Check for the matching acknowledgment before
assuming that a listener was installed. A [destroy notification](../reference/behavior.md#observe-legacy-cache-deactivation)
can end the stream, while a truncate notification leaves it open.

## Locate a failed or stalled request

| Last observation | Check next |
| --- | --- |
| No stream opens | Confirm the resolved proxy address and transport status. If using discovery, follow the `AbstractGrpcChannelFactory` resolver to the NameService lookup. See [channel factory](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/AbstractGrpcChannelFactory.java) and [proxy lifecycle](extend.md). |
| Stream opens, but no `InitResponse` arrives | Check the terminal gRPC status, requested protocol and version range, scope and serializer. `ProxyServiceChannel` takes the stream error path for a rejected initialization or an operation sent before initialization. Inspect the server-side cause where diagnostics permit it. |
| Initialization succeeds, then an operation fails | Match the error envelope by outer request ID. Inspect the operation enum, resource ID, and both `Any` type URLs. Errors during operation unpacking or dispatch take the per-request error path. The configured disclosure policy controls the error details. |
| A result arrives, but the operation remains pending | Look for `complete` or `error` with the same ID. Check the pending observer in `GrpcConnectionV1`. The presence of a result by itself leaves the request open. |
| The proxy leaves or the request times out | `GrpcConnectionV1` closes on a terminal stream signal and fails pending observers. A client timeout can occur after the storage write. The stream ID tracks the reply, so use the operation's semantics and observed cluster state before retrying. Follow [ownership changes](ownership-change.md) for a storage-owner departure behind a live proxy. |

## Cancel a stream with a pending observer

When a result arrives just before a disconnect, identify the terminal
callback for its **outer request ID**. Several calls can share one cache
ID. Count callbacks at [GrpcConnectionV1](../../../coherence-grpc-client-common/src/main/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1.java)
before a wrapper or future can hide a duplicate. See the
[stream evidence](../reference/behavior.md#grpc-stream-cancellation).

1. A result leaves its entry in `m_mapFuture`. A terminal reply in
   `onNext` removes the entry before completing or failing the observer.
2. During cancellation, `closeInternal` detaches the stream and takes
   only the entries it can still remove by ID and request. It releases
   the connection lock and waits for an in-progress response callback
   to leave `f_observerLock` before reporting the errors. Whoever removed
   an entry owns its terminal callback.
3. For an explicit [heartbeat](../reference/behavior.md#grpc-heartbeats),
   `poll` registers an observer only if the caller requests an
   acknowledgment. A matching reply removes that observer. The
   periodic `HeartbeatTask` calls `sendRequest` directly. It tracks
   acknowledgments in a counter without registering a pending observer.

[GrpcCancellationTrace](../examples/GrpcCancellationTrace.java) connects
the Java client to a scripted peer over an in-process gRPC channel.
Both sides use direct executors. The peer acknowledges only the first
heartbeat that requests a reply. Cancel the context that opened the
stream after the partial result. The peer sees `CANCELLED`, the client
disconnects and only two observers receive an error at cancellation.

| Observer | Before cancellation | Additional callback at cancellation |
| --- | --- | --- |
| Completed request | `result, complete` | None |
| Rejected request | `request error` | None |
| Pending request | `result` | One `CANCELLED` |
| Acknowledged heartbeat | `ack, complete` | None |
| Heartbeat sent without requesting acknowledgment | `complete` | None |
| Heartbeat waiting for acknowledgment | None | One `CANCELLED` |

On older clients, two errors for one pending request point to separate
notification passes in `closeInternal`. If an acknowledged heartbeat
gets an error at disconnect, check whether the reply released its entry.
To check whether a storage operation took effect, use the
[live put trace](#cancel-a-put-during-storage-processing).

### Run the cancellation trace

Use JDK 25 from `prj/` after installing the
[gRPC module and its dependencies](#check-or-regenerate-the-grpc-catalog).
Keep `revision` set to the same build. The in-process transport below
matches the gRPC version in the [dependency management POM](../../../coherence-dependencies/pom.xml).

```sh
out=$(mktemp -d)
mvn -Pmodules,-coherence -nsu -Drevision="$revision" -pl coherence-grpc-client-common \
  compile dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile="$out/classpath"
mvn -Pmodules,-coherence -nsu -Drevision="$revision" -pl coherence-grpc-client-common \
  dependency:copy -Dartifact=io.grpc:grpc-inprocess:1.75.0 -DoutputDirectory="$out"
cp="coherence-grpc-client-common/target/classes:$(cat "$out/classpath"):$out/*"
javac -cp "$cp" -d "$out" docs/internals/examples/GrpcCancellationTrace.java
java -Dcoherence.cluster="grpc-cancel-$(uuidgen)" -Dcoherence.wka=127.0.0.1 \
  -Dcoherence.localhost=127.0.0.1 -cp "$out:$cp" GrpcCancellationTrace
```

## Cancel a put during storage processing

[GrpcInFlightTrace](../examples/GrpcInFlightTrace.java) sends an
[ensure and put](#trace-an-ensure-and-put) over a Netty v1 stream.
A single disposable member hosts the loopback proxy and storage. The
fixture allows Java serialization for this proxy and names the nested
`Hold` trigger in the member's serialization settings. Keep those
settings local to the trace.

From `prj/`, use JDK 25 and the same unique `revision` as your
[built JAR](../examples/put-trace.md#run-the-example). Run each case in
a fresh JVM.

```sh
mvn -Pmodules,-coherence -nsu -Drevision="$revision" \
  -pl coherence-grpc-proxy,coherence-grpc-client-common -am -DskipTests install
out=$(mktemp -d)
mvn -Pmodules,-coherence -nsu -Drevision="$revision" -pl coherence-grpc-proxy \
  dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile="$out/classpath"
cp="coherence-grpc-proxy/target/classes:coherence-grpc-client-common/target/classes:$(cat "$out/classpath")"
javac -cp "$cp" -d "$out" docs/internals/examples/GrpcInFlightTrace.java
for mode in complete cancel
do
    java -cp "$out:$cp" internals.GrpcInFlightTrace "$mode" || exit 1
done
```

First check the `EnsureCache` observer for a value and completion. Follow
`Put` (17) through [ProxyServiceChannel](../../../coherence-grpc-proxy-common/src/main/java/com/oracle/coherence/grpc/proxy/common/ProxyServiceChannel.java)
to the `MapTrigger` on a `PartitionedCacheWorker`. At that point the
original value of `sky` is `blue`, the proposed value is `green` and the
put observer has received no callback.

| Mode | Next action | Put observer | Member read after release |
| --- | --- | --- | --- |
| `complete` | Release the trigger and wait for the reply. | The previous value `blue`, then completion. | `green` |
| `cancel` | Cancel the stream context and wait for the terminal callback before releasing the trigger. | One `CANCELLED` on the client gRPC executor, with no value. | `green` |

The trace checks the callback list again after closing the channel.
Cancellation ended the client's wait while the worker could still
finish the put. Check the stored state before retrying a mutation.
This run leaves cancellation before dispatch and loss of the storage
member untested. The [scripted peer](#cancel-a-stream-with-a-pending-observer)
covers the different case where a partial reply has already arrived.

## Reproduce the exchange in tests

Start with the in-process client test for callback counts. For a live
connection, the [Netty proxy test module](../../../test/functional/grpc-proxy-netty/pom.xml)
runs the cancellation regression and [proxy TCK](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy)
through Maven Failsafe.

| Test | What it checks |
| --- | --- |
| [GrpcConnectionV1CancellationTest](../../../coherence-grpc-client-common/src/test/java/com/oracle/coherence/grpc/client/common/v1/GrpcConnectionV1CancellationTest.java) | The in-process tests inspect the pending map, including periodic heartbeats with and without acknowledgment. |
| [GrpcConnectionCancellationIT](../../../test/functional/grpc-proxy-netty/src/main/java/netty/grpc/proxy/GrpcConnectionCancellationIT.java) | After a real Netty proxy returns a cache ID, hold its `Complete` envelope. Deliver it first, cancel first or race the two. Expect exactly one terminal signal, respectively `OK`, `CANCELLED` or either. |
| [ProxyServiceIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/ProxyServiceIT.java) | `shouldInitialize` checks the matching init ID, selected version and proxy identity. The pre-init cases exercise heartbeat acknowledgment and rejection of a service message. |
| [NamedCacheProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedCacheProxyProtocolIT.java) | `shouldFailIfCacheNotEnsured` exercises an operation with cache ID zero. `shouldInsertNewEntry` and `shouldUpdateEntry` compare the returned value with the result on the server-side cache. |
| [NamedQueueProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/NamedQueueProxyProtocolIT.java) and [NamedTopicServiceProxyProtocolIT](../../../test/functional/grpc-proxy-tck/src/main/java/grpc/proxy/version_1/topics/NamedTopicServiceProxyProtocolIT.java) | Exercise the queue and topic ensure exchanges and subsequent resource operations. |
| [ProxyV0RestartIT](../../../test/functional/grpc-client-tck/src/main/java/grpc/client/ProxyV0RestartIT.java) | `shouldCleanUpProxiesOnServiceStop` checks listener cleanup when the legacy proxy service restarts. |

## Check or regenerate the gRPC catalog

`GrpcMessageCatalogTest` compares both checked-in files with the compiled
protobuf descriptors and protocol version constants. Its scope is the
Coherence-authored gRPC schemas in this module. Source links in the JSON
are relative to the catalog file. Use `files[].enums[]` for the enum and
numeric value, `files[].rpcs[]` for method paths and streaming flags,
and `files[].messages[]` for field tags and `oneof` membership.
[Catalog check](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java) · [JSON index](../reference/grpc-messages.json)

From `prj/`, use the configured Coherence build environment with Maven,
JDK 21 or later, and `uuidgen`. Use a Maven revision unique to the worktree
and keep it the same for all commands. Build the core artifacts first,
then install the gRPC module and its dependencies. The catalog check was
run with JDK 25.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
make coherence ARGS="-Drevision=$revision"
mvn -Pmodules,-coherence -nsu -pl coherence-grpc -am -Drevision="$revision" -DskipTests install
mvn -Pmodules,-coherence -nsu -pl coherence-grpc -Drevision="$revision" \
  -Dtest=GrpcMessageCatalogTest -Dcoherence.cluster="grpc-catalog-$(uuidgen)" test
```

For an intentional schema or version change, add
`-Dcoherence.catalog.update=true` before `test` in the last command.
Review both generated files, remove the property and rerun the check.
For a dispatch change, review the supported version ranges, exercise the
operation and its terminal reply in the TCK, and check any legacy RPC
it shares with the streaming implementation.

[Proxy API guide](../../../coherence-grpc/docs/How_to_use_the_proxy_service_v1_api.md) · [Cache protocol guide](../../../coherence-grpc/docs/protocols/CacheService_Protocol_v1.md) · [Queue protocol guide](../../../coherence-grpc/docs/protocols/QueueService_Protocol_v1.md) · [Internals guide](../README.md)
