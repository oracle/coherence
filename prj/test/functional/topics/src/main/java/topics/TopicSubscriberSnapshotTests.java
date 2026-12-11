/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package topics;

import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.SystemPropertyIsolation;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic;
import com.tangosol.internal.net.topic.NamedTopicSubscriber;
import com.tangosol.internal.net.topic.SimpleChannelAllocationStrategy;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicCaches;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicConfigMap;
import com.tangosol.internal.net.topic.impl.paged.PagedTopicPartition;
import com.tangosol.internal.net.topic.impl.paged.agent.CloseSubscriptionProcessor;
import com.tangosol.internal.net.topic.impl.paged.model.Page;
import com.tangosol.internal.net.topic.impl.paged.model.PagedPosition;
import com.tangosol.internal.net.topic.impl.paged.model.PagedTopicSubscription;
import com.tangosol.internal.net.topic.impl.paged.model.SubscriberId;
import com.tangosol.internal.net.topic.impl.paged.model.Subscription;
import com.tangosol.io.ExternalizableLite;
import com.tangosol.net.BackingMapContext;
import com.tangosol.net.Coherence;
import com.tangosol.net.PagedTopicService;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Position;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Subscriber;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;

import org.junit.ClassRule;
import org.junit.Test;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static com.tangosol.internal.net.topic.NamedTopicSubscriber.withNotificationId;
import static com.tangosol.net.topic.Subscriber.inGroup;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertTrue;

