/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package topics;

import com.oracle.bedrock.junit.CoherenceClusterResource;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.JMXManagementMode;
import com.oracle.bedrock.runtime.coherence.options.LocalHost;
import com.oracle.bedrock.runtime.coherence.options.LocalStorage;
import com.oracle.bedrock.runtime.coherence.options.Logging;
import com.oracle.bedrock.runtime.coherence.options.RoleName;
import com.oracle.bedrock.runtime.coherence.options.WellKnownAddress;
import com.oracle.bedrock.runtime.java.options.IPv4Preferred;
import com.oracle.bedrock.runtime.options.DisplayName;

import com.oracle.bedrock.junit.SessionBuilders;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.options.CacheConfig;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.concurrent.RemoteRunnable;
import com.oracle.bedrock.runtime.java.options.SystemProperty;

import com.oracle.bedrock.testsupport.junit.TestLogs;

import com.oracle.coherence.common.base.Classes;
import com.tangosol.coherence.config.Config;

import com.tangosol.internal.net.ConfigurableCacheFactorySession;
import com.tangosol.internal.net.topic.NamedTopicSubscriber;
import com.tangosol.internal.util.invoke.Lambdas;

import com.tangosol.net.ExtensibleConfigurableCacheFactory;
import com.tangosol.net.Session;

import com.tangosol.net.topic.NamedTopic;
import com.tangosol.net.topic.Position;
import com.tangosol.net.topic.Publisher;
import com.tangosol.net.topic.Subscriber;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;

import org.junit.Test;
import org.junit.runner.RunWith;

import org.junit.runners.Parameterized;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.oracle.bedrock.testsupport.deferred.Eventually.assertDeferred;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.number.OrderingComparison.greaterThan;

/**
 * @author jk 2015.05.28
 */
@RunWith(Parameterized.class)
@SuppressWarnings("unchecked")
public class NamedTopicTests
        extends AbstractNamedTopicTests
    {
    // ----- constructors ---------------------------------------------------

    public NamedTopicTests(String sSerializer)
        {
        super(sSerializer);
        }

    @BeforeClass
    public static void setupClass()
        {
        System.setProperty(LocalStorage.PROPERTY, "false");
        }

    @Before
    public void logStart()
        {
        String sMsg = ">>>>> Starting test: " + m_testWatcher.getMethodName();
        for (CoherenceClusterMember member : cluster.getCluster())
            {
            member.submit(() ->
                {
                System.err.println(sMsg);
                System.err.flush();
                return null;
                }).join();
            }
        }

    @After
    public void logEnd()
        {
        String sMsg = ">>>>> Finished test: " + m_testWatcher.getMethodName();
        for (CoherenceClusterMember member : cluster.getCluster())
            {
            member.submit(() ->
                {
                System.err.println(sMsg);
                System.err.flush();
                return null;
                }).join();
            }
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
        System.setProperty("com.oracle.coherence.common.internal.util.HeapDump.Bug-27585336-tmb-migration", "true");

        String sHost = LocalPlatform.get().getLoopbackAddress().getHostAddress();
        System.setProperty("coherence.localhost", sHost);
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
    public void shouldDestroy() throws Exception
        {
        String             sTopicName = ensureTopicName(m_sSerializer + "-topic-foo");
        NamedTopic<String> topic      = getSession().getTopic(sTopicName);

        Subscriber<String> foo = topic.createSubscriber(Subscriber.inGroup("foo"));

        topic.createPublisher().publish("value-1").get(1, TimeUnit.MINUTES);

        CompletableFuture<Subscriber.Element<String>> future1 = foo.receive();
        CompletableFuture<Subscriber.Element<String>> future2 = foo.receive();

        Thread.sleep(5000);

        topic.destroySubscriberGroup("foo");

        future1.handle((v, err) ->
            {
            if (err != null)
                {
                err.printStackTrace();
                }

            return null;
            });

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

    @Test
    public void shouldReconnectOnReceiveAfterIdleReconnectAttempt() throws Exception
        {
        assertReceiveAfterIdleReconnectAttempt(false);
        }

    @Test
    public void shouldReconnectOnBatchReceiveAfterIdleReconnectAttempt() throws Exception
        {
        assertReceiveAfterIdleReconnectAttempt(true);
        }

    // ----- helper methods -------------------------------------------------

    private void assertReceiveAfterIdleReconnectAttempt(boolean fBatch) throws Exception
        {
        NamedTopic<String> topic = ensureTopic(m_sSerializer);

        try (NamedTopicSubscriber<String> subscriber = (NamedTopicSubscriber<String>) topic.createSubscriber(Subscriber.inGroup("idle"));
             Publisher<String>            publisher  = topic.createPublisher())
            {
            publisher.publish("value").get(1, TimeUnit.MINUTES);

            int cReconnect = subscriber.getAutoReconnectTaskCount();
            subscriber.disconnect();

            // wait until the one-shot reconnect task has observed the empty receive queue
            assertDeferred(subscriber::getAutoReconnectTaskCount, greaterThan(cReconnect));
            assertThat(subscriber.isDisconnected(), is(true));

            Subscriber.Element<String> element = fBatch
                    ? subscriber.receive(1).get(30, TimeUnit.SECONDS).get(0)
                    : subscriber.receive().get(30, TimeUnit.SECONDS);
            assertThat(element, is(notNullValue()));
            assertThat(element.getValue(), is("value"));
            assertThat(subscriber.isConnected(), is(true));
            }
        }

    @Override
    protected Session getSession()
        {
        return new ConfigurableCacheFactorySession(getECCF(), Classes.getContextClassLoader());
        }

    protected ExtensibleConfigurableCacheFactory getECCF()
        {
        return (ExtensibleConfigurableCacheFactory) cluster
            .createSession(SessionBuilders.storageDisabledMember());
        }

    @Override
    protected void runInCluster(RemoteRunnable runnable)
        {
        cluster.getCluster().forEach((member) -> member.submit(runnable));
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

    // ----- constants ------------------------------------------------------

    public static final int STORAGE_MEMBER_COUNT = 2;

    public static final String CACHE_CONFIG_FILE = "topic-cache-config.xml";

    @ClassRule
    public static TestLogs s_testLogs = new TestLogs(NamedTopicTests.class);

    @ClassRule
    public static CoherenceClusterResource cluster =
            new CoherenceClusterResource()
                    .with(ClusterName.of(Config.getProperty("coherence.cluster", "TopicTests")),
                            Logging.at(9),
                            CacheConfig.of(CACHE_CONFIG_FILE),
                            LocalHost.only(),
                            WellKnownAddress.of("127.0.0.1"),
                            JMXManagementMode.ALL,
                            IPv4Preferred.yes(),
                            SystemProperty.of("coherence.topic.publisher.close.timeout", "2s"),
                            SystemProperty.of("coherence.management.remote", "true"),
                            SystemProperty.of("coherence.management.refresh.expiry", "1ms"),
                            SystemProperty.of("com.oracle.coherence.common.internal.util.HeapDump.Bug-27585336-tmb-migration", "true"),
                            SystemProperty.of(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY,
                            Config.getProperty(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY)))
                    .include(STORAGE_MEMBER_COUNT,
                             CoherenceClusterMember.class,
                             DisplayName.of("NamedTopicTests"),
                             RoleName.of("storage"),
                             s_testLogs.builder());
    }
