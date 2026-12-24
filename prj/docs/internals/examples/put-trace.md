<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Observe a put during transfer and failover

[PutTrace.java](PutTrace.java) runs a storage-disabled caller and two
storage members on loopback. It creates a unique cluster, uses the
[default thin distributed scheme](../../../coherence-core/src/main/resources/com/oracle/coherence/defaults/coherence-cache-config.xml)
and deliberately terminates the storage JVM it started as the new primary.
The test uses disposable in-memory data. Run it in a fresh JVM with only
the example and the built Coherence JAR on its class path.

## Run the example

From `prj/` in a configured build environment, use a POSIX shell, Make,
Maven and a JDK supported by this checkout. The example was tested with
JDK 25. Use the same worktree-specific revision for the build and the
JAR path. Skip the build if that JAR is current.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
make coherence ARGS="-Drevision=$revision"
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/PutTrace.java
java -cp "$out:$jar" PutTrace
```

Expect a loopback warning from each member. The partition number can vary.
A successful run prints three observations among the cluster logs.

```text
Partition 0 moved to second, backup on first
Put returned blue and the listener observed blue -> green
First promoted, next put returned green and the cache contains gold
```

## Interpret the observations

1. **Transfer.** The first member owns the initial data. The caller
   seeds one key per partition using [SimplePartitionKey](../../../coherence-core/src/main/java/com/tangosol/net/partition/SimplePartitionKey.java)
   and keeps issuing single-key puts as the second member starts.
   Each call must return the last value written for that key. The caller
   selects a partition that moved to the second member and has its backup
   on the first. It resets that entry to `blue`.
2. **Update.** A key listener requests the full event. The caller puts
   `green` and checks the return value and the event separately. Waiting
   for the event after the call permits the callback to run on either
   side of the return. See [event delivery](../protocols/single-key-put.md#separate-event-delivery-from-the-return-value).
3. **Failure.** The caller removes the listener, checks the primary and
   stops the second process abruptly. It issues the next put without
   waiting for promotion. That put must return `green`. The caller then
   checks that the first member owns the partition and a read returns
   `gold`.

If ownership does not settle, check child process output, local socket
access and the cluster name and port. If a previous value differs,
record the partition and both owners. Inspect the [retry path](../protocols/ownership-change.md#recognize-a-retry)
before changing the assertion. The example waits up to 30 seconds for
the listener and checks ownership on a one-minute deadline. Individual
cache calls can also block.

## What the example leaves open

The run observes API results, listener delivery, transfer and promotion.
The exact time of a topology update varies. A successful run does not
prove that a particular call retried or that a primary failed between
a mutation and its reply. To investigate those cases, trace
`BinaryMap.put`, `PartitionedCache.postPriorResult` and
`DistributedCacheKeyRequest.Poll.onResponse`. Compare the SUID and poll
ID for successive attempts. Run the next example to force that boundary.

## Drop the reply after apply

[LostReplyTrace.java](LostReplyTrace.java) uses a storage-disabled caller,
two storage members, one immediate backup and a single key in partition 0.
It wraps the internal message publisher in these disposable JVMs. Use
the same `jar` and JDK as above. Each case starts its own cluster.

```sh
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/LostReplyTrace.java
for mode in transfer crash
do
    for state in present absent
    do
        java -cp "$out:$jar" internals.LostReplyTrace "$mode" "$state" || exit 1
    done
done
```

1. The caller records the first `PutRequest`, its destination, SUID and
   poll. The primary discards just the successful reply to that caller
   and [poll](../concepts/messaging.md#how-a-reply-finds-its-request).
   The test suppresses the send before transport. There is no packet
   loss or resend to account for.
2. While the caller waits, check the primary value, the identity index
   bucket and the key listener. All three must already show `green`.
   If the put completed or ownership changed, the run missed the window.
3. In `transfer` the primary shuts down its service. Require a new
   transfer commit for partition 0. In `crash` the runner kills that
   storage process. In either case the former backup must become primary.
4. Correlate the new poll with the original SUID. The example uses
   `StackWalker` at the new owner's send to check that `postPriorResult`
   sent the answer. A refactoring that moves the send to another thread
   would require a different probe.

| Initial key | Original call returns | Value and only index bucket after retry | Listener through the marker put |
| --- | --- | --- | --- |
| Present | `blue` | `green` | `blue → green`, then `green → gold` |
| Absent | `null` | `green` | `null → green`, then `green → gold` |

A return of `green` would suggest a second write. Compare the saved
[result on the new owner](../protocols/ownership-change.md#what-can-be-replayed)
before drawing conclusions from the final value. The marker put bounds
the event check. It cannot rule out every later callback. These results
cover an internal retry with immediate backup. A fresh application call
gets a new SUID.

Compare [losing the primary before publication](../protocols/event-fabric.md#lose-the-primary-with-two-rows-on-one-key).
There the backup still holds `blue` when the primary dies. Here the new
owner has both the updated value and the original answer.

## Compare scheduled backup with transfer

Did the new primary receive both the data and the answer to the first
put? Run the same trace with a one-second backup interval. Reuse
`out` and `jar` from [the immediate backup example](#drop-the-reply-after-apply).

```sh
for mode in transfer crash
do
    for state in present absent
    do
        java -cp "$out:$jar" internals.LostReplyTrace "$mode" "$state" scheduled || exit 1
    done
