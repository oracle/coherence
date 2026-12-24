/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.net.Coherence;
import com.tangosol.net.TopicService;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Publisher.OrderBy;
import com.tangosol.net.topic.Subscriber;
import com.tangosol.net.topic.Subscriber.CommitResultStatus;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.tangosol.net.topic.Subscriber.inGroup;
import static com.tangosol.net.topic.Subscriber.subscribeTo;
import static com.tangosol.net.topic.Subscriber.withListener;

/** Move channel 0 between a receive and its commit in one subscriber group. */
public class TopicReassignmentTrace
    {
    @SuppressWarnings("unchecked") // Generic varargs on the topic factory methods.
    public static void main(String[] args) throws Exception
        {
        if (args.length == 0)
            {
            System.setProperty("coherence.cluster", "topic-reassignment-" + UUID.randomUUID());
            System.setProperty("coherence.localhost", "127.0.0.1");
            System.setProperty("coherence.wka", "127.0.0.1");
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
                {
                System.setProperty("coherence.clusterport", String.valueOf(socket.getLocalPort()));
                }
            }
        else if (args.length != 1 || !Set.of("proxy", "client", "before", "at", "after",
                "owner-before", "owner-after", "survivor").contains(args[0]))
            {
            throw new IllegalArgumentException("Use run_peers.py topic for the Extend trace");
            }

        boolean remote = args.length == 1 && !args[0].equals("proxy");
        try (var coherence = remote ? Coherence.client() : Coherence.clusterMember())
            {
            coherence.startAndWait();
            if (!remote && args.length == 1)
                {
                System.out.println("PROXYREADY");
                System.in.read();
                return;
                }
            NamedTopic<String> topic = coherence.getSession().getTopic("orders");
            if (remote)
                {
                String type = topic.getTopicService().getInfo().getServiceType();
                if (!TopicService.TYPE_REMOTE.equals(type))
                    {
                    throw new AssertionError("Expected an Extend topic service, got " + type);
                    }
                System.out.println("Client service " + type);
                }
            if (remote && args[0].equals("survivor"))
                {
                awaitHandoff(topic);
                return;
                }
            boolean disconnect = remote && args[0].startsWith("owner-");
            try (var first = disconnect ? topic.createSubscriber(inGroup("billing"), subscribeTo(0))
                                        : topic.createSubscriber(inGroup("billing"));
                 var publisher = topic.createPublisher(OrderBy.id(0)))
                {
                publisher.publish("paid").get(30, TimeUnit.SECONDS);
                var paid = first.receive().get(30, TimeUnit.SECONDS);
                if (paid.getChannel() != 0 || !"paid".equals(paid.getValue())
                        || paid.commitAsync().get(30, TimeUnit.SECONDS).getStatus() != CommitResultStatus.Committed)
                    {
                    throw new AssertionError("Could not establish the committed position");
                    }

                publisher.publish("pending").get(30, TimeUnit.SECONDS);
                var pending = first.receive().get(30, TimeUnit.SECONDS);
                if (pending.getChannel() != 0 || !"pending".equals(pending.getValue()))
                    {
                    throw new AssertionError("Expected pending on channel 0");
                    }

                if (disconnect)
                    {
                    holdOwner(first, publisher, paid, pending, args[0].equals("owner-after"));
                    return;
                    }

                try (var second = topic.createSubscriber(inGroup("billing"), subscribeTo(0)))
                    {
                    long start = System.nanoTime();
                    while (first.isOwner(0) || !second.isOwner(0))
                        {
                        if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(30))
                            {
                            throw new AssertionError("Channel 0 did not move");
                            }
                        Thread.sleep(20);
                        }

                    var late = pending.commitAsync().get(30, TimeUnit.SECONDS);
                    System.out.println("Former owner: " + late);
                    if (late.getStatus() != CommitResultStatus.Rejected
                            || !late.getError().orElseThrow().toString().contains("unowned channel"))
                        {
                        throw new AssertionError("Expected an owned-only commit");
                        }
                    var replay = second.receive().get(30, TimeUnit.SECONDS);
                    if (replay.getChannel() != 0 || !pending.getPosition().equals(replay.getPosition())
                            || !pending.getValue().equals(replay.getValue()))
                        {
                        throw new AssertionError("Expected the same uncommitted element");
                        }
                    var result = replay.commitAsync().get(30, TimeUnit.SECONDS);
                    System.out.println("New owner: " + replay.getValue() + " " + result);
                    if (result.getStatus() != CommitResultStatus.Committed
                            || !replay.getPosition().equals(second.getLastCommitted().get(0)))
                        {
                        throw new AssertionError("Group position did not advance");
                        }
                    if (remote && !args[0].equals("client"))
                        {
                        verifySeek(args[0], second, publisher, paid, replay);
                        }
                    }
                }
            }
        }

    private static void holdOwner(Subscriber<String> first, Publisher<String> publisher,
                                  Subscriber.Element<String> paid, Subscriber.Element<String> pending,
                                  boolean commit) throws Exception
        {
        if (commit && pending.commitAsync().get(30, TimeUnit.SECONDS).getStatus() != CommitResultStatus.Committed)
            {
            throw new AssertionError("Expected an acknowledged commit");
            }
        var next = publisher.publish("next").get(30, TimeUnit.SECONDS).getPosition();
        var expected = commit ? next : pending.getPosition();
        System.out.println("HELD");
        System.in.read(); // the survivor has an outstanding receive
        var last = first.getLastCommitted().get(0);
        if (!first.isOwner(0) || !(commit ? pending : paid).getPosition().equals(last))
            {
            throw new AssertionError("Lost ownership or unexpected commit before disconnect");
            }
        System.out.printf("EXPECT last=%s receive=%s at %s%n", last, commit ? "next" : "pending", expected);
        System.in.read(); // the launcher kills just this process
        }

    @SuppressWarnings("unchecked")
    private static void awaitHandoff(NamedTopic<String> topic) throws Exception
        {
        var listener = new Subscriber.ChannelOwnershipListener()
            {
            public void onChannelsAssigned(Set<Integer> channels)
                {
                if (channels.contains(0))
                    {
                    System.out.println("ASSIGNED 0 on " + Thread.currentThread().getName());
                    }
                }
            public void onChannelsRevoked(Set<Integer> channels) {}
            public void onChannelsLost(Set<Integer> channels) {}
            };
        try (var survivor = topic.createSubscriber(inGroup("billing"), withListener(listener)))
            {
            var receive = survivor.receive().thenApply(element ->
                {
                System.out.println("DELIVERED on " + Thread.currentThread().getName());
                return element;
                });
            if (survivor.isOwner(0) || receive.isDone())
                {
                throw new AssertionError("Expected a waiting subscriber without channel 0");
                }
            System.out.println("WAITING");
            var element = receive.get(45, TimeUnit.SECONDS);
            if (!survivor.isOwner(0) || element.getChannel() != 0)
                {
                throw new AssertionError("Expected channel 0 on the surviving subscriber");
                }
            System.out.printf("ACTUAL last=%s receive=%s at %s%n", survivor.getLastCommitted().get(0),
                    element.getValue(), element.getPosition());
            if (element.commitAsync().get(30, TimeUnit.SECONDS).getStatus() != CommitResultStatus.Committed
                    || !element.getPosition().equals(survivor.getLastCommitted().get(0)))
                {
                throw new AssertionError("Group position did not advance after disconnect");
                }
            }
        }

    private static void verifySeek(String when, Subscriber<String> owner, Publisher<String> publisher,
                                   Subscriber.Element<String> paid, Subscriber.Element<String> replay)
            throws Exception
        {
        var tail = replay.getPosition();
        if (!tail.equals(owner.seek(0, tail)))
            {
            throw new AssertionError("Position seek did not return the tail");
            }

        var target = switch (when)
            {
            case "before" -> replay.getTimestamp().minusMillis(1);
            case "at"     -> replay.getTimestamp();
            case "after"  -> replay.getTimestamp().plusMillis(1);
            default       -> throw new IllegalArgumentException(when);
            };
        boolean rewind = when.equals("before");
        var expected = rewind ? paid.getPosition() : tail;
        var actual = owner.seek(0, target);
        var committed = owner.getLastCommitted().get(0);
        if (!expected.equals(actual) || !expected.equals(committed))
            {
            throw new AssertionError("Expected " + expected + " but seek returned " + actual
                    + " and the group committed " + committed);
            }

        var next = rewind ? tail : publisher.publish("next").get(30, TimeUnit.SECONDS).getPosition();
        var received = owner.receive().get(30, TimeUnit.SECONDS);
        if (received.getChannel() != 0 || !next.equals(received.getPosition())
                || !(rewind ? "pending" : "next").equals(received.getValue()))
            {
            throw new AssertionError("Unexpected delivery after seek: " + received);
            }
        System.out.println("Seek " + when + " tail: " + actual + ", committed " + committed
                + ", received " + received.getValue() + " at " + next);
        }
    }
