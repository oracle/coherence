<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Observe admission and client negotiation

When startup stalls, first identify the peer that owes a reply. A joining
member polls the cluster senior. An Extend client negotiates a protocol
with the proxy and sends requests on a channel. Use separate processes to
see where each wait ends.

Run [run_peers.py](run_peers.py) from `prj/` with Python 3.9 or later,
JDK 25 on `PATH` and `jar` set to the [built 27.1 JAR](put-trace.md#run-the-example).
Each run starts a new loopback cluster, compiles its own peers and stops
only the processes it started. The script groups output by process.

## Lose the senior during a join

```sh
python3 docs/internals/examples/run_peers.py senior "$jar"
```

[AdmissionTrace.java](AdmissionTrace.java) starts storage members A and B.
C joins the cluster and waits before accessing the cache. The runner
checks the member IDs in this fresh cluster. It pauses A's cache service
thread with a local message, leaving its ClusterService free to record
C's request. Once A sees C joining and C has an open
[ServiceJoinRequest poll](../protocols/service-join.md#follow-a-retry-after-the-senior-leaves)
to A, the runner kills A.

Look for these lines from C. Poll numbers vary.

```text
PENDING 7 to 1
PENDING 9 to 2
UP C PartitionedCache cluster=2 service=2
RECOVERED
```

The new poll targets B. C sees B as both seniors and reads back its
own write. If the observer misses a short poll, or the pause expires,
the trace is inconclusive. If both polls appear but the cache stays
unavailable, inspect welcome processing and the service's client gate.
This check does not count endpoint registrations or pending joins on B.

## Compare negotiated cache versions

Export `JAVA21_HOME` for the older clients. The launcher checks that the
Java executable matches this installation. Supply local CE artifacts for
22.06.8 and 24.09. The example uses the
[server](../../../test/functional/extend/src/main/resources/server-cache-config-simple.xml)
and [client](../../../test/functional/extend/src/main/resources/client-cache-config-simple.xml)
configurations in this checkout.

```sh
export JAVA21_HOME
repo="$HOME/.m2/repository/com/oracle/coherence/ce/coherence"
python3 docs/internals/examples/run_peers.py versions "$jar" \
    "$JAVA21_HOME/bin/java" "$repo/22.06.8/coherence-22.06.8.jar" \
    "$repo/24.09/coherence-24.09.jar"
```

[ClientVersionTrace.java](ClientVersionTrace.java) starts one 27.1 proxy
with storage. Each client opens the same cache, reads the factory version
from the cache channel, puts its label at `sky` and reads it back.

| Client in run order | JDK | NamedCache factory | Put returned | Read returned |
| --- | ---: | ---: | --- | --- |
| 22.06.8 | 21 | 11 | `null` | `22.06.8` |
| 24.09 | 21 | 11 | `22.06.8` | `24.09` |
| 27.1 | 25 | 13 | `24.09` | `27.1` |

A client that fails in `getSubject` before connecting has supplied no
negotiation evidence. Check its JDK first. For a different factory,
inspect [the handshake](../protocols/extend.md#find-and-open-the-proxy-connection).
For a different result, check the cache name and the
[response codec](../reference/behavior.md#cache-service-and-cache-results).
This run exercises successful puts and gets. It leaves tracing, rejection
and redirect for separate checks.

[Internals guide](../README.md)
