/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package util;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.common.base.Continuation;

import common.AbstractFunctionalTest;
import common.SystemPropertyResource;

import com.tangosol.coherence.component.net.Packet;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid$PollArray;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.InvocationService$InvocationRequest;

import com.tangosol.net.AbstractInvocable;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.InvocationService;
import com.tangosol.net.Member;
import com.tangosol.net.NonBlockingInvocable;
import com.tangosol.net.RequestTimeoutException;

import java.io.NotSerializableException;

import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verify that ordered replies reach the caller that submitted each query.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
public class OrderedInvocationTests
        extends AbstractFunctionalTest
    {
    public OrderedInvocationTests()
        {
        super("ordered-invocation-cache-config.xml");
        }

    @BeforeClass
    public static void _startup()
        {
        s_cluster = new SystemPropertyResource("coherence.cluster", "OrderedInvocationTests-" + UUID.randomUUID());
        AbstractFunctionalTest._startup();
        }

    @AfterClass
    public static void _shutdown()
        {
        try (SystemPropertyResource ignored = s_cluster)
            {
            AbstractFunctionalTest._shutdown();
            }
        }

    @Test
    public void shouldCorrelateInOrderReplies() throws Exception
        {
        checkReplies(false, Gate.B);
        }

    @Test
    public void shouldCorrelateDeferredReply() throws Exception
        {
        checkReplies(true, Gate.B);
        }

    @Test
    public void shouldCorrelateDeferredSerializationFailure() throws Exception
        {
        checkReplies(true, Gate.UNSERIALIZABLE);
        }

    private void checkReplies(boolean fReverse, Gate gateB) throws Exception
        {
        String     sServer = m_testName.getMethodName();
        Properties props   = new Properties();

        // let the OS allocate the receiver's JMX port when suites run in parallel
        props.setProperty("com.sun.management.jmxremote.port", "0");

        ExecutorService callers = Executors.newFixedThreadPool(2);
        try
            {
            InvocationService      service = (InvocationService) getFactory().ensureService("OrderedInvocation");
            Grid$PollArray         polls   = ((Grid) ((SafeService) service).getRunningService()).getPollArray();
            CoherenceClusterMember server  = startCacheServer(sServer, "util", getCacheConfigPath(), props);
            int                    nId     = server.submit(() ->
                {
                Grid grid = (Grid) ((SafeService) CacheFactory.getService("OrderedInvocation")).getRunningService();
                assertTrue(grid.getDaemonPool().isStarted());
                assertTrue(grid.getDaemonPool().getDaemonCount() >= 2);
                return grid.getThisMember().getId();
                }).get(30, SECONDS);

            Eventually.assertDeferred(() -> service.getInfo().getServiceMember(nId), notNullValue(), within(10, SECONDS));
            Member member = service.getInfo().getServiceMember(nId);
            assertNotEquals(service.getCluster().getLocalMember(), member);

            // wait for A to enter the receiver's pool before submitting B
            Future<Map> a    = callers.submit(() -> service.query(new OrderedTask(Gate.A), Collections.singleton(member)));
            long        lIdA = Gate.A.awaitArrival(server, polls);
            Future<Map> b    = callers.submit(() -> service.query(new OrderedTask(gateB), Collections.singleton(member)));
            long        lIdB = gateB.awaitArrival(server, polls);
            assertNotEquals(lIdA, lIdB);
            assertNotNull(polls.get(lIdA));
            assertNotNull(polls.get(lIdB));

            if (fReverse)
                {
                gateB.finish(server);
                assertFalse("B replied ahead of A", b.isDone());
                Gate.A.finish(server);
                }
            else
                {
                Gate.A.finish(server);
                gateB.finish(server);
                }

            try
                {
                assertReply(a, member, Gate.A, lIdA);
                assertReply(b, member, gateB, lIdB);
                }
            finally
                {
                // check normal and timeout cleanup before interrupting callers or stopping the receiver
                if (a.isDone() && b.isDone())
                    {
                    Eventually.assertDeferred(() -> polls.get(lIdA) == null && polls.get(lIdB) == null,
                            is(true), within(5, SECONDS));
                    System.out.printf("%s: polls %d and %d unregistered%n", sServer, lIdA, lIdB);
                    }
                }
            }
        finally
            {
            callers.shutdownNow();
            stopCacheServer(sServer, true);
            assertTrue(callers.awaitTermination(5, SECONDS));
            }
        }

    private static void assertReply(Future<Map> query, Member member, Gate gate, long lId)
            throws Exception
        {
        try
            {
            Map<?, ?> result = query.get(20, SECONDS);
            System.out.printf("Query %s (poll %d) returned %s from member %d%n",
                    gate, lId, result.get(member), member.getId());
            if (gate == Gate.UNSERIALIZABLE)
                {
                // query returns a NonBlockingInvocable's exception as the member result
                assertEquals(Collections.singleton(member), result.keySet());
                assertThat(result.get(member), instanceOf(Throwable.class));
                Throwable cause = (Throwable) result.get(member);
                while (cause.getCause() != null && cause.getCause() != cause)
                    {
                    cause = cause.getCause();
                    }
                assertThat(cause, instanceOf(NotSerializableException.class));
                }
            else
                {
                assertEquals(Collections.singletonMap(member, gate.name()), result);
                }
            }
        catch (ExecutionException e)
            {
            if (e.getCause() instanceof RequestTimeoutException)
                {
                throw new AssertionError("Query " + gate + " (poll " + lId
                        + ") timed out after both workers completed", e.getCause());
                }
            throw e;
            }
        }

    // ----- receiver barriers ----------------------------------------------

    /** Each test starts a fresh receiver JVM with one gate per query. */
    private enum Gate
        {
        A, B, UNSERIALIZABLE;

        long awaitArrival(CoherenceClusterMember server, Grid$PollArray polls) throws Exception
            {
            // reconstruct the sender's full poll id from the three bytes carried on the wire
            long lId = server.submit(() -> f_pollId.get(5, SECONDS)).get(10, SECONDS);
            return Packet.translateTrint(Packet.makeTrint(lId), polls.getFirstIndex());
            }

        void finish(CoherenceClusterMember server) throws Exception
            {
            assertTrue("Worker did not finish " + this, server.submit(() ->
                {
                f_release.countDown();
                return f_finished.await(5, SECONDS);
                }).get(10, SECONDS));
            }

        final CompletableFuture<Long> f_pollId   = new CompletableFuture<>();
        final CountDownLatch          f_release  = new CountDownLatch(1);
        final CountDownLatch          f_finished = new CountDownLatch(1);
        }

    /**
     * With an ordinary Invocable the service calls proceed after run returns.
     * Using the continuation lets the worker signal the test only after the
     * service has sent or deferred the reply.
     */
    public static class OrderedTask
            extends AbstractInvocable
            implements NonBlockingInvocable
        {
        OrderedTask(Gate gate)
            {
            f_sResult = gate.name();
            }

        @Override
        public boolean isRespondInOrder()
            {
            return true;
            }

        @Override
        public long getRequestTimeoutMillis()
            {
            return 15_000L;
            }

        @Override
        public void run()
            {
            throw new AssertionError("Expected a continuation");
            }

        @Override
        @SuppressWarnings("unchecked")
        public void run(Continuation cont)
            {
            Gate                                gate    = Gate.valueOf(f_sResult);
            InvocationService$InvocationRequest request = (InvocationService$InvocationRequest) cont;
            gate.f_pollId.complete(request.getFromPollId());
            assertTrue(request.isRespondInOrder());
            try
                {
                assertTrue("Worker was not released", gate.f_release.await(10, SECONDS));
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
                }
            cont.proceed(gate == Gate.UNSERIALIZABLE ? new Object() : f_sResult);
            gate.f_finished.countDown();
            }

        private final String f_sResult;
        }

    private static SystemPropertyResource s_cluster;
    }
