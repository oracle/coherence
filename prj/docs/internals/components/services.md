<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Service hierarchy and lifecycle

A Coherence service can have a live daemon thread and enter `SERVICE_STARTED` while it is still joining its peers. To trace startup, follow the caller into `start()`, switch to the service thread at `onEnter()`, and follow the service-specific path to `setAcceptingClients(true)`. [Service.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Service.java) · [Grid.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java)

## Class hierarchy

This diagram shows the main service families in Community Edition. The solid arrows point from each superclass to its subclasses. The dotted arrow shows the service's worker-pool collaborator.

```mermaid
flowchart LR
    Daemon --> QueueProcessor --> Service
    Service -. uses .-> DaemonPool
    Service --> Grid
    Service --> Peer
    Grid --> CS["ClusterService"]
    CS --> CCS["Cluster.ClusterService"]
    Grid --> TS["TransportService"]
    TS --> CTS["Cluster.TransportService"]
    Grid --> ProxyService
    Grid --> InvocationService
    Grid --> SimpleCache
    Grid --> ReplicatedCache --> Optimistic
    Grid --> PartitionedService --> PartitionedCache --> PagedTopic
    Peer --> Acceptor
    Peer --> Initiator --> TcpInitiator
    Acceptor --> TcpAcceptor
    TcpAcceptor --> NST["NameService.TcpAcceptor"]
    Acceptor --> HttpAcceptor
    Acceptor --> GrpcAcceptor
    Acceptor --> MemcachedAcceptor
```

`Daemon` owns the thread and its execution loop. `QueueProcessor` adds a queue and uses it as the notifier that wakes the daemon. The internal `Service` component adds lifecycle state, client admission, service listeners, and worker-pool configuration. Its two branches are `Grid`, which manages membership and messaging for a clustered service, and `Peer`, which manages connections and channels. [Daemon.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/Daemon.java) · [QueueProcessor.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/QueueProcessor.java) · [Grid.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java) · [Peer.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java)

- `ClusterService` handles cluster membership and coordinates service joins. The cluster instantiates its nested `Cluster.ClusterService` specialization. The abstract `TransportService` hosts a message bus that other grid services can share. Its implementation is `Cluster.TransportService`. [ClusterService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java) · [TransportService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportService.java) · [Cluster.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java)
- `PartitionedService` manages partition ownership and distribution. `PartitionedCache` extends it and implements the distributed cache service. `PagedTopic` extends `PartitionedCache` and implements the paged-topic service. [PartitionedService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java) · [PartitionedCache.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java) · [PagedTopic.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java)
- `ReplicatedCache` supplies the replicated cache service. Its subclass `Optimistic` implements the configured `OptimisticCache` type. `SimpleCache` extends `Grid` directly and replicates resources using a thread-safe resource map without concurrency control for replication. [ReplicatedCache.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java) · [Optimistic.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/replicatedCache/Optimistic.java) · [SimpleCache.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) · [Operational configuration](../../../coherence-core/src/main/resources/tangosol-coherence.xml)
- `InvocationService` executes invocable tasks. `ProxyService` starts its connection acceptor inside `onServiceStarting()`. Follow that acceptor into the `Peer` branch, where `Acceptor` has TCP, HTTP, gRPC, and memcached implementations and `Initiator` has `TcpInitiator`. The name service supplies its own `NameService.TcpAcceptor` specialization. [InvocationService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java) · [ProxyService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ProxyService.java) · [Acceptor.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java) · [Initiator.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java) · [NameService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/NameService.java)

## Threading and dispatch

The daemon thread calls `onEnter()`, then cycles through `onWait()`, periodic `onInterval()`, and `onNotify()`. In a grid service, `Grid.onNotify()` drains up to 512 messages per pass so that periodic work gets a chance to run. `Grid.onMessage()` validates the message before invoking its `onReceived()` handler. During startup, `processDeferredQueue()` can defer non-internal messages until the service accepts requests from other members. [Messaging](../concepts/messaging.md)

Services can hand off selected tasks to their `DaemonPool`. The base pool can run work on the submitting thread if the pool has yet to start, so a call to `add()` alone gives no guarantee of a thread switch. The separate `Service.EventDispatcher` delivers queued events to asynchronous listeners. `Service.isServiceThread(true)` includes both the service thread and the event-dispatcher thread, so compare the current thread with `getThread()` when a handler specifically requires the service loop. [DaemonPool.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/DaemonPool.java) · [Service.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Service.java)

A `Peer` service follows the same daemon loop with a different queue payload. In `Peer.onEnter()`, it opens its internal connection and sends `Peer.MessageFactory.NotifyStartup` on the internal channel. Its startup hook starts the worker pool when configured and then admits local client threads. On a member that hosts a proxy, the proxy service and its acceptor each run their own service loop. [Peer.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java)

