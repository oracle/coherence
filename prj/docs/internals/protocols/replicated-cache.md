<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a replicated cache update

A client writes `green`. Another member still sees `blue`. First check
the cache scheme. In a [partitioned cache](single-key-put.md) you would
look for a partition owner. In a replicated cache, find the **issuer
of the lease for this resource** and compare the versions on both
members. Every participating cache member can have a local copy.

## Check whether the reader has joined

After [service admission](service-join.md),
[ReplicatedCache.onServiceStarted](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) initializes the backing-map
manager when present, opens peer admission and calls `requestCacheUpdate`.
It targets other members already in `MEMBER_JOINED`. Including peers
still waiting for welcome responses can deadlock startup.

With no eligible peers the member admits clients immediately. Otherwise
it sends `CacheUpdateRequest` (44). Peers supply state using
`CacheUpdate` (43). Inspect `getUpdatingMemberSet()` and
`CacheUpdateRequest.Poll.onCompletion`. While the service remains
started, a departure can force another update round before the service
calls `setAcceptingClients(true)`.

## Follow an existing lease

The [ReplicatedCache registry](../reference/grid-messages.md#replicatedcache)
assigns type 42 to `LeaseUpdateRequest`. This is a third meaning for
the [number seen during service join](../reference/message-types.md#what-does-type-42-mean).

```mermaid
sequenceDiagram
    participant A as Applicant
    participant I as Lease issuer
    participant R as Other replica
    A->>I: LeaseUpdateRequest 42
    I->>I: Validate lease and update resource
    I-->>R: Post LeaseUpdate 41
    I-->>A: Post correlated LeaseUpdate 41
    A->>A: Complete request poll
```

1. [CacheHandler.put](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/CacheHandler.java) calls
   `ReplicatedCache.updateResource`. Check the catalog lease for the
   cache and the key's own lease. For an unissued key, the configured
   mobile-issuer path can issue locally. Otherwise follow `requestIssue`,
   `LeaseIssueRequest` (34) and `LeaseIssue` (33).
2. For an available lease, the caller looks up its issuer and reads the
   cached old value if requested. `requestUpdate` targets that issuer.
   With multiple members it serializes the value on the caller's
   thread before polling. A serialization failure can occur before any
   peer sees the request.
3. `onLeaseUpdateRequest` validates the current lease. If locked, it
   checks the holder as well as the issuer. `performUpdate` increments
   the resource version and calls `CacheHandler.onLeaseUpdate`.
   A rejected request can receive current lease information through
   `notifyLease`. Inspect the response type as well as poll completion.
4. On acceptance, the issuer posts `LeaseUpdate` (41) to other peers,
   excluding the applicant, then uses `notifyLease` to correlate a
   separate update to the applicant's poll. The applicant does not
   collect an acknowledgment from every replica.

## Diagnose a stale or rejected update

| Observation | Check next |
| --- | --- |
| A replica logs `Rejected update` | Compare cache index, resource key, issuer, holder, lease version, resource version and effective time. `CacheHandler.onLeaseUpdate` rejects an incoming lease that does not compare newer. |
| The issuer logs `Rejecting update` | Inspect the sender and current holder in `onLeaseUpdateRequest`. Compare both versions with those on the applicant. |
| The issuer left during a write | `requestUpdate` checks the poll's left members. `updateResource` can look up the issuer again. On survivors follow `onNotifyServiceLeft` into `CacheHandler.onFarewell` and pending lock evaluation. |
| The caller gets `ConcurrentModificationException` | Check whether a different member or thread owns the lock. `CacheHandler.put` retries this exception with bounded backoff. |

Use [Lease.compareTo](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Lease.java) for version ordering. It compares
lease versions first, then resource versions, then effective time for
ties. The version counters wrap. Ordinary integer ordering can give the
wrong result near the wrap point.

## Trace an issuer departure

Member 3 issued leases for two keys. Member 2 holds a lock on one.
When 3 leaves, do both keys get the same issuer?

Run [LeaseDepartureTrace](../examples/LeaseDepartureTrace.java) from
the repository root with JDK 25 and `JAR` set to the Coherence JAR
from this checkout. The example supplies the surviving membership and
a fixed clock to the internal handlers. It starts no services.

```sh
java -cp "$JAR" prj/docs/internals/examples/LeaseDepartureTrace.java
```

```text
free issuer=1 holder=0
held issuer=2 holder=2
held issuer=1 holder=0
```

1. `CacheHandler.onFarewell` visits the leases. `Lease.validate`
   clears the departed issuer. Both resources still exist.
2. The unlocked key goes to member 1, the oldest survivor. Member 2
   still holds an unexpired lock, so `validateLease` makes 2 its issuer.
3. Remove member 2 and run the handler again. Validation clears the
   missing holder and issuer. Member 1 now issues both leases.

For a request already in flight, also inspect the [lock poll](../reference/behavior.md#acquire-or-release-a-lease)
or [mutation result](../reference/behavior.md#apply-a-replica-mutation).
The example exercises reassignment only. It cannot tell you whether a
departed issuer applied the last write before losing its reply.

## Distinguish the other cache services

[Optimistic.CacheHandler](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java)
routes a put to `updateResourceOptimistically`, which sets the local
member as issuer. Its `clear` uses `LeaseRemoveAll` (129). Check the
[Optimistic registry](../reference/grid-messages.md#optimistic) before
assuming a replicated-cache lock or issuer path.

[SimpleCache](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) is a separate Grid branch.
Its child declarations collide with inherited Grid types in this
checkout. [The catalog](../reference/grid-messages.md#simplecache)
shows the rejected declarations above the active rows.

| ID | Active mapping | Rejected declaration |
| ---: | --- | --- |
| 1 | `Grid.Acknowledgement` | `SimpleCache.ResourceUpdate` |
| 2 | `SimpleCache.ResourceRemove` | `Grid.Response` |
| 3 | `Grid.PingRequest` | `SimpleCache.ResourceRemoveAll` |

[Grid.registerMessageType](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) logs a duplicate and skips the later
registration. Check `getMessageClass(name)` before trusting a call site
that constructs a message by name. Treat any renumbering as a protocol
change requiring compatibility review.

## Compare versions across wrap

A replica reports version 255 and the issuer sends 2. A plain integer
comparison would discard the newer update. Run
[LeaseWrapTrace](../examples/LeaseWrapTrace.java) with the
[management and lease script](../components/management.md#watch-a-model-owner-leave).
The first two lines should report that 2 sorts after 255 for the lease
and resource versions respectively.

The trace copies the versions at 255, increments one counter on the copy
and checks `Lease.compareTo` in both directions. It isolates the counters
used by the [lease update request](../reference/behavior.md#lease-update-request).
It leaves issuer departure and replica convergence untested.

## Before changing replication

- Start one member, write `blue`, then join a second member. Check
  both local copies before and after replacing it with `green`.
  A directed [invocation](invocation.md) on each member can sample its
  local cache. Allow for delivery time before classifying a stale copy.
- Repeat with an issuer departure and a lock held elsewhere. Confirm
  lease cleanup and check the old value returned to the caller.
- Preserve the lease comparison, expiry and payload order. Exercise
  version wrap and mixed-version peers. [ReplicatedCacheDependenciesTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/internal/net/service/grid/ReplicatedCacheDependenciesTest.java)
  checks settings and cloning. It does not exercise replication over
  the network.

[Internals guide](../README.md) · [Grid catalog](../reference/grid-messages.md)
