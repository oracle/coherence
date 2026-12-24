<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Messages, requests, and polls

A Coherence service sends a `Message` to run message-specific logic on the receiving member. A `RequestMessage` also opens a `Poll` on the sending service. The poll tracks which recipients still owe replies and holds any result collected by the request. This chapter follows the internal messages used by `Grid` services. See [Coherence internals](../README.md) for the reading order and [Services](../components/services.md) for the service lifecycle.

## How a service identifies a message

Each `Grid` instance has its own message class registry and its own `PollArray`. During `Grid.onInit()`, the service registers its message child classes by name and by numeric message type. Callers use `instantiateMessage(String)` to construct a message by name. On receive, the transport finds the local service by service ID and calls that service's `instantiateMessage(int)` to construct the message by type. The service ID and message type together determine how to interpret the message. For example, the bus path reads both from the serialized header, while the datagram path obtains them from the message packet. See [Grid.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java), [MessageHandler.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java), [PacketReceiver.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java), and the [message type reference](../reference/message-types.md).

## How a reply finds its request

Before dispatch, `RequestMessage.ensureRequestPoll()` creates the request's poll if necessary and adds it to the originating service's `PollArray`. The assigned nonzero index becomes both the poll's `PollId` and the request's `FromPollId`. `Poll.prepareDispatch()` copies the request's recipients into its remaining member set before a reply can arrive. The poll object stays on the origin. The request carries its ID.

A receiver constructs the reply and calls `Message.respondTo(request)`. That method addresses the reply to the request's source member and copies the request's `FromPollId` into the reply's `ToPollId`. For remote messages, the internal message fields carry the poll IDs in three bytes each. The receiver of the reply reconstructs its `ToPollId` relative to the first index in its own service's poll window. The reply's `Message.getPoll()` then uses that index to find the originating poll. See [RequestMessage.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/RequestMessage.java) and [Message.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java).

