/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.internal.net.ResumableSelectionService;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.BusState;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.Connection;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.ConnectionState;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.EndPoint;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.channels.SelectableChannel;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * A migration unregisters the failed channel before queuing a separate reconnect.
 * Release or disconnect can finish between those two selector tasks.
 */
public class SocketBusReconnectTest
    {
    @Test
    public void shouldIgnoreReconnectAfterRelease() throws Exception
        {
        Runnable reconnect = pendingReconnect();
        m_bus.release(m_conn.getPeer());
        assertTrue(m_bus.f_released.await(10, TimeUnit.SECONDS));
        assertEquals(ConnectionState.FINAL, m_conn.m_state);
        assertObsolete(m_bus, reconnect);
        }

    @Test
    public void shouldIgnoreReconnectAfterDisconnect() throws Exception
        {
        Runnable reconnect = pendingReconnect();
        m_bus.disconnect(m_conn.getPeer());
        assertTrue(m_bus.f_disconnected.await(10, TimeUnit.SECONDS));
        assertEquals(ConnectionState.DEFUNCT, m_conn.m_state);
        assertObsolete(m_bus, reconnect);
        }

    @Test
    public void shouldIgnoreReconnectWhileBusIsClosing() throws Exception
        {
        Runnable reconnect = pendingReconnect();

        // close on the single selector so queued connection shutdown cannot run yet
        FutureTask<Void> check = new FutureTask<>(() ->
            {
            m_bus.close();
            m_bus.verifyState(BusState.CLOSING);
            assertEquals(ConnectionState.ACTIVE, m_conn.m_state);
            assertObsolete(m_bus, reconnect);
            }, null);
        m_bus.scheduleUnsafeTask(check, 0L);
        check.get(10, TimeUnit.SECONDS);
        }

    @Test
    public void shouldKeepInboundReplacement() throws Exception
        {
        connect();
        // a successful handoff must renew the budget for the next failure
        for (int i = 0; i <= RETRY_LIMIT; i++)
            {
            Socket previous = m_bus.m_socket;
            startMigration();
            Runnable stale = m_bus.awaitReconnect();
            m_peer.awaitReconnect().run();
            awaitReady();

            Socket replacement = m_bus.m_socket;
            assertNotNull(replacement);
            assertNotSame(previous, replacement);
            assertTrue(previous.isClosed());
            assertTrue(replacement.isConnected());
            assertEquals(m_peer.m_socket.getLocalSocketAddress(), replacement.getRemoteSocketAddress());
            assertObsolete(m_bus, stale);
            assertSame(replacement, m_bus.m_socket);
            assertTrue(replacement.getChannel().isOpen());
            }
        }

    @Test
    public void shouldRetryInitialSocketSetup() throws Exception
        {
        EndPoint peer = m_peer.getLocalEndPoint();
        m_bus.m_fCapture = true;
        m_bus.m_fFailSetup = true;
        m_bus.connect(peer);
        Connection conn  = m_bus.ensureConnection(peer);
        Runnable   retry = m_bus.awaitReconnect();
        assertEquals(ConnectionState.OPEN, conn.m_state);
        assertTrue(m_bus.m_socket.isClosed());

        m_bus.m_fFailSetup = false;
        retry.run();
        awaitReady();
        assertSame(conn, m_bus.ensureConnection(peer));
        assertEquals(ConnectionState.ACTIVE, conn.m_state);
        assertEquals(2, m_bus.m_cSetups);
        }

    @Test
    public void shouldReportFailureWhenRetriesAreExhausted() throws Exception
        {
        connect();
        startMigration();
        Connection other = m_peer.ensureConnection(m_bus.getLocalEndPoint());
        m_bus.awaitReconnect(); // hold the other peer's retry
        int cOpens = m_peer.m_cSetups;
        m_peer.m_fFailSetup = true;
        for (int i = 0; i < RETRY_LIMIT; i++)
            {
            m_peer.awaitReconnect().run();
            }

        assertTrue(m_peer.f_disconnected.await(10, TimeUnit.SECONDS));
        assertEquals(ConnectionState.DEFUNCT, other.m_state);
        assertEquals(cOpens + RETRY_LIMIT, m_peer.m_cSetups);
        assertTrue(m_peer.m_disconnectCause instanceof ConnectException);
        assertTrue(m_peer.f_reconnect.isEmpty());
        }

    @Test
    public void shouldIgnoreSupersededRetryAfterFailedSetup() throws Exception
        {
        connect();
        startMigration();
        Runnable   retry = m_peer.awaitReconnect();
        m_bus.awaitReconnect(); // hold the junior peer's attempt

        Socket original = m_peer.m_socket;
        m_peer.m_fFailSetup = true;
        retry.run();
        Runnable current = m_peer.awaitReconnect();
        m_peer.m_fFailSetup = false;

        // This transport uses the failed channel itself as the retry identity.
        Socket failed = m_peer.m_socket;
        assertNotSame(original, failed);
        assertTrue(failed.isClosed());
        assertObsolete(m_peer, retry);
        current.run();
        awaitReady();
        assertNotSame(failed, m_peer.m_socket);
        assertTrue(m_peer.m_socket.getChannel().isOpen());
        }

    private Runnable pendingReconnect() throws Exception
        {
        connect();
        m_peer.close();
        return m_bus.awaitReconnect();
        }

    private void startMigration()
        {
        Connection other = m_peer.ensureConnection(m_bus.getLocalEndPoint());
        m_peer.m_fCapture = true;
        other.migrate(new ConnectException("test migration"));
        }

    private static void assertObsolete(TestBus bus, Runnable reconnect)
        {
        Socket socket = bus.m_socket;
        reconnect.run();
        assertSame(socket, bus.m_socket);
        }

    @Before
    public void openBuses() throws Exception
        {
        m_bus  = new TestBus();
        m_peer = new TestBus();
        m_bus.open();
        m_peer.open();
        }

    private void connect() throws Exception
        {
        m_bus.connect(m_peer.getLocalEndPoint());
        awaitReady();

        // only the junior peer backs off on the first ordinary failure
        if (!m_bus.junior(m_peer.getLocalEndPoint()))
            {
            TestBus temp = m_bus;
            m_bus  = m_peer;
            m_peer = temp;
            }
        m_conn = m_bus.ensureConnection(m_peer.getLocalEndPoint());
        m_bus.m_fCapture = true;
        }

    @After
    public void close() throws Exception
        {
        m_bus.close();
        m_peer.close();
        assertTrue(m_bus.f_closed.await(10, TimeUnit.SECONDS));
        assertTrue(m_peer.f_closed.await(10, TimeUnit.SECONDS));
        }

    private void awaitReady() throws InterruptedException
        {
        long lDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!m_bus.active() || !m_peer.active())
            {
            assertTrue("peers did not connect", System.nanoTime() < lDeadline);
            Thread.sleep(5);
            }
        }

    private static final int RETRY_LIMIT = 3;

    private TestBus    m_bus;
    private TestBus    m_peer;
    private Connection m_conn;

    private static class TestBus extends SocketMessageBus
        {
        TestBus() throws IOException
            {
            this(driver());
            }

        private TestBus(SocketBusDriver driver) throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            setEventCollector(new Collector<Event>()
                {
                public void add(Event event)
                    {
                    try
                        {
                        switch (event.getType())
                            {
                            case DISCONNECT:
                                m_disconnectCause = event.getContent();
                                f_disconnected.countDown();
                                break;
                            case RELEASE:    f_released.countDown(); break;
                            case CLOSE:      f_closed.countDown(); break;
                            default: break;
                            }
                        }
                    finally
                        {
                        event.dispose();
                        }
                    }

                public void flush() {}
                });
            }

        private static SocketBusDriver driver()
            {
            ResumableSelectionService service = new ResumableSelectionService(r ->
                {
                Thread thread = new Thread(r, "SocketBusReconnectTest");
                thread.setDaemon(true);
                return thread;
                });
            service.setIdleTimeout(10L);
            SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb").setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE).setSelectionService(service)
                    .setSocketReconnectDelayMillis(DELAY).setSocketReconnectLimit(RETRY_LIMIT));
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        boolean active()
            {
            return getConnections().stream().anyMatch(c -> c.m_state == ConnectionState.ACTIVE && c.m_handler == c);
            }

        boolean junior(EndPoint peer)
            {
            Connection conn = ensureConnection(peer);
            return comparePeerSeniority(peer, usesPeerIdentity(conn.getProtocolVersion()) ? conn.m_uuidPeer : null) > 0;
            }

        Runnable awaitReconnect() throws InterruptedException
            {
            Runnable task = f_reconnect.poll(10, TimeUnit.SECONDS);
            assertNotNull("missing delayed reconnect", task);
            return task;
            }

        @Override
        protected void configureSocket(Socket socket) throws IOException
            {
            ++m_cSetups;
            m_socket = socket;
            if (m_fFailSetup)
                {
                throw new ConnectException("test socket setup failure");
                }
            super.configureSocket(socket);
            }

        @Override
        protected void scheduleUnsafeTask(SelectableChannel channel, Runnable task, long cMillis)
            {
            if (m_fCapture && cMillis == DELAY)
                {
                if (m_channelFailed == channel)
                    {
                    m_channelFailed = null;
                    f_reconnect.add(task);
                    return;
                    }
                m_channelFailed = channel;
                cMillis = 0; // let the unregister task run on its normal selector
                }
            super.scheduleUnsafeTask(channel, task, cMillis);
            }

        private static final long DELAY = 1234L;

        private volatile int               m_cSetups;
        private volatile Socket            m_socket;
        private volatile Object            m_disconnectCause;
        private volatile boolean           m_fFailSetup;
        private volatile boolean           m_fCapture;
        private volatile SelectableChannel m_channelFailed;

        final BlockingQueue<Runnable> f_reconnect    = new LinkedBlockingQueue<>();
        final CountDownLatch          f_disconnected = new CountDownLatch(1);
        final CountDownLatch          f_released     = new CountDownLatch(1);
        final CountDownLatch          f_closed       = new CountDownLatch(1);
        }
    }