done
```

The launcher sets `coherence.distributed.asyncbackup=1s` in all three
JVMs. In [PartitionedCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java),
`prepareBackupSingleRequest` schedules the key. Later `onSendBackups`
sends `BackupAllRequest` (53) with data but no request results or
event replay state.

After the reply drops, the caller sends the pending SUID to the backup
over the child process's input pipe. The backup waits for `green` in its
local backup map and checks that `getPendingResultInfo(suid)` contains
no entry for that SUID. Wait for `Backup has green without result` in
the log. Sleeping for one interval would leave the arrival of the
backup unverified.

| Departure after the probe | Return for present / absent key | Listener events before the marker put |
| --- | --- | --- |
| Orderly transfer | `blue` / `null` | One change to `green` |
| Abrupt loss of the primary | `green` / `green` | The first change to `green`, then `green → green` |

On transfer, [the pending results](../protocols/ownership-change.md#what-can-be-replayed)
travel with the partition. The new primary can answer from
`postPriorResult`. After abrupt loss the promoted backup has the value
alone. The same SUID arrives on a new poll, the put executes again and
the caller receives the value left by the first attempt. The index
still contains only `green` in both cases. Check the old value, replay
probe and event sequence together.

These runs keep the caller and one storage member alive. A
[cold restart](recovery-trace.md) ends every process, including the
caller. A new application call after recovery has its own request
context. In that run, the writer finds the old answer by SUID
before shutdown. The restarted member recovers the entry but has no
result for that SUID.

## Transfer before the scheduled flush

The caller saw the listener event but the backup still lacks the value.
Can a live transfer preserve the old answer? Run the two transfer cases
below after compiling [LostReplyTrace](LostReplyTrace.java). Keep the
one-second `scheduled` transfer above as the control.

```sh
for state in present absent
do
    java -cp "$out:$jar" internals.LostReplyTrace transfer "$state" pending || exit 1
done
```

The `pending` mode sets the backup interval to 300 seconds, well beyond
the request timeout. In the present case the initial `blue` write is
also waiting to be backed up. The trace checks the actual backup map
and request history before it asks the primary to leave.

| Observation for partition 0 | Before the flush | After the flush |
| --- | --- | --- |
| Backup before transfer | No value and no result for the SUID | `green` and no result for the SUID |
| Outgoing primary fragment (34) | The value has `DECO_BACKUP` | The value has no backup decoration |
| Receiver when posting the transfer response (38) | Pending backup work and a saved result | No pending backup work and a saved result |
| Retry with the original SUID on a new poll | Returns `blue` or `null` | Returns `blue` or `null` |

1. On the sender, [PartitionedCache.transferPartition](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java)
   marks the value when the key is still scheduled. The last fragment
   carries pending request results separately. A decoration alone
   cannot supply the answer.
2. On the receiver, `onTransferRequest` merges the results.
   [Storage.insertPrimaryTransfer](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java)
   removes the decoration, installs the value and schedules another
   backup for the key. The probe checks the SUID and pending backup
   state on the service thread as it posts 38, before unlocking.
3. Compare the two counters. The receiver sets its partition counter
   to the incoming counter plus one. The caller sees a newer ownership
   version after the [handoff](../protocols/ownership-change.md#trace-the-two-transfer-polls).
   The numbers need not match. The retry reaches `postPriorResult`
   and the listener sees only one change to `green` before the marker.

This run moves one key while the flush is still queued. It leaves one
storage member. It cannot show when a replacement backup catches up,
what happens if the sender dies before the flush, or whether a type 53
already in transit reaches the old backup.

[Trace a single-key put](../protocols/single-key-put.md) · [Internals guide](../README.md)
