<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow a put across an ownership change

A client sent `PutRequest` (72) for `green` and expected `blue` back.
The old primary disappeared. **Did it change the entry before the
caller lost contact?** Find the last completed step in the
[normal put path](single-key-put.md), then follow the request identity
and ownership of that partition. A timeout alone cannot answer the question.

## Recognize a retry

| Observation | Scope | Where to find it |
| --- | --- | --- |
| Cache ID, binary key, partition | Entry and routing | [BinaryMap.put and ensureRequestTarget](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java) |
| Request SUID | One logical operation, including its internal retries | [RequestContext.getRequestSUID](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/RequestContext.java) |
| From poll ID, destination member | One dispatch attempt on this service | [RequestMessage.ensureRequestPoll](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/RequestMessage.java) |
| Primary, backup and ownership version | One view of the assignment | [PartitionedService](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) and its `PartitionControl` |

[Grid.registerRequestContext](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) assigns the request SUID and
records the oldest pending SUID for the requesting member. Each dispatch
has its own [poll](../concepts/messaging.md#how-a-reply-finds-its-request).
A reply with `RESULT_RETRY` makes
[DistributedCacheKeyRequest.Poll.onResponse](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java) return
`RESPONSE_UNKNOWN` through the poll. `onCompletion` also sets that
sentinel if the target never responded or the service stopped.

When `BinaryMap.put` receives the sentinel, it refreshes the oldest
pending SUID and clones the request. `RequestMessage.cloneMessage`
retains the context and request deadline. The subclass copies the key,
cache ID, value, expiry and return flag. `ensureRequestTarget` waits for
redistribution and selects the current primary again. The outer `finally`
clears the status and unregisters the context. A thrown timeout or
failure can end the call before another attempt.

```mermaid
sequenceDiagram
    participant C as Caller
    participant A as Previous primary
    participant B as New primary
    C->>A: PutRequest, request R, poll P1
    alt Partition already closing
        A-->>C: Response with RESULT_RETRY
    else Update made but reply lost
        A->>B: Result for R if transferred or replicated
        Note over C,A: Departure closes P1 without a reply
    end
    C->>C: Recheck owner within original deadline
    C->>B: PutRequest, request R, poll P2
    alt Saved result available
        B-->>C: Return blue without another write
    else No saved result
        B->>B: Check ownership and process if admitted
        B-->>C: Return the result of that attempt
    end
```

The diagram shows two possible histories for the same symptom. A failed
pin rejects the request before mutation. If the first owner applied it,
the next owner needs the saved result to recognize that work. Seeing
`green` in the backing map cannot tell it that the old value was `blue`.

## When the primary moves

Follow the [partitioned service messages](../reference/grid-messages.md#partitionedcache)
on the old and new owners. A transfer can race a client routing decision.

1. In [PartitionedService.transferPrimary](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java), the sender obtains
   exclusive partition access. A concurrent write that already pinned
   the partition must leave before exclusive access succeeds. A later
   `pinOwnedPartition` can fail because the partition is closed or the
   receiver is no longer primary. `onPutRequest` posts `RESULT_RETRY`
   on that path.
2. `onFinalizeSendPrimary` can defer transfer while backup polls are
   outstanding. [PartitionedCache.transferPartition](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java)
   sends the partition in one or more `TransferRequest` (34) messages.
   The last fragment carries pending results and events for the partition.
   For a [transfer before a scheduled flush](../examples/put-trace.md#transfer-before-the-scheduled-flush),
   inspect `DECO_BACKUP` on the value separately from the saved answer.
3. `PartitionedCache.onTransferRequest` checks the topology and merges
   pending results. Follow `PartitionedService.onFinalizeReceivePrimary`
   through installation, unlocking and publication of the assignment.
   Inspect `TransferResponse` (38) and `onTransferRequestCompleted` on
   the sender if the exchange stalls.
4. The caller can still hold the old view. `BinaryMap.waitForRedistribution`
   marks the partition in transition. `waitForPartitionRedistribution`
   checks whether contention cleared or the primary changed. One waiting
   thread can probe again even before a new assignment arrives.

## Trace the two transfer polls

A copy has arrived, but another move cannot begin. Follow the **last
primary fragment** and keep the two poll IDs separate. The IDs here
are illustrative and belong to different services' local poll arrays.

| Step | Old primary A | New primary B |
| --- | --- | --- |
| Send [34](../reference/behavior.md#transfer-fragments) | Holds outgoing access and waits on poll 101. | Collects fragments. An incomplete reply to an earlier fragment does not authorize release. |
| Install the partition | Still holds the old copy. | Under exclusive access, assigns primary ownership locally and installs the transfer. Prevents a further transfer. |
| Post [38](../reference/behavior.md#transfer-response-and-confirmation) | Receives a reply to 101 that also asks for a reply to 202. | Keeps the affected partitions on poll 202. After posting, synchronizes backups, unlocks and publishes the assignment. |
| Process 38 | Posts type 2 to 202 **before** passing the map to poll 101. The map says which copies to release or keep as backups. | Completion of 202 permits another transfer of the listed partitions. |

These are local sequences. B can enable another transfer before A finishes
its event callbacks. For the client view, inspect the published ownership
version and the ability to pin the partition. Neither the first copied
entry nor a pending poll on A identifies the member that can serve a new
write.

Try closing each poll by departure. If B leaves before answering 101,
the sender treats the missing result as rejection. Follow rollback and
[backup confirmation](../reference/behavior.md#backup-handoff). If A
leaves while B waits on 202, completion still calls `enableTransfer`.
A closed 202 is therefore insufficient evidence of a reply from A.

Run [TransferPollTrace](../examples/TransferPollTrace.java) from the
repository root with a supported JDK and `JAR` set to the matching built
Coherence JAR.

```sh
java -cp "$JAR" prj/docs/internals/examples/TransferPollTrace.java
```

The example supplies poll IDs, members and a result map. It invokes the
receive and poll callbacks directly and captures the return message,
completion decision and call to `enableTransfer`. It does not move data,
run the event dispatcher or simulate a network race.

## Trace a partial query

A response can finish one member's poll and still leave work for the
caller. Consider a [partitioned query](../reference/behavior.md#query-fragments-and-retries)
to one member for partitions 0, 1 and 2. Read the three sets on the
request separately.

| Received from this member | Request mask | Replies still expected | Caller still needs |
| --- | --- | --- | --- |
| Nothing yet | 0, 1, 2 | 0, 1, 2 | 0, 1, 2 |
| Results for 0 | 0, 1, 2 | 1, 2 | 1, 2 |
| Rejection of 1 | 0, 2 | 2 | 1, 2 |
| Results for 2 | 0, 2 | Empty | 1 |

The rejection explicitly reports an empty set of successes. If that set
were absent, `PartialRequest.Poll` would count the nonrejected request
mask as reported. At the last step the member counts as a responder.
The caller still has to find an owner for partition 1.

Run [QueryPollTrace](../examples/QueryPollTrace.java) with the same JAR.

```sh
java -cp "$JAR" prj/docs/internals/examples/QueryPollTrace.java
```

The example supplies three decoded type 88 replies to a real request
poll. It checks the masks and responder set, without running a filter
or sending the retry.

## When the primary leaves

[Grid.onNotifyServiceLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) closes affected polls through
[Poll.onLeft](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java). For a single target, its departure can
remove the last outstanding member. Poll closure frees the caller to
recheck routing. It does not elect the next primary.

On the [partitioned service](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java), follow `onNotifyServiceLeft` and
`checkDistribution`. The ownership senior reconciles assignments because
the departing owner may already have transferred the partition. Look for
`OwnershipRequest` (33) and `OwnershipResponse` (42). A member can defer
its response while its membership view or transfers are unsettled.

- **A backup survived.** `restoreOrphans` selects the first surviving
  backup in the reconciled order. The selected member promotes its copy.
  `onFinalizeRestorePrimary` releases partition access and publishes
  the ownership changes. Check the new primary before assuming that the
  first backup in an earlier snapshot won.
- **No live copy survived.** Follow `onOwnershipRequestCompleted` into
  [recovery and assignment](recovery.md). Check policy, available
  persistent stores and `PartitionRecoverRequest` (43) where applicable.
  `assignOrphans` distinguishes an initial assignment from
  `PARTITION_LOST` for previously assigned data. Restoring entry data
  alone does not establish that an in-memory request result survived.

## What can be replayed?

[PartitionedCache.registerSingleResult](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) records a result under
the request SUID, partition and binary key. On a repeat,
`postPriorResult` checks this state **before** pinning and writing.
`ResultInfo.extractResults` returns a map so a previous null value is
distinguishable from a missing result. Keep that distinction when
changing the response path.

| Path | Evidence to look for |
| --- | --- |
| Immediate backup | `prepareBackupSingleRequest` includes the context and compressed result. `onBackupSingleRequest` reconstructs and registers the result. An asynchronous reply can precede backup completion. |
| Live transfer | `collectPendingResults` and `mergeTransferredResults` carry outstanding results to the receiver. |
| Scheduled backup | `onSendBackups` sends data in `BackupAllRequest` (53) without request results or event replay state. Compare the [transfer and crash runs](../examples/put-trace.md#compare-scheduled-backup-with-transfer) for [type 53](../reference/behavior.md#scheduled-backup). |
| Cleanup | `getResultInfo` discards results older than the requester's oldest pending SUID. `onNotifyServiceLeft` drops results for a departed requester. |

A new application call registers a new request. Retrying `put` after an
ambiguous timeout can overwrite a later writer, return a different old
value, reset expiry or fire another event. If retries must survive a new
call, design an application-level check such as an operation ID recorded
atomically with the update. Avoid inferring exactly-once execution from
a successful read of the intended value.

## Locate the wait

| Last observation | Next check |
| --- | --- |
| Caller in `Grid.poll` | Inspect the attempt's remaining member and the primary's entry lock, result and [backup completion counter](single-key-put.md#what-releases-the-response). |
| `Request timed-out due to a redistribution delay` | In `BinaryMap.waitForPartitionRedistribution` compare the rejected owner and the current primary. Check outstanding transfers and assignment changes. |
| No destination or policy rejection | Check `getOwnershipEnabledMembers()`, `checkQuorum` and cache destruction. A service member can run without storage. |
| Repeated mutation after failover | Compare SUIDs first, then poll IDs. For the same SUID, check the prior result on both owners and which backup mode was active. |

Use [the public partitioned service API](../../../coherence-core/src/main/java/com/tangosol/net/PartitionedService.java)
to capture `getKeyOwner`, `getPartitionOwner` and `getBackupOwner` with
member identities and timestamps. These observations can change between calls.

## Before changing retry behavior

- [Run the transfer and failover exercise](../examples/put-trace.md).
  Check old values and event delivery as well as the final cache value.
- Compare [DistributionThrashTests.testThrashing](../../../test/functional/partition/src/main/java/partition/DistributionThrashTests.java)
  for contents during churn and [ScheduledBackupTests](../../../test/functional/partition/src/main/java/partition/ScheduledBackupTests.java)
  for delayed backup and transfer. [Coh10400RegressionTests.testPut](../../../test/functional/partition/src/main/java/partition/Coh10400RegressionTests.java)
  checks for a policy exception with no storage.
- [Drop the successful reply](../examples/put-trace.md#drop-the-reply-after-apply).
  Compare transfer with abrupt promotion. Check the SUID and new poll,
  saved result, index and event count for both present and absent keys.
- Keep the original deadline across attempts. Check old and new members
  together before changing transfer fragments, result encoding or cleanup.

[Single-key put](single-key-put.md) · [Internals guide](../README.md)
