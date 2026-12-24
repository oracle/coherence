<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Follow a member through departure and restart

Member 7 has left. A later log shows member 7 joining a service, and
then a listener stops receiving events. **Which member did the log
identify, and which cache instance held the registration?** Record the
member UUID, service ID and service join time on both sides of the gap.

| What changed? | Where to look |
| --- | --- |
| The same numeric ID now has a different UUID. | Compare the old departure with the [current occupant](#replay-an-old-departure). |
| The UUID is unchanged, but the service join time changed. | The member stayed in the cluster while the service left and rejoined. Check [endpoint release](#follow-the-departure-on-a-survivor). |
| The application still holds the same cache reference. | Compare the [internal cache and listener registrations](#follow-a-listener-across-a-service-restart) before and after the first new operation. |

## Identify the membership view

[Member.equals][member] compares the UUID returned by `getUid32()`.
`getUuid()` exposes that same value. It incorporates the timestamp,
address, port and machine ID. The small integer returned by `getId()`,
also called the **mini-ID**, can be reused.

| Object in the debugger | What you can infer |
| --- | --- |
| [MemberSet][set] | The base implementation tests a bit indexed by mini-ID. Even `contains(oldMember)` can return true for a replacement. |
| [ActualMemberSet][actual] | `getMember(id)` gives the object for the slot. Compare its UUID with the one you recorded. |
| [MasterMemberSet][master] | ClusterService indexes live members by UUID and socket address and keeps a separate recycle set for recent departures. |
| [ServiceMemberSet][service-set] | Join times determine service seniority. Check state, version and endpoint in the cluster's [ServiceInfo][info] directory and in the running service's own set. They can change on different threads. |
| [DependentMemberSet][dependent] | `contains(id)` checks both this set and its base. `getMember(id)` delegates to the base alone. Resolving a member does not prove that the subset includes it. |

For a single recipient, [SingleMemberSet][single] stores a member object
and [LiteSingleMemberSet][lite] stores only its ID. Polls also use the
immutable [EmptyMemberSet][empty] before the first departure or reply.

### Can this object still control the local member?

Starting in 27.01, a [LocalMember](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/LocalMember.java)
can initiate a storage drain. Equal UUIDs alone cannot authorize that
operation. [MemberDrainCoordinator.isLocalMember](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/MemberDrainCoordinator.java)
checks that ClusterService is running and that `getThisMember()` returns
the **same object**. A copy can compare equal and still throw
`IllegalStateException` on `drain`. After restart, reacquire the local
member. Serialization carries the identity without the local controls.
[MemberDrainMemberTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/MemberDrainMemberTest.java)
checks a copied identity, a stopped service and three serialization paths.

## Follow the departure on a survivor

Start after the [liveness decision](liveness.md). A graceful departure can
send [`MemberLeaving` (35)](../reference/grid-messages.md#clusterservice)
first. A crash can skip that warning. On the **ClusterService thread**,
[ClusterService.removeMember][cs] removes the member from each affected
service directory entry before removing it from the master set. For a
remote member, `onServiceLeft` sends a local `NotifyServiceLeft` (−12)
to each affected running service that has installed its member set.

```mermaid
sequenceDiagram
    participant C as ClusterService
    participant G as Local Grid service
    participant B as Message bus
    C->>C: Remove peer from service directory
    C->>G: Queue NotifyServiceLeft
    C->>C: Retire member ID and notify local daemons
    G->>G: Look up the old endpoint
    opt Established bus connection
        G->>B: Request release
        B-->>G: Remaining inbound messages
        B-->>G: RELEASE
    end
    G->>G: Remove peer from service set
    G->>G: Update polls and process deferred actions
```

The two threads can run concurrently. A cluster departure log can appear
while a service still lists the peer.

- **Cluster cleanup.** `ClusterService.onMemberLeft` notifies
  [Cluster][cluster] and the TCP ring, then sends local `NotifyMemberLeft`
  (−6) messages. [PacketPublisher.onMemberLeft][publisher] redirects
  deferred packets for cleanup. [PacketReceiver.onMemberLeft][receiver]
  queues the departed member so the receiver thread runs `cleanup`.
- **Service cleanup.** [Grid.NotifyServiceLeft.onReceived][grid] proceeds
  immediately without a handler or endpoint. For an established connection,
  [MessageHandler.Connection.release][handler] saves a continuation until
  `onReleased` processes the end of the inbound stream. A connection that
  never became established can run the continuation immediately.
- **Completion.** On the service thread, `NotifyServiceLeft.proceed` calls
  `onNotifyServiceLeft`. The base implementation removes the peer, calls
  [Poll.onLeft][poll] through `closePolls`, updates the configuration map
  and skips the departure event for an aborted join. A poll can close
  when its last outstanding target leaves. See [ownership changes](ownership-change.md#when-the-primary-leaves)
  for the separate decision about where to retry. After the service's
  handler returns, `processServiceLeftActions` runs deferred work.

If the log says `has not finished processing service departure notification`,
inspect both checks in `Grid.NotifyServiceJoining.onReceived`. The old
member might still be in the service set, or the connection map might
still contain the endpoint a new process wants to use. Follow the
[transport](transport.md) and the [admission retry](service-join.md#follow-a-retry-after-the-senior-leaves)
before investigating the service action policy.

## Replay an old departure

[MasterMemberSet.remove][master] clears the live indexes and calls
`Member.setDead(true)`. The timestamp on the retired object now records
local safe time at death. Its cached UUID still identifies the original
join. [Cluster.configureDaemons][cluster] sets the recycle interval to
four times the publisher resend timeout. During [induction](cluster-join.md#assign-an-id-and-distribute-membership),
the senior skips a vacant ID if its recorded departure is too recent.

Follow two different checks in [ClusterService][cs].

1. **Cluster departure.** `MemberLeft.onReceived` (36) looks up each
   departed UUID. If it finds no live match, it can record a death for
   a vacant ID. `ensureMember` then ignores a delayed join for the same
   retired ID and UUID. If a new member already occupies that ID, the
   old departure leaves the new member in place.
2. **Service departure.** `ServiceLeft.onReceived` (45) looks up the
   member by mini-ID. Before removing it from the service directory, the
   handler compares the reported service join time with the current one.
   A stale nonzero time fails this check. **Zero bypasses the comparison.**
   Capture the actual field when diagnosing an unexpected removal.

Run [MemberLeftTrace.java](../examples/MemberLeftTrace.java) from the
configured `prj` directory with JDK 25 and this checkout's built JAR.
Use the same revision as your build.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/MemberLeftTrace.java
java -cp "$out:$jar" MemberLeftTrace
```

The example calls the handler in memory. It first delivers a departure
before the join. It then installs a replacement directly in slot 7 and
delivers the old departure again. Check both output lines.

```text
Late join ignored for the departed member
ID 7 is present. The new UUID survived the old departure.
```

No service starts. The example bypasses the timer, induction and wire
encoding. [MemberTest][member-test] checks equality after serialization.
[MemberSetTest][set-test] covers set operations and the version displayed
while a member joins.

## Follow a listener across a service restart

A remote peer leaving does not by itself replace your local cache. Use
[ServiceTests.testRestartOnEventDispatcher][restart] to isolate a local
restart. The [test configuration][config] maps both `foo` and `bar` to
`distributed-service`. Set breakpoints in [SafeNamedCache][cache] and
[SafeService][safe] on the test client.

1. **Register once.** The test adds a delete listener to `foo`. For
   this ordinary asynchronous listener, `addMapListener` keeps the
   application listener in `MapListenerSupport` and registers the safe
   cache itself on the underlying cache. A first delete causes the
   callback to write the old value to `bar`. A listener that implements
   `MapListenerSupport.SynchronousListener` takes a different branch
   and registers directly on the running cache.
2. **Stop the delegate.** The test stops the running service behind
   `bar`. The safe service remains eligible to restart. Calling
   `stop()` on the wrapper instead would leave it in `SERVICE_STOPPED`,
   where `ensureRunningService` rejects an implicit restart.
3. **Access the old handle.** On the test thread, `foo.remove(1)` needs
   a running cache. `ensureRunningNamedCache` rechecks under the lock,
   clears the inactive delegate and calls `restartNamedCache`. The safe
   service obtains and starts a replacement through `restartService`.
   Watch `registerListeners` restore each filter and key on the new
   cache, including the minimum versions and whether lite events suffice.
4. **Check the callback.** `translateMapEvent` accepts an event only
   when its source is the current internal cache. It substitutes the safe
   handle as the event source and dispatches through listener support.
   On the event dispatcher, the delete handler now uses the existing
   `bar` handle. The test requires the put to return successfully. It
   does not count duplicates or check for events during the outage.

The first operation matters. [Service.isServiceThread(false)][service]
includes the dispatcher and pool threads. `ensureRunningNamedCache`
guards against restarting a stopped service from its own thread. Here
the caller has already restarted the service when the callback needs
the second cache. Released or destroyed handles reject reactivation.
For the asynchronous API, [SafeAsyncNamedCacheTest][async] checks both
delegate replacements after a simulated failed restart.

If the local member has to rejoin the cluster in the same JVM, check
[SafeCluster.ensureRunningCluster][safe-cluster] and its restart flag.
Follow `Cluster.stop` through daemon and transport shutdown to
`STATE_EXITED`. On a new internal cluster, `Cluster.onStart` binds the
sockets and starts the daemons before `STATE_JOINING`.
`startSystemServices` starts ClusterService and then the optional
TransportService before `STATE_RUNNING`. A fresh JVM must recreate its
application listeners. The safe wrapper and its registrations lived in
the previous process.

[Internals guide](../README.md) · [Cluster join](cluster-join.md) · [Service join](service-join.md)

[member]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Member.java
[set]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MemberSet.java
[actual]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/ActualMemberSet.java
[master]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/actualMemberSet/serviceMemberSet/MasterMemberSet.java
[service-set]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/actualMemberSet/ServiceMemberSet.java
[info]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/ServiceInfo.java
[dependent]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/DependentMemberSet.java
[single]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/SingleMemberSet.java
[lite]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/LiteSingleMemberSet.java
[empty]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/memberSet/EmptyMemberSet.java
[cs]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java
[cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java
[publisher]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketPublisher.java
[receiver]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/packetProcessor/PacketReceiver.java
[grid]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java
[handler]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/MessageHandler.java
[poll]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Poll.java
[cache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeNamedCache.java
[safe]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeService.java
[service]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Service.java
[safe-cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeCluster.java
[member-test]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/MemberTest.java
[set-test]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/MemberSetTest.java
[async]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/SafeAsyncNamedCacheTest.java
[restart]: ../../../test/functional/net/src/main/java/net/ServiceTests.java
[config]: ../../../test/functional/net/src/main/resources/coherence-cache-config.xml
