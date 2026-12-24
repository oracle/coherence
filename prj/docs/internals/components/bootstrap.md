<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace startup from the application to a service

A thread dump shows two classes named `Coherence`. Which one owns the
future the application is waiting for? Start with the package and the
method on the stack.

| Entry point | What it controls |
| --- | --- |
| [com.tangosol.net.Coherence][api] | A named application instance, its configuration, sessions, lifecycle events and startup future. |
| [com.tangosol.net.CacheFactory][factory] | Static access to the runtime. Its `main` method launches the command console. |
| [component.application.console.Coherence][console] | The console and the static bridge that initializes the logger, cluster wrapper and management gateway. The bridge also runs in applications that never start the command loop. |

## Follow a cluster member

[`startAndWait()`][api] waits for the Coherence instance to finish
starting. When startup succeeds, the caller continues to `getSession()`
and `getMap("colors")`. The default wait is five minutes in this checkout.
If it expires, the method throws `InterruptedException` and the caller
skips the map operations. To wait for shutdown instead, a server can
call `coherence.whenClosed().join()` after startup.

Import [Coherence][api] and [NamedMap][map] from `com.tangosol.net`.
This example assumes a default session, a cache scheme matching `colors`
and available storage. The enclosing method can propagate
`InterruptedException`.

```java
try (var coherence = Coherence.clusterMember())
    {
    coherence.startAndWait();
    NamedMap<String, String> colors = coherence.getSession().getMap("colors");
    colors.put("sky", "blue");
    }
```

