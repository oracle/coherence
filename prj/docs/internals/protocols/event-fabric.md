<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a backing-map event

An entry processor updates key `5`. On the same thread it writes key `10`
directly to the backing map. Both values reach storage, but only key `5`
appears in the transaction event. **Who publishes the second change?**

On the primary, [Storage](../components/storage.md) observes changes to
the backing map. Each [PartitionedCache][service] service has a
`ResourceCoordinator` that uses an **event fabric** to connect those
observations to the operations responsible for publishing them. Changes
outside the enlisted entries can require separate, out-of-band (OOB)
publication.

## Follow one write

Start with the [single-key put](single-key-put.md) and assume a stable
primary, a registered key listener and a synchronous backup. The arrows
show calls and data flow on the primary. The fabric holds local objects.

```mermaid
sequenceDiagram
    participant I as Invocation
    participant S as Storage
    participant M as Backing map
    participant F as Event fabric
    participant R as ResourceCoordinator
    I->>S: Stage change and run pre-commit interceptors
    S->>M: Write primary resource
    M->>S: onBackingMapEvent
    S->>F: Link one holder by thread and by key
    I->>R: processChanges calls finalizeInvoke
    R->>F: Find events for this operation
    R->>S: Maintain indexes and prepare listener messages
    R->>F: Unlink processed holder from both queues
    R-->>I: Return any additional statuses to publish
    I->>I: Publish changes and coordinate backup completion
```

For an entry processor, [Storage.invoke][storage] runs `agent.process` on
the locked `BinaryEntry`. The invocation context runs `processInterceptors`
and then `postInvoke` for enlisted entries. A processor exception skips
`postInvoke`. A direct backing-map call can already have fired a callback
by then. Use this distinction when investigating a failed invocation.

## Find the same event in two queues

`Storage.onBackingMapEvent` checks the partition gate. During a
[transfer](ownership-change.md), look for deferred events or an addendum
to the outgoing transfer. On the normal path, `doBackingMapEvent` checks
primary ownership. The coordinator's `ensureStatus` finds or creates an
`EntryStatus` in this storage instance's map by binary key. Storage checks
the status under its monitor and retries if another thread has retired it.

For an ordinary change, storage submits a partition version and records
the versioned raw event on the status. It then creates one
[BMEventFabric.EventHolder][fabric] with the status, event and a new
coordinator event ID. [QueueFabric.add][queues] links that holder twice.

| Follow | What it tells you |
| --- | --- |
| `getNextByThread()` along a row | Which changes a thread observed, possibly across many keys. A thread without a local queue, or one already finalizing, uses the shared unmanaged row. |
| `getNextByKey()` down a column | Which changes reached this `EntryStatus`, possibly from several threads. Start at `status.getEventQueue()`. |

The coordinator assigns each holder a unique ID. The partition version
travels with the map event. Use the cache and binary key to identify the
status. A row alone cannot tell you which entries an invocation enlisted.

## Drain the queues and assign publication

`PartitionedCache.processChanges` calls `ResourceCoordinator.finalizeInvoke`
on a service or worker thread. `flushOOBEvents` can also trigger this work
without a client request.

1. **Try each row.** `finalizeInvokeSingleThreaded` checks the current
   thread's row and the shared row separately. On a concurrent service it
   tries the row lock without waiting. If each key's holders belong to
   that row, it processes through the last holder it examined.
2. **Follow shared keys.** If a lock is busy or a key spans rows,
   `finalizeInvokeMultiThreaded` follows key columns to other rows and
   collects holders by event ID. On lock contention it releases acquired
   row locks, closes the fabric gate with `lockAll` and restarts the search.
   It processes the collected holders in ID order. This ordering applies
   to the collected work on this member.
3. **Identify the publisher.** A managed status already has a responsible
   operation. For an unmanaged status, `processEvent` tries `lockKey`
   with zero wait. Success gives the draining thread responsibility for
   the change. `processEvent` returns `false` so the caller adds the
   status to the OOB set. If locking fails and the partition has moved,
   the former primary skips publication. If this member still owns the
   partition, the drain proceeds with local maintenance and checks again
   for a publisher when it removes the holder.
