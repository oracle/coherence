<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Recover a partition after the last owner leaves

The JVMs have restarted. The service is running. A client still has no
destination for partition `21`. **Is the service waiting for a store,
reading it, or assigning a partition with no data?** Start with
`getOwnershipSenior()` on the [partitioned service API][api]. This is
the senior among the service's storage members. The cluster senior can
be a different member.

| What survived? | Which path should you follow? |
| --- | --- |
| A live backup | [Promote the first surviving backup](ownership-change.md#when-the-primary-leaves) in the reconciled order. This member already holds the data. |
| Active stores and no live copy | The ownership senior gathers inventories, checks recovery policy and assigns work to members that can read the selected stores. [Run a cold restart](../examples/recovery-trace.md). |
| A named snapshot | An explicit [snapshot restore](#restore-a-named-snapshot) replaces service state with the selected point in time. On-demand persistence alone supplies no automatic restart data. |

A **persistent backup store** can survive the exit of the member that
created it. Reading that store during restart is recovery. A live backup
can take over without opening a recovery store.

## Follow the two ownership rounds

Find `checkDistribution` in [PartitionedService][service]. A missing
primary triggers reconciliation when restoration is allowed and the
senior can start the protocol. Use the [PartitionedCache catalog][catalog]
for the message numbers. Both rounds use the same
[request](../reference/behavior.md#ownership-rounds) and
[response](../reference/behavior.md#ownership-response).

```mermaid
sequenceDiagram
    participant S as Ownership senior
    participant M as Storage members
    participant T as Selected member's service thread
    participant W as Recovery workers
    S->>M: 33 OwnershipRequest (query)
    M-->>S: 42 OwnershipResponse (assignments)
    S->>M: 33 OwnershipRequest (resolved owners and recovery set)
    M->>M: Promote surviving backups and list candidate stores
    M-->>S: 42 OwnershipResponse (store inventory and quorum evidence)
    alt Policy defers automatic recovery
        S->>S: Schedule another distribution check
    else Recovery allowed
        S->>T: 43 PartitionRecoverRequest (store GUIDs and assignment set)
        T->>W: Lock partitions and enqueue batches
        W-->>T: Complete jobs and recovery events
        T->>T: Publish successful ownership changes
        T-->>S: 2 Response (failures)
        S->>M: 45 PartitionRecoverCleanup for eligible stores
    end
```

1. **Query.** `doOwnershipProtocol` sends the ownership member set with
   `isQuery() == true`. Each member reports its primary and backup
   assignments. `OwnershipRequest.Poll` checks the responders and resolves
   conflicts. A departure, a different membership view or a transfer in
   progress can invalidate the round. For automatic recovery, the senior
   schedules another check after 500 ms on this conflict path.
2. **Act on the result.** `onOwnershipRequestCompleted` builds the recovery
   set from rows whose primary **and every backup** are zero. It sends
   the resolved assignments with `isQuery() == false`. Members run
   `restoreOrphans` for surviving copies. If any partition needs recovery,
   `onFinalizeRestorePrimary` also returns information about visible
   stores. Inspect this second poll for the evidence used in the decision.

## Decide whether the stores are sufficient

A [persistence environment][environment] supplies managers for active
storage, persistent backups and snapshots as configured. A [manager][manager]
lists and opens [stores][store]. A partition store can hold entries from
several caches. Its GUID encodes the partition, ownership version, service
join time and member ID. Many entry updates can share one ownership
version.

[GUIDResolver.resolve][guid] groups candidates by partition. It prefers
a populated store over an empty one, then the higher ownership version
for candidates in the same state. It records which members can see the
selected GUID. Several members may see the same files on shared storage.
With Unified Persistence Journal backups, an empty physical copy can
even share a GUID with a populated copy. Only the populated copy qualifies
in that case.

The policy also needs evidence from before the failure.
`onOwnershipStable` writes [QuorumInfo][info] to the global partition
(currently partition 0) with [CachePersistenceHelper.writeQuorum][helper].
It records the last stable storage membership, owners and versions.
Compatible members also share the record through the partition
configuration. Check both the global store and the senior's cached quorum
bytes in `OwnershipRequest.Poll.onCompletion`.

For automatic recovery, `isRecoverPartitionsAllowed` first rejects a
suspended service. For active persistence it normally asks the action
policy about a `PartitionRecoveryAction`. In the
[configurable policy][policy], inspect both `checkRecoveryMembership`
and the current rule's recovery permission.

| Evidence | Decision to investigate |
| --- | --- |
| A requested store is missing or older than the recorded owner version | Look for `Unreachable` or `Stale storage versions`. More members help only if they make suitable stores available. |
| Stores are visible but too few members returned | With the last stable membership available, the dynamic policy uses an explicit count or rounds down a percentage of that membership. The default is two thirds. Nonshared storage also has a per-machine capacity check. |
| Last membership is unavailable | The dynamic check permits a completely fresh inventory, a complete inventory or a partial recovery with every requested store visible. An incomplete inventory during full recovery can produce `Unreachable quorum info`. |
| The scheme specifies `recovery-hosts` | Check for each configured address among the ownership members. This branch also checks partially missing inventories and stale versions. |
| Only empty Unified Persistence Journal copies remain | For full recovery with journal backups, check `getUnconfirmedEmptyPartitions`. An empty primary must match the recorded primary and ownership version. A backup placeholder alone cannot establish that a partition was empty. |

For a full cold recovery with Unified Persistence Journal backups, a populated
inventory also requires last-known ownership evidence. A complete set of
partition directories does not establish that every historical owner returned.
The service preserves the published quorum in global backups and consults
compatible backup records when primary and cached evidence are unavailable.
Conflicting content still fails the journal guard before policy or force
recovery can admit it. A stopped legacy inventory without ownership evidence
needs an independently authoritative migration source. The explicit offline
`JournalLegacyImporter` can construct a complete snapshot from a supported,
operator-attested inventory without manufacturing historical ownership records.
Its receipt does not participate in automatic recovery. See the
[JournalLegacyImporter API contract](../../../coherence-core/src/main/java/com/tangosol/persistence/journal/JournalLegacyImporter.java).

On denial, the senior sets the next distribution check using
`getDistributionRepeatMillis()`. Look for the rate-limited
`Action "recover" disallowed` message and, when available, the
`recover.disallowed` management notification. No recovery job has started
for that attempt. [Observe this wait](../examples/recovery-trace.md#observe-a-refusal-to-recover)
with one missing store. Even opening the map can block while the service
waits for ownership.

**Forcing recovery risks data loss.** It bypasses the
normal policy check and can leave the service assigning partitions without
their old contents. Preserve the stores and establish which copies are
missing before considering that decision.

## Follow a store onto a worker

1. **Choose a reader.** `CentralDistribution.recoverOrphans` passes the
   resolver's member-to-partition map to `analyzeOrphans`. It groups work
   into one `PartitionRecoverRequest` per selected member. On the senior,
   compare `getPartsRecover()` with `getPartsAssign()`. The senior uses
   the first set to select a store GUID for each partition to recover.
   The second set identifies partitions to assign without a store.
   A fresh assignment cannot reconstruct old entries.
2. **Protect the transition.** On a remote member, break in
   `PartitionRecoverRequest.read()`. The recovery set stays on the
   senior. Inspect `getGUIDs()` and `getPartsAssign()` after decoding.
   To find partition 21, apply `GUIDHelper.getPartition` to each recovery
   GUID and check the assignment set separately. On the service thread,
   `scheduleRecoveryJobs` calls `lockForRecovery`.
   It takes `LOCK_PERSISTENCE` for the stores to recover, prepares local
   ownership changes and queues batches of GUIDs in the daemon pool.
   A local primary ID can appear before the member publishes the change.
3. **Validate and open.** A worker runs `onPartitionRecoverJob`. Follow
   `openStoreForRead` and `openStores` from the selected source to the
   target. For an open active store, check the partition count, internal
   metadata and seal. If opening fails, automatic recovery can try a
   retained backup. With no usable source the partition can fail this
   attempt. Keep that outcome separate from an initial empty assignment.
   [PartitionedServiceRecoveryTest.shouldOfferBackupWhenFatalOpenCannotMoveActiveStore][alternate]
   checks the alternate store in a mocked response. It does not open
   that store and read the recovered entries.
4. **Rebuild the cache.** [PartitionedCache.recoverPartitions][cache]
   ensures the required storage instances exist. `recoverPartition`
   resolves persisted cache names against today's cache IDs and moves
   extents when needed. `RecoveryVisitor.visitCacheEntry` puts binary
   entries into [primary storage](../components/storage.md). Check the
   event store separately for listener versions. With recovered entries
   and a running pool, the cache schedules partition index work.
5. **Publish.** Each job merges its results into shared recovery state.
   The last job finishes the assignment work. `onPartitionsRecovered` passes a
   continuation through the recovery events. Back on the service thread,
   `onFinalizeRecoverPrimary` discards failed provisional owners, unlocks
   recovered partitions, publishes their configuration and responds.
   For the assignment set, check `PARTITION_ASSIGNED` versus
   `PARTITION_LOST` using the previous assignment history.

The store engine also performs its own recovery in step 3. For example, the
[Unified Persistence Journal guide][journal] describes checkpoint loading
and replay. A successful replay of one file says nothing about whether
the other partitions have owners.

## Check completion on both members

| Where to stop | What it establishes |
| --- | --- |
| Recovering member, `PersistenceControl.completeLocalRecovery` | Check `getLastRecoverySource()`, `getLastRecoveryRecoveredPartitions()` and `getLastRecoveryFailedPartitions()`. These describe local work. Publication can still be pending. |
| Senior, `PartitionRecoverRequest.Poll.onResponse` | The legacy `getPartsRecovered()` field here accumulates **failed** partitions. The response format for peers compatible with 21.06 carries separate data and event-store failure sets. Older peers receive the data failure set. |
| Senior, last poll's `onCompletion` | The active request count reaches zero. Automatic cleanup subtracts the reported data failures. The snapshot controller receives the last request's event-store failure set. The senior checks remaining orphans and schedules distribution again unless suspended. A missing owner can trigger another recovery round. |
| Caller | Check `getPartitionOwner` for the affected partitions, service suspension and the relevant read or write policy. Verify known values and a permitted operation. Check backup coverage separately. |

When event persistence is enabled, inspect **each recovery request**.
In [CentralDistribution.recoverOrphans()][service], the senior gives all
requests the same data-failure set through `setPartsRecovered()` but
calls `setEventsPartsFailed()` with a fresh set for each request.
At `PartitionRecoverRequest.Poll.onResponse()`, record the responding
member and both sets from each array response before the poll completes.
An older response with only data failures gives no event-store result.

For example, if the first member reports an event-store failure for
partition 21 and the last reports none, the last request's
`getEventsPartsFailed()` can be empty. Check the earlier response
before concluding that listener versions were restored for 21.

When checking a missing store, inspect the receiver as well as the
senior's [cleanup mask](../reference/behavior.md#retire-old-stores).
[PartitionedService.onPartitionRecoverCleanup][service] checks
`parts.contains(iPart)` for both active and backup stores. A failed
partition outside the mask keeps its backup through this cleanup.
Reopen the store to check that the next attempt can read the data.
A client's [storage confirmation](../reference/behavior.md#confirm-cache-storage)
also cannot prove that a particular partition accepts writes.

The log line `Persistence recovery is complete.` marks the end of a round.
For request timings, start the participating JVMs with
`-Dcoherence.persistence.recovery.timing=true` and enable informational
logging. Compare `phase=start` on the recipient with `phase=complete` on
the senior. A zero active request count also occurs **before** quorum
admits recovery. A [successful service join](service-join.md) alone
cannot distinguish those states.

### Inspect backup cleanup after a mixed result

What happens if partition 0 recovers and partition 1 fails? Run
[RecoveryCleanupTrace](../examples/RecoveryCleanupTrace.java) from
`prj/` with the [same JAR](../examples/recovery-trace.md#run-the-example)
and JDK 25. Each case creates and releases its own journal stores.

```sh
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/RecoveryCleanupTrace.java
java -Dcoherence.cluster="recovery-cleanup-$(uuidgen)" -cp "$out:$jar" RecoveryCleanupTrace
```

The fixture supplies the aggregate failure set to the last
`PartitionRecoverRequest.Poll` and intercepts its actual type 45
message. The receiver runs `onPartitionRecoverCleanup` directly.
The old stores name member 3. The trace checks which stores remain,
then reopens each retained backup and reads the value it wrote.

| Case | Cleanup request | Active 0 | Backup 0 | Active 1 | Backup 1 |
| --- | --- | --- | --- | --- | --- |
| Both failed | None | Kept | Readable | Kept | Readable |
| Primary-only control | Mask {0}, flag forced on | Removed | Readable | Kept | Readable |
| Member 3 still in a backup slot for 0 | Mask {0} | Removed | Readable | Kept | Readable |
| Mixed result, no owner for 1 | Mask {0} | Removed | Removed | Kept | Readable |
| Same result, only a backup for 1 | Mask {0} | Removed | Removed | Never seeded | Readable |

Compare the last two rows with the controls. The mask protects backup 1
even when it is the only copy. For partition 0, primary-only cleanup
skips the backup scan. Otherwise, the receiver keeps a store whose
member ID is still in a backup slot. Before deleting an eligible backup,
it also checks the local member ID and the service join times.

[PartitionRecoverCleanupTest][cleanup] checks the mask and ownership
independently. Like the trace, it supplies the poll's failure set and
ownership state. Neither fixture makes a journal open fail on a member.

To follow the retry across two members, use
[JournalRecoveryCleanupTests.shouldRetryFromRemoteBackupAfterMixedRecovery][retry].
The test gives the active store and remote backup for partition 1 the
same GUID, then truncates the active store's extent table. Look for
`EOFException` and `parts-recovered=1, parts-failed=1` in the first
round. After retry, both partitions must have owners and their seeded
values. The write to partition 1 must return `value-1`, and the next
read must return `after-retry`.

## Restore a named snapshot

Locate the persistence coordinator with
[`CachePersistenceHelper.getMBeanName`][helper] for the service.
[`PersistenceManagerMBean.recoverSnapshot`][mbean] is asynchronous and
affects the entire service. It also resets transient caches. A restore
can overwrite newer data. Use a disposable service for investigation.

1. The ownership senior's `PersistenceControl.SnapshotController` checks
   the operation state and snapshot name. It polls `SnapshotListRequest`
   (48) for available stores. Missing partitions normally fail this
   check before suspension. A local snapshot explicitly marked
   `snapshot.sparse=true` can omit empty stores. Keep the sparse exception
   in `validateForSnapshotRecovery` separate from active-store validation.
2. The controller remembers whether it suspended the service and posts
   `NotifySnapshotRecoverRequest` (44) locally. The query round abandons
   the current primaries and backups and reports empty assignments.
   The named operation uses snapshot managers and bypasses the automatic
   recovery quorum decision. It shares the worker and publication path.
3. Inspect `recover.snapshot.end` for the success or failure message and
   failed partition set. Both outcomes can emit `recover.end` and return
   the controller to idle. `checkResume` resumes a service the controller
   suspended. A caller that suspended it earlier retains responsibility
   for resuming it. Check the intended snapshot's values before declaring
   success.

For individual message IDs, compare [listing and creation](../reference/behavior.md#snapshot-inventory-and-creation),
[archive and retrieval](../reference/behavior.md#archive-or-retrieve-a-snapshot)
and [the recovery event](../reference/behavior.md#snapshot-recovery-and-notification).
The named recovery path can send `MemberRecovered` (18) after a failed
restore. Inspect the failed partitions before trusting the event.

## Before changing recovery

- [Run the restart trace](../examples/recovery-trace.md). Compare it with
  [live promotion](../examples/put-trace.md) and the rolling BDB and
  Unified Persistence Journal cases in [BackupPromotionRecoveryTests][promotion].
- [SimpleRecoveryProtocolTests.testHalfOn3HalfMissing][missing] hides
  stores 21 through 42. Even after four storage members have joined,
  inspect `partsMissing` for those 22 partitions. The count alone
  cannot make the stores visible. The test's final ownership check
  iterates over empty sets.
  Inspect the actual owners and the policy's rejection reason.
  In a disposable cluster, target the affected partition with a known
  key. Check the old value returned by a put and read back the new value.
  The [restart trace](../examples/recovery-trace.md#compare-ownership-data-and-replay) checks the owner
  and updates the key in partition 1 after restoring its store. The separate 21–42 case
  still needs its own write check.
- [SimpleRecoveryDynamicQuorumTests][dynamic] restarts a six-member
  deployment. The default, fixed three and 33% cases expect four, three
  and one storage members respectively. Its final balance check leaves
  the contents unverified.
- [BerkeleyDBSimplePersistenceTests.testActiveSnapshotSmoke][bdb] checks
  the old value and the absence of a key added after snapshot creation.
  See [testSnapshotSmoke][snaphelper] for the actual assertions.
- [GUIDHelperTest][unit] distinguishes stale, empty and populated copies.
  [JournalSparseRecoveryTests][sparse] restarts with sparsely populated
  active storage. [JournalSimplePersistenceTests][snapshot] restores an
  on-demand snapshot and checks that the old value returns.
- When changing retries or cleanup, interrupt a recovery job, preserve
  alternative stores for failed partitions and verify the next attempt.
  Compare ownership, values, indexes and listener versions independently.

[Internals guide](../README.md) · [Grid operations](../reference/grid-operations.md#ownership-recovery-and-storage)

[api]: ../../../coherence-core/src/main/java/com/tangosol/net/PartitionedService.java
[service]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java
[cache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[catalog]: ../reference/grid-messages.md#partitionedcache
[environment]: ../../../coherence-core/src/main/java/com/oracle/coherence/persistence/PersistenceEnvironment.java
[manager]: ../../../coherence-core/src/main/java/com/oracle/coherence/persistence/PersistenceManager.java
[store]: ../../../coherence-core/src/main/java/com/oracle/coherence/persistence/PersistentStore.java
[guid]: ../../../coherence-core/src/main/java/com/tangosol/persistence/GUIDHelper.java
[info]: ../../../coherence-core/src/main/java/com/tangosol/net/internal/QuorumInfo.java
[helper]: ../../../coherence-core/src/main/java/com/tangosol/persistence/CachePersistenceHelper.java
[policy]: ../../../coherence-core/src/main/java/com/tangosol/net/ConfigurableQuorumPolicy.java
[journal]: ../../core/01_unified_persistence.adoc
[mbean]: ../../../coherence-core/src/main/java/com/tangosol/persistence/PersistenceManagerMBean.java
[promotion]: ../../../test/functional/persistence/src/main/java/persistence/BackupPromotionRecoveryTests.java
[cleanup]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionRecoverCleanupTest.java
[retry]: ../../../test/functional/persistence/src/main/java/persistence/JournalRecoveryCleanupTests.java
[alternate]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedServiceRecoveryTest.java
[missing]: ../../../test/functional/persistence/src/main/java/persistence/SimpleRecoveryProtocolTests.java
[dynamic]: ../../../test/functional/persistence/src/main/java/persistence/SimpleRecoveryDynamicQuorumTests.java
[unit]: ../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/persistence/GUIDHelperTest.java
[sparse]: ../../../test/functional/persistence/src/main/java/persistence/JournalSparseRecoveryTests.java
[bdb]: ../../../test/functional/persistence/src/main/java/persistence/BerkeleyDBSimplePersistenceTests.java
[snaphelper]: ../../../test/functional/persistence/src/main/java/persistence/AbstractSimplePersistenceTests.java
[snapshot]: ../../../test/functional/persistence/src/main/java/persistence/JournalSimplePersistenceTests.java