## Startup and shutdown

1. **Configure and launch.** `Service.setDependencies()` clones and validates its input and invokes `onDependencies()`. It accepts dependencies once, during `SERVICE_INITIAL`. For an ordinary grid service, `Grid.start()` registers the service to obtain an ID before starting the daemon. On the daemon thread, `Grid.onEnter()` prepares transport and action policy, sets `SERVICE_STARTING`, and posts `Grid.NotifyStartup`. Subclasses that need initialization during `SERVICE_INITIAL` do it before calling `Grid.onEnter()`.
2. **Join and admit requests.** `Grid.NotifyStartup.onReceived()` sets `SERVICE_STARTED`. `Grid.onServiceState()` then runs `ClusterService.doServiceJoining()` for ordinary grid services and starts the welcome exchange for a member joining an existing service. `Grid.onServiceStarted()` validates the service configuration before allowing traffic. `isAcceptingOthers()` tracks admission of requests from other members, and `isAcceptingClients()` tracks admission of local client threads. `PartitionedService.finalizeStartup()` establishes peer admission after validating member and partition configuration, then `onFinalizeStartup()` opens client admission. `Service.setAcceptingClients()` wakes the caller waiting in `Service.start()`. [Service join](../protocols/service-join.md)
3. **Stop and clean up.** A normal `Grid.shutdown()` sends `Grid.NotifyShutdown` to the service thread. The [base handler](../reference/behavior.md#grid-shutdown) advances the state to `SERVICE_STOPPING` and calls `stop()`. [ClusterService](../reference/behavior.md#cluster-service-shutdown) announces departure first. [PartitionedService](../reference/behavior.md#partitioned-service-shutdown) can keep running while it sheds ownership. On exit the service stops the worker pool, publishes `SERVICE_STOPPED`, and shuts down the event dispatcher. At `SERVICE_STOPPED`, `Grid.onServiceState()` closes outstanding polls and calls `ClusterService.doServiceLeft()` to deregister the service. State changes advance monotonically within a component instance. When a wrapper restarts a service, `SafeService.restartService()` creates a new instance. [SafeService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeService.java)

If a managed server has yet to send the shutdown request to its services,
[check the member drain](bootstrap.md#trace-a-managed-shutdown). A failed
attempt can leave storage serving data while the container waits.

Keep the state checks at the layer that owns them. `Daemon.start()` waits for the thread to finish `onEnter()` and enter its loop. The startup timeout checked by `Service.start()` applies to the subsequent wait for client admission. `Service.isRunning()` combines `isAcceptingClients()` with the daemon's exit flag. Cache operations can have additional prerequisites. The partitioned cache's `BinaryMap.isReady()` also checks that the map is active, that partition zero has an owner, and that there is an ownership senior. [Daemon.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/Daemon.java) · [BinaryMap.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java)

When adding startup work, put it before the hook that opens client admission. For example, `SimpleCache.onServiceStarted()` initializes its backing-map manager before calling the superclass hook. Preserve each service's shutdown ordering as well. The base `onServiceStopping()` clears client admission, and `PartitionedService.onServiceStopping()` keeps it open until later in shutdown. [SimpleCache.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java) · [PartitionedService.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java)

## Debugging a service

If the service accepts clients and the backlog keeps growing,
[trace the workers](workers.md). Compare a running task with a queued
task that needs the same key. If the service instance changed, check
[listener registration after restart](../protocols/member-restart.md).

- **Startup appears stuck.** Check `getServiceStateName()`, `isAcceptingClients()`, and, for a grid service, `isAcceptingOthers()`. Trace a started service with closed client admission through the welcome path or startup finalization. A daemon failure during `onEnter()` is recorded in `getStartException()`. `Grid.onStartupTimeout()` throws a `RequestTimeoutException` when startup exceeds the configured timeout.
- **Work builds up.** Find the service thread by its decorated name and inspect its stack alongside the worker and event-dispatcher stacks. In the Service MBean, `TaskBacklog` includes pending worker tasks and the grid service queue. `EventBacklog` counts queued asynchronous events, and `RequestPendingCount` counts outstanding polls. [ServiceMBean.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/manageable/modelAdapter/ServiceMBean.java) · [ServiceModel.java](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/localModel/ServiceModel.java)
- **Read the regression tests.** `ServiceTests.testRestartOnEventDispatcher()` stops a cache's underlying service and checks that a map listener can use that cache after restart. `DaemonPoolComponentTest.testResizeWithAssociatedBacklog()` checks the order of associated work while the pool resizes. [ServiceTests.java](../../../test/functional/net/src/main/java/net/ServiceTests.java) · [DaemonPoolComponentTest.java](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/DaemonPoolComponentTest.java)

[Internals guide](../README.md)
