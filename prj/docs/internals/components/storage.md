<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# From a cache handle to local storage

A member can put an entry into a partitioned cache with local storage disabled.
A storage member can own that entry without an application ever opening the
cache there. To connect the two in a debugger, record the service, cache name,
cache ID and key partition. Follow the request to the primary owner.

```mermaid
flowchart TD
    subgraph Caller
        Safe[SafeNamedCache] -->|current delegate| View[ViewMap]
        View -->|convert key and value| Binary[BinaryMap]
        Binary -->|find primary| Routing[PartitionedService ownership]
    end
    subgraph Primary owner
        Request[PartitionedCache.onPutRequest] -->|cache ID| Store[Storage]
        Request -->|pin partition| Control[PartitionControl]
        Request -->|lock entry| Context[InvocationContext]
        Context -->|enlist entry| Store
        Store -->|apply update| Map[Primary backing map]
    end
    Binary -->|PutRequest| Request
```

The two roles can run on the same member. The diagram follows an ordinary
write. For the response, backup and retry paths, see
[Trace a single-key put](../protocols/single-key-put.md).

## Identify the state you are inspecting

| Scope | Where to look | What to check |
| --- | --- | --- |
| Application handle | [SafeNamedCache.getRunningNamedCache][safe] | Check the current delegate after a service restart. |
| Cache name and class loader | [PartitionedCache.ensureCache][cache] | The scoped cache store can hold different [ViewMap][view] instances for different loaders. |
| Cache within the local service | [BinaryMap][binary] | Views can share a binary map. Compare the name in `getReferencesBinaryMap()` with the ID in `getBinaryMapArray()`. |
| Partition within the service | [PartitionedService][partitioned] | Identify the primary and backups for this partition across the service's caches. |
| Cache on a storage member | [Storage][storage] | Look up the ID in `getStorageArray()`. Inspect the primary and backup maps separately. |

On a miss in the scoped store, `ensureCache(String, ClassLoader)` obtains the
binary map before it creates a view. If the local service lacks the binary
map, `ensureCache(String)` first sends a `StorageIdRequest` to its own member.
Follow `StorageIdRequest.onReceived` and its poll to see when the service
needs the senior to create the cache. Check `confirmCache()` before assuming
an existing mapping is current.

On an ownership-enabled member, `ensureStorage(long)` allocates or finds the
storage by ID. Allocation and initialization are separate steps.
[Storage.ensureInitialized][storage] runs on the service thread. It creates
the primary map and, when the backup count is positive, a backup map. It
then sets the cache name and marks the storage valid after configuration.
If the server has no local binary map, `getStorage(String)` can still find
the named storage by scanning the storage array.

## Follow a key to its primary owner

1. In [ViewMap.put][view], step into `ensureConverterMap()`. The
   [converter map][converters] converts the application key and value on the
   way in and converts the previous value on the way out. Check the view's
   class loader if the call succeeds but deserialization fails.
2. Inspect [PartitionedService.ConverterKeyToBinary][partitioned]. The key
   converter accounts for the configured partitioning strategy. With the
   default strategy, an associated key can determine the hash while the
   original key remains the entry's identity. `getKeyPartition(Binary)`
   uses the integer decoration if present and otherwise calculates the
   natural partition. Use `getKeyToInternalConverter()` for keys and
   `getValueToInternalConverter()` for values in server-side extensions.
   The service uses the same `getFromBinaryConverter()` for both reverse
   conversions.
