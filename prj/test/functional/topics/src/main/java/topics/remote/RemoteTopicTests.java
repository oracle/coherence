/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package topics.remote;

import com.oracle.bedrock.junit.CoherenceClusterResource;
import com.oracle.bedrock.junit.SessionBuilders;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.JMXManagementMode;
import com.oracle.bedrock.runtime.coherence.options.CacheConfig;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.coherence.options.LocalHost;
import com.oracle.bedrock.runtime.coherence.options.LocalStorage;
import com.oracle.bedrock.runtime.coherence.options.Logging;
import com.oracle.bedrock.runtime.coherence.options.RoleName;
import com.oracle.bedrock.runtime.coherence.options.WellKnownAddress;
import com.oracle.bedrock.runtime.concurrent.RemoteRunnable;
import com.oracle.bedrock.runtime.java.options.IPv4Preferred;
import com.oracle.bedrock.runtime.java.options.SystemProperty;
import com.oracle.bedrock.runtime.options.DisplayName;
import com.oracle.bedrock.testsupport.junit.TestLogs;
import com.oracle.coherence.common.base.Classes;
import com.tangosol.coherence.component.net.extend.RemoteSubscriber;
import com.tangosol.coherence.component.util.safeNamedTopic.SafeSubscriberConnector;
import com.tangosol.coherence.config.Config;
import com.tangosol.internal.net.ConfigurableCacheFactorySession;
import com.tangosol.internal.net.topic.NamedTopicSubscriber;
import com.tangosol.internal.net.topic.SubscriberConnector;
import com.tangosol.internal.util.invoke.Lambdas;
import com.tangosol.net.ExtensibleConfigurableCacheFactory;
import com.tangosol.net.Invocable;
import com.tangosol.net.InvocationService;
import com.tangosol.net.Member;
import com.tangosol.net.MemberIdentity;
import com.tangosol.net.Session;
import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Position;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Subscriber;
import com.tangosol.util.Binary;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import topics.AbstractNamedTopicTests;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedList;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;

