<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Check which poll gets an ordered reply

A sender submits A and then B. B finishes first. **B must wait for A
and still reply to B's poll.** Use the process ID to find the slot in
the receiver's window and the poll ID to identify the waiting caller.

[OrderedReplies.java](OrderedReplies.java) queues the two requests as
[InvocationRequest.onReceived](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/grid/InvocationService.java)
would on a pooled receiver. The example calls `proceed` in both orders
and intercepts `send` before transport. It checks that B cannot send
early and that the service sends exactly the expected pairs in order.
It starts no cluster or worker pool.

From `prj/`, use the [built JAR](../reference/catalog.md#check-or-regenerate-the-catalog)
and its revision. These commands use a POSIX shell and JDK 25.

```sh
revision=27.1.0-0-0-coherence-internals-SNAPSHOT
jar="coherence/target/coherence-$revision.jar"
out=$(mktemp -d)
javac -cp "$jar" -d "$out" docs/internals/examples/OrderedReplies.java
java -cp "$out:$jar" OrderedReplies
```

Both runs should print the same destinations.

```text
Complete A then B
Result A targets poll 101
Result B targets poll 102
Complete B then A
Result A targets poll 101
Result B targets poll 102
```

For the second run, stop after `second.proceed("B")`. In
`getProcessArray(sender)`, A's slot still contains the request. B's
slot already holds a response addressed to poll 102. Step through
`first.proceed("A")`. The service addresses A's response to poll 101,
then sends B's stored response unchanged. Follow the
[ordered response path](../protocols/invocation.md#distinguish-a-slow-task-from-a-held-response)
to see how a failed send preserves the same destination.

## Check what reaches the callers

[OrderedInvocationTests](../../../test/functional/util/src/main/java/util/OrderedInvocationTests.java)
uses two query threads on one sender and a
[remote service with two platform workers](../../../test/functional/util/src/main/resources/ordered-invocation-cache-config.xml).
It waits for A to arrive before submitting B. The fixture records the
actual poll IDs, releases the workers in a selected order and checks
that both polls disappear from the sender's poll array.

| Test | What to check |
| --- | --- |
| `shouldCorrelateInOrderReplies` | Each query returns its own member-to-result map. |
| `shouldCorrelateDeferredReply` | After B finishes its continuation, B's query still waits. Releasing A lets both queries complete with their own results. |
| `shouldCorrelateDeferredSerializationFailure` | B supplies a result that cannot be serialized. A gets its value. B's query returns a throwable for the member with `NotSerializableException` as its root cause. |

The third case uses a `NonBlockingInvocable`. Compare the
[query and observer outcomes](../protocols/invocation.md#distinguish-a-slow-task-from-a-held-response)
before expecting the same result shape for another task.

[Internals guide](../README.md) · [Messages and polls](../concepts/messaging.md)