/**
 * Exercises a subscriber close while the service allocation is updated.
 *
 * @author phf
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class TopicSubscriberSnapshotTests
    {
    @Test
    public void shouldReplayAllMessagesWhenAllocationChangesDuringCopy() throws Exception
        {
        verifyHandoff(true);
        }

    @Test
    public void shouldReplayAllMessagesWhenAllocationChangesDuringClose() throws Exception
        {
        verifyHandoff(false);
        }

    private void verifyHandoff(boolean fUpdateDuringCopy) throws Exception
        {
        System.setProperty("coherence.cluster", "TopicSubscriberSnapshot-" + System.nanoTime());
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.distributed.localstorage", "true");
        System.setProperty("coherence.cacheconfig", "topics-channel-config.xml");
        System.setProperty("coherence.serializer", "java");
        System.setProperty("coherence.proxy.enabled", "false");
        System.setProperty("coherence.serialization.allowed", RacingCloseProcessor.class.getName());

        try (Coherence coherence = Coherence.clusterMember().startAndWait())
            {
            NamedTopic<String> topic = coherence.getSession().getTopic("snapshot-handoff");
            try (NamedTopicSubscriber<String> one = (NamedTopicSubscriber<String>) topic.createSubscriber(
                         inGroup("handoff"), withNotificationId(1874876128));
                 NamedTopicSubscriber<String> two = (NamedTopicSubscriber<String>) topic.createSubscriber(
                         inGroup("handoff"), withNotificationId(247177993));
                 NamedTopicSubscriber<String> three = (NamedTopicSubscriber<String>) topic.createSubscriber(
                         inGroup("handoff"), withNotificationId(337971884)))
                {
                Eventually.assertDeferred(() -> one.isOwner(10) && two.isOwner(0) && three.isOwner(5), is(true));
                AtomicInteger channel = new AtomicInteger();
                try (Publisher<String> publisher = topic.createPublisher(Publisher.OrderBy.value(v -> channel.get())))
                    {
                    assertThat(publisher.getChannelCount(), is(17));
                    for (int c = 0; c < 17; c++)
                        {
                        channel.set(c);
                        for (int i = 0; i < 30; i++)
                            {
                            publisher.publish("Element-" + c + "-" + i);
                            }
                        }
                    publisher.flush().get(1, TimeUnit.MINUTES);
                    }

                Set<String> received = new HashSet<>();
                receiveAndCommit(one, received);
                receiveAndCommit(two, received);
                PagedPosition committed = receiveAndCommit(three, received);
                assertThat(committed.getOffset(), is(18));
                receiveUncommitted(one);

                PagedTopicService service = (PagedTopicService) topic.getTopicService();
                long subscriptionId = one.getSubscriptionId();
                PagedTopicSubscription current = service.getSubscription(subscriptionId);

                try (PagedTopicCaches caches = new PagedTopicCaches(topic.getName(), service, false))
                    {
                    int partition = service.getBackingMapManager().getContext().getKeyPartition(
                            service.getBackingMapManager().getContext().getKeyToInternalConverter()
                                    .convert(new Page.Key(5, committed.getPage())));
                    Subscription.Key key = new Subscription.Key(partition, 5, one.getSubscriberGroupId());
                    assertThat(caches.Subscriptions.get(key).getPosition(), is(30));

                    if (fUpdateDuringCopy)
                        {
                        PagedTopic internal = (PagedTopic) ((SafeService) service).getService();
                        PagedTopicSubscription update = new PagedTopicSubscription(current);
                        update.removeSubscribers(one.getSubscriberId());
                        update.updateChannelAllocations(new SimpleChannelAllocationStrategy());
                        // coordinate the first config update with the close processor's subscription copy
                        try (CopyRace race = new CopyRace(current,
                                () -> PagedTopicConfigMap.updateSubscription(internal.getTopicConfigMap(), update)))
                            {
                            invokeClose(caches, one, partition, null);
                            assertTrue("the close processor must exercise the copy race", race.f_triggered.get());
                            race.awaitUpdate();
                            assertThat(current.getOwningSubscriber(5), is(two.getSubscriberId()));
                            }

                        Eventually.assertDeferred(() -> two.getChannels().length + three.getChannels().length, is(17));
                        receiveAndCommit(two, received);
                        receiveAndCommit(three, received);
                        receiveUncommitted(two);
                        }
                    else
                        {
                        // publish the first removal before its close fanout, so subscriber two owns channel 5
                        service.destroySubscription(subscriptionId, one.getSubscriberId());
                        assertThat(current.hasSubscriber(one.getSubscriberId()), is(false));
                        assertThat(current.getOwningSubscriber(5), is(two.getSubscriberId()));
                        Eventually.assertDeferred(() -> two.isOwner(5) && !three.isOwner(5), is(true));
                        receiveAndCommit(three, received);

                        // publish the second removal after the selected partition has chosen its subscription
                        // state but before it applies the intermediate ownership; two does not poll in between
                        AtomicBoolean updated = new AtomicBoolean();
                        invokeClose(caches, one, partition, () ->
                            {
                            CompletableFuture.runAsync(() -> service.destroySubscription(subscriptionId, two.getSubscriberId()))
                                    .orTimeout(1, TimeUnit.MINUTES).join();
                            assertThat(current.getOwningSubscriber(5), is(three.getSubscriberId()));
                            updated.set(true);
                            });
                        assertTrue("the close processor must exercise the channel walk race", updated.get());
                        Subscription afterFirstClose = caches.Subscriptions.get(key);
                        System.err.println("Channel walk first close partition state " + afterFirstClose);
                        assertThat("the first close must apply the intermediate channel owner",
                                afterFirstClose.getOwningSubscriber(), is(two.getSubscriberId()));
                        assertThat("the first close must roll back the prefetched channel position",
                                afterFirstClose.getPosition(), is(19));
                        }

                    two.close();
                    Eventually.assertDeferred(() -> three.getChannels().length, is(17));

                    try
                        {
                        while (received.size() < 510)
                            {
                            Subscriber.Element<String> element = three.receive().get(1, TimeUnit.MINUTES);
                            assertTrue("duplicate " + element.getValue(), received.add(element.getValue()));
                            }
                        }
                    finally
                        {
                        System.err.println((fUpdateDuringCopy ? "Snapshot copy" : "Channel walk")
                                + " handoff received " + received.size() + "/510");
                        System.err.println("Channel 5 partition state " + caches.Subscriptions.get(key));
                        }
                    assertThat(received.size(), is(510));
                    for (int c = 0; c < 17; c++)
                        {
                        for (int i = 0; i < 30; i++)
                            {
                            assertTrue(received.contains("Element-" + c + "-" + i));
                            }
                        }
                    }
                }
            }
        }

    private static void invokeClose(PagedTopicCaches caches, NamedTopicSubscriber<?> subscriber, int partition,
                                    Runnable beforeChannelWalk)
        {
        List<Subscription.Key> keys = new ArrayList<>();
        for (int p = 0; p < caches.getService().getPartitionCount(); p++)
            {
            keys.add(new Subscription.Key(p, 0, subscriber.getSubscriberGroupId()));
            }
        s_partition = partition;
        s_beforeChannelWalk = beforeChannelWalk;
        try
            {
            caches.Subscriptions.invokeAll(keys, new RacingCloseProcessor(subscriber.getSubscriberId()));
            }
        finally
            {
            s_beforeChannelWalk = null;
            }
        }

    private static PagedPosition receiveAndCommit(Subscriber<String> subscriber, Set<String> received) throws Exception
        {
        Map<Integer, Position> commits = new HashMap<>();
        PagedPosition position = null;
        for (int i = 0; i < 19; i++)
            {
            Subscriber.Element<String> element = subscriber.receive().get(1, TimeUnit.MINUTES);
            assertTrue("duplicate " + element.getValue(), received.add(element.getValue()));
            commits.put(element.getChannel(), element.getPosition());
            position = (PagedPosition) element.getPosition();
            }
        subscriber.commitAsync(commits).get(1, TimeUnit.MINUTES).values()
                .forEach(result -> assertTrue(result.toString(), result.isSuccess()));
        return position;
        }

    private static void receiveUncommitted(Subscriber<String> subscriber) throws Exception
        {
        for (int i = 0; i < 19; i++)
            {
            subscriber.receive().get(1, TimeUnit.MINUTES);
            }
        }

    /**
     * Runs the production close path, coordinating the selected partition with a config update.
     */
    public static class RacingCloseProcessor
            implements InvocableMap.EntryProcessor<Subscription.Key, Subscription, long[]>, ExternalizableLite
        {
        public RacingCloseProcessor()
            {
            }

        RacingCloseProcessor(SubscriberId id)
            {
            m_id = id;
            }

        @Override
        public long[] process(InvocableMap.Entry<Subscription.Key, Subscription> entry)
            {
            s_copy.set(entry.getKey().getPartitionId() == s_partition);
            if (Boolean.TRUE.equals(s_copy.get()))
                {
                System.err.println("Snapshot race reached partition " + s_partition);
                }
            try
                {
                Runnable beforeChannelWalk = s_beforeChannelWalk;
                if (Boolean.TRUE.equals(s_copy.get()) && beforeChannelWalk != null)
                    {
                    BinaryEntry<?, ?> binaryEntry = (BinaryEntry<?, ?>) entry;
                    BackingMapContext context = binaryEntry.getBackingMapContext();
                    PagedTopicPartition partition = new PagedTopicPartition(context.getManagerContext(),
                            PagedTopicCaches.Names.getTopicName(context.getCacheName()), entry.getKey().getPartitionId())
                        {
                        @Override
                        protected BackingMapContext getBackingMapContext(PagedTopicCaches.Names name)
                            {
                            if (name == PagedTopicCaches.Names.SUBSCRIPTIONS)
                                {
                                beforeChannelWalk.run();
                                }
                            return super.getBackingMapContext(name);
                            }
                        };
                    partition.closeSubscription(entry.getKey(), m_id);
                    return null;
                    }
                return new CloseSubscriptionProcessor(m_id).process(entry);
                }
            finally
                {
                s_copy.remove();
                }
            }

        @Override
        public void readExternal(DataInput in) throws IOException
            {
            m_id = ExternalizableHelper.readObject(in);
            }

        @Override
        public void writeExternal(DataOutput out) throws IOException
            {
            ExternalizableHelper.writeObject(out, m_id);
            }

        private SubscriberId m_id;
        }

    /**
     * Coordinates a genuine config update with the subscription copy. The source
     * lock decides whether that update can finish before the copy reads membership.
     */
    private static class CopyRace extends TreeMap<Long, SubscriberId> implements AutoCloseable
        {
        CopyRace(PagedTopicSubscription source, Runnable update) throws Exception
            {
            f_field = PagedTopicSubscription.class.getDeclaredField("m_mapSubscriber");
            f_field.setAccessible(true);
            f_original = (Map<Long, SubscriberId>) f_field.get(source);
            putAll(f_original);
            Field lockField = PagedTopicSubscription.class.getDeclaredField("f_lock");
            lockField.setAccessible(true);
            f_lock = (ReentrantLock) lockField.get(source);
            f_source = source;
            f_update = update;
            f_field.set(source, this);
            }

        @Override
        public Set<Long> keySet()
            {
            coordinateUpdate();
            return super.keySet();
            }

        @Override
        public Set<Map.Entry<Long, SubscriberId>> entrySet()
            {
            coordinateUpdate();
            return super.entrySet();
            }

        private void coordinateUpdate()
            {
            if (Boolean.TRUE.equals(s_copy.get()) && f_triggered.compareAndSet(false, true))
                {
                Thread writer = new Thread(() ->
                    {
                    try
                        {
                        f_update.run();
                        f_finished.complete(null);
                        }
                    catch (Throwable t)
                        {
                        f_finished.completeExceptionally(t);
                        }
                    }, "subscription-config-update");
                writer.setDaemon(true);
                writer.start();
                long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
                while (!f_finished.isDone() && !f_lock.hasQueuedThread(writer))
                    {
                    assertTrue("config update must finish or wait for the source snapshot lock",
                            System.nanoTime() < deadline);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                    }
                }
            }

        void awaitUpdate() throws Exception
            {
            f_finished.get(1, TimeUnit.MINUTES);
            }

        @Override
        public void close() throws Exception
            {
            try
                {
                if (f_triggered.get())
                    {
                    awaitUpdate();
                    }
                }
            finally
                {
                f_original.clear();
                f_original.putAll(this);
                f_field.set(f_source, f_original);
                }
            }

        private final Field f_field;
        private final Map<Long, SubscriberId> f_original;
        private final PagedTopicSubscription f_source;
        private final ReentrantLock f_lock;
        private final Runnable f_update;
        private final AtomicBoolean f_triggered = new AtomicBoolean();
        private final CompletableFuture<Void> f_finished = new CompletableFuture<>();
        }

    @ClassRule
    public static final SystemPropertyIsolation PROPERTIES = new SystemPropertyIsolation();

    private static final ThreadLocal<Boolean> s_copy = new ThreadLocal<>();
    private static volatile int s_partition;
    private static volatile Runnable s_beforeChannelWalk;
    }
