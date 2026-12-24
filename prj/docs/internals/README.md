<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Coherence internals

Start with the distinction that matters most when debugging startup.
A process can belong to a cluster, run several services and still be
waiting for one of them to accept work. Each clustered service has its own
thread, membership and message registry. Find the service that owns the wait
before following a message or interpreting a status flag.

## Follow a member from discovery to service readiness

Start with [application bootstrap](components/bootstrap.md) if the thread
dump shows `Coherence.startAndWait` or the command console. Then follow
the member and service separately.

| Read | Question to answer |
| --- | --- |
| 1. [Service hierarchy and lifecycle](components/services.md) | What runs on the service thread, and which hook releases the caller? |
| 2. [Messages, requests and polls](concepts/messaging.md) | How does a reply reach the waiting caller? What happens if a peer leaves? |
| 3. [Cluster join](protocols/cluster-join.md) | When does a process acquire an ID, learn about peers and finish joining service 0? |
| 4. [Service join](protocols/service-join.md) | Who admits a member to a named service? Why might the client still wait? |

[Run the join example](examples/join-trace.md) to see two members agree
on each senior and watch the surviving member take over both roles.
Then [lose the senior during admission](examples/admission-and-versions.md#lose-the-senior-during-a-join)
and identify the new poll.

## Follow a write through the cluster

1. [Trace a single-key put](protocols/single-key-put.md) from the safe
   handle to the primary, backup, listener and caller.
2. [Find the backing map and entry](components/storage.md) on the owner.
3. [Trace a backing-map event](protocols/event-fabric.md) to see how
   storage updates indexes and decides who publishes each change.
4. [Follow an ownership change](protocols/ownership-change.md) to see
   what happens to an outstanding request during transfer or failover.
5. [Run the failover example](examples/put-trace.md) to check old values and a
   listener event, then lose the primary and write again.
   [Drop the reply](examples/put-trace.md#drop-the-reply-after-apply) to
   see the same operation retry on another owner.
6. [Follow recovery](protocols/recovery.md) when the last live owner
   disappears. [Run a cold restart](examples/recovery-trace.md) to
   check ownership, data and a new write separately.

## Follow a service or transport

| What are you investigating? | Walkthrough | Identifiers |
| --- | --- | --- |
| A member send stalls or times out | [Message bus and TCMP packets](protocols/transport.md) · [Liveness decisions](protocols/liveness.md) | [Packet and frame formats](reference/transport-formats.md) |
| An invocation result is missing | [Invocation and ordered replies](protocols/invocation.md) | [InvocationService](reference/grid-messages.md#invocationservice) |
| Members disagree about a value | [Replicated cache leases](protocols/replicated-cache.md) | [ReplicatedCache](reference/grid-messages.md#replicatedcache) · [Optimistic](reference/grid-messages.md#optimistic) · [SimpleCache](reference/grid-messages.md#simplecache) |
| An element is delivered again | [Paged topics and commits](protocols/topics.md) | [PagedTopic](reference/grid-messages.md#pagedtopic) |
| A remote client cannot open a cache | [TCP Extend and proxy connections](protocols/extend.md) | [Extend protocols](reference/extend-messages.md) · [ProxyService](reference/grid-messages.md#proxyservice) |
| A streaming call fails or never completes | [gRPC negotiation and requests](protocols/grpc.md) · [Aggregate replies](protocols/grpc.md#compare-aggregation-replies) · [Subscriber positions](protocols/grpc.md#follow-a-topic-subscriber) | [RPCs and protobuf messages](reference/grpc-messages.md) |

[Choose a catalog](reference/catalog.md) before searching for a number.
A packet type, a Grid message ID, an Extend message ID and a protobuf
field number each have a different scope.

## Start from a symptom

- **A put returns an unexpected old value on retry.** Compare the
  [backup value and saved answer](examples/put-trace.md#transfer-before-the-scheduled-flush)
  before and after transfer.
- **An eviction leaves events queued on the previous owner.** Compare
  [both thread rows with the new owner's index](protocols/event-fabric.md#transfer-a-partition-during-unpublished-eviction).
- **A subscriber disappears with work outstanding.** Check the
  [survivor's first receive against the last commit](protocols/extend.md#disconnect-a-subscriber-with-a-receive-pending).
- **A request still waits after delivery.** Check the
  [bus receipt and Grid poll](protocols/transport.md#pause-a-worker-after-a-partial-write).
  If a remote client cancelled the call, check
  [what the storage worker finished](protocols/grpc.md#cancel-a-put-during-storage-processing).
- **A server keeps running after a drain timeout.** Identify [who is waiting for shutdown](components/bootstrap.md#trace-a-managed-shutdown)
  and which operation can resume the drain.
- **A seek returns the right position but skips a value.** Compare the
  [group commit and next receive](protocols/extend.md#compare-position-and-timestamp-seeks).
  If the time was already wrong before the seek, check the
  [simple receive conversion](protocols/grpc.md#check-a-simple-receive-timestamp).
- **Workers are idle while the backlog grows.** [Compare worker stacks with the queue](components/workers.md#run-a-two-worker-trace)
  and identify which task holds the association.
- **A member ID reappears or a listener goes quiet.** [Follow the departure and restart](protocols/member-restart.md)
  and check both the member UUID and the wrapped service.
- **A client reconnects repeatedly.** [Trace the next proxy lookup](protocols/extend.md#follow-a-disconnect-through-the-next-lookup)
  before investigating the cache request.
- **A log file is empty.** [Check filtering, queues and the destination](components/management.md#check-for-missing-log-records).
- **The second invocation finishes first.** Check when its
  [ordered reply reaches the caller](examples/ordered-replies.md).
- **A name query returns unexpected MBeans.** Identify
  [which gateway handles the pattern](components/management.md#determine-where-a-name-query-runs).
- **A service MBean shows zero while a request waits.** Compare the
  [issuing member, storage member and snapshot age](components/management.md).
- **You recognize a message name but need its purpose.** Look up the
  [Grid operation](reference/grid-operations.md) or
  [Extend operation](reference/extend-operations.md).
- **The same ID leads to different handlers.** Find the
  [behavior, tests and open questions](reference/behavior.md) for
  the receiving service or negotiated channel.
- **A join repeats discovery.** Look for the [wait or rejection](protocols/cluster-join.md#trace-a-wait-rejection-or-restart)
  that resets the attempt counter.
- **The cluster looks healthy but the cache will not start.** Use the
  [service join checkpoints](protocols/service-join.md#locate-the-wait).
- **Storage members are back but partitions have no owner.** Inspect
  [the two ownership rounds](protocols/recovery.md#follow-the-two-ownership-rounds),
  then check [store selection and recovery quorum](protocols/recovery.md#decide-whether-the-stores-are-sufficient).
- **A snapshot operation is idle but the data looks wrong.** Check the
  [restore result](protocols/recovery.md#restore-a-named-snapshot).
- **Two puts for one key have different poll IDs.** Compare the
  [request SUIDs](protocols/ownership-change.md#recognize-a-retry)
  before counting writes.
- **A put is waiting after a member leaves.** Compare the
  [poll and redistribution waits](protocols/ownership-change.md#locate-the-wait).
- **A processor changed two keys but the transaction event lists one.**
  [Identify the publisher for each key](protocols/event-fabric.md#drain-the-queues-and-assign-publication).
- **A put returned before the listener ran.** Check the
  [order of event and response posting](protocols/single-key-put.md#separate-event-delivery-from-the-return-value).
- **A log shows a number such as 42.** Find the dispatching service in the
  [Grid message catalog](reference/grid-messages.md). For type 42,
  [compare the three handlers](reference/message-types.md#what-does-type-42-mean)
  before following the request.
- **You need to search across services.** [Query the catalog](reference/catalog.md)
  or read the [JSON index](reference/grid-messages.json) directly.
- **A thread is waiting in a poll.** Check [what closes a poll](concepts/messaging.md#what-closes-a-poll)
  and distinguish a missing reply from a member departure.

## Read the implementation

The [public API](../../coherence-core/src/main/java/com/tangosol/net)
and the [runtime components](../../coherence-core-components/src/main/java/com/tangosol/coherence/component)
often use similar names. Start from the concrete class of the object in
your debugger. If you have a safe wrapper, identify the service instance
that it currently wraps. A restart can change that instance.

Inside a component, look up a child by name in `__mapChildren` and follow
the mapped class. It can be a nested class in a superclass's file. For
example, `PartitionedCache` maps `OwnershipResponse` to a class declared
by `PartitionedService`. Search for `class OwnershipResponse` inside that
file. For a stack frame with `$` separators, follow each nested class in
order. Check the caller, the receiving method and any overridden
completion handler before deciding which code to change.

These chapters describe the source in this checkout. When investigating
another release, compare its handlers, wire formats and tests before
applying a conclusion. Source links use file paths and method names so
that they can be followed offline or on GitHub.

When changing the guide, [check the links, catalogs and diagrams](../tools/internals/README.md).