@RunWith(Parameterized.class)
public class RemoteTopicTests
        extends AbstractNamedTopicTests
    {
    public RemoteTopicTests(String sSerializer)
        {
        super(sSerializer);
        }

    @BeforeClass
    public static void setupClass()
        {
        System.setProperty(LocalStorage.PROPERTY, "false");
        }

    // ----- test lifecycle methods -----------------------------------------

    @Parameterized.Parameters(name = "serializer={0} extend={1}")
    public static Collection<Object[]> parameters()
        {
        return Arrays.asList(new Object[][]
            {
            {"pof"}, {"java"}
            });
        }

    @BeforeClass
    public static void setup() throws Exception
        {
        System.setProperty("coherence.topic.publisher.close.timeout", "2s");
        System.setProperty("coherence.topic.reconnect.wait", "1s");
        System.setProperty("com.oracle.coherence.common.internal.util.HeapDump.Bug-27585336-tmb-migration", "true");

        String sHost = LocalPlatform.get().getLoopbackAddress().getHostAddress();
        System.setProperty("coherence.localhost", sHost);
        System.setProperty("coherence.cluster", CLUSTER_NAME);
        System.setProperty("coherence.cacheconfig", "client-cache-config.xml");
        }

    // ----- test methods ---------------------------------------------------

    @Test
    public void shouldReplayElementAfterSeekByTimestamp() throws Exception
        {
        NamedTopic<String> topic = ensureTopic(m_sSerializer + "-rewindable");

        try (Subscriber<String> subscriber = topic.createSubscriber(Subscriber.CompleteOnEmpty.enabled());
             Publisher<String> publisher = topic.createPublisher(Publisher.OrderBy.id(0)))
            {
            publisher.publish("tail").get(1, TimeUnit.MINUTES);
            Subscriber.Element<String> tail = subscriber.receive().get(1, TimeUnit.MINUTES);

            assertThat(subscriber.receive().get(1, TimeUnit.MINUTES), is(nullValue()));
            Position position = subscriber.seek(tail.getChannel(), tail.getTimestamp().minusMillis(1));
            assertThat(position, is(notNullValue()));
            Subscriber.Element<String> replayed = subscriber.receive().get(1, TimeUnit.MINUTES);
            assertThat(replayed, is(notNullValue()));
            assertThat(replayed.getPosition(), is(tail.getPosition()));
            assertThat(replayed.getValue(), is("tail"));
            }
        }

    @Test
    public void shouldRollBackOneCommittedElementOnTimestampSeek() throws Exception
        {
        NamedTopic<String> topic = ensureTopic(m_sSerializer + "-rewindable");

        try (Subscriber<String> subscriber = topic.createSubscriber(Subscriber.inGroup("billing"),
                                                                   Subscriber.CompleteOnEmpty.enabled());
             Publisher<String> publisher = topic.createPublisher(Publisher.OrderBy.id(0)))
            {
            publisher.publish("pending").get(1, TimeUnit.MINUTES);
            Subscriber.Element<String> pending = subscriber.receive().get(1, TimeUnit.MINUTES);
            assertThat(pending.commit().getStatus(), is(Subscriber.CommitResultStatus.Committed));

            subscriber.seek(pending.getChannel(), pending.getTimestamp().minusMillis(1));
            Subscriber.Element<String> replayed = subscriber.receive().get(1, TimeUnit.MINUTES);
            assertThat(replayed, is(notNullValue()));
            assertThat(replayed.getPosition(), is(pending.getPosition()));
            assertThat(replayed.getValue(), is("pending"));
            }
        }

    @Test
    public void shouldSeekToTailAtOrAfterTailTimestamp() throws Exception
        {
        NamedTopic<String> topic = ensureTopic();

        try (Subscriber<String> subscriber = topic.createSubscriber();
             Publisher<String> publisher = topic.createPublisher(Publisher.OrderBy.id(0)))
            {
            publisher.publish("tail").get(1, TimeUnit.MINUTES);
            Subscriber.Element<String> tail = subscriber.receive().get(1, TimeUnit.MINUTES);
            int nChannel = tail.getChannel();

            subscriber.seekToHead(nChannel);
            assertThat(subscriber.seek(nChannel, tail.getTimestamp()), is(tail.getPosition()));
            subscriber.seekToHead(nChannel);
            assertThat(subscriber.seek(nChannel, tail.getTimestamp().plusMillis(1)), is(tail.getPosition()));

            publisher.publish("next").get(1, TimeUnit.MINUTES);
            assertThat(subscriber.receive().get(1, TimeUnit.MINUTES).getValue(), is("next"));
            }
        }

    @Test
    public void shouldSeekByTimestampOnEmptyChannel() throws Exception
        {
        NamedTopic<String> topic = ensureTopic();
        int nChannel = 0;

        try (Subscriber<String> subscriber = topic.createSubscriber();
             Publisher<String> publisher = topic.createPublisher(Publisher.OrderBy.id(nChannel)))
            {
            assertThat(subscriber.seek(nChannel, Instant.EPOCH), is(nullValue()));

            publisher.publish("first").get(1, TimeUnit.MINUTES);
            assertThat(subscriber.receive().get(1, TimeUnit.MINUTES).getValue(), is("first"));
            }
        }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldReceiveSpecifiedNumberOfMessages() throws Exception
        {
        NamedTopic<String> topic  = ensureTopic();
        int                nCount = 10;

        try (Publisher<String>            publisher  = topic.createPublisher(Publisher.OrderBy.id(0));
             NamedTopicSubscriber<String> subscriber = (NamedTopicSubscriber<String>) topic.createSubscriber())
            {
            SubscriberConnector<String> connector = subscriber.getConnector();
            if (connector instanceof SafeSubscriberConnector<String>)
                {
                connector = ((SafeSubscriberConnector<String>) connector).ensureRunningConnector();
                }

            RemoteSubscriber<String> grpcConnector = (RemoteSubscriber<String>) connector;

            publisher.publish("Message 0").get(1, TimeUnit.MINUTES);

            Subscriber.Element<String> element = subscriber.receive().get(1, TimeUnit.MINUTES);
            assertThat(element, is(notNullValue()));
            assertThat(element.getValue(), is("Message 0"));

            int nChannel = element.getChannel();

            for (int i = 0; i < nCount; i++)
                {
                publisher.publish("Message " + i).get(1, TimeUnit.MINUTES);
                }

            Queue<Binary> queue = new LinkedList<>();

            SubscriberConnector.ReceiveHandler handler = (lVersion, result, error, continuation) ->
                {
                queue.addAll(result.getElements());
                if (continuation != null)
                    {
                    continuation.onContinue();
                    }
                };

            grpcConnector.receive(subscriber, nChannel, null, 0L, 2, handler).get(1, TimeUnit.MINUTES);
            assertThat(queue.size(), is(2));

            grpcConnector.receive(subscriber, nChannel, null, 0L, 1, handler).get(1, TimeUnit.MINUTES);
            assertThat(queue.size(), is(3));
            }

        }

    @Test
    public void shouldDestroy() throws Exception
        {
        String             sTopicName = ensureTopicName(m_sSerializer + "-topic-foo");
        NamedTopic<String> topic      = getSession().getTopic(sTopicName);

        Subscriber<String> foo = topic.createSubscriber(Subscriber.inGroup("foo"));

        topic.createPublisher().publish("value-1").get(1, TimeUnit.MINUTES);

        CompletableFuture<Subscriber.Element<String>> future1 = foo.receive();
        CompletableFuture<Subscriber.Element<String>> future2 = foo.receive();

        assertThat(future1.get(1, TimeUnit.MINUTES).getValue(), is("value-1"));

        topic.destroySubscriberGroup("foo");

        future2.handle((v, err) ->
            {
            if (err != null)
                {
                err.printStackTrace();
                }

            return null;
            });

       // Thread.sleep(60000);
        }

    // ----- helper methods -------------------------------------------------

    @Override
    protected Session getSession()
        {
        return new ConfigurableCacheFactorySession(getECCF(), Classes.getContextClassLoader());
        }

    protected ExtensibleConfigurableCacheFactory getECCF()
        {
        return (ExtensibleConfigurableCacheFactory) cluster
            .createSession(SessionBuilders.extendClient("client-cache-config.xml"));
        }

    @Override
    protected void runInCluster(RemoteRunnable runnable)
        {
        cluster.getCluster().forEach((member) -> member.submit(runnable));
        }

    @Override
    @SuppressWarnings("unchecked")
    protected <R> R runOnServer(Invocable invocable)
        {
        InvocationService service = (InvocationService) getECCF().ensureService("RemoteInvocation");
        Map<Member, R>    map     = service.query(invocable, null);
        return map.isEmpty() ? null : map.values()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        }

    @Override
    protected int getStorageMemberCount()
        {
        return STORAGE_MEMBER_COUNT;
        }

    @Override
    protected String getCoherenceCacheConfig()
        {
        return CACHE_CONFIG_FILE;
        }

    // ----- data members ---------------------------------------------------

    public static final int STORAGE_MEMBER_COUNT = 2;

    public static final String CLUSTER_NAME = getClusterName();

    public static final String CACHE_CONFIG_FILE = "topic-cache-config.xml";

    @ClassRule
    public static TestLogs s_testLogs = new TestLogs(RemoteTopicTests.class);

    @ClassRule
    public static CoherenceClusterResource cluster =
            new CoherenceClusterResource()
                    .with(ClusterName.of(CLUSTER_NAME),
                            Logging.at(5),
                            CacheConfig.of(CACHE_CONFIG_FILE),
                            LocalHost.only(),
                            WellKnownAddress.of("127.0.0.1"),
                            JMXManagementMode.ALL,
                            IPv4Preferred.yes(),
                            SystemProperty.of("coherence.topic.publisher.close.timeout", "2s"),
                            SystemProperty.of("coherence.topic.reconnect.wait", "1s"),
                            SystemProperty.of("coherence.management.remote", "true"),
                            SystemProperty.of("coherence.invocation.enabled", true),
                            SystemProperty.of("coherence.management.refresh.expiry", "1ms"),
                            SystemProperty.of("com.oracle.coherence.common.internal.util.HeapDump.Bug-27585336-tmb-migration", "true"),
                            SystemProperty.of(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY,
                            Config.getProperty(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY)))
                    .include(STORAGE_MEMBER_COUNT,
                             CoherenceClusterMember.class,
                             DisplayName.of("storage"),
                             RoleName.of("storage"),
                             s_testLogs.builder());

    private static String getClusterName()
        {
        String sCluster = Config.getProperty("coherence.cluster");
        if (sCluster == null)
            {
            return RemoteTopicTests.class.getSimpleName();
            }

        String sSuffix    = "-RT";
        int    cMaxPrefix = MemberIdentity.MEMBER_IDENTITY_LIMIT - sSuffix.length();
        return sCluster.substring(0, Math.min(sCluster.length(), cMaxPrefix)) + sSuffix;
        }
    }
