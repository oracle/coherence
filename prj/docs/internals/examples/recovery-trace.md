<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Observe a cold restart

[RecoveryTrace.java](RecoveryTrace.java) starts a storage JVM, writes
one entry per partition and waits for the process to exit. It tries a
restart with one store missing, then returns the store and starts a
third JVM. Only one member runs at a time. **No live backup can supply
a value.** Compare this with
the [put example](put-trace.md), where a second member stays up.

## Run the example

Use a configured `prj` directory, Bash, Make, Maven and JDK 25. This
example targets the development sources in this checkout. It uses the
[Unified Persistence Journal](../../core/01_unified_persistence.adoc)
primary and backup configuration from the persistence tests. It also
reads internal service counters that can change between releases.

Use your worktree's revision consistently. Skip the build if that JAR
is current. Run the launcher without arguments.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
make coherence ARGS="-Drevision=$revision"
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
cp test/functional/persistence/src/main/resources/journal-sparse-recovery-{cache-config,override}.xml "$out/"
javac -cp "$jar" -d "$out" docs/internals/examples/RecoveryTrace.java
java -cp "$out:$jar" RecoveryTrace
```

The [cache configuration][config] defines the `orders` cache, 17
partitions and one configured backup. With just one storage member,
there is no second owner. The [operational override][override] uses
`active-backup` mode. The launcher supplies fresh temporary directories,
a unique cluster name and a loopback port. It removes its stores when
the run ends. The compiled example and copied XML stay in `$out`.

Look for these lines among the startup messages.

```text
Saved result before shutdown for 283273062814861
Wrote one entry in each of 17 partitions
Writer exited. No cluster member is running.
Startup completed. Partition 1 unreachable, no primaries assigned.
No saved result after restart for 283273062814861
Owned 17, recovered 17 from active, failed 0
Verified 17 values and updated restored partition 1
```

On the **first** start, you may see `Failed to find a partition assignment
for orphaned PartitionSet{0..16}`. The directories are new. Inspect
`CentralDistribution.recoverOrphans` and its assignment set.

## Observe a refusal to recover

With the writer down, the example moves the directory for partition 1
outside its temporary active directory. Partition 0 stays visible, so
the policy can compare the available stores with the recorded ownership.
Use only the disposable directories the example creates. Moving files
in a live environment can cause data loss.

On the **second** start, `startAndWait()` returns. The example checks the
member log for `Unreachable PartitionSet{1}` and verifies that the member
owns no primaries and the senior has no active recovery requests. The
missing partition holds up recovery of the whole set. This check depends
on the diagnostic text in this checkout.

Why look up `OrdersService` through the cluster before calling `getMap`?
Opening the map can itself wait. From
[`PartitionedCache.ensureCache`][cache], follow
[`BinaryMap.confirmCache`][binary]. It creates a
[`StorageConfirmRequest` (83)](../reference/grid-messages.md#partitionedcache)
for an unconfirmed cache. Follow `sendPartitionedRequest` through
`ensureRequestTarget` into `waitForPartitionRedistribution`. Without
a primary the client can wait before it sends the request.
The example can inspect the running service without issuing that request.

After the second JVM exits, the launcher restores the missing store.
On the **third** start, check whether the member owns the partition,
recovers its data, retains the old request result and accepts a new write.

## Compare ownership, data and replay

1. **Ownership.** After [startup](../components/bootstrap.md), the example
   waits for the local member to own all 17 partitions and for the
   senior's active recovery count to reach zero. In this topology the
   member plays both roles. Inspect the senior and each recovering member
   separately in a larger cluster.
2. **Data.** The example unwraps `SafeService` to inspect the local
   persistence controller. It checks the source and counts, then reads
   every seeded value using [SimplePartitionKey][key]. A new assignment
   could satisfy the ownership check with none of those values.
3. **Replay.** In partition 1 the final seed put replaces `before` with
   `order-1`. The writer decodes the previous value in
   [PartitionedCache.ResultInfo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java)
   and saves its request SUID outside the persistence directories. The
   number varies. After recovery, before opening the map, the example
   checks that `getPendingResultInfo(suid)` no longer contains that entry.
   The previous call completed before shutdown. There is no surviving
   caller or poll to retry it. Compare a [live transfer](put-trace.md#compare-scheduled-backup-with-transfer).
4. **Access.** The example checks that the local member owns partition
   1, whose store was missing. A put using that partition's key must
   return `order-1`. The next read must return `updated`.
   Backup redundancy still requires another storage member.

If a child times out, check its startup output and the
[quorum decision](../protocols/recovery.md#decide-whether-the-stores-are-sufficient).
The denial check allows 30 seconds and the ownership wait allows 45.
The launcher allows each JVM
90 seconds including startup, map calls and shutdown. It stops only
the child it started. The writer shuts down cleanly. To study a
change in capacity or a rolling restart, use the
[clustered recovery tests](../protocols/recovery.md#before-changing-recovery).

[Recovery protocol](../protocols/recovery.md) · [Internals guide](../README.md)

[cache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[binary]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java
[config]: ../../../test/functional/persistence/src/main/resources/journal-sparse-recovery-cache-config.xml
[override]: ../../../test/functional/persistence/src/main/resources/journal-sparse-recovery-override.xml
[key]: ../../../coherence-core/src/main/java/com/tangosol/net/partition/SimplePartitionKey.java
