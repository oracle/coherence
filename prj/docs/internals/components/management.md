<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Investigate a stale service MBean

A cache request is waiting. A dashboard shows zero pending requests on
the service. Before changing a timeout, establish which member issued the
request, which member supplied the metric and when the management server
refreshed its copy. If a matching log line is missing, trace the
[record through the logger](#check-for-missing-log-records) on the
member that should have emitted it.

## Find the member and the measurement

Query the service MBeans with `type=Service,*` through the cluster's
[MBeanServerProxy]. Record the returned object name, including the
service name, `nodeId` and any scope or tenant information. Read
`RequestPendingCount` and `TaskBacklog` for that same object. Repeat
on the requesting member and the storage member.

[ServiceModel] obtains these measurements in different ways.

| Attribute | Source | What to investigate |
| --- | --- | --- |
| `RequestPendingCount` | Nonempty slots in the issuing Grid service's poll array. The getter returns −1 if it cannot obtain the array. | Find the [poll](../concepts/messaging.md) on the sender. A receiver doing work for a peer can have zero polls of its own. |
| `TaskBacklog` | The started daemon pool's backlog plus the size of the Grid service queue, where available. | Inspect both the [service thread](services.md) and [worker queues](workers.md). A task already running can be absent from both queues. |

The poll scan can race with completion. Even a fresh sample can miss a
short-lived request. For a [single-key put](../protocols/single-key-put.md),
record the request identity as well as the current owner.

## Trace registration and lookup

The `createGateway` method in [Gateway] selects the management role from the configured
mode and remote management setting. A member can publish its own models
for another member to manage without hosting the cluster's MBean server.
Check the actual gateway after startup. A dynamic gateway can redirect
to a local one.

For a clustered cache service, follow one name from the owner to the
managing member.

1. **Starting caller.** [`SafeService.ensureRunningService`][SafeService] calls
   `register` after starting or replacing the service. It gives the
   registry the safe handle and the global name for `type=Service,name=…`.
   This path excludes the cluster service and Extend remote services.
   `Gateway.register` applies the name filter before creating the model.
2. **Owner.** [`Local.registerLocalModel`][Local] registers an MBean in the
   local server and forwards to a remote gateway if present. For a global
   name, follow [`Remote.registerLocalModel`][Remote] to
   [`Connector.registerModel`][Connector]. Check the connector's local registry
   before looking for traffic. A replacement of the same model type
   under the same node-specific name can update the registry and skip
   the send. The manager can still hold the previous snapshot.
3. **Management service.** Once the owner has announced itself,
   `sendRegister` sends a separate snapshot to each manager because the
   encoding can depend on the peer version. Look for `registerAll` during
   the handshake. The [one-way invocation](../protocols/invocation.md)
   runs on the receiving `Management` service thread unless its daemon
   pool has started, in which case a worker runs the task.
4. **Manager.** `Connector.onRegister` resolves the sender ID in the
   management service's member set. If that lookup fails, it discards
   the registration. Otherwise it sets the snapshot and owner on a
   [RemoteModel] and calls `Local.registerModelMBean`. If the remote
   model exists but the name is missing from JMX, check for
   `Failed to register MBean` here.

```mermaid
sequenceDiagram
    participant C as Client
    participant M as Managing member
    participant O as Service member
    O->>M: InvocationMessage 35 with Register
    C->>M: Query service names
    M-->>C: Matching object names
    C->>M: Read RequestPendingCount through JMX
    alt Snapshot needs refresh under refresh-expired
        M->>O: InvocationRequest 33 with RemoteModel
        O-->>M: InvocationResponse 34 with snapshot
    end
    M-->>C: Attribute from selected snapshot
```

The diagram follows an ordinary JMX read on the managing member.
`Local.queryNames` asks its MBean server which names match.
`Local.getAttribute` validates the read and asks the server for the
attribute. A matching name alone says nothing about snapshot age.

A caller using the [remote gateway][Remote] can take another path.

1. `Remote.getAttribute` first looks for a local model. A miss can send
   `Connector.InvokeRemote` to a managing member. The task's
   `ACTION_GET` (0) and `ACTION_QUERY` (4) are action codes inside the
   [invocation exchange](../reference/grid-messages.md#invocationservice).
2. `Connector.chooseRemoteServer` checks compatibility with 12.2.1.1.0 for
   a name query. An empty server set produces `None of the nodes are managed`.
   In `sendProxyRequest`, a missing member key in the result map triggers
   another selection. A present key with a null value ends the loop.
3. If the managing service thread handles a forwarded get for a remote
   model, `onRemoteInvoke` installs a continuation. `RemoteModel.doGet`
   uses the named remote invocation path. The observer resumes the call
   with the invocation result. This avoids blocking the service thread
   while it needs to process the reply.

### Determine where a name query runs

First identify the proxy returned to the caller. An explicit `local()`
view and the managing member's [Local] gateway use different name sets.

| Entry point | Where the query runs |
| --- | --- |
| `Local.queryNames` | The managing member's MBean server matches names and applies the query filter. It can include models from other members. |
| `Remote.queryNames` | The `ObjectName` overload passes the canonical string or null to the string overload. `isLocalPattern` selects a local scan or delegation through the connector. |
| `local().queryNames` on either gateway | Both overloads go directly to [Gateway] and inspect the local models on the calling thread. |

For example, with local member 7, `type=Node,nodeId=7,*` qualifies for
the [Remote] shortcut. It has an empty domain, a property-list wildcard
and an exact local `nodeId` property. A domain such as `Coherence:`,
another node ID, text inside a quoted value or a wildcard only in
`type=N*` cannot establish that match. A null pattern also takes the
delegated path on `Remote`. If no connector is available that path
returns an empty set.

For a local scan, `Gateway.queryLocalNames(String, Filter)` parses a
non-null pattern and calls `queryLocalNames(ObjectName, Filter)`
directly. With both arguments null it copies the local registry keys.
Otherwise it converts each candidate key to an `ObjectName`, applies
the pattern if present, then evaluates the optional filter on the
matching candidate. The result contains the original name strings.
A null pattern on the explicit local view still allows filtering.

[GatewayLocalQueryTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/net/management/GatewayLocalQueryTest.java)
uses a connector that echoes the requested pattern. Its six tests
distinguish the local results from delegation, including domain-qualified
names, both overloads, null patterns and per-candidate filtering.
Use a live managing member to check the remote server's returned names.

## Watch a model owner leave

[ManagementTrace](../examples/ManagementTrace.java) uses
`CacheFactory.ensureCluster()` to start just the cluster and its management
gateway. It needs no cache or application session. Run the
[script](../examples/boundaries.sh) from `prj/` with JDK 25, Bash, Python 3,
`uuidgen` and a [built JAR](../examples/put-trace.md#run-the-example).
It first checks [lease version wrap](../protocols/replicated-cache.md#compare-versions-across-wrap),
then launches three disposable JVMs on loopback.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
bash docs/internals/examples/boundaries.sh "$jar"
```

The manager uses `coherence.management=all`. The model owner and the
querying member use `none` with remote management enabled.

1. Filter `local().queryNames("type=Node,*", filter)` by the querying
   member's ID. Expect one name.
2. Ask the remote gateway for `Coherence:type=Node,nodeId=<owner>,*`.
   Wait for the manager to return one name before stopping the owner.
3. Repeat the delegated query until it returns no names. Check that the
   filtered local result is unchanged. The manager stays up throughout.

The script prints the log directory. If step 2 stalls, check which member
became manager and whether it registered the owner's model.

## Trace removal

Compare the same global name in the owner's registry, the manager's
remote models and its MBean server. Identify which event happened first.

- **Service shutdown.** On the calling thread, `SafeService.shutdown`
  calls `unregister` before cleanup. The separate `stop` method skips
  this explicit call. For a global name, `Connector.unregisterModel`
  removes the local entry and, if the service is running and announced,
  sends `Unregister` to known managers. On the receiver, `onUnregister`
  checks the owner against the sender for an exact name. A pattern
  ending in `,*` takes the separate bulk removal path.
- **Remote member departure.** The connector is a synchronous member
  listener on the `Management` service. Its `memberLeft` callback removes
  subscriptions and models owned by the departing member and unregisters
  their MBeans. This path can clean up without an `Unregister` message.
- **Local management service stops.** The local branch of `memberLeft`
  clears remote servers and models, stops the JMX connector server if
  present and drops the service reference. Expect a new handshake on
  restart. The local registry survives until the gateway resets.

## Check the snapshot

For a read without a continuation, `RemoteModel.doGet` calls
`Connector.ensureFreshSnapshot`. Compare `ExpiryDelay`, `RefreshPolicy`
and `RefreshTimeoutCount` on the managing member's [Management MBean].
Expiry controls when a snapshot needs attention. The wait for a refresh
has its own timeout.

| Policy | Behavior on the read path |
| --- | --- |
| `refresh-expired` | When a refresh is due, start a request and wait up to the attribute timeout for completion. |
| `refresh-ahead` | Follow the expired path and also schedule refreshes for other accessed models that need them. |
| `refresh-behind` | Start a refresh when needed and return the available snapshot without waiting for the new data. |
| `refresh-onquery` | Expect the query wrapper to initiate refreshes through `refreshRemoteModels`. The getter waits on the execution mutex. Check how [ManagementModel] detects the wrapper in `isRefreshOnQuery`. |

On the owner, `RemoteModel.run` looks up the named model in the connector's
local registry. A refresh has no method name. On the manager, the observer
passes a returned model to `setSnapshot`. During a burst of reads this
can put it in `SnapshotNext`. Once the active period ends, `getSnapshot`
can promote it. This keeps adjacent attribute reads together. A completed
refresh can therefore precede the reader's first view of the new value.

If a wait times out, inspect `acquireExecuteMutex` and the refresh timeout
counter. If the owner logs `Missing model` or the manager logs
`Missing result for`, compare registration and departure times before
assuming that the cache service failed.

## Check for missing log records

Start with one distinctive message and its severity. Compare the
[Node MBean][ClusterNodeModel] attributes `LoggingDestination`,
`LoggingLevel` and `LoggingLimit` with the running logger on that
member. These values describe the logger's configuration. A remote
read can be stale, and a destination can apply its own filters.

### Follow the record across threads

1. **Caller.** [Coherence.debugOutput] checks `isEnabled`. The
   [`Logger.log`][Logger] method checks again. If accepted on the
   normal path, `createMessage` captures the record, uptime and calling
   thread. The caller adds the message to the logger's queue. The
   thread shown in the default message format identifies the caller.
2. **Logger daemon.** `onNotify` removes the message and checks the
   level again. Lowering verbosity while the message waits can suppress
   it here. For a surviving record, follow `formatMessage` and
   `LogOutput.log` to the selected destination.
3. **Destination.** In `Logger.onDependencies`, match `coherence.log`
   from the [operational configuration][config] to the actual
   [LogOutput] instance. Check which stream, handler or appender
   received the record.

| Destination | Where to check the level and delivery |
| --- | --- |
| `stderr`, `stdout` or a file path | [Standard] inherits the Coherence level. Inspect the selected `PrintStream` in `configure` and the write and flush in `log`. |
| `jdk` | [Jdk] translates the severity and calls `isLoggable`. Check the named Java logger and its handlers. |
| `log4j2` | [Log4j2] maps the level and checks the Log4j logger. Inspect the effective configuration and appender filters. |
| `slf4j` | [SLF4J] checks the provider's enabled levels. For example, levels 5 and 6 both test `isDebugEnabled`. Check the provider bound to the application. |

For the last three destinations, verify the logger name set through
`coherence.log.logger`. A successful level check alone cannot establish
that a handler wrote the record.

### Separate two kinds of loss under load

- **Queue overflow on the caller.** In `Logger.setLimit`, the half
  threshold is the smaller of 4,000 and the character limit divided by
  256, rounded down. With the default limit of 1,048,576, overflow
  starts at 8,000 queued messages. `processOverflow` can lower the
  threshold for accepted log levels. While overflow persists at or above
  the full queue threshold, `log` can discard more verbose messages
  before enqueueing. Look for `The configured logger is stuck or too slow`.
  At the error threshold the caller can write directly to standard error.
- **Character limit on the daemon.** Each `onNotify` drain counts
  formatted text and stack traces. It writes the record that crosses
  the limit, then counts and discards subsequent enabled records in
  that drain. At an empty queue it attempts to log
  `Asynchronous logging character limit exceeded` with the discarded
  count. That warning also passes through the level check.

At shutdown, `Logger.shutdown` enqueues a zero-length marker for a
started daemon. A different calling thread waits up to one second
before closing the output. Check this boundary if only the tail of
the log is missing.

### Diagnose a failed destination

Use the built `jar` from the [cold restart instructions](../examples/recovery-trace.md#run-the-example)
and JDK 25. Run from `prj/` in a fresh JVM with a deliberately missing
parent directory. This probe calls the [public logging API][api] and
uses `CacheFactory.shutdown` to stop the process-wide logger. It needs
no cluster member.

```sh
out=$(mktemp -d)
cat > "$out/CheckLog.java" <<'JAVA'
import com.oracle.coherence.common.base.Logger;
import com.tangosol.net.CacheFactory;

class CheckLog
    {
    public static void main(String[] args)
        {
        Logger.info("phase8-probe");
        CacheFactory.shutdown();
        }
    }
JAVA
java -cp "$jar" -Dcoherence.cluster="log-probe-$(uuidgen)" \
    -Dcoherence.log="$out/no-parent/service.log" "$out/CheckLog.java" \
    > "$out/stdout" 2> "$out/stderr"
grep -F 'using System.out for log output instead' "$out/stderr"
grep -F 'phase8-probe' "$out/stdout"
```

[`Standard.configure`][Standard] reports the file failure on **standard
error** and redirects the INFO message to **standard output**. It leaves
the configured destination unchanged. On a running member the Node MBean
can therefore still report the original file path.

If creating or configuring an adapter throws, `Logger.onDependencies`
instead sets the destination to **standard error** and logs
`Error configuring logger`. A later exception that escapes the daemon's
write reaches `Logger.onException`, which prints `Logger:` and the stack
trace to standard error. Check the destination's own diagnostics for
failures it handles internally.

## Before changing management

- Check the management and HTTP startup combinations in [ManagementStartupModeTests].
  The `testJmxManagement` method in [BaseManagementInfoResourceTests] checks what the
  HTTP endpoint reports for its test configuration.
- Keep the exposed method and argument checks in [RemoteModelTest].
  Exercise both the direct JMX read and the forwarded service-thread get.
  In a two-member test, hold the owner's reply, read twice and release
  the reply. Check the next snapshot after the active period. Repeat
  with owner departure and check that the old registration disappears.
- In [JmxTests], `testRemoteEmitterMBean` registers a custom MBean on a
  second member, checks two notifications and waits for the name to
  disappear after that member stops. This exercises departure cleanup.
  Check explicit service shutdown separately. `testConfigureLogLevel`
  checks level changes across members.
- Compare `testLogLevel` in [LogLevelTests] with [JavaUtilLogLevelTests].
  The former checks initial filtering and the later INFO message. Its
  retry loop for FINEST has no final assertion on that message. The
  latter checks actual handler output after both Coherence and Java
  level changes. Exercise queue overflow and the drain limit separately.

[Internals guide](../README.md)

[api]: ../../../coherence-core/src/main/java/com/oracle/coherence/common/base/Logger.java
[SafeService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeService.java
[ClusterNodeModel]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/localModel/ClusterNodeModel.java
[config]: ../../../coherence-core/src/main/resources/tangosol-coherence.xml
[LogOutput]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/LogOutput.java
[Standard]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/logOutput/Standard.java
[Jdk]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/logOutput/Jdk.java
[Log4j2]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/logOutput/Log4j2.java
[SLF4J]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/logOutput/SLF4J.java
[JmxTests]: ../../../test/functional/jmx/src/main/java/jmx/JmxTests.java
[JavaUtilLogLevelTests]: ../../../test/functional/logging/src/main/java/logging/JavaUtilLogLevelTests.java
[MBeanServerProxy]: ../../../coherence-core/src/main/java/com/tangosol/net/management/MBeanServerProxy.java
[Gateway]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/Gateway.java
[Local]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/gateway/Local.java
[Remote]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/gateway/Remote.java
[Connector]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/Connector.java
[RemoteModel]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/RemoteModel.java
[ServiceModel]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/localModel/ServiceModel.java
[ManagementModel]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/management/model/localModel/ManagementModel.java
[Management MBean]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/manageable/modelAdapter/ManagementMBean.java
[Coherence.debugOutput]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/application/console/Coherence.java
[Logger]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/Logger.java
[ManagementStartupModeTests]: ../../../test/functional/management/src/main/java/management/ManagementStartupModeTests.java
[BaseManagementInfoResourceTests]: ../../../test/functional/management/src/main/java/management/BaseManagementInfoResourceTests.java
[RemoteModelTest]: ../../../test/unit/coherence-core-tests/src/test/java/com/tangosol/coherence/component/net/management/model/RemoteModelTest.java
[LogLevelTests]: ../../../test/functional/logging/src/main/java/logging/LogLevelTests.java