3. In [BinaryMap.ensureRequestTarget][binary], compare the partition and
   selected primary with the receiving member. If ownership changed, follow
   [the retry path](../protocols/ownership-change.md#recognize-a-retry).
   The manager context's `isKeyOwned` checks primary ownership at that
   instant. It does not pin the partition.
4. On the receiving service thread, inspect
   [DistributedCacheKeyRequest.onReceived][request]. With a concurrent
   service, follow `PutRequest.run` on a worker. Check preprocessing and
   the daemon pool configuration if the handoff differs. In
   [PartitionedCache.onPutRequest][cache], distinguish the partition pin
   that protects ownership from the entry lock that serializes updates.
5. In [Storage.put][storage], compare the staged entry with the result after
   interceptors run. Follow `postPut` into `putPrimaryResource` for an
   ordinary update. If the map changed but an index or listener appears
   stale, follow the [backing-map events](../protocols/event-fabric.md)
   through `ResourceCoordinator.finalizeInvoke`.

## Choose the right backing-map context

Two public interfaces in `com.tangosol.net` appear in this path.
[BackingMapManagerContext][manager-api]
provides service-wide operations such as conversion, partition lookup and
access to a cache by name. [BackingMapContext][context-api] describes one
cache, including its indexes and entries. Check the runtime type before
calling `getBackingMapEntry`.

| Where you obtain the context | Manager context | Per-cache context |
| --- | --- | --- |
| The service calls [BackingMapManager.init][manager] | `PartitionedCache.BackingMapContext` | `getBackingMapContext(name)` returns local `Storage` or `null`. |
| A processor receives a [BinaryEntry][entry] with an active invocation | `entry.getContext()` returns `PartitionedCache.InvocationContext`. | `entry.getBackingMapContext()` returns an `InvocationContext.StorageContext`. |

Despite its short name, [PartitionedCache.BackingMapContext][cache] extends
the abstract [BackingMapManagerContext component][base]. Its siblings include
[ReplicatedCache.BackingMapContext][replicated] and
[SimpleCache.BackingMapManagerContext][simple]. The partitioned implementation's
`Storage.getBackingMapEntry` throws `IllegalStateException` because plain
storage has no transaction.

To update a related entry from a processor, start with the entry's own
context. [WrapperContext.getBackingMapContext][wrapper] caches a wrapper for
each participating cache. Pass the internal key to
[InvocationContext.StorageContext.getBackingMapEntry][cache]. It checks that
the invocation allows writes, that the calling thread still owns the context
and that the partition participates in the invocation. It then locks the
entry. Acquire related entries in a consistent order to avoid deadlocks.
Keep the context and entries on the invocation thread and within the call.

## Check creation and teardown

[PartitionedCache.setBackingMapManager][cache] rejects changes while the
service is running. Configure the manager before startup.
[Storage.instantiateBackingMap][storage] asks the manager for a map, wraps
it if necessary to observe changes and installs the primary listener.
With a `ReadWriteBackingMap`, distinguish the observable backing map from
its internal cache when setting a breakpoint. Compare
`getBackingMapInternal()` with `getBackingInternalCache()`.

[PartitionedCache.releaseCache][cache] removes the scoped view and invalidates
it. `destroyCache` also asks the service senior to destroy the cache when a
binary map exists. On a storage member, follow `Storage.invalidate` to see
the listener detach and the manager release the backing map. After a
destroy and recreate, check the cache ID again before following an old
request.

## Verify a change

- In [LiteTxnProcessorTests.testCoh15249][processor-test], follow
  `TestGetReadonlyEntryProcessor` from one cache to an associated key in a
  second cache. The first read sees an absent entry. After enlistment,
  `getReadOnlyEntry` returns the same entry the processor just obtained
  for writing.
- In [LiteTxnProcessorTests.testDeadlockDetectionDiff1][processor-test],
  follow two callers acquiring entries in opposite cache order. Check
  the returned results and both stored values. This exercises entry
  locking. The event fabric uses separate row locks.
- In [EntryEventsTests][events-test], compare `testUpdatingEntryEvent`,
  where a put of `3` produces a stored value of `4`, with
  `testUpdatedEntryEvent`, which uses a listener to check asynchronous
  results.

[Internals guide](../README.md) · [Follow the event](../protocols/event-fabric.md)

[safe]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/SafeNamedCache.java
[cache]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/PartitionedCache.java
[view]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/ViewMap.java
[binary]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/BinaryMap.java
[partitioned]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/PartitionedService.java
[storage]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/Storage.java
[converters]: ../../../coherence-core/src/main/java/com/tangosol/util/ConverterCollections.java
[request]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/message/requestMessage/DistributedCacheKeyRequest.java
[manager-api]: ../../../coherence-core/src/main/java/com/tangosol/net/BackingMapManagerContext.java
[context-api]: ../../../coherence-core/src/main/java/com/tangosol/net/BackingMapContext.java
[manager]: ../../../coherence-core/src/main/java/com/tangosol/net/BackingMapManager.java
[entry]: ../../../coherence-core/src/main/java/com/tangosol/util/BinaryEntry.java
[base]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/BackingMapManagerContext.java
[replicated]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/ReplicatedCache.java
[simple]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/SimpleCache.java
[wrapper]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/WrapperContext.java
[processor-test]: ../../../test/functional/processor/src/main/java/processor/LiteTxnProcessorTests.java
[events-test]: ../../../test/functional/events/src/main/java/events/EntryEventsTests.java
