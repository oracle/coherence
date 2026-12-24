<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Trace a paged topic from publish to commit

A publisher reports a channel and position, but the group sees the
message again after a subscriber restart. Find the **last committed
position for that group and channel**. Publishing, receiving and
committing advance different state.

## Identify the service and the data

[The Grid service](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java) extends `PartitionedCache`.
`ensureTopic` manages topic views and creates [PagedTopicCaches](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicCaches.java).
Start with its `Names` definitions. The pages cache tracks page metadata,
the content cache holds elements, and the subscriptions cache holds
partition-local subscription state. The subscribers cache tracks
subscriber information. Distinguish these from the service's topic
configuration map, which coordinates subscriptions and channel allocation.

Use the [PagedTopic registry](../reference/grid-messages.md#pagedtopic)
for the actual child mappings. This checkout adds five topic control
messages. Most data operations use entry processors through inherited
partitioned cache messages. In particular, the parent registers
`ContinuousAggregationRequest` (89) but the topic service does not.

When a trace shows type 53, 68, 72 or 80, identify the
[underlying cache operation](../reference/behavior.md#topic-storage-messages)
before interpreting it as progress on a topic channel.

## Follow a published element

```mermaid
sequenceDiagram
    participant P as Publisher
    participant S as Storage
    participant C as Subscriber
    P->>S: OfferProcessor on a page key
    S-->>P: Accepted count and position
    C->>S: PollProcessor on a subscription key
    S-->>C: Elements and next index
    C->>C: Process the element
    C->>S: CommitProcessor for a channel position
    S-->>C: CommitResult
```

The arrows show operations. The members that own the relevant partitions
can change between operations.

1. **Offer.** [PagedTopicChannelPublisherConnector.offer](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicChannelPublisherConnector.java)
   builds a `Page.Key` from channel and page ID. It computes the partition
   and invokes [OfferProcessor](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/agent/OfferProcessor.java) on `Pages`
   using that partition's unit of order. Follow
   [PagedTopicPartition.offerToPageTail](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicPartition.java)
   for page capacity, server capacity and the accepted elements.
   Check the returned status and count before retrying a batch.
   `prepareOfferRetry` moves to the next page.
2. **Receive.** [PagedTopicSubscriberConnector.receive](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicSubscriberConnector.java)
   derives the partition from the channel and head page, then addresses
   a `Subscription.Key` by partition, channel and group.
   [PollProcessor](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/agent/PollProcessor.java) calls `pollFromPageHead`.
   On the client, `onReceive` uses the next index and remaining count
   to update the channel head. This processor is distinct from the
   [Grid request poll](../concepts/messaging.md#how-a-reply-finds-its-request).
3. **Commit.** Trace `PagedTopicSubscriberConnector.commit` into
   [CommitProcessor](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/agent/CommitProcessor.java) and `commitPosition`.
   Record the channel, page, offset, group and subscriber ID. Check
   `CommitResult`, including its status and error. A missing subscription,
   an unread position or an unowned channel under an owned-only commit
   policy can cause rejection. A position already committed can return
   `AlreadyCommitted`. Check the committed and rollback positions before
   interpreting redelivery.

## Locate a control request

Follow these methods in [the service component](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/partitionedService/partitionedCache/PagedTopic.java).
A subscriber group can exist while a particular member still waits for
its local view of that group.

| Type | Message | What to inspect |
| ---: | --- | --- |
| 1000 | `SetChannelCountRequest` | `ensureChannelCount` sends to the service senior when the known count is insufficient and the peer supports the API. `onSetChannelCountRequest` schedules work on the channel-count executor. |
| 1001 | `SubscriberIdRequest` | `ensureSubscription` can poll the local member first. `onSubscriberId` coordinates creation on the senior or forwards to a compatible senior. Check the action, group, filter and converter. |
| 1002 | `SubscriberConfirmRequest` | `confirmSubscriber` and `onSubscriberConfirm` check propagation. Inspect the requested subscription and rejected partitions. |
| 1003 | `ChannelCountConfirmRequest` | `confirmChannelCount` checks storage members. `onChannelCountConfirmRequest` compares the count, then returns a partial response with unresolved partitions. |
| 1004 | `GetRemainingMessagesRequest` | `onGetRemainingMessagesRequest` checks subscription and content storage, pins owned partitions and uses rollback positions. Compare the group's channels with the requested mask. |

## Trace a channel assignment

A group has four channels. A second subscriber joins, but its first
receive waits. Check three different facts before changing the poll loop.

1. **The count is visible.** If the publisher requested an increase,
   compare the [local configuration and owner replies](../reference/behavior.md#increase-the-channel-count).
   Four configured channels say nothing about which subscriber owns them.
2. **The senior assigned channels.** Follow the [subscription request](../reference/behavior.md#confirm-a-subscriber-assignment)
   to `onSubscriberId`. Inspect any explicit channel list, the allocation
   strategy and the subscription written to the topic configuration map.
   The long returned to the caller identifies the subscription. It does
   not contain the assigned channels.
3. **The owners know the subscriber.** Trace type 1002 across the
   requested partitions. A matching subscriber lets each owner remove
   its primaries from the rejection mask. That check can succeed even
   if the subscriber has no channels. Compare the caller's actual
   allocation with the channels in its [remaining count](../reference/behavior.md#count-remaining-topic-messages).

If the assignment changed after receive, check [ownership at commit](#move-a-channel-between-receive-and-commit).

## Diagnose a stall or replay

- **An increase stalls.** Check the current senior, the required count
  and the requested count. `ensureChannelCount` first waits for the
  local configuration map, then confirms the count across storage.
  A timeout waiting for a config update points to the first wait.
  For the second, inspect the confirmation mask and partition owners.
- **A subscriber reconnects.** Check the group ID, subscriber ID, channel
  owner and heartbeat state. Follow `ensureSubscription` and the
  `PHASE_INQUIRE`, `PHASE_PIN` and `PHASE_ADVANCE` processors in
  `PagedTopicCaches`. An existing group's filter and converter must match.
  A reassignment can occur between a receive and its commit.
- **An application processes an element twice.** Compare the received
  position with the last successful commit. A failure between an external
  side effect and the commit can expose that element again. Account for
  this when designing the side effect. A [Grid retry](ownership-change.md)
  has a different identity and lifetime.

For remote clients, trace the [Extend channel](extend.md#follow-invocation-and-topic-requests)
or [gRPC protocol](grpc.md#find-the-rpc-and-protocol) before matching
these internal operations. The IDs in those protocols have their own scope.

## Move a channel between receive and commit

For a separate client and proxy, [repeat the handoff through Extend](extend.md#move-a-topic-channel-through-extend).
For a local member, use the following setup.

Run [TopicReassignmentTrace](../examples/TopicReassignmentTrace.java)
from `prj/` with JDK 25 and the [built JAR](../examples/put-trace.md#run-the-example).
It starts a single loopback member using the
[topic test configuration](../../../test/functional/topics/src/main/resources/topics-channel-config.xml).

```sh
out=$(mktemp -d)
cp test/functional/topics/src/main/resources/topics-channel-config.xml "$out/"
javac -cp "$jar" -d "$out" docs/internals/examples/TopicReassignmentTrace.java
java -Dcoherence.cacheconfig=topics-channel-config.xml -Dcoherence.proxy.enabled=false \
  -Dcoherence.management=none -cp "$out:$jar" TopicReassignmentTrace
```

1. The first subscriber in `billing` commits `paid` on channel 0.
   It receives `pending` on the same channel and holds the element.
2. A second subscriber in the group asks for channel 0 explicitly.
   Wait until the first loses ownership and the second sees it.
3. The first subscriber now tries to commit `pending`. Under the
   default owned-only policy, `commitPosition` returns `Rejected` for
   the former owner. The exception identifies the unowned channel.
4. The new owner receives `pending` at the same position, commits it
   and verifies the group's last committed position. Compare the page
   and offset within one run. They can vary between runs.

The two subscribers remain in one process. This exercises channel
reassignment while storage ownership stays fixed. Allowing unowned
commits changes the condition under test.

To isolate process loss, [disconnect the first client](extend.md#disconnect-a-subscriber-with-a-receive-pending)
while a second client waits for a value. If the first client held
`pending` without committing it, the new owner receives `pending` again.
Once that commit succeeds, the new owner receives `next`. A replay can
repeat an external side effect performed before the original commit.

## Check what a timestamp seek changed

A subscriber seeks back one element and gets the expected position.
Will the next receive return that element? Compare the seek position,
the next position to read and the group's commit in the
[Extend trace](extend.md#compare-position-and-timestamp-seeks).

1. [PagedTopicSubscriberConnector.seekToTimestamp](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicSubscriberConnector.java)
   captures the tails before searching. It finds the lowest position
   with a timestamp **strictly later** than the target and seeks to its
   predecessor. If the search finds nothing, it uses the captured tail.
   Fetching the tail again could skip a concurrent publication. A channel
   with no tail and no matching element contributes no result.
2. [PagedTopicPartition.seekPosition](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/impl/paged/PagedTopicPartition.java)
   sets the next position to read. If the commit is at or beyond that
   position, it rolls back the commit. Equality matters when replaying
   just one committed element. Seeking forward alone leaves the commit
   unchanged.
3. [NamedTopicSubscriber.updateSeekedChannel](../../../coherence-core/src/main/java/com/tangosol/internal/net/topic/NamedTopicSubscriber.java)
   installs the returned head when present and marks the channel populated.
   An empty poll at the previous head no longer applies. It also removes
   prefetched elements for the channel.

Use [RemoteTopicTests](../../../test/functional/topics/src/main/java/topics/remote/RemoteTopicTests.java)
to distinguish an empty channel from a drained subscriber. In
`shouldSeekByTimestampOnEmptyChannel`, the seek returns `null` and
the subscriber receives the first publication. In
`shouldReplayElementAfterSeekByTimestamp`, a receive returned `null`
before the seek. The next receive must replay the retained element.
`shouldRollBackOneCommittedElementOnTimestampSeek` checks group replay.
`shouldSeekToTailAtOrAfterTailTimestamp` checks both tail targets and
delivery after a new publication.

## Before changing topics

- Create a group before publishing, publish one identifiable value and
  compare the channel and position on the publisher status, the received
  element and the commit result. Restart the subscriber before and after
  committing. Repeat while storage ownership changes.
- Preserve the senior's version checks, the confirmation masks and the
  order of work for each partition. Test a publisher with fewer channels
  than the service and grow the count while subscribers are active.
- Start with [AbstractTopicChannelCountTests.shouldIncreaseChannelCountWhileActive](../../../test/functional/topics/src/main/java/topics/AbstractTopicChannelCountTests.java)
  and [TopicSubscriberRaceTests.shouldNotSkipMessages](../../../test/functional/topics/src/main/java/topics/TopicSubscriberRaceTests.java).
  For persistence, check [TopicChannelCountRecoveryTests.shouldRecoverCorrectChannelCount](../../../test/functional/topics/src/main/java/topics/TopicChannelCountRecoveryTests.java).

[Internals guide](../README.md) · [PagedTopic registry](../reference/grid-messages.md#pagedtopic)
