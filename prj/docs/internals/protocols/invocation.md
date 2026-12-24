<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow an invocation to a member

A caller expects results from two members. One result is missing.
Before inspecting the worker pool, find out **which call the client made**
and which members belonged to that service at dispatch. An invocation
targets members. A [cache entry processor](single-key-put.md#find-the-right-request)
targets data through a different service.

## Identify the exchange

Start at [SafeInvocationService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/safeService/SafeInvocationService.java)
and follow the running [InvocationService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java). A null target set
selects the current service members, including the caller if it belongs
to the service. Check the actual recipient set on the message.

| Call | [Grid message](../reference/grid-messages.md#invocationservice) | What the caller can observe |
| --- | --- | --- |
| `query(task, members)` | `InvocationRequest` (33) | `poll` waits and returns a member-to-result map on normal completion. |
| `execute(task, members, observer)` | `InvocationRequest` (33) | `send` starts the exchange. The observer receives per-member callbacks and a completion callback. |
| `execute(task, members, null)` | `InvocationMessage` (35) | A one-way send. There is no result poll or completion callback for the task. |

Even `execute` can spend time in `drainOverflow` on a blocking caller.
This is sender flow control. Check the [transport backlog](transport.md)
before interpreting that stack as a task still running on a peer.

## Trace a request

```mermaid
sequenceDiagram
    participant C as Caller
    participant R as Recipient
    participant W as Task
    C->>R: InvocationRequest 33
    R->>R: Read task and call init
    R->>W: Run via pool or inline
    W-->>R: proceed with result or failure
    R-->>C: InvocationResponse 34
    C->>C: Update member result and poll
```

1. In `InvocationRequest.read` and `onReceived`, check deserialization
   and `task.init(service)`. A read or initialization failure can produce
   an exception response before `run` executes. Check class availability,
   serializer compatibility and the receiving member's filter diagnostics.
   For example, a receiver can report `InvalidClassException` when its
   [serialization allowlist](../../../coherence-core/src/main/java/com/tangosol/io/internal/SerializationAllowlist.java)
   rejects a custom task. In a query, look for a null result on that
   member and an exception in the logs. Check the exact task class and
   the configured policy on each peer.
2. If the daemon pool has started, `onReceived` enqueues the request.
   Otherwise it calls `onInvocationRequest` directly. Blocking this
   inline path can stall unrelated service work.
3. For an ordinary task, `onInvocationRequest` calls `run()` and passes
   `getResult()` to `InvocationRequest.proceed`. A
   [NonBlockingInvocable](../../../coherence-core/src/main/java/com/tangosol/net/NonBlockingInvocable.java)
   receives the continuation. Check that every success and failure path
   completes it exactly once. The one-way path uses `onInvocationMessage`
   and logs task failures locally.
4. `proceed` constructs `InvocationResponse` (34). `sendResponse`
   correlates it to the request. If sending the result throws, the
   service attempts to send an exception response.
5. On the caller, `InvocationRequest.Poll.onResponse` handles each
   member separately. Follow the [poll lifecycle](../concepts/messaging.md#what-closes-a-poll)
   for departures and timeouts.

## Distinguish a slow task from a held response

For an [InvocableInOrder](../../../coherence-core/src/main/java/com/tangosol/net/InvocableInOrder.java)
that requests ordered responses, check the pool first. Without a started
pool, `InvocationRequest.onReceived` clears the ordering flag and runs
the task inline. With a started pool it adds the request to
`getProcessArray(sender)` before submission. The returned process ID
orders the receiver's work for that sender. The request's `FromPollId`
identifies the caller's poll.

Follow `InvocationRequest.proceed` under the window lock.

1. **A later task finishes first.** The response calls
   [Message.respondTo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java)
   with its own request. This sets the destination member and copies
   `FromPollId` to `ToPollId`. The response replaces the request in its
   slot and waits.
2. **The head finishes.** The receiver removes the head and calls
   `sendResponse(request, response)` to address and send that reply.
   It drains consecutive completed slots with the one-argument
   `sendResponse(response)`. These replies already have destinations.
   The drain stops at an unfinished request or the end of the window.
3. **A send throws.** The one-argument helper clones the response, sets
   the exception, copies the destination member set and `ToPollId`, and
   attempts to send that failure. Check both fields if a result cannot
   be serialized.

[Check both completion orders](../examples/ordered-replies.md) and
compare the result and poll at each send. If the sender left, check
`onNotifyServiceLeft`, which removes that sender's window.

| Symptom | Check |
| --- | --- |
| A member is absent from the query map | Compare the original recipients with `getRespondedMemberSet()` and `getLeftMemberSet()`. A departure can close the poll without a result from that member. |
| A member maps to null | Inspect the response exception and recipient logs. For an ordinary task the query path records the result and logs an exception. For a nonblocking task it can put the exception itself in the map. |
| The observer never sees success | Look for `memberFailed` or `memberLeft`. `onCompletion` calls `invocationCompleted` after the poll completes. |
| The wait times out | Check `calculateRequestTimeout`, caller deadline and receiver backlog. A caller timeout alone gives no evidence that a remote side effect did not happen. |

## Before changing invocation

- Exercise a successful result, an exception and departure with two
  targets. Verify the query map and observer callbacks independently.
- Run the [clustered correlation tests](../examples/ordered-replies.md#check-what-reaches-the-callers)
  for normal, deferred and failed replies. Check sender departure with
  a held response and the no-pool path separately.
- Compare task and result serialization on both versions. Preserve the
  distinction between the [Extend channel](extend.md) and the Grid exchange.
- [DaemonPoolTests.testPool](../../../test/functional/util/src/main/java/util/DaemonPoolTests.java)
  uses `execute` with an observer under load.
  [LiteTxnProcessorTests.testDeadlockDetectionSame](../../../test/functional/processor/src/main/java/processor/LiteTxnProcessorTests.java)
  uses directed queries. Neither case alone verifies ordered replies.

[Internals guide](../README.md) · [Invocation registry](../reference/grid-messages.md#invocationservice)
