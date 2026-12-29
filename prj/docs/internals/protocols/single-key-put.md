<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a single-key put

A client calls `cache.put(key, "green")` on a partitioned cache that
already holds `"blue"`. The caller wants the old value. A listener wants
the change. A backup needs enough state to take over. **Where can each
of them observe progress?**

Follow a synchronous call from a storage-disabled cluster member to a
remote primary with one synchronous backup, no persistence and a key
listener on the caller. Assume a direct distributed cache with no near
cache, store or custom interceptors. [Run this example](../examples/put-trace.md)
or jump to [a change of owner](ownership-change.md).

## Find the right request

Use the [PartitionedCache registry](../reference/grid-messages.md#partitionedcache)
for all the IDs here. While the caller waits in `Grid.poll`, the primary may still be
working on the entry or waiting for backup completion.

| Type | Message | What to follow |
| ---: | --- | --- |
| 72 | `PutRequest` | Caller to primary. Inspect cache ID, binary key, value, expiry, return flag and request context. |
| 80 | `BackupSingleRequest` | Primary to the backup chain. Compare the partition version with the receiver's counter. |
| 68 | `MapEvent` | Primary to registered listeners. Check filtering, event version and dispatch. |
| 2 | `Response` | Primary to caller. Match `ToPollId` to this attempt's poll and inspect the result code. |

An explicit `invoke` can change the same key via `InvokeRequest` (63).
[DistributedAsyncNamedCache.put](../../../coherence-core/src/main/java/com/tangosol/internal/util/DistributedAsyncNamedCache.java)
also invokes an entry processor. If you see those frames, start at
`BinaryMap.invoke` and `onInvokeRequest`. A bulk `PutAllRequest` (71)
has different response and retry rules.

## Route the operation

1. [SafeNamedCache.put](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeNamedCache.java)
   calls `getRunningNamedCache()`. Inspect the current delegate. The safe
   handle can survive a service restart. A released or destroyed handle
   cannot simply restart its cache.
2. [ViewMap.put](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/ViewMap.java)
   calls `ensureConverterMap()`. The [converter](../../../coherence-core/src/main/java/com/tangosol/util/ConverterCollections.java)
   converts the key and value to their internal forms, calls the binary map
   and converts the result on the way back.
3. [BinaryMap.put](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) requests the old value and uses the default
   expiry delay (zero). It registers one request context and fills in
   `PutRequest`. In `ensureRequestTarget`, locate the key's partition,
   the quorum check and the owner in `KeyRequestStatus`. `getTarget`
   selects the primary because `isCoherentResult()` is true. A read
   locator cannot redirect this write to a backup.
4. The caller sets the destination and calls [Grid.poll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java).
   The [request poll](../concepts/messaging.md#how-a-reply-finds-its-request)
   tracks a single attempt. Record both its ID and the request context's
   `RequestSUID`. Only the latter follows a [retry](ownership-change.md#recognize-a-retry).

## Follow the write on the primary

A large value does not move `PutRequest` (72) to a filter decode
worker. [PartitionedCache.PutRequest.read](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java)
reads the inherited fields, return flag, binary value, expiry and tracing
on the original receive path. The [split reader](transport.md#check-the-wire-prefix)
applies only to filter types 52, 62, 73, 87 and 92. Distinguish the worker
that executes a put from a [worker that decodes a filter](../components/workers.md#follow-a-filter-from-decode-to-execution).

[DistributedCacheKeyRequest.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java) submits the request
to the daemon pool. In a concurrent service, look for the worker running
`PutRequest.run()`. The inherited `getAssociatedKey()` returns the request
itself, whose equality and hash include the cache ID and key. This
associates work on the same entry. Check `preprocess()` and the pool
configuration before assuming a particular thread handoff.

In [PartitionedCache.onPutRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java), follow these checks in order.

1. Create a correlated `Response`, validate storage and call `postPriorResult`.
   A saved result can satisfy this request before another write.
2. [Pin the owned partition](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) and lock the entry through the invocation
   context. The pin protects ownership during processing. The entry lock
   protects the mutation. The service can reject a stale target before
   either value changes.
3. Check write authorization if configured. [Storage.put](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java)
   stages the new binary value and expiry, then runs interceptors.
   `postPut` reads the resulting entry, calls `putPrimaryResource` for an
   ordinary update and stores the old value in `EntryStatus`. Even putting
   the same value can reset expiry and produce an event.
4. The primary puts `blue` in the response, records it with
   `registerSingleResult` and marks the processed partition. In the
   `finally` blocks, `processChanges` handles publication and
   `releaseInvocationContextAndUnpin` releases the context and pin.

The backing map may already contain `green` while the caller still waits.
`ResourceCoordinator.finalizeInvoke` processes backing-map events, updates
indexes and prepares listener notifications. One entry normally takes
the single-entry `publishChanges` path. Additional entries enlisted by
interceptors or unexpected backing-map changes can require a batch and
`BackupAllRequest` (53).

To inspect the primary, [find the storage and entry context](../components/storage.md).
If a change appears outside the request, [trace the event by key and thread](event-fabric.md#find-the-same-event-in-two-queues)
to identify the operation responsible for publishing it.

## What releases the response?

To identify a wait by type, compare [backup 80](../reference/behavior.md#single-entry-backup),
[result 2](../reference/behavior.md#put-result) and
[event 68](../reference/behavior.md#cache-event-delivery) in the same registry.

```mermaid
sequenceDiagram
    participant C as Caller
    participant P as Primary
    participant B as Backup
    participant L as Listener member
    C->>P: PutRequest 72, green
    P->>P: Write green and save result blue
    P->>B: BackupSingleRequest 80
    par Local publication
        P->>P: onPublishCompleted
    and Backup protocol
        B-->>P: Chain reply or eligible delivery notification
        P->>P: onRequestCompleted
    end
    P->>P: Outstanding count reaches zero
    P-->>L: Post MapEvent 68
    P-->>C: Post Response 2, blue
```

The listener member and caller can share a JVM. The diagram shows
completion signals at the primary. It omits the backup's local apply
step because the reply alone cannot establish when that step finished.

In [prepareBackupSingleRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java), the primary attaches the
partition version, key, delta, request context, compressed result and
any event state. For the example, the outstanding operation count starts
at two. `onPublishCompleted` accounts for local publication.
`BackupSingleRequest.onRequestCompleted` accounts for synchronous backup
completion. Whichever finishes last calls `onOperationCompleted` and
decrements the count to zero. Required primary persistence can add
another completion.

On the backup, [BackupSingleRequest.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/backupRequest/BackupSingleRequest.java)
checks ownership. [PartitionedService.processBackup](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) compares the
incoming partition version with the local counter plus one.

| Incoming version | Action |
| --- | --- |
| Older than expected | Forward or reply without applying the update twice. |
| Ahead of expected | Defer the message until the gap closes. A transfer out can also require deferral. |
| Expected and ready | Call `forwardOrReply`, then `doBackup`, advance the counter and flush deferred backups. |

[PartitionedCache.onBackupSingleRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) applies the delta,
restores the saved result and registers event state when present. A null
delta means no difference. `Binary.EMPTY` marks removal. Track the
replication version separately from `MapEventVersion`, which maintains
listener version continuity if the backup takes over.

**By default, delivery is sufficient.** The backup calls
[forwardOrReply](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/ChainedRequest.java) before applying the update.
On an eligible last hop, [BackupRequest.Poll.prepareDispatch](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/chainedRequest/BackupRequest.java)
allows a MessageBus delivery notification to close the poll. Neither
signal proves that the backup has finished applying the change in
memory or writing it to disk.

With no assigned backup, the primary can normally publish without a backup poll.
An asynchronous backup does not hold the response for its completion.
Scheduled backups collect keys for later transfer and have different
[replay limits](ownership-change.md#what-can-be-replayed).

### Wait for a direct journal backup

With `coherence.distributed.requireJournalBackup=true` on all storage
members, a synchronous direct journal backup takes a different path.
The primary requires an explicit commit count in the chain response.
A delivery notification cannot close that poll. On each backup, the
worker applies the mutation and synchronizes the affected journal
extents. The service thread validates ownership, completes bookkeeping
and advances the partition version before forwarding or replying.
For a bulk request, follow each deferred partition through
`processBackupMulti` before counting that member's confirmation.

A missing reply or a delivery-only reply cannot supply a confirmation.
The primary can report an incomplete operation after applying the
mutation. Check the [journal backup settings](../../core/01_unified_persistence.adoc)
and compare the blocked sync tests in
[JournalBackupIoTests](../../../test/functional/persistence/src/main/java/persistence/JournalBackupIoTests.java).

## Separate event delivery from the return value

Once the required work completes, the primary dispatches server events.
`publishToClients` calls `postEvents` before posting the response.
These calls order the posts. An ordinary listener callback can still
run after `put` returns.

- **Missing event.** Check the registration and filter, then follow
  `PartitionedCache.onMapEvent` into [BinaryMap.dispatch](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java).
  [CacheEvent.dispatchSafe](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheEvent.java) handles synchronous
  listeners inline and queues ordinary listeners. A server-side entry
  interceptor has a different dispatch path.
- **Wrong return value.** Check `EntryStatus.getResult()`, the saved
  request result and [DistributedCacheKeyRequest.Poll.onResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java).
  Success returns the previous binary value. Failure carries an exception.
  Retry produces an unknown result. A successful null is a valid answer.

## Before changing the path

- Check [the example](../examples/put-trace.md) with a distinct old and
  new value. [Suppress the reply](../examples/put-trace.md#drop-the-reply-after-apply)
  for both present and absent keys. Test equal values and explicit expiry separately.
- Preserve association, pin and lock release on all exits. Check batch
  fallback if a trigger changes another entry.
- Compare `read` and `write` on both peers and their superclasses.
  For example, `BackupSingleRequest.read` checks for remaining bytes before
  reading `MapEventVersion`. Test mixed versions before changing the payload.
- Check [entry interceptor phases](../../../test/functional/events/src/main/java/events/EntryEventsTests.java)
  in `testUpdatingEntryEvent` and `testUpdatedEntryEvent`, and listener
  delivery in [MapListenerTests.testDistBoth](../../../test/functional/cache/src/main/java/cache/MapListenerTests.java).
  Exercise [ownership changes](ownership-change.md) separately.

[Internals guide](../README.md) · [Message catalog](../reference/grid-messages.md#partitionedcache)