4. **Apply the observation.** For a real event, `processEventLocked` uses
   its old and new values to reconcile the read-only entry as needed.
   It maintains the key index on insert or delete, updates applicable user
   indexes and commits the submitted version in a `finally` block. It calls
   `prepareDispatch` for listeners and uses the status's pending flag to
   protect the merge of values and prepared messages against publication.

In `processEventLocked`, the coordinator removes the holder from both
queues under the status monitor. If the status still lacks a publisher, it adds a holder
with a **null event** to the shared row to retry publication. This marker
carries no second mutation. On failure, inspect the key unlock in
`processEvent` and the OOB cleanup in `publishChanges`. A row lock protects
the drain, while the entry lock determines who publishes.

A direct backing-map write can bypass enlistment even on the processor's
thread. To include a related entry in the transaction, use the
[processor's backing-map context](../components/storage.md#choose-the-right-backing-map-context)
and the internal key. The key must belong to a participating partition.
The example's key `10` need not meet that condition.

## Distinguish the consumers

Additional OOB statuses take a single-key request through batch publication.
`publishChangesLocked` can group both sets for backup while retaining
separate entry information for server events.

- **Interceptors.** Before an enlisted write, entry interceptors can
  change or reject it. `onTransactionPreCommit` dispatches `COMMITTING`
  for the transaction. After the required publication work,
  `dispatchServerEvents` sends eligible entry changes through
  `onEntryChanged`. It routes the enlisted set to `TransactionEvent`
  and the OOB set to `UnsolicitedCommitEvent`, both with type `COMMITTED`.
- **Map listeners.** `Storage.prepareDispatch` checks key and filter
  registrations. It takes `EVT_SYNTHETIC` from the binary entry and
  `EVT_EXPIRED` from the backing `CacheEvent`. Check these flags separately
  for eviction and expiry. Follow [message 68](../reference/grid-messages.md#partitionedcache)
  through [client dispatch](single-key-put.md#separate-event-delivery-from-the-return-value).
  An ordinary callback can run after the caller receives its response.

An **expiry-only update** changes expiry metadata. With an invocation
context, equal old and new values and either a read-only request or an
expiry-only status, storage queues the observation without submitting a
raw event version. The drain skips user indexes, interceptors and listener
messages for this update. An **expired entry** generates a deletion when
the backing map removes it. A synthetic deletion can originate on a
managed thread, just like a direct write to another key.

## Reproduce the difference before changing the fabric

- In [TransactionEventTests.testTxnEventsOOB][txn], break at
  `doBackingMapEvent` and `collectOOBStatus`. On `dist-plo-i`,
  `UnsolicitedPutProcesser` updates the enlisted key `5` and writes key
  `10` directly.
  Expect transaction pre- and post-events for `5` and an unsolicited
  insert for `10`. Then `EvictingProcesser` explicitly evicts `10`.
  The test checks its absence and the unsolicited removal. The
  [assertion helper][assertions] checks entries and event types. It
  does not check `BinaryEntry.isSynthetic()`.
- In [EntryEventsTests][entry], `testExpiringDeleted` and
  `testExpiringDeletedRWBM` check both synthetic and expired flags on
  the listener's `CacheEvent`. The local variant bypasses the distributed
  path. Use `testUpdatingEntryEventException` to check that a rejected
  update preserves the prior value.
- [ReadWriteBackingMapTests.testOutOfBandUpdates][write-behind] writes
  1,000 entries in each of two write-behind configurations. After all
  entries reach the store, it waits for fewer than 32 pending holders in
  `getUnmanagedEventQueue()`. A passing test can leave some holders queued.
  In `flushOOBEvents`, the service checks whether the queue is nonempty.

## Lose the primary with two rows on one key

[EventPromotionTrace.java](../examples/EventPromotionTrace.java) starts two
storage JVMs in a unique loopback cluster and forcibly stops only its child.
Use a fresh JVM with the default thin scheme and disposable data. From
`prj/`, use JDK 25 and the revision of your [built JAR](../examples/put-trace.md#run-the-example).

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/EventPromotionTrace.java
java -cp "$out:$jar" internals.EventPromotionTrace
```

The trace uses `CacheFactory` to inspect the partitioned service and its
local storage. It allows the nested `Change` processor by name. Two helper
keys on different partitions let two workers run on the same primary.
Only this fixture deliberately writes through the deprecated backing-map
accessor to bypass enlistment of a third, shared key.

1. **Hold both workers.** One updates `blue` to `green`. The other evicts
   the key after the update callback. Verify two thread rows linked by one
   key column in event ID order. The deletion is synthetic and unexpired.
2. **Stop before publication.** The primary has no local value. Its backup
   still holds `blue`. The trace stops the primary with both processors paused.
   After promotion expect `blue` in the cache and both directions of the identity
   index. The first put returns `blue` and the listener sees only
   `blue → navy` through this update.
3. **Let both workers finish.** Repeat on the survivor starting at `navy`.
   Both rows and the column drain. The target status and index entry
   disappear. A fresh insert returns null and indexes `gold`. Through that
   insert the listener must see exactly three more changes in order,
   `navy → green`, deletion of `green` and insertion of `gold`.

A missing row, changed owner or missed hold deadline means the fixture
missed the trigger. Check worker placement and the child output first.
After a confirmed trigger, compare the backup with the promoted index and
trace unexpected callbacks through `prepareDispatch`.

## Transfer a partition during unpublished eviction

Run the [same trace](../examples/EventPromotionTrace.java) in another JVM
with the [class path from the crash case](#lose-the-primary-with-two-rows-on-one-key).
This time both storage members stay up.

```sh
java -cp "$out:$jar" internals.EventPromotionTrace transfer
```

1. **Check the two workers.** The update and synthetic eviction must each
   head a different thread row. Follow `getNextByKey` from the update and
   `getPrevByKey` from the deletion to verify the same pair in both
   directions. The backing map has lost the key while the primary index
   and the backup still show `blue`.
2. **Move just the target partition.** A local `DistributionPlanUpdate`
   swaps its owners. The two helper partitions stay put. Wait for
   `PARTITION_RECEIVE_COMMIT` and `PARTITION_TRANSMIT_COMMIT` on the
   respective `DistributedCache:PartitionedCache` service threads before
   releasing the workers. The new primary has neither the key nor an
   index entry. The old primary still has both links.
3. **Check again after both calls return.** Insert `gold` on the new
   owner. Expect a null return, an index entry for `gold` and just the
   insert through this point in the listener stream. The former primary
   now holds `gold` as a backup and has no index for the partition.

In the transfer run, the former primary reported
`Both rows still linked to the registered status` after the workers
returned and again after the insert. The trace looks up the status in
`Storage.getEntryStatusMap()` at each check. It also recognizes a complete
drain and fails if it finds partially detached holders.

Start in [ResourceCoordinator.processEvent][service]. When the unmanaged
key lock fails after ownership moves, the method can return before
`processEventLocked` calls [the fabric's remove method][fabric]. Compare
the drain with unchanged ownership above. The two samples leave the
lifetime of the rows open. Repeat with unrelated work on the same workers
and move the partition back before concluding that the rows accumulate.
The fixture bypasses normal enlistment and establishes no loss of an
acknowledged cache update.

[Internals guide](../README.md) · [Run the put trace](../examples/put-trace.md)

[service]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[storage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java
[fabric]: ../../../coherence-core/src/main/java/com/tangosol/internal/util/BMEventFabric.java
[queues]: ../../../coherence-core/src/main/java/com/tangosol/internal/util/QueueFabric.java
[write-behind]: ../../../test/functional/rwbm/src/main/java/rwbm/ReadWriteBackingMapTests.java
[txn]: ../../../test/functional/events/src/main/java/events/TransactionEventTests.java
[assertions]: ../../../test/functional/events/src/main/java/events/common/TxnAssertingInterceptor.java
[entry]: ../../../test/functional/events/src/main/java/events/EntryEventsTests.java
