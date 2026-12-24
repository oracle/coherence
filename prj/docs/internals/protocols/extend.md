<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a TCP Extend request

A Java client calls `cache.put(key, "green")` through a remote cache
session. It expects the previous value, `"blue"`. To find where the
call is waiting, check whether the client has resolved an address,
opened a connection, opened a channel or sent the cache request.

A connection links a client initiator to the proxy's acceptor over one
socket. It carries multiple logical channels. Channel 0 manages the
connection and other channels. Each application channel has a protocol,
a negotiated message factory and, where needed, a receiver for a service
or resource. Follow a request using the connection, channel ID and request
ID. Look up the message type within that channel's protocol in the
[Extend catalog](../reference/extend-messages.md).

This walkthrough follows the Java TCP Extend implementation in this
checkout. It assumes an enabled TCP proxy with a cache service receiver,
matching serializers and a partitioned cache with storage available.

## Find and open the proxy connection

1. [ProxyService] configures the acceptor, registers the application
   protocols, and registers the receivers for enabled cache, invocation
   and topic proxies. Its `onServiceStarting` method starts the acceptor
   and records the listen address. Its `onServiceStarted` method binds
   the proxy service name in NameService.
2. A direct client uses its configured proxy addresses. For NameService
   discovery, the [RemoteService] `lookupProxyServiceAddress` method
   uses a separate [RemoteNameService] to look up the named proxy.
   The response supplies the host and port for the application's TCP
   initiator. A lookup that returns no binding means the client reached
   the cluster and did not find that service. [NameService] registers its
   own [lookup protocol](../reference/extend-messages.md#nameserviceprotocol)
   and receiver with its acceptor.
3. [TcpInitiator] opens the socket. On channel 0, its
   [OpenConnectionRequest](../reference/behavior.md#open-a-peer-connection) (1) carries the required protocol names and
   versions. [Acceptor]'s `negotiateProtocols` method selects the
   highest common version for each range and honors exact version
   requirements. The proxy rejects unknown protocols and incompatible
   versions. The `OpenConnectionResponse` (0) reports version downgrades,
   and each side installs its per-connection map of factories. Inspect that
   map when tracing how a later channel selects its factory.
4. [RemoteCacheService] opens a channel with `CacheServiceProtocol` and
   the receiver name `CacheServiceProxy`. Channel 0 carries
   `OpenChannelRequest` (11) and `OpenChannelResponse` (12). The
   [Connection] methods `openChannelInternal`, `openChannelRequest`
   and `openChannelResponse` handle the exchange.

### Separate discovery from redirection

A log can show two short-lived sockets before the client opens a cache.
Record the service name, the address returned by the lookup, each socket
destination and the final connection ID. The following steps explain why
those addresses can differ.

1. **Publish a name.** On the Grid service thread, `ProxyService` binds
   itself as a resolvable object. Check for a `Failed to bind` warning
   even when the acceptor has started. [NameService] checks its directory,
   then its lookup callbacks for an absent name. For a proxy binding it
   calls `ProxyService.resolve` with the caller's context. For TCP, the
   proxy looks for a routable address among the load balancer's choices,
   then the remaining members. If both searches fail, it logs a warning
   and returns its own listen address. Verify that the client can reach it.
2. **Resolve the address.** On the client thread opening the service
   channel, `RemoteCacheService.openChannel` calls
   `RemoteService.lookupProxyServiceAddress`. For a unicast NameService
   address, [RemoteNameService] sends `LookupRequest` (1) on its own
   channel. The caller installs the returned endpoint on the application
   initiator and stops the temporary naming service in `finally`. A close
   here is expected. For `Unable to locate cluster`, inspect the nested
   exception. For `Unable to locate ProxyService`, check the requested
   name and binding.
3. **Admit a connection.** [Initiator] reuses an open connection or asks
   [TcpInitiator] to open one. The acceptor tracks a new connection in
   `getConnectionPendingSet()`. Its `OpenConnectionRequest.onRun` checks
   the connection filter before the acceptance limit and protocol
   negotiation. `Acceptor.onConnectionOpened` moves a successful handshake
   into `getConnectionSet()`. A rejected handshake can disappear from the
   pending set without ever contributing to the open count.

## Distinguish proxy messages from client frames

[ProxyService] also runs as a Grid service. Its [local messages](../reference/grid-messages.md#proxyservice)
use a separate registry from the protocol factories on the connection.
In `checkConnection`, inspect the requested cluster and service names
and the connection action policy before looking for a redirect.

- `RedirectRequest` (259) polls the local proxy member. In
  `onRedirectRequest`, check the load balancer, the client's redirect
  support and whether the connection already followed a redirect.
  A positive result causes `checkConnection` to signal a redirect.
- `NotifyConnectionOpened` (257) and `NotifyConnectionClosed` (258)
  relay connection events to the service. Inspect their handlers and
  connection identity when the proxy's connection count looks stale.
  [ProxyServiceLoadTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyServiceLoadTest.java)
  checks load comparison and serialization. It does not open a socket.

The TCP acceptor copies the redirect flag and address list into the
failed `OpenConnectionResponse`. In `TcpInitiator.openConnection`, watch
`iterRedirect`. The initiator tries those addresses on fresh sockets,
marks each attempt as redirected and returns to the address provider
when the list runs out. The proxy skips its load-balancer decision for
an already redirected connection. This loop can try several addresses
during **one** lookup. A second call to `lookupProxyServiceAddress` for
the same service marks a separate attempt to open its channel.

## Distinguish the channel handshakes

When a thread waits for an Extend channel, find out whether it supplied
a **receiver name** or a **URI**. Both exchanges use channel 0 of the
external connection. The negative IDs describe local work on the peer.

| Starting point | Local work | Request and response on channel 0 |
| --- | --- | --- |
| [Named service receiver](../reference/behavior.md#open-a-named-receiver) | `OpenChannel` (−7) returns a request status. | Type 11 asks the peer to find a receiver and allocate a channel. Type 12 returns its ID. |
| [Pending channel](../reference/behavior.md#create-a-pending-channel) | The provider creates a channel directly or through −4. A service reply carries its URI. The caller uses −1 to [accept it](../reference/behavior.md#accept-a-pending-channel). | Type 13 claims the existing ID on that connection. Type 14 completes acceptance. |

The local status can be ready while the caller still waits for the
wire response. Match the **request ID** first. Messaging version 2 can
omit the **channel ID** in the type 14 result. The caller already saved
it in the request. From version 3 the peer echoes it. The cluster name
service supports versions 2–3, while the other three peer factories
support 2–4. A URI from a closed connection cannot open a channel on
its replacement.

## Create a cache channel and send the put

[Compare three client versions](../examples/admission-and-versions.md#compare-negotiated-cache-versions)
to see which factory each cache channel actually uses.

`RemoteCacheService.createRemoteNamedCache` sends `EnsureCacheRequest`
(1) on the cache service channel. [CacheServiceProxy] supplies the cache
service and access settings. [CacheServiceFactory]'s handler ensures the
cache, creates a `NamedCacheProxy` for it and creates a pending
`NamedCacheProtocol` channel. The response carries the channel URI.
The client calls `acceptChannel` with that URI. The
`AcceptChannelRequest` (13) and `AcceptChannelResponse` (14) travel
on channel 0. They complete the channel on both ends and pair
`RemoteNamedCache` with the server's per-cache proxy.

~~~mermaid
sequenceDiagram
    participant C as Extend client
    participant P as TCP proxy
    participant S as Cache service
    C->>P: EnsureCacheRequest 1 on cache service channel
    P->>S: Ensure the named cache
    P-->>C: Response 0 with pending channel URI
    C->>P: AcceptChannelRequest 13 on channel 0
    P-->>C: AcceptChannelResponse 14
    C->>P: PutRequest 5 on named cache channel
    P->>S: Put green
    S-->>P: Previous value blue
    P-->>C: Response 0 with matching request ID
~~~

1. [RemoteNamedCache]'s `BinaryCache.put` creates the
   [NamedCacheFactory] `PutRequest` (5) with the key, value, expiry and
   return-value flag. [Channel]'s `request` method registers a request
   ID and status, posts the message and waits on the calling thread.
2. The proxy decodes the frame and delivers the message on its destination
   channel. [NamedCacheProxy]'s `onMessage` method sets itself as the
   request's cache and runs it. The `PutRequest.onRun` method calls
   `put` on that proxy, which checks writability before delegating to the
   member's cache. Follow the [partitioned write](single-key-put.md) from
   the delegate if the thread is waiting on the cluster.
3. `Channel.receive` sends the resulting `NamedCacheFactory.Response`
   (0) with the original request ID. The client matches it in the same
   channel's request array and completes the status. A failed response
   cancels the status with the remote error. A successful response can
   carry a null previous value.

The Extend request ID belongs to the TCP channel. The
[Grid poll ID](../concepts/messaging.md#how-a-reply-finds-its-request)
belongs to an internal cluster request. At the proxy, switch to the
delegated call to find its Grid poll.

## Find the thread that owns the wait

- **Read.** [TcpAcceptor]'s `TcpProcessor.onRead` method reads frames
  on a selector thread. [Peer]'s `receive` method queues them
  to the peer service thread or, when the proxy pipeline is active,
  to a decode lane assigned to the connection. The lane takes control
  and application frames from the same queue in receive order.
- **Decode.** `Peer.decodeMessage` reads the channel ID and finds the
  channel. [Codec] reads the type ID and creates the message with
  that channel's factory before reading its Portable Object Format
  (POF) fields. Check the factory version and codec methods on the
  concrete message. For example, `PutRequest` reads and writes its
  tracing field only when the implementation version exceeds 11.
- **Execute.** `Peer.decodeAndDispatchProxyMessage` and
  `Peer.onNotify` can hand off ordinary application work to a
  daemon pool. Control messages and messages that require ordered
  execution run inline. `Channel.execute` calls the receiver if
  present, or runs the message directly. Check the downstream service
  and outbound connection queue when the request reaches the proxy but
  the reply is delayed.

## Diagnose a rejection, timeout or disconnect

| Last observed step | Next check |
| --- | --- |
| The socket never opens | Compare the direct addresses or NameService result with the proxy's listen address. Check the socket provider and the initiator's connect timeout. |
| The socket opens but the handshake fails | Check the connection filter and the requested protocol names and versions on the acceptor. The initiator can follow a redirect to a different proxy address during connection establishment. |
| The handshake completes but a channel fails to open | Check the enabled service receiver and the protocol factory on that connection. For a resource channel, check the URI and the pending channel at the peer that created it. |
| A request returns a failure | Inspect the response result and the proxy handler. For a put, check read-only policy and whether the member's cache can route to storage. |
| A request times out | Check `Channel.request` and the request status's `waitForResponse` method. The timeout cancels the local status. An eventual reply with no matching status is ignored, and the remote write may already have completed. |
| The connection drops | Check the peer's close cause and ping timeout, then inspect `Channel.closeInternal`. Closing the channel cancels its outstanding requests. `RemoteCacheService.connectionClosed` releases cached handles. A subsequent service or cache lookup can open a new connection and channel. |

A fresh connection or channel has its own request statuses. Before
retrying a write, determine whether it reached storage. Any
[Grid retry](ownership-change.md#recognize-a-retry) happens within a
separate request path.

## Follow a disconnect through the next lookup

Start with the last working connection ID. A resource channel can close
while the connection remains open. A connection failure affects every
channel on that socket.

1. **Find the first close.** For a client read failure,
   `TcpInitiator.TcpConnection.TcpReader.onNotify` catches the I/O
   exception and requests a close without waiting for the result.
   `Connection.dispatchClose` delegates to [Peer] through its internal
   `CloseConnection` (-3) when the caller lacks service-thread authority.
   `Peer.isServiceThread(connection)` also recognizes the TCP proxy
   decode lane assigned to that connection.
2. **Inspect outstanding requests.** `Connection.closeInternal` first
   attempts to close the nonzero channels. `Channel.closeInternal`
   removes and cancels their pending statuses under the request-array
   lock. If a thread still holds a gate, follow `closeOnExit` through
   `gateExit`. A waiter can see cancellation before teardown finishes.
   When requested, the peer sends `NotifyChannelClosed` (20) for an
   individual channel or `NotifyConnectionClosed` (10) for the connection
   on channel 0. A broken socket can prevent delivery.
3. **Check resource cleanup.** On the proxy,
   `NamedCacheProxy.unregisterChannel` gives the cleanup task the
   closing channel's listener and lock map before it clears the channel.
   A running daemon pool can finish this work after detachment. Check
   [both resources](#check-delayed-proxy-cleanup) after the task runs.
   On the client, `RemoteNamedCache.unregisterChannel`
   clears the channel and `onChannelClosed` signals deactivation listeners.
4. **Find the departure event.** The connection closes channel 0, clears
   pending channels and calls the manager. The initiator clears its
   connection only if the closed instance is still current. Follow
   `Peer.dispatchConnectionEvent` through [Service.dispatchEvent] to
   the initiator's event dispatcher. Both `RemoteCacheService.connectionClosed`
   and `connectionError` release cached handles. The superclass clears
   the service channel and dispatches local leaving and left events.
   Use the cluster's member set to check which storage members remain.
   The remote client's `memberLeft` describes its own connection.
5. **Trace the next access.** `RemoteService.ensureChannel` opens a
   missing or closed service channel. With NameService discovery, watch
   the new lookup and the application handshake separately. Compare the
   new connection ID and channel with the original pair even if the
   proxy reused its port.

During an orderly proxy shutdown, `Acceptor.onServiceStopping` stops
admitting connections and requests closure of pending and open ones.
`ProxyService.onServiceStopped` stops the acceptor, updates load and
unbinds the TCP service name. A name bound by a remote client belongs
to its naming channel instead. `NameService.TcpAcceptor.TcpConnection.unregisterChannel`
removes those bindings. Disposing the [NameService] itself shuts down
its own acceptor.

### Check delayed proxy cleanup

Distinguish an [explicit unlock](../reference/behavior.md#unlock-a-key)
from [local close work](../reference/behavior.md#close-a-local-channel-or-connection)
and a [close notification](../reference/behavior.md#notify-the-other-peer).

If a listener still fires or a key stays locked, distinguish a queued
task from one that has finished. A null channel on [NamedCacheProxy]
tells you the proxy detached. It says nothing about task completion.

1. In `unregisterChannel`, `CleanupTask.setProxy` saves references to
   the channel's `ATTR_LISTENER` and `ATTR_LOCK_MAP` while both are set.
2. A running daemon pool takes the task. Otherwise the caller runs it
   inline. After submission or inline execution, `unregisterChannel`
   clears both attributes and the proxy's channel.
3. `CleanupTask.run` calls `removeListener(proxy)` on the saved
   `MapListenerProxy` and `cache.unlock(key)` for each saved key.
   Inspect both effects. The task catches `RuntimeException` around
   the whole sequence, so an exception during listener removal can
   prevent the unlock loop even when the task returns normally.

Run [ProxyCleanupTrace.java](../examples/ProxyCleanupTrace.java) from
`prj/` on JDK 25 with the [built JAR](../examples/put-trace.md#run-the-example).
The two runs should report the same result.

```sh
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/ProxyCleanupTrace.java
java -Dcoherence.cluster="proxy-cleanup-$(uuidgen)" -cp "$out:$jar" ProxyCleanupTrace
```

```text
Inline listener present=false, lock acquired by caller=true
Delayed listener present=false, lock acquired by caller=true
```

The example sends `ListenerKeyRequest` (11) and `LockRequest` (31)
through the proxy. The delayed run holds cleanup until both channel
attributes and the proxy's channel are null. Older implementations
looked up the channel in `run`. That ordering caused a
`NullPointerException` and left both resources behind.

Use [NamedCacheProxyCleanupTest](../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/util/NamedCacheProxyCleanupTest.java)
to check each effect inline and after detachment.

- `shouldRemoveOnlyTheChannelListener` keeps an unrelated listener
  on the same key. Removing every listener would also stop the stale
  callback, but would silently break the other subscriber.
- `shouldReleaseTheChannelLock` checks that another thread cannot
  lock the key before cleanup and can lock and unlock it afterwards.

Local `WrapperNamedCache` locks belong to the acquiring thread. Both
fixtures run cleanup on that thread. To measure the delay on a live
proxy, close a connection under worker backlog and track task completion,
listener delivery and competing lock attempts separately.

### Reproduce a proxy restart

Use [CQCProxyTests.testEvents] in the Extend functional tests. Its
[client configuration][simple-client] resolves `ExtendTcpProxyService`
through NameService. The [server configuration][simple-server] lets
the test restart the proxy while two other members remain up.

1. Record the address returned by `RemoteNameService.lookup` and the
   connection ID in `Initiator.onConnectionOpened` for the cache service.
   The test loads 100 entries, creates a [ContinuousQueryCache] and waits
   for 100 events before resetting its counter.
2. Follow `restartProxy` through the departure and replacement. On the
   client, `ContinuousQueryCache.ServiceListener.memberLeft` marks the
   view disconnected for a local departure. The test waits for a second
   listener to observe the departure before it calls `get("junkkey")`.
3. Follow `ensureSynchronized` and `configureSynchronization` to the
   underlying cache. Capture the next lookup and connection ID. The test
   checks for 100 events again and checks the count after another 250 ms.
   It does not assert the endpoint, count lookup calls or verify each key.

For a refusal during admission, run [LoadBalancerNSTests] with the inherited
[testConnectionLimitExceeded] method. It opens two services against two
proxies limited to one connection each and expects the third service to
fail. Check the cause and pending set to locate the rejection. The test
accepts a connection or completion exception and stops both proxies.

## Identify the adapter before decoding traffic

[ProxyService] also manages endpoints with other wire protocols.
The acceptor's `onServiceStarting` method identifies the next component.

| Acceptor | Where to follow the request | Focused check |
| --- | --- | --- |
| [HttpAcceptor] | It supplies a session and resource configuration to the HTTP server, starts it and reads its listen address. The proxy can bind this endpoint in NameService. Follow the HTTP method and resource path. | [DefaultRestGetPutTests.testPutToCacheStore] |
| [MemcachedAcceptor] | It gives the memcached server a cache name, executor and socket settings. Follow the memcached command there. The proxy's TCP, HTTP and gRPC name binding branch excludes this acceptor. | [SpymemcachedClientTests.testShared] |

Both adapters delegate shutdown to their servers. Neither exchanges the
TCP Extend channel-0 handshake described here. For a gRPC proxy, follow
[stream negotiation](grpc.md).

## Follow invocation and topic requests

| Operation | Receiver and dispatch |
| --- | --- |
| NameService lookup | The [NameServiceFactory] lookup request calls the service to resolve a name. Proxy service resolution can use the cluster's proxy load and listen addresses. |
| Invocation query | [RemoteInvocationService] opens an `InvocationServiceProxy` channel. The [InvocationServiceFactory] `InvocationRequest` passes the invocable through to the member's invocation service. |
| Topic operation | [RemoteTopicService] opens a `TopicServiceProxy` channel. [TopicServiceFactory] creates channels for the topic, publisher or subscriber. Use [NamedTopicFactory] and the channel's receiver to follow the subsequent operation or event. |

## Compare event fields and continuation cookies

Use [ExtendCodecTrace](../examples/ExtendCodecTrace.java) to distinguish a
field the sender omitted from one the application set to false. Run from
`prj/` with JDK 25 and the [built JAR](../examples/put-trace.md#run-the-example).

```sh
java -cp "$jar" docs/internals/examples/ExtendCodecTrace.java
```

The example encodes and decodes synthetic message bodies with each
NamedCache factory from 2 through 13. It uses a local channel and
does not negotiate a connection. For [event 13](../reference/behavior.md#dispatch-cache-events),
expect one filter ID through version 3 and an array from 4. Truncate,
priming and expiry first survive at 6, 7 and 9 respectively.

For [partial response 1000](../reference/behavior.md#resume-a-cache-query),
the binary partition cookie survives every round trip. The filter page
cookie first appears at 3. If a query stops early, trace the partition
cookie into the next request. If an application page repeats, inspect
the limit filter's anchors and page cookie. For a
[filtered processor](../reference/behavior.md#track-partial-processor-results),
check for applied changes before retrying a disconnected request.

## Move a topic channel through Extend

Repeat the [member example](topics.md#move-a-channel-between-receive-and-commit)
through a proxy. From `prj/` with Python 3, JDK 25 and the same JAR,
run the [peer launcher](../examples/run_peers.py).

```sh
python3 -B docs/internals/examples/run_peers.py topic "$jar"
```

The launcher starts a loopback member and a separate client. Check for
`Client service RemoteTopic`. The client uses one publisher and two
[subscribers](../reference/behavior.md#create-a-remote-subscriber) in
group `billing`. Each subscriber has its own Extend channel. **Topic
channel 0** moves between them while both subscribers remain connected.

1. The first subscriber commits `paid` and [receives](../reference/behavior.md#receive-or-peek-at-an-element)
   `pending`. The second requests topic channel 0 explicitly.
2. Wait for [ownership](../reference/behavior.md#follow-remote-channel-ownership)
   to change on both subscribers. The former owner's late commit reports
   `Rejected` under the default owned-only policy.
3. Compare the page and offset in both [commit results](../reference/behavior.md#commit-after-remote-reassignment).
   The new owner receives the same `pending` element, commits it and
   checks the group's last committed position. The first delivery alone
   left the group at `paid`.

## Disconnect a subscriber with a receive pending

The subscriber that processed a value has disappeared. Will its peer
receive that value again? Compare the group's last acknowledged commit
with the first delivery to the new owner. Use the same setup as the
[connected handoff](#move-a-topic-channel-through-extend).

```sh
for serializer in java pof; do
  for timing in before after; do
    JAVA_TOOL_OPTIONS="-Dcoherence.serializer=$serializer" \
      python3 -B docs/internals/examples/run_peers.py topic "$jar" --disconnect "$timing" || exit 1
  done
done
```

[The launcher](../examples/run_peers.py) starts a proxy and two separate
client JVMs. The first client explicitly owns channel 0, commits `paid`,
receives `pending` and publishes `next`. The second belongs to the same
group and reports `WAITING` with a receive outstanding and no ownership
of channel 0. The first checks ownership and reads the group's commit.
Only then does the launcher kill that first client without closing its
subscriber.

| When the owner disappears | Last commit observed by both clients | First delivery to the survivor |
| --- | --- | --- |
| `before` it commits `pending` | `paid` | `pending` at the original position |
| `after` the commit succeeds | `pending` | `next` at the publisher's reported position |

Compare `EXPECT` with `ACTUAL` in the output. The launcher checks the
value, page and offset. [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java)
also checks ownership, commits the new delivery and reads the position
back. The launcher prints each process's log separately. Read them by
marker because the logs do not share a timeline.

If the survivor hangs, follow these steps.

1. On the proxy, [TopicSubscriberProxy.unregisterChannel](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/TopicSubscriberProxy.java)
   closes the subscriber associated with the failed Extend channel.
   Look for a new allocation on the surviving connection.
2. For [subscriber event 25](../reference/behavior.md#follow-remote-channel-ownership),
   follow `SubscriberChannelEvent.run` into
   [NamedTopicSubscriber.Listener.onEvent](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java).
   The allocation goes to the channel daemon. The `ASSIGNED 0` callback
   ran on `Topic:Subscriber:orders:Channels:<id>` in these runs.
3. For an assigned channel, follow [receive 14](../reference/behavior.md#receive-or-peek-at-an-element).
   The `DELIVERED` callback ran on `Topic:Subscriber:orders:<id>`.
   Compare [position query 20 and commit 17](../reference/behavior.md#commit-after-remote-reassignment)
   if the value repeats.

The markers show application callbacks. They do not capture individual
wire messages. The proxy and storage member stay up. To investigate a
lost commit reply, interrupt the connection after storage applies the
commit but before its response arrives. Neither run forces that timing.

## Compare position and timestamp seeks

Run each seek on a fresh pair of peers. The new owner has already
committed `pending` at the tail. First the trace checks that a position
seek returns that tail. Then it seeks by timestamp and checks the reply,
the group's commit and the next delivery on channel 0.

```sh
for serializer in java pof; do
  for target in before at after; do
    JAVA_TOOL_OPTIONS="-Dcoherence.serializer=$serializer" \
      python3 -B docs/internals/examples/run_peers.py topic "$jar" --seek "$target"
  done
done
```

| Target relative to the timestamp of `pending` | Seek result and group commit in this trace | Next delivery |
| --- | --- | --- |
| `before` · one millisecond earlier | Both point to `paid`. The commit moved back one element. | `pending` at its original position |
| `at` · the same instant | Both stay at `pending`. | `next` at the position returned by the new publication |
| `after` · one millisecond later | Both stay at `pending`. | `next` at the position returned by the new publication |

[SeekRequest](../reference/behavior.md#seek-on-a-remote-topic) returns
a collection of entries for either kind of seek.
[RemoteSubscriber.sendSeek](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteSubscriber.java)
collects them into a map keyed by channel. If a client casts the reply
directly to `Map`, check the decoder on that version. If the reply looks
right but delivery skips an element, follow the [head and commit on storage](topics.md#check-what-a-timestamp-seek-changed).

If an exception mentions `NullConverter`, inspect the original failure
and its partial result before blaming the seek.
[ViewMap.processRequestIncomplete](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/ViewMap.java)
copies converted keys or entries into a set or map so live converters
stay off the wire. [PortableException.readResolve](../../../coherence-core/src/main/java/com/tangosol/io/pof/PortableException.java)
keeps an instance that already has the required type.
[ViewMapPartialResultTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/cache/ViewMapPartialResultTest.java)
checks the exception type, cause message and failed keys or partial map
after Java and POF round trips. That check isolates exception handling
from the topic operation.

## Check a change to the request path

- Compare the initiator, proxy and naming peer factories and run [ExtendMessageCatalogTest].
  The catalog checks all supported version registrations. Pair that
  check with a mixed-version exchange when changing a field, type
  or handshake rule.
- Use [AddressProviderTests.connect] for connections through a configured
  address provider and [NameServiceTests] for discovery. Inspect the port found by the
  initiator and the version assigned to the channel factory.
- Use [ConcurrentClientTests.testConcurrentRequests] for concurrent
  requests and [ReadOnlyExtendTests.putReadOnly] for a rejected put.
  [AbstractExtendTests.put] exercises the success path with a second
  put that returns the first value for a non-bundled cache.
- Check [InvocationExtendTests] for invocation delivery and
  [RemoteTopicTests] for remote topic operations. Exercise closing the
  connection with a request in flight when changing shutdown or
  response dispatch.

[Internals guide](../README.md) · [Extend catalog](../reference/extend-messages.md)

[ProxyService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java
[RemoteService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteService.java
[TcpInitiator]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/initiator/TcpInitiator.java
[Acceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java
[RemoteCacheService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteCacheService.java
[NameService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/NameService.java
[Connection]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Connection.java
[CacheServiceProxy]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/serviceProxy/CacheServiceProxy.java
[CacheServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/CacheServiceFactory.java
[RemoteNamedCache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/RemoteNamedCache.java
[NamedCacheFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java
[Channel]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Channel.java
[NamedCacheProxy]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java
[TcpAcceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/TcpAcceptor.java
[Peer]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java
[Codec]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/Codec.java
[NameServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NameServiceFactory.java
[RemoteInvocationService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteInvocationService.java
[InvocationServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/InvocationServiceFactory.java
[RemoteTopicService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteTopicService.java
[TopicServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java
[NamedTopicFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java
[ExtendMessageCatalogTest]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java
[AddressProviderTests.connect]: ../../../test/functional/extend/src/main/java/extend/AddressProviderTests.java
[NameServiceTests]: ../../../test/functional/extend/src/main/java/extend/NameServiceTests.java
[AbstractExtendTests.put]: ../../../test/functional/extend/src/main/java/extend/AbstractExtendTests.java
[ConcurrentClientTests.testConcurrentRequests]: ../../../test/functional/extend/src/main/java/extend/ConcurrentClientTests.java
[ReadOnlyExtendTests.putReadOnly]: ../../../test/functional/extend/src/main/java/extend/ReadOnlyExtendTests.java
[InvocationExtendTests]: ../../../test/functional/extend/src/main/java/extend/InvocationExtendTests.java
[RemoteTopicTests]: ../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java
[RemoteNameService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/remoteService/RemoteNameService.java
[Initiator]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java
[Service.dispatchEvent]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Service.java
[ContinuousQueryCache]: ../../../coherence-core/src/main/java/com/tangosol/net/cache/ContinuousQueryCache.java
[CQCProxyTests.testEvents]: ../../../test/functional/extend/src/main/java/extend/CQCProxyTests.java
[simple-client]: ../../../test/functional/extend/src/main/resources/client-cache-config-simple.xml
[simple-server]: ../../../test/functional/extend/src/main/resources/server-cache-config-simple.xml
[LoadBalancerNSTests]: ../../../test/functional/extend/src/main/java/extend/LoadBalancerNSTests.java
[testConnectionLimitExceeded]: ../../../test/functional/extend/src/main/java/extend/AbstractLoadBalancerTests.java
[HttpAcceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/HttpAcceptor.java
[MemcachedAcceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/MemcachedAcceptor.java
[DefaultRestGetPutTests.testPutToCacheStore]: ../../../test/functional/rest/src/main/java/rest/DefaultRestGetPutTests.java
[SpymemcachedClientTests.testShared]: ../../../test/functional/memcached/src/main/java/memcached/SpymemcachedClientTests.java