At a breakpoint on the peer, poll 9 can appear as 16777225.
`RequestMessage.readInternal` sets bit 24 above the three wire bytes so
that even a low part of zero remains nonzero. When [matching a reply](../examples/put-trace.md#drop-the-reply-after-apply)
before the origin translates it, compare the low 24 bits, the caller and
the service. The low bits repeat. Use the full local poll ID at the origin.

```mermaid
sequenceDiagram
    participant A as Origin service
    participant B as Peer service
    A->>A: Register poll in PollArray
    A->>B: Request carries FromPollId
    B->>B: Handle request and call respondTo
    B-->>A: Reply carries ToPollId
    A->>A: Look up poll and call onResponse
```

The diagram shows a single recipient. For a request sent to multiple members, their replies refer to the same poll on the originating service. The poll identifies each response by its sending member. A single message can also carry both fields when it replies to one request and opens a new poll of its own. A transport delivery notification has its own path through `Poll.onDelivery()`, which can close a poll configured for delivery-based completion.

## Dispatch and threading

| Method | What the caller gets |
| --- | --- |
| `Grid.post(Message)` | Dispatches without waiting for a reply. Follow a batch of posts with `Grid.flush()` before blocking. |
| `Grid.send(Message)` | Posts and flushes without waiting for a reply. |
| `Grid.poll(RequestMessage)` | Sends the request and waits for poll closure, then returns the poll's result. The wait can time out. |

`Message.dispatch()` routes local deliveries to the service queue and
remote deliveries to the message publisher. On the usual receive path,
[Grid.onNotify()](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java)
drains the queue and calls `deserializeMessage()` when needed. A bus
collector can also call it. Check the return value before concluding
that a missing `onReceived()` means the receiver discarded the message.

- **True.** The caller can dispatch the decoded message now.
- **False.** Validation or decoding may have failed. For a
  [large filter request](../protocols/transport.md#find-the-thread-that-decodes-a-filter),
  Grid may instead have transferred the input to a worker. Follow the
  [worker's return to dispatch](../components/workers.md#follow-a-filter-from-decode-to-execution)
  before investigating the request poll.

`Grid.onMessage()` validates the sender, invokes `onReceived()` and then
calls `Poll.onResponse()` if the message identifies an existing poll.
A handler that submits the request to a pool can return before the
application operation runs.

The blocking `Grid.poll()` asserts that the caller is off the thread of the service that owns the poll. This leaves that service thread free to handle messages and close the poll. A service that needs its own thread to keep processing can use `send()` with a request-specific `Poll.onCompletion()` to continue once that poll closes.

## What closes a poll

The base `Poll` moves each outstanding recipient to the responded set when a reply is handled, or to the left set when the member leaves the service. An event from a member outside the remaining set cannot advance this bookkeeping. `Grid.onNotifyServiceLeft()` removes a departed member from the service member set before updating outstanding polls. `Poll.prepareDispatch()` also checks whether a recipient already departed, covering the race between choosing recipients and dispatching the request.

Once the remaining set is empty, the base poll closes. Other paths can close it earlier, including service shutdown, dispatch failure, configured expiry, and a blocking caller that times out or is interrupted. `Poll.waitCompletion()` throws `RequestTimeoutException` when its wait budget expires, and `Grid.poll()` asks the service to close the poll in its cleanup path. That closes local tracking. Work already dispatched may still finish on a peer.

`Poll.close()` runs `onCompletion()` once, marks the poll closed, and signals the waiter. `Grid.onPollClosed()` removes the poll from the array. Completion code can use the result, the responded and left sets, and any recipients still outstanding when the poll closed. After removal, a late reply can no longer update the originating poll. Its own receive logic may still run, which matters for messages that also carry a request. See [Poll.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java).

## Trace two recipients

A receipt arrives for a request to A and B. A leaves. Why is the
caller still waiting? Read the poll sets on the **sending service**.
For a base poll that requires a reply, the sequence looks like this.

| Event | Remaining | Responded | Left | State |
| --- | --- | --- | --- | --- |
| Request dispatched | A, B | — | — | Open |
| [Delivery callback](../reference/behavior.md#delivery-receipts) | A, B | — | — | Open |
| [Departure notification](../reference/behavior.md#poll-closure) for A | B | — | A | Open |
| Duplicate departure for A | B | — | A | Open |
| B replies | — | B | A | Closed |

If B leaves instead, both members end up in the left set. An explicit
close can even leave B outstanding. Check the request's result before
assuming a closed poll succeeded. Some backup polls can close on delivery
alone when their transport and partition checks pass.

Run [PollClosureTrace](../examples/PollClosureTrace.java) from the
repository root with a JDK supported by the build. Set `JAR` to the
matching built Coherence JAR.

```sh
java -cp "$JAR" prj/docs/internals/examples/PollClosureTrace.java
```

The trace calls the local handlers directly and checks the sets after
a duplicate departure and the last response. Separate polls exercise a
last departure, explicit closure and delivery-based completion. It supplies
the poll association and eligibility flag. It starts no cluster and does
not exercise packet delivery, backup version checks or waiter scheduling.

## Example from service join

In `ClusterService.doServiceJoining()`, the joining service's thread calls `poll()` on its local `ClusterService` for a `ServiceJoinRequest` addressed to the cluster senior. The senior uses `send()` for a separate `ServiceJoining` request to the cluster members other than itself and the joiner. Its `ServiceJoining.Poll.onCompletion()` can then send a final `ServiceJoining` to a remote joiner on the successful path. That message's `ToPollId` answers the joiner's original request, and its own `FromPollId` allows the joiner to acknowledge it with a `ServiceUpdateResponse`. The messages in this exchange belong to `ClusterService`, so their poll IDs resolve in its poll array. The joining service's ID is carried in the message payload. On successful completion, `ServiceJoinRequest.Poll.onCompletion()` installs the joining service's `ServiceMemberSet` before the waiting service thread resumes. See [ClusterService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) and [Service join](../protocols/service-join.md).

## Example from a partitioned cache

A [single-key put](../protocols/single-key-put.md) can open a new poll
when the target loses ownership. Use the [request SUID](../protocols/ownership-change.md#recognize-a-retry)
to connect attempts. The primary's backup poll is a separate exchange.

## Check a change

- Keep type IDs stable within a service and preserve the matching read and
  write order across supported versions.
- Check departures before dispatch and while the request is outstanding.
  Exercise duplicate and late replies and verify that completion runs once.
- If a callback changes threads, check who owns the state it mutates and
  which thread must remain free to dispatch the reply.

## Tests to read

- `LiteTxnProcessorTests.testDeadlockDetectionSame()` issues directed `InvocationService.query()` calls to a remote member and checks both returned results. Follow `InvocationService.query()` into `Grid.poll()` for another request and response pair. [LiteTxnProcessorTests.java](../../../test/functional/processor/src/main/java/processor/LiteTxnProcessorTests.java) · [InvocationService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java)
- `PriorityAggregatorTests` exercises finite and unlimited timeouts for distributed aggregation. Its cluster-member cases cover caller-visible timeout behavior. [PriorityAggregatorTests.java](../../../test/functional/aggregator/src/main/java/aggregator/PriorityAggregatorTests.java)