Startup covers the services configured to start automatically. A first
map lookup can still wait for a service that starts on demand. The
try-with-resources block closes the instance after the put. In a managed
application, use the supplied session and let its owner handle
[shutdown](#trace-a-managed-shutdown).

1. **Start the instance.** [Coherence.start][api] returns the same
   future during a start in progress. By default a daemon thread named
   `Coherence` or `Coherence:<name>` runs startup. `startOnCallingThread`
   runs the startup work inline. Follow `startInternal` through the system
   session, health registration and user configurations in descending
   [priority][configuration].
2. **Activate the session.** In `startSession`, check the enabled flag,
   mode and provider result. A provider can return an empty optional.
   The code logs `Skipping Session` and proceeds. For a
   [ConfigurableCacheFactorySession][session], `activate` dispatches session
   events. The instance stores that session before it finishes starting
   the underlying services.
3. **Start configured services.** In member mode, follow the inactive
   factory into [ExtensibleConfigurableCacheFactory.activate][eccf].
   It validates the cache configuration and calls `startServices` for
   auto-start schemes. A factory that is already active takes a separate
   reporting path. For a client, follow the selected remote scheme into
   [Extend](../protocols/extend.md) or [gRPC](../protocols/grpc.md).
4. **Complete the future.** The startup thread calls `waitForServiceStart`
   on the recorded servers, sets the started flag and completes the
   future before dispatching the instance's started event. A caller can
   wake up while a started listener still has work to do.
5. **Acquire a map.** The session's `getMap` delegates to `getCache`.
   Check the name, type assertion and class loader before assuming two
   lookups reuse a handle. On a miss, `ensureTypedCache` resolves the cache
   through the factory. A lazily started service can make the first
   lookup wait. Trace a [single-key put](../protocols/single-key-put.md)
   only after the handle exists.

## Distinguish a wrapper from a running member

```mermaid
sequenceDiagram
    participant App as Caller
    participant CF as CacheFactory
    participant C as Console component
    participant S as SafeCluster
    participant M as Cluster
    App->>CF: getCluster()
    CF->>C: getSafeCluster()
    C-->>App: SafeCluster via CacheFactory
    App->>CF: ensureCluster()
    CF->>S: Lock and check isRunning()
    opt Start required
        CF->>S: start()
        S->>M: Configure and start the internal cluster
        M-->>S: Cluster started
    end
    CF-->>App: Running member
```

[CacheFactory.getCluster][factory] calls the console's `getSafeCluster`
through a cached reflective method. During initial construction a
thread-local holds the wrapper while the logger, dependencies and
gateway initialize. Seeing that wrapper tells you little about membership.
`ensureCluster` takes the exclusive lock and starts the wrapper if needed.
In [SafeCluster][safe], trace `ensureRunningCluster` into `restartCluster`
and [cluster join](../protocols/cluster-join.md). A halted internal cluster
can prevent restart. Check the original halt before investigating discovery.

For a console process, `main` enters `run`. With no arguments it calls
`ensureCluster`. With an initial command it calls `getCluster` and then
processes the command. A thread at the prompt can therefore have a
different startup history from the application above.

## Locate a startup failure

| Last observation | Next check |
| --- | --- |
| `Coherence startup exceeded` | `startAndWait(Duration)` translates a timed wait into `InterruptedException`. Timing out does not cancel the startup future. Capture the startup thread and the original log before deciding whether to close the instance. |
| The future completed exceptionally | Inspect the cause from the startup thread. The failure path invokes `closeInternal`. Check the session provider and factory validation before looking for join traffic. |
| Startup completed, but `getSession(name)` throws | Compare the name and registered session map with enabled configurations and provider results. Check whether the application has closed the instance. |
| A service reports started but the map still waits | Separate [client admission](../protocols/service-join.md#locate-the-wait) from partition ownership. [Reproduce a wait in `getMap`](../examples/recovery-trace.md#observe-a-refusal-to-recover) with a missing store. Compare the issuing and storage members' [management samples](management.md). |

## Trace a managed shutdown

A member has timed out while draining, yet the process still serves
data. Check which call the thread is waiting for. In 27.01 and later,
the drain timeout limits a single attempt. A container that has
committed to stopping can wait indefinitely for recovery.

| Caller | What releases the wait |
| --- | --- |
| Application calling [`shutdown()`][api] | The method returns a stage for this attempt. Concurrent requests share the work. A failed drain fails the stage and leaves storage running. `close()` joins the same operation. |
| Container calling [`shutdownManaged()`][api] | The caller waits for shutdown and cleanup. After a failed drain, it waits for explicit recovery. Repeating the container notification does not restart the drain. |
| Server waiting on `whenClosed()` | The instance closes. This future stays pending after a failed drain. [`run()`][api] also waits for the shutdown owner to finish cleanup. |

1. **Find the owner.** Inspect `getConfiguration().getDrainTimeout()`.
   An empty result means ordinary shutdown. An explicit
   [`withDrainOnShutdown`][config] wins over
   `coherence.server.drain.timeout`. When draining is enabled,
   `buildForManagedServer` leaves shutdown to the container. In
   [CoherenceExtension][extension], CDI shutdown and the application
   scope notification used by Helidon MP both enter
   [CdiLifecycle.containerClosing][cdi]. Keep beans and session
   providers available while the member drains.
2. **Find the attempt.** [CoherenceLifecycle.shutdown][lifecycle] checks
   the timeout and shutdown hook settings of instances sharing a draining
   member. A conflict fails before storage closes. The lifecycle worker
   runs `finish`, waits for startup and checks the current member's drain.
   Record the member UUID, operation ID, attempt and status.
3. **Check the retry.** Correct the blocker. An authorized caller can
   issue another `shutdown()` or resume a retained, resumable drain from
   another thread. Without a retained operation, issue a new shutdown
   request. The worker checks the current drain and readiness again
   before closing the participating instances. The original failed
   stage stays failed. Never block a service thread waiting for recovery.

[CoherenceLifecycleTest][lifecycle-test] checks that a managed waiter
joins a failed attempt until explicit recovery. In
[ManagedShutdownTests][managed-test], a read still succeeds after the
timeout. Adding a survivor leaves the attempt number at one. Only an
explicit resume starts attempt two and lets the target JVM exit.
See [safe member drain](../../core/08_safe_member_drain.adoc) for the
configuration and recovery procedure.

## Before changing startup

Use [CoherenceTest][unit] to check the startup future and session start
and stop order with test doubles. Use [CoherenceBootstrapTests][functional]
for session availability and restart. A change to event ordering also
needs a listener that records the future's state inside the callback.
Keep the instance and session names, mode, configuration, class loader and
target release in a reproduction. Rerun the [transfer example](../examples/put-trace.md)
to check a complete member and cache path.

[api]: ../../../coherence-core/src/main/java/com/tangosol/net/Coherence.java
[config]: ../../../coherence-core/src/main/java/com/tangosol/net/CoherenceConfiguration.java
[lifecycle]: ../../../coherence-core/src/main/java/com/tangosol/internal/net/CoherenceLifecycle.java
[extension]: ../../../coherence-cdi/src/main/java/com/oracle/coherence/cdi/CoherenceExtension.java
[cdi]: ../../../coherence-cdi/src/main/java/com/oracle/coherence/cdi/CdiLifecycle.java
[lifecycle-test]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/CoherenceLifecycleTest.java
[managed-test]: ../../../test/functional/partition/src/main/java/partition/ManagedShutdownTests.java
[map]: ../../../coherence-core/src/main/java/com/tangosol/net/NamedMap.java
[configuration]: ../../../coherence-core/src/main/java/com/tangosol/net/SessionConfiguration.java
[factory]: ../../../coherence-core/src/main/java/com/tangosol/net/CacheFactory.java
[console]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/application/console/Coherence.java
[safe]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeCluster.java
[session]: ../../../coherence-core/src/main/java/com/tangosol/internal/net/ConfigurableCacheFactorySession.java
[eccf]: ../../../coherence-core/src/main/java/com/tangosol/net/ExtensibleConfigurableCacheFactory.java
[unit]: ../../../test/unit/coherence-tests/src/test/java/com/tangosol/net/CoherenceTest.java
[functional]: ../../../test/functional/bootstrap/src/main/java/bootstrap/CoherenceBootstrapTests.java

[Internals guide](../README.md) · [Service lifecycle](services.md)
