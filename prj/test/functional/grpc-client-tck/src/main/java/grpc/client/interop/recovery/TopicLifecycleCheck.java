/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package grpc.client.interop.recovery;

import com.tangosol.net.Coherence;
import com.tangosol.net.PagedTopicService;
import com.tangosol.net.Session;
import com.tangosol.net.RequestPolicyException;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Subscriber;

import java.net.ServerSocket;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Repeatedly destroy and recreate a topic while channel growth and subscriber setup overlap. */
public class TopicLifecycleCheck
    {
    public static void main(String[] args) throws Exception
        {
        System.setProperty("coherence.cluster", "topic-lifecycle-" + UUID.randomUUID());
        System.setProperty("coherence.clusterport", Integer.toString(freePort()));
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.log.level", "2");
        System.setProperty("coherence.distributed.request.timeout", "2s");

        try (Coherence coherence = Coherence.clusterMember().start().get(60, TimeUnit.SECONDS))
            {
            Session session = coherence.getSession();
            String  topicName = "topic-lifecycle-" + UUID.randomUUID();
            for (int i = 0; i < 10; i++)
                {
                NamedTopic<String> topic = session.getTopic(topicName);
                exercise(topic, (PagedTopicService) topic.getService(), i);
                topic = session.getTopic(topicName);
                exercise(topic, (PagedTopicService) topic.getService(), i + 10);
                }
            for (int i = 0; i < 10; i++)
                {
                NamedTopic<String> topic = session.getTopic(topicName);
                raceDestroyAndGrowth(session, topicName, (PagedTopicService) topic.getService(), i);
                }
            System.out.println("PASS: 20 synchronous and 10 overlapping destroy/recreate cycles");
            }
        }

    private static void exercise(NamedTopic<String> topic, PagedTopicService service, int sequence) throws Exception
        {
        String name = topic.getName();
        service.ensureChannelCount(name, 17);
        if (topic.getChannelCount() < 17)
            {
            throw new AssertionError("expected at least 17 channels, got " + topic.getChannelCount());
            }
        String group = "group-" + sequence;
        try (Subscriber<String> subscriber = topic.createSubscriber(Subscriber.Name.of(group));
             Publisher<String> publisher = topic.createPublisher())
            {
            String expected = "value-" + sequence;
            publisher.publish(expected).get(5, TimeUnit.SECONDS);
            String received = subscriber.receive().get(5, TimeUnit.SECONDS).getValue();
            if (!expected.equals(received))
                {
                throw new AssertionError("received " + received + " instead of " + expected);
                }
            }
        topic.destroy();
        }

    private static void raceDestroyAndGrowth(Session session, String name, PagedTopicService service, int sequence)
            throws Exception
        {
        NamedTopic<String> old = session.getTopic(name);
        CountDownLatch       start = new CountDownLatch(1);
        ExecutorService      executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> grow = executor.submit(() ->
                {
                await(start);
                try
                    {
                    int cRequired = 33 + sequence;
                    service.ensureChannelCount(name, cRequired);
                    }
                catch (RequestPolicyException e)
                    {
                    // the old topic was destroyed before channel growth completed
                    }
                });
            Future<?> subscribe = executor.submit(() ->
                {
                await(start);
                try (Subscriber<String> ignored = old.createSubscriber(Subscriber.Name.of("race-" + sequence)))
                    {
                    }
                catch (RequestPolicyException | IllegalStateException e)
                    {
                    if (!(e instanceof RequestPolicyException) && !isDestroyedTopic(e))
                        {
                        throw e;
                        }
                    }
                });
            start.countDown();
            old.destroy();
            NamedTopic<String> fresh = session.getTopic(name);
            grow.get(8, TimeUnit.SECONDS);
            subscribe.get(8, TimeUnit.SECONDS);
            service.ensureChannelCount(name, 25);
            if (fresh.getChannelCount() < 17)
                {
                throw new AssertionError("recreated topic has only " + fresh.getChannelCount() + " channels");
                }
            if (fresh.getChannelCount() < 25)
                {
                throw new AssertionError("recreated topic did not grow to 25 channels");
                }
            try (Publisher<String> publisher = fresh.createPublisher();
                 Subscriber<String> subscriber = fresh.createSubscriber(Subscriber.Name.of("fresh-" + sequence)))
                {
                String expected = "fresh-" + sequence;
                publisher.publish(expected).get(5, TimeUnit.SECONDS);
                String received = subscriber.receive().get(5, TimeUnit.SECONDS).getValue();
                if (!expected.equals(received))
                    {
                    throw new AssertionError("recreated topic received " + received + " instead of " + expected);
                    }
                }
            fresh.destroy();
            }
        catch (ExecutionException e)
            {
            throw new AssertionError("unexpected lifecycle task failure", e.getCause());
            }
        finally
            {
            executor.shutdownNow();
            if (!executor.awaitTermination(5, TimeUnit.SECONDS))
                {
                throw new AssertionError("lifecycle worker threads did not terminate");
                }
            }
        }

    private static boolean isDestroyedTopic(Throwable error)
        {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            {
            String message = cause.getMessage();
            if (message != null && (message.toLowerCase().contains("destroy")
                    || message.toLowerCase().contains("released")))
                {
                return true;
                }
            }
        return false;
        }

    private static void await(CountDownLatch latch)
        {
        try
            {
            latch.await();
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
            }
        }

    private static int freePort() throws Exception
        {
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))
            {
            return socket.getLocalPort();
            }
        }
    }
