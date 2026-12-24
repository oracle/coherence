<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Find a message and its handler

Start with the boundary where you observed the number. A remote cache
operation can cross several of these boundaries before it returns.

| Observation | Lookup key | Reference | JSON |
| --- | --- | --- | --- |
| Member service dispatch | Concrete Grid service and signed type | [Grid messages](grid-messages.md) | [Services](grid-messages.json) |
| TCP Extend channel | Protocol, negotiated version, receiving peer and type | [Extend messages](extend-messages.md) | [Factories](extend-messages.json) |
| gRPC client or proxy | RPC path, stream protocol and enum, or enclosing protobuf message and field tag | [gRPC messages](grpc-messages.md) | [Descriptors](grpc-messages.json) |
| Datagram or bus | Packet type, or transport protocol and negotiated frame version | [Transport formats](transport-formats.md) | [Formats](transport-formats.json) |

Once you have a name, use the [Grid](grid-operations.md) or
[Extend](extend-operations.md) operation guide for its purpose and the
next check. The catalog tests compare the names in the first column of
each guide with all active registry names. Check each service override
and negotiated version separately when changing behavior.

For a source-backed explanation and its test limits, use the
[behavior index](behavior.md). A mapping can have a purpose in the
operation guide while its dispatch or failure behavior awaits review.

## Identify the dispatching Grid service

If a trace omits the service, keep all matches until you identify the
sender or receiver. `ClusterService` is the nested class installed by
the cluster. `ClusterServiceBase` shows the standalone superclass for
comparison. Abstract `Grid`, `PartitionedService` and `TransportService`
supply inherited behavior. The `TransportService` table uses the concrete
specialization in `Cluster`.

For example, ClusterService type 42 leads to
[`Cluster.ClusterService.ServiceJoinRequest`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java).
Its [`onReceived()` implementation](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ClusterService.java)
lives in the superclass `ClusterService.ServiceJoinRequest`. Follow the
[admission exchange](../protocols/service-join.md) to see who can delay
the reply. On PartitionedCache, type 42 is a response. Its empty
`Message.onReceived()` makes the [originating poll](../concepts/messaging.md#how-a-reply-finds-its-request)
the next place to look.

For a write, start at [PutRequest (72)](../protocols/single-key-put.md#find-the-right-request).
Follow [ownership changes](../protocols/ownership-change.md) if the
request appears again with a different destination.

## Query the JSON catalog

Run this command from `prj/` with `jq` to list every
match for type 42. Change the number to search for another type, including
a negative one.

```sh
jq -r --argjson id 42 '
  .services[] | .service as $service | .messages[]
  | select(.type == $id) | [$service, .name] | @tsv
' docs/internals/reference/grid-messages.json
```

```text
ClusterService      ServiceJoinRequest
PartitionedCache    OwnershipResponse
ReplicatedCache     LeaseUpdateRequest
PagedTopic          OwnershipResponse
Optimistic          LeaseUpdateRequest
ClusterServiceBase  ServiceJoinRequest
```

Use [schema version 1](grid-messages.json) with the same source checkout
that supplied the catalog. Key each entry by the service's full `class`
and the message's `type`. The short `service` label is for display.

| Message field | How to use it |
| --- | --- |
| `type`, `name` | Look up the numeric ID or the registered child name in that service. |
| `class` | Find the concrete class instantiated by the service. |
| `onReceived`, `read`, `write` | Find the classes that declare the receive handler and the two serialization methods. Follow superclass calls to see the full behavior. |
| `readBody` | For a filter request, find the class that reads the payload after the header. Other entries omit this field. |
| `poll` | Find the poll created for a fresh request. A null value means the message does not extend `RequestMessage`. |

Only `messages` contains active registrations. The optional `rejected`
array records the [known SimpleCache collisions](../protocols/replicated-cache.md#distinguish-the-other-cache-services).
Do not dispatch by a rejected name.

Class names use Java binary notation. Split at the first `$`, look up the
outer class in `sources` and resolve the path relative to the JSON file.
Search the file for each nested class in order. The service's source file
contains its child mappings. Check the sender, version gates and receiver
before changing a protocol. Registration alone tells you neither who sends
a message nor whether it crosses the network. Treat gaps as unclassified.

## Find the filter decoder

Suppose the stack stops in a worker while reading a partitioned query.
Look up type 87 in the receiving service. The `read` field leads to
[FilterRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/distributedCacheRequest/partialRequest/FilterRequest.java).
Its inline path calls `readHeader` and then `readBody`. On the
[worker path](../protocols/transport.md#trace-the-tcp-message-bus-path),
Grid can call those methods separately.

The `readBody` field leads to
[PartitionedCache.PartitionedQueryRequest](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java).
Follow its superclass calls. The base reads the filter, `QueryRequest`
reads the keys-only flag and `PartitionedQueryRequest` reads tracing
information if decoding succeeded. A change to the base can affect
types 52, 62, 73, 87 and 92. Check each service that registers them.

## Check or regenerate the catalog

[GridMessageCatalog](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalog.java)
constructs the services without starting them. It enumerates the
compiled message children, reads each initialized type and compares the
result with both name and numeric lookups after
[`Grid.onInit()`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Grid.java).
[GridMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/GridMessageCatalogTest.java)
checks the concrete services under the Grid component package and the
nested services in `Cluster`. It compares the generated files with the
checkout and verifies IDs in the join and put guides. Expect three
duplicate-type diagnostics during `SimpleCache` initialization. The test
checks the exact rejected classes. A new collision fails the check.

[ExtendMessageCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ExtendMessageCatalogTest.java)
inspects the factories for each supported version. Adjacent versions
with the same mappings share a section. [TransportCatalogTest](../../../test/unit/coherence-tests/src/test/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/TransportCatalogTest.java)
checks packet decoding and socket bus framing. The checks need no running
cluster. For gRPC use the [descriptor check](../protocols/grpc.md#check-or-regenerate-the-grpc-catalog)
in its own module.

Use a configured Coherence build environment with Maven, Make and
`uuidgen`. These commands were tested from `prj/` with JDK 25. Use a Maven
revision unique to your worktree and keep it the same for all three steps.
Rebuild the artifacts after changing product code.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
make coherence ARGS="-Drevision=$revision"
mvn -Pmodules -nsu -pl test/unit/coherence-tests -am -DskipTests \
  -Drevision="$revision" install
mvn -Pmodules -nsu -pl test/unit/coherence-tests -Drevision="$revision" \
  -Dtest=GridMessageCatalogTest,ExtendMessageCatalogTest,TransportCatalogTest \
  -Dcoherence.cluster="service-catalog-$(uuidgen)" test
```

If the test reports a difference, inspect the registration or declaration
first. For an intentional change, add `-Dcoherence.catalog.update=true`
before `test` in the last command. Review the generated Markdown and JSON, update the
affected explanations and run the check again without that property.
A change inside a method can leave every catalog field unchanged. Run
the relevant protocol tests and review compatibility separately.

[Grid message catalog](grid-messages.md) · [Internals guide](../README.md)
