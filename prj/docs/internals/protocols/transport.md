<!--
  Copyright (c) 2000, 2027, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow a message through member transport

A requester posted a [`PutRequest`][put], but its poll is still open.
First identify the publisher and the target member. The send path has
three different checkpoints. A pending write has yet to reach the
socket. A pending receipt has yet to be acknowledged by the peer
transport. A pending poll still needs an application-level response or
a membership change that closes it.

This chapter describes member-to-member transport in this checkout. For
packet type codes and TCP message bus framing, see the
[transport format inventory][formats].

## Find the publisher

[Grid.initializeTransport][grid] chooses the outbound publisher. An
explicit datagram transport uses the cluster's `PacketPublisher`. A
dedicated message bus uses a service-specific `MessageHandler`. A
service sharing the cluster transport uses the publisher supplied by
[Cluster.getMessagePublisher][cluster], which is the shared transport
handler when TransportService is running and the packet publisher
otherwise. Cluster discovery still uses datagrams.

1. [Grid.post][grid] sets the message's service and calls
   [Message.post][message]. A local recipient can receive the message
   through its service queue. A remote recipient goes through the
   publisher.
2. [MessageHandler.post][handler] looks up each remote member's
   service endpoint. A known endpoint goes to its message bus. A
   recipient without an endpoint goes to the parent publisher. With
   multiple recipients, a message can use both paths.
3. `Grid.send` calls `post` and `flush`. Code that batches several
   calls to `post` must flush before blocking. The flush starts
   transport progression. A reply returns through the service's
   [request and poll machinery][poll].

The diagram follows one recipient at a time. A send to multiple members
can take several branches. A bus receipt or a datagram acknowledgment
can arrive before the destination service processes the message.

```mermaid
flowchart TD
    A[Grid.post] --> B{Local recipient?}
    B -->|Yes| C[Local service queue]
    B -->|No| D{Publisher and endpoint}
    D -->|Bus endpoint| E[MessageHandler]
    E --> F[Bus frame]
    F --> G[Destination handler]
    D -->|Datagram publisher or fallback| H[PacketPublisher]
    H --> I[Directed and any Sequel packets]
    I --> J[PacketReceiver reassembly]
    G --> K[Destination service dispatch]
    J --> K
    C --> K
```

## Trace the TCP message bus path

1. **Serialize on the sending thread.** `MessageHandler.serializeMessage`
   obtains pooled buffers and calls [Grid.serializeMessage][grid]. The
   serialized Grid message starts with the service ID and message type,
   each written as a two-byte field. The message's internal fields and
   body follow. The sender passes the resulting `BufferSequence` and
   the original `Message` as the receipt token to the bus.
2. **Frame and write.** [SocketMessageBus.send][socket] holds sends
   made before negotiation until the connection is ready. Once ready it
   prefixes a length header and publishes the frame for transmission.
   The [buffered socket bus][buffered] advances batches as the socket
   becomes writable. A partial write can continue on the transport
   thread after the sending thread has returned.
