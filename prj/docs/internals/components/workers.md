<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Find work that stopped making progress

A service still accepts clients. Its backlog is positive, yet a worker
is waiting for work. Before increasing the thread count, pick one
request. Find the last thread that owned it and the condition that
lets the next thread proceed.

| Last observation | Where to look next |
| --- | --- |
| A message arrived but its handler did not run | Check preprocessing, the receive queue and the service thread's current handler. |
| A task was submitted but has no worker stack | Check its due time, association key and the pool's available work. |
| A worker entered the task | Trace its lock, I/O or nested request. Check the guard context for that worker. |
| The task returned but the caller still waits | Follow [ordered replies](../protocols/invocation.md) and the [caller's poll](../concepts/messaging.md). |

## Follow the handoff

Take an [invocation request](../protocols/invocation.md) that uses a
platform worker. Keep the service name, member, request ID and task
association together. A request ID correlates a reply. An association
key controls which work can run together.

1. **Receiving thread.** [Grid.ReceiveQueue.add][grid] first offers the
   message a chance to `preprocess` when enabled. A true result bypasses
   the queue. Otherwise [SingleConsumerQueue.add][queue] appends the
   message and signals the notifier at a batch boundary. For a partial
   batch, check that the producer calls `flush`.
2. **Service thread.** [QueueProcessor.onInit][qp] installs the queue as
   the notifier. [Daemon.run][daemon] calls `onWait`, runs any due
   interval work and calls `onNotify` unless exiting. `Grid.onWait`
   flushes outgoing work. `QueueProcessor.onWait` skips the wait when
   its queue already has work. A stack in the notifier is a snapshot.
   Compare successive dumps with the receive count and queue contents.
3. **Handler.** `Grid.onNotify` takes up to 512 iterations per pass on
   this branch. Check the deferred queue during startup, deserialization
   and `onMessage`. In [InvocationRequest.onReceived][invocation],
   initialization happens before submission. With a started pool, check
   the ordered response slot, if required, then `pool.add(this)`.
   Otherwise follow the service's inline path.
4. **Worker.** [DaemonPool.Daemon.onNotify][pool] polls for eligible
   work. Follow `WrapperTask.run` to the application call. On return
   the worker releases the wrapper's association in a `finally` block.
   The reply can still wait behind an earlier result.

## Follow a filter from decode to execution

A stack in `Grid.DeserializeMessageTask.run` identifies a reader.
The cache operation has yet to run. For an [eligible filter request](../protocols/transport.md#decide-whether-the-body-moves),
check three transitions in [Grid][grid].

1. **Submission.** `offloadDeserialization` registers the task with the
   service before calling `DaemonPool.add`. The task uses standard
   priority and has no association key. It retains the request and the
   input positioned at the filter. A queued task can own a bus buffer
   without appearing on a worker stack.
2. **Decode.** The worker claims the queued task, checks that shutdown
   has not closed submission and checks the pool again. This also covers
   a stopped pool that calls `run` inline. `deserializeFilterBody`
   revalidates the sender after the queue wait. For ordinary service
   requests, `validateMessage` checks the sender's ID in the current
   service member set. Under the cluster serialization role the worker
   reads the body, then request and senior metadata extensions.
3. **Dispatch.** The worker releases the input before handing back the
   request. Successful completion requires an open service, a started
   pool and a transition from running to completed. In
   `enqueueDeserializedMessage`, enabled preprocessing gives
   [DistributedCacheRequest.preprocess][distributed] a chance to call
   `Grid.onMessage` on this worker if the service is concurrent and its
   gate admits entry. Otherwise `ReceiveQueue.addDecoded` adds and
   flushes the request for the service thread while admission is open.
   `Grid.onMessage` validates again. `DistributedCacheRequest.onReceived`
   submits the actual operation to the pool. Look for the concrete
   request's `run` method to identify its execution thread.

For a missing result, check which read failed. `Grid.onMessageReadException`
can discard the message. [FilterRequest.readBody](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/partialRequest/FilterRequest.java)
can instead record a filter read exception on the request. Check
[PartitionedCache.validateRequestForStorage](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java)
for the error response.

### Find who releases the input

`Grid.releaseIncomingMessage` clears the deserialization flag and calls
[Message.releaseIncoming][message] to dispose of the retained controller.
For inline reads, the receive path owns this cleanup. For transferred
input, inspect `DeserializeMessageTask.runCanceled` and the task state.

| Race | Release and dispatch |
| --- | --- |
| Shutdown or failed submission while queued | Cancellation claims the queued task and releases its input. A later `run` cannot claim it. |
| Cancellation during a read | The worker keeps the input until its `finally` block. A canceled task cannot publish a late completion. |
| Sender leaves before the worker starts | A failed revalidation skips the body. The worker releases the input and skips dispatch. |

`Grid.onExit` closes registration and cancels pending tasks before
draining the receive queue. When debugging, compare the pending set
with the task state. A running task can remain registered until it exits.

[GridDeserializationOffloadTest][decode-unit] drives eligibility, order
IDs, cancellation and release with a controlled pool.
[RequestDeserializationTests][decode-functional] uses a remote storage
member and the TCP message bus. Its `WorkerFilter.readExternal` accepts
a virtual thread or the configured platform worker group. With
`OrderBy.id(4321)`, the processor and aggregator test checks the count
after a write. The filter and single-key tests check the final value
after a large operation and a small one. Checking callback order alone
would miss an operation that ran too soon.

## Run a two-worker trace

[WorkerTrace.java](../examples/WorkerTrace.java) uses the internal
platform pool directly. It needs no cluster. Use JDK 25 from a
configured `prj` directory and set `revision` to your local build's
revision. Skip the build if the JAR is current.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
make coherence ARGS="-Drevision=$revision"
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/WorkerTrace.java
java -cp "$out:$jar" WorkerTrace
```

A1 and B hold the two workers on latches. The caller submits A2 with
A1's key, then C with a different key. The program prints the queue
state alongside each pair of worker stacks. Worker numbers can vary.

```text
Queued A2 and C, backlog=2, available=true
C ran while A1 still held A
Queued A2, backlog=1, available=false
A2 ran after A1 returned
```

| At the dump | Executing | Queued and eligible | Waiting for an association |
| --- | --- | --- | --- |
| Before B returns | A1 and B, both in the latch example | C | A2 |
| After C signals completion | A1 still holds A. The other worker may be returning from C or idle. | None | A2 |

Find `WorkerTrace.hold` above `DaemonPool$WrapperTask.run` and
`DaemonPool$Daemon.onNotify`. A1 owns its association even while its
Java thread waits on the latch. **A2 has no stack yet.** Its presence
follows from the known submissions, the backlog and the completion
latches. An ordinary thread dump alone cannot identify it. In a live
system, capture the association at submission or inspect the pile in
a debugger. The sample uses fixed gates so the observations are stable.
Production counters can change between reads.

## Distinguish saturation from serialization

```mermaid
sequenceDiagram
    participant P as Producer
    participant Q as Association pile
    participant W as Worker holding A
    participant F as Other worker
    P->>Q: Add A1
    W->>Q: Poll A1
    P->>Q: Add A2 with the same key
    Note over Q: Defer A2 until release
    P->>Q: Add C with a different key
    F->>Q: Poll C when B returns
    F->>Q: Release C
    Note over Q,F: Backlog 1, no eligible task
    W->>Q: Release A1
    Note over Q: A2 becomes eligible
```

The diagram combines the platform pool's piles for clarity. To find
the actual queue, follow [DaemonPool.add][pool] and `WorkSlot.add`.
For an ordinary task, the wrapper reads `Associated.getAssociatedKey`.
A non-null key selects a work slot by hash. A null key uses
`findMinBacklogSlot`. Several slots can share a queue. The slot gate
protects access to that mapping during resize.

- **Waiting for A.** [ConcurrentAssociationPile][pile] makes the first
  item for a key available and defers its successors. `poll` removes
  an eligible item from the count. `release` makes the next one available
  when allowed. `ASSOCIATION_ALL` coordinates associated work across
  keys in the pile. Unassociated tasks can still proceed.
- **Waiting for a worker.** The worker polls its own queue first.
  `removeFromAnotherQueue` can take an eligible task from another
  active slot after entering its gate. It puts management tasks back.
  The wrapper retains the source pile and gate until release. Stealing
  leaves the same-key constraint intact. Check the optional idle-worker
  wake-up path in `Daemon.onWait` and `nudgeIdleDaemon`.
- **Waiting for a resize.** `ResizeTask.run` can request a new count.
  `setDaemonCount` ignores a second request during a transition and
  consults [DaemonPoolSizing][sizing] when registered. Follow the queued
  start or stop task. On contraction, `onDaemonStop` can move work,
  remap slots and reopen their gates. Compare requested and active counts
  after the transition. More workers cannot release A1's key.

Check two exceptions before diagnosing a queue. The base pool runs
`add` inline while stopped. In a running pool `SCHEDULE_FIRST` and
`SCHEDULE_IMMEDIATE` use a one-off worker. For a positive delay,
`schedule` registers a timer only while started. When the timer fires,
`ScheduleTask.run` executes resize and nonblocking tasks directly and
resubmits ordinary tasks through `add`. A delay expiring only makes that
submission possible.

## Check a worker timeout

For a guarded platform worker, inspect the wrapper's stop time,
execution timeout and the heartbeat in `Daemon.onNotify`. At recovery,
`Daemon.Guard.recover` can interrupt a stuck worker repeatedly. Capture
the task ID and distinguish an interrupt from an actual return. At
termination, `Guard.terminate` marks the worker abandoned, starts
abandonment processing and calls `replaceDaemon`. Check the original
stack and any side effects before retrying a write. A replacement thread
does not prove the first operation stopped. Compare with
[member failure detection](../protocols/liveness.md) before diagnosing a
member departure.

## Check the virtual pool separately

Start at [Service.shouldUseVirtualDaemonPool][service] and
`ensureDaemonPool`. Inspect the effective service dependencies and the
actual pool class. A virtual application caller says nothing about the
service's worker pool.

- In `Service.VirtualDaemonPool.add`, ordinary associated writes enter a
  keyed mailbox. Follow `enqueueAssociatedTask`, `runMailbox` and
  `reconcileMailboxAfterDrain`. Check drainer admission separately from
  the task permit in `runTask`. A successor can wait in the mailbox
  without its own thread.
- Unassociated tasks take a direct path. Associated read-only tasks use
  the associated barrier's read lock outside the keyed mailbox.
  `ASSOCIATION_ALL` takes its write lock. Priority tasks still launch a
  platform thread through `startPriorityTask` on this branch.
- Capture virtual threads with `jcmd <pid> Thread.dump_to_file -format=json <file>`
  on JDK 25. Compare the task limit and admission waits. The virtual
  pool's `getBacklog` adds queued work and an estimate of parked work,
  adjusting for waiting mailbox drainers. The platform example's pile
  counts measure something different.

## Choose a regression test

| Change | Focused check |
| --- | --- |
| Release or work availability | [ConcurrentAssociationPileMetricsTest][metrics] separates deferred and available values. |
| Movement during resize | [DaemonPoolComponentTest][resize] checks the order of associated tasks and eventual drain. [DaemonPoolSizingComponentTest][budget] checks explicit bounds and ignored resizes. |
| Scheduling or timeout | [DaemonPoolTest][guard] uses a mock guardian to exercise submission, delay, recovery and termination. |
| Virtual execution | [VirtualDaemonPoolComponentTest][virtual] covers same-key ordering, different keys, the barrier, task limits, shutdown and a race during mailbox drain. |

[distributed]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheRequest.java
[message]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Message.java
[decode-unit]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/GridDeserializationOffloadTest.java
[decode-functional]: ../../../test/functional/processor/src/main/java/processor/RequestDeserializationTests.java
[grid]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java
[queue]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/queue/SingleConsumerQueue.java
[qp]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/QueueProcessor.java
[daemon]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/Daemon.java
[invocation]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java
[pool]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/DaemonPool.java
[pile]: ../../../coherence-core/src/main/java/com/oracle/coherence/common/util/ConcurrentAssociationPile.java
[sizing]: ../../../coherence-core/src/main/java/com/tangosol/internal/util/DaemonPoolSizing.java
[service]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Service.java
[metrics]: ../../../test/unit/coherence-core-tests/src/test/java/com/oracle/coherence/common/util/ConcurrentAssociationPileMetricsTest.java
[resize]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/DaemonPoolComponentTest.java
[budget]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/DaemonPoolSizingComponentTest.java
[guard]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/util/DaemonPoolTest.java
[virtual]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/VirtualDaemonPoolComponentTest.java
