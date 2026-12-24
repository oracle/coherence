<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Observe a join and a change of senior

[JoinTrace.java](JoinTrace.java) starts two storage members in separate
JVMs on loopback. The first waits for the second to confirm its view
through a map write. It then shuts down normally. The survivor checks
the two membership lists and the two seniors independently.

## Run in a disposable cluster

Use a fresh JVM, the default thin profile and the Coherence JAR built
from this checkout. The example disables proxy and topic auto-start, selects a unique
cluster name and uses an available loopback port. It needs permission to start a child JVM and
bind local sockets. From `prj/`, use the same revision you built with
[these commands](../reference/catalog.md#check-or-regenerate-the-catalog).
The commands below were tested with JDK 25 and a POSIX shell.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/JoinTrace.java
java -cp "$out:$jar" JoinTrace
```

Expect loopback warnings. The two middle lines can appear in either order.

```text
first sees 1 in cluster and PartitionedCache, senior of both is first
first sees 2 in cluster and PartitionedCache, senior of both is first
second sees 2 in cluster and PartitionedCache, senior of both is first
second sees 1 in cluster and PartitionedCache, senior of both is second
```

## Read the evidence

- **Only the first line appears.** Check the child's startup log, cluster
  name and address. Compare [Cluster.getMemberSet](../../../coherence-core/src/main/java/com/tangosol/net/Cluster.java)
  with [ServiceInfo.getServiceMembers](../../../coherence-core/src/main/java/com/tangosol/net/ServiceInfo.java).
  If the cluster lists both members, move from [discovery](../protocols/cluster-join.md)
  to [service admission](../protocols/service-join.md#locate-the-wait).
- **Both middle lines appear.** Both members observed the same senior for
  both roles. The second member must also write `ready` and the first
  must read it. Check cache ownership if that handshake stalls.
- **The last line appears.** The surviving member observed both lists
  shrink and both senior roles change. A cluster member without this
  service could have made the two seniors differ.

The reads of these views are separate samples. The example waits for
agreement after a successful join. To test a departure *during* admission,
pause the joining exchange at the [senior retry point](../protocols/service-join.md#follow-a-retry-after-the-senior-leaves)
and inspect pending joins on the survivors. For abrupt primary loss use
the [put example](put-trace.md).

[Bootstrap](../components/bootstrap.md) · [Internals guide](../README.md)