3. **Deliver to the receiving Grid.** `MessageConnection.ReadBatch`
   accumulates a complete frame before emitting a `MESSAGE` event.
   [MessageHandler.processMessage][handler] associates the endpoint with
   a member. `Connection.prepareMessage` reads the service ID and type
   and instantiates the message from that service's
   [registry][grid-messages]. Follow the [decode decision](#find-the-thread-that-decodes-a-filter)
   before looking for the handler. The service thread, bus collector
   and a worker can each participate. With a negative worker count the
   collector can dispatch a successfully decoded message directly.
4. **Return a delivery receipt.** [BufferedSocketBus][buffered] exchanges
   batched receipt requests and returns. The sender's collector passes
   the receipt token to `MessageHandler.processReceipt`, which accounts
   for buffered bytes and releases one reference to the serialized
   message. A receipt can be marked suspect during disconnect. A decoded
   and delivered frame can still be waiting in the receiving service's
   queue when its sender receives a receipt.

On a reconnectable version, a logical peer connection can replace its
physical socket. [AbstractSocketBus][abstract] binds each callback to
the socket's transport epoch. When a replacement becomes ready,
`BufferedSocketBus` rewinds unacknowledged batches and sends a sync
frame before replay. The peers use delivered and received message counts
to resume without handing duplicate frames to the collector. Initial
connect, replacement handshake, receipt progression and a terminal
disconnect are separate states.

## Pause a worker after a partial write

Can a caller still be waiting after the bus releases the request buffer?
[BusWriteTrace](../examples/BusWriteTrace.java) captures the actual
`InvokeRequest` and its poll on a storage-disabled caller. It starts a
child storage JVM on loopback, selects the dedicated `tmb` transport and
allows the nested `Pause` processor by name. From `prj/`, use JDK 25 and
set `jar` to the [built JAR](../examples/put-trace.md#run-the-example).
Use a fresh JVM for each mode because the bus reads its test settings
during initialization.

```sh
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/BusWriteTrace.java
for mode in normal partial
do
    java -cp "$out:$jar" internals.BusWriteTrace "$mode" || exit 1
done
```

1. **Check for an interrupted write.** Both invocations carry 256 KiB.
   In `partial` the sender limits one write to 98,304 bytes, forces the
   next write to return zero and drops one write wakeup. Look for
   `partial=1 zero=1 dropped=1` and a positive byte count queued at the
   dropped wakeup. In `normal` all three counters are zero. The queued
   count samples that wakeup only.
2. **Follow the remaining bytes.** [BufferedSocketBus.WriteBatch][buffered]
   keeps the unsent data. Check the [socket write path][abstract] on the
   selection service. The trace requires subsequent progress without a
   reconnect or another application send. Compare
   [testPartialWriteProgressWithoutSubsequentSend][bus-test].
3. **Hold the reply.** Wait for the child to print `Paused` from a
   `PartitionedCacheWorker` and for the sender to report delivery. These
   observations can arrive in either order. [MessageHandler.processReceipt][handler]
   calls [Message.releaseOutgoing](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java).
   With the last reference released, expect `delivered=true buffer=false`.
   The same poll must still report `closed=false` and the caller must
   still be waiting.
4. **Release the worker.** The service response closes the original poll
   and the caller gets `blue/262144`. If the receipt arrived but the
   result is missing, follow the worker and the receiving Grid service
   before diagnosing a stalled socket.

This injects a short write and a missed wakeup on a live connection.
A suspect receipt during disconnect and replay on a replacement socket
need separate runs.

## Find the thread that decodes a filter

A bus receipt can arrive while a large filter still waits for a worker.
Start at [MessageHandler.processMessage][handler]. For a message that
needs decoding, it installs the bus event as the buffer controller.
The collector can call [Grid.deserializeMessage][grid] when the
configured worker count is zero or negative and either the target
accepts peers or the handler belongs to that service. Otherwise follow
the queued message into `Grid.onNotify` on the service thread.

### Check the wire prefix

`Grid.deserializeMessage` validates the sender, consumes the two shorts
for the service and message type and calls `readInternal`. The catalog
leads to [FilterRequest.read][filter] for all five types below. It calls
`readHeader` and then `readBody`. Grid can call those methods separately
on the same input. The split preserves the wire layout.

The final `readHeader` delegates to the superclass readers. Check the
cache ID, timeouts, priority, order ID and any ordered ownership versions
in [DistributedCacheRequest.read][distributed], then the optional
partition mask in [PartialRequest.read][partial]. The input now points
at the filter. The common `FilterRequest.readBody` reads that filter.
Follow the concrete `readBody` override in [PartitionedCache][cache]
for the remaining fields.

| Type | Body reader | What follows a successful filter read |
| --- | --- | --- |
| 52 | `AggregateFilterRequest.readBody` | Aggregator binary and tracing |
| 62 | `InvokeFilterRequest.readBody` | Processor binary, ownership versions for an async operation, then tracing |
| 73 | `QueryRequest.readBody` | Keys-only flag and tracing |
| 87 | `PartitionedQueryRequest.readBody` | Calls `QueryRequest.readBody`, then reads tracing again, matching its own `write` |
| 92 | `ReadOnlyInvokeFilterRequest` inherits `InvokeFilterRequest.readBody` | Same payload as 62. Check the [read-only contract](../reference/behavior.md#read-only-entry-processors) on the owner. |
| 97, 98 | `PartitionedInvokeFilterRequest` and `ReadOnlyPartitionedInvokeFilterRequest` inherit `InvokeFilterRequest.readBody` | Same payload as 62 and 92. The owner schedules one job per selected partition before acquiring locks. |

### Decide whether the body moves

Check the following conditions at `Grid.deserializeMessage` and
`shouldOffloadDeserialization`.

1. The input has no protocol filter wrapping the stream. A request's
   query filter is part of its payload and serves a different purpose.
2. The message still requires deserialization and has a buffer
   controller. A reassembled TCMP packet message lacks the retained bus
   input required here.
3. The runtime class matches **exactly** one of the five classes in
   the table. A new subclass needs its own eligibility check.
4. The daemon pool has started, and the **whole encoded message**
   meets or exceeds the positive threshold. `Grid.onInit` reads
   `coherence.service.deserialization.threshold`. The default is `8K`
   (8,192 bytes). Set it to `0` before service creation to disable
   this handoff.

An already decoded message skips this path. For a message awaiting
decode, a failed eligibility check keeps the read on the receiving
thread. Otherwise Grid reads the header and checks `isAsyncOperation()`.
A nonzero order ID keeps the body on the receiving thread so a small
follower cannot overtake a large request during decoding. With order
ID zero, Grid submits an unassociated [decode task][worker-decode]
and returns `false` to prevent immediate dispatch. Follow that task
to see who releases the input and how the request returns to dispatch.
When the ordered request reaches the pool, `DistributedCacheRequest.getAssociatedKey`
uses that same nonzero order ID to serialize execution.

## Trace the TCMP datagram path

1. **Packetize for the destination.** [PacketPublisher.post][publisher]
   adds the message to its input queue. `InQueue.add` calls
   `packetizeMessage` before enqueueing and can reuse the buffers from a layered
   `MessageHandler`. [Message.packetize][message] splits an addressed
   message into one `Directed` packet and zero or more `Sequel`
   packets within the chosen packet length. The first packet carries the
   service and message type, part count and first payload segment. The
   sequel carries the original sender message ID and part index. The
   destination header can identify one member, a list of up to 255 members
   or a bit set.
2. **Send and track confirmation.** When the publisher drains its input
   queue it assigns message IDs and bundles packets. [PacketSpeaker][speaker]
   sends the datagrams from the send queue. The publisher retains confirmable
   packets for retransmission until acknowledged or until the
   destination is no longer eligible. A discovery `Broadcast` fits
   into one packet and has no confirmation.
3. **Acknowledge and reassemble.** [Cluster.onPacket][cluster] routes
   received datagrams. [PacketReceiver.onPacket][receiver] confirms
   incoming addressed data packets and accumulates acknowledgements.
   `checkReadyMessages` waits for each message's missing parts and the
   next consecutive message in the sender's receive window. It then
   hands the message to its destination service queue. An `Ack` can
   therefore leave while the receiver is still collecting parts. The
   inventory includes the `Request` decoder. The current
   `PacketReceiver.onPacketRequest` throws if that packet is dispatched
   to it.
4. **Release and advance flow control.** `PacketPublisher.onConfirmation`
   registers the acknowledgement and advances its outstanding packet
   tracking. Acknowledging a packet can release the message's remaining
   outgoing buffer reference and make room for deferred sends. A packet
   that remains unconfirmed can be retried, and ultimately reported to
   ClusterService as a [delivery timeout][liveness].

## Interrupt a multipart reply

[MultipartTrace.java](../examples/MultipartTrace.java) drives two member
objects and an unstarted Grid service on one thread. It serializes a
`Grid.Response` to a registered one-peer poll, packetizes it and passes
each selected datagram through `Packet.extract` and
[PacketReceiver.onPacket][receiver]. The same codec handles the returning
ACKs. From `prj/`, use JDK 25 and the revision of your
[built JAR](../examples/put-trace.md#run-the-example).

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/MultipartTrace.java
java -cp "$out:$jar" MultipartTrace
```

Follow sender message ID `17` at slot `1` in the caller's receive window.
The fixture withholds the middle packet and runs two endings.

| Checkpoint | What to expect |
| --- | --- |
| Deliver parts 0 and 2 | Both get ACKs. The contiguous part stays at 0. The receive window and message pile point to the same incomplete reply. The service queue is empty and the poll remains open. |
| Supply part 1 | Its ACK now reports a contiguous prefix through 2. Exactly one complete reply reaches the service queue. Decoding resolves the poll ID and preserves the payload. The poll stays open until `Grid.onMessage` records the response and the poll closes. |
| Repeat the gap and remove the sender | `PacketReceiver.cleanup` clears the partial receive state. The poll remains open until `Poll.onLeft` records the departure. It closes without a response. |

For a stalled poll, compare the **contiguous** part with the individual
ACK entries before looking at [reply dispatch][poll]. For a closed poll,
distinguish a responding member from a departing one. The fixture closes
each ACK after `onPacket`, calls `registerAck` directly and drives the
departure callbacks separately. It leaves socket loss, ACK batching,
resend timing and failure detection untested.

## Observe a live TCMP retransmission

[LiveMultipartTrace.java](../examples/LiveMultipartTrace.java) starts a
storage-disabled caller and one storage JVM in a unique loopback cluster.
Both use datagram transport. This time the gap is in the request.
The example uses `CacheFactory` to access the running cluster publisher. Run it in a fresh JVM from `prj/` with JDK 25
and the revision of your [built JAR](../examples/put-trace.md#run-the-example).
The example temporarily replaces the caller's unicast send path. Use only
these disposable members.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/LiveMultipartTrace.java
java -cp "$out:$jar" internals.LiveMultipartTrace
```

The caller replaces an empty value with 256 KiB. The wrapper identifies
the multipart `PutRequest` (type 72), saves its open poll and discards the
first send of part 1 before it reaches the socket. It forwards the retry
through the original socket. Match the sender message ID and part index
across attempts. The poll has its own ID. IDs, part count and retry count
can vary.

```text
Directed message=30 parts=17
Sequel message=30 index=1 attempt=1
Sequel message=30 index=1 attempt=2
Poll 6 open at drop, now closed. Part cleared. Read-back matched.
```

The caller checks the old value, reads back every byte and verifies that
the same poll closed. It also checks that
[MessagePacket.isResendNecessary](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/MessagePacket.java)
cleared for the dropped part. With both peers still present that is sender-side
evidence of acknowledgment. The example does not capture the ACK on the wire,
order it against poll closure or distinguish early loss detection from a timer
resend. The check fails if the selected header or part shares a datagram with
other packets and the wrapper cannot isolate it.

## Locate a stalled send

| Observation | Check next |
| --- | --- |
| Sender is in `Grid.drainOverflow` | Check the remaining request timeout. For a bus, follow `MessageHandler.drainOverflow` and the matching `BACKLOG_EXCESSIVE` and `BACKLOG_NORMAL` events. The scope can be a remote endpoint, the local receive backlog, or the whole bus. For datagrams, check packet and per-member deferred queues and outstanding acknowledgements. |
| A bus connection exists but sends accumulate | Check whether the handshake reached ready. With an established connection, distinguish queued bytes from unacknowledged bytes and check write progress or receipt progress. With a replacement in flight, check reconnect and replacement-handshake timeout logs. |
| Datagram resend counts are rising | Check receiver acknowledgements and receive-window gaps for the same member. In `Cluster.formatStats` compare publisher and receiver counters and use the [point-to-point model][point-to-point] for per-peer rates. |
| The transport receipt arrived but the poll is open | Check the receiving Grid queue, `onReceived` handler and reply posting. Then trace the reply to its poll. |
| Several requests time out together | Check [member liveness][liveness] for a transport timeout, ring departure, machine reachability timeout or local guardian event. |

The bus negotiates the highest shared version. In this checkout the
ordinary driver used by TransportService advertises up to version 5.
Drivers explicitly configured for peer identity can advertise version 6.
Datagram format selection uses the packet type, and cluster join checks
the peer's packet size and compatibility before admission. See
[cluster join][join] and the [format inventory][formats] for the current
identifiers and versioned headers.

## Tests to read

- [TransportCatalogTest][catalog-test] runs the packet decoder and probes
  the TCP bus frame sizes and length fields at each supported version.
- [MessageBusTestTests][bus-test] exercises partial writes, socket
  backpressure and receipts across a replacement connection. See
  `testPartialWriteProgressWithoutSubsequentSend`,
  `testMpscRealSocketBackpressureProgress` and
  `testAdaptiveDirectToMpscReceiptMigration`.
- [SocketBusPeerIdentityTest][identity-test] covers v6 peers that share an
  advertised address and negotiation between an identity-enabled peer
  and a legacy peer.

[filter]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/partialRequest/FilterRequest.java
[distributed]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheRequest.java
[partial]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/PartialRequest.java
[cache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[worker-decode]: ../components/workers.md#follow-a-filter-from-decode-to-execution
[put]: single-key-put.md
[join]: cluster-join.md
[poll]: ../concepts/messaging.md#how-a-reply-finds-its-request
[liveness]: liveness.md
[formats]: ../reference/transport-formats.md
[grid-messages]: ../reference/grid-messages.md
[cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java
[grid]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java
[message]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java
[handler]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java
[socket]: ../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/SocketMessageBus.java
[abstract]: ../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java
[buffered]: ../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java
[publisher]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketPublisher.java
[speaker]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketSpeaker.java
[receiver]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java
[point-to-point]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/localModel/PointToPointModel.java
[catalog-test]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java
[bus-test]: ../../../test/functional/tcmp/src/main/java/tcmp/MessageBusTestTests.java
[identity-test]: ../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/internal/net/socketbus/SocketBusPeerIdentityTest.java
