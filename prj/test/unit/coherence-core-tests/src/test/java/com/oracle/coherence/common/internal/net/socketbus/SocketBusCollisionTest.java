/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.internal.net.ResumableSelectionService;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.Connection;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.HandshakeHandler;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.HandshakePhase;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;
import com.oracle.coherence.common.net.exabus.util.UrlEndPoint;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A delayed simultaneous dial and a half-open retry both introduce themselves
 * with CONNECT_NEW and the same peer ID. Only the latter should migrate.
 */
public class SocketBusCollisionTest
    {
    @Test
    public void shouldKeepWinningDial() throws Exception
        {
        checkIntroduction(false, true);
        }

    @Test
    public void shouldKeepWinningDialWithPeerIdentity() throws Exception
        {
        checkIntroduction(true, true);
        }

    @Test
    public void shouldAllowHalfOpenRetry() throws Exception
        {
        checkIntroduction(false, false);
        }

    @Test
    public void shouldAllowHalfOpenRetryWithPeerIdentity() throws Exception
        {
        checkIntroduction(true, false);
        }

    private void checkIntroduction(boolean fIdentity, boolean fOutbound) throws Exception
        {
        TestBus one = new TestBus(fIdentity);
        TestBus two = new TestBus(fIdentity);
        one.open();
        two.open();
        try (SocketChannel channel = SocketChannel.open())
            {
            UrlEndPoint point  = (UrlEndPoint) two.getLocalEndPoint();
            TestBus     senior = one.comparePeerSeniority(point, point.getPeerIdentity()) < 0 ? one : two;
            TestBus     junior = senior == one ? two : one;

            (fOutbound ? senior : junior).connect((fOutbound ? junior : senior).getLocalEndPoint());
            long lDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!senior.ready() || !junior.ready())
                {
                assertTrue(System.nanoTime() < lDeadline);
                Thread.sleep(5);
                }

            // Replay the junior's introduction after the senior has learned its ID.
            // With an inbound original socket the junior could have missed our reply.
            Connection conn = senior.ensureConnection(junior.getLocalEndPoint());
            Connection.TransportEpoch winner = conn.getReadyTransportEpoch();
            assertEquals(fOutbound, winner.f_fOutbound);

            HandshakeHandler handler = senior.new HandshakeHandler(channel);
            handler.m_phase     = HandshakePhase.INTRODUCE;
            handler.m_nProtocol = conn.getProtocolVersion();
            handler.m_headerIn  = introduction((UrlEndPoint) junior.getLocalEndPoint(), conn.m_lIdentityPeer);
            handler.m_headerOut = ByteBuffer.allocate(32);

            senior.m_thread = Thread.currentThread();
            int nOps = handler.onIntroduce();
            if (fOutbound)
                {
                assertFalse(senior.m_fMigration);
                assertEquals(SelectionKey.OP_READ, nOps);
                assertEquals(HandshakePhase.ABANDON, handler.m_phase);
                assertFalse(handler.m_headerOut.hasRemaining());
                assertSame(winner, conn.getReadyTransportEpoch());
                }
            else
                {
                assertTrue(senior.m_fMigration);
                assertEquals(0, nOps);
                }
            }
        finally
            {
            one.m_thread = two.m_thread = null;
            one.close();
            two.close();
            assertTrue(one.f_closed.await(10, TimeUnit.SECONDS));
            assertTrue(two.f_closed.await(10, TimeUnit.SECONDS));
            }
        }

    private static ByteBuffer introduction(UrlEndPoint peer, long lId)
        {
        String     sName = peer.getCanonicalName();
        UUID       uuid  = peer.getPeerIdentity();
        ByteBuffer buf   = ByteBuffer.allocate(2 * sName.length() + 33);
        for (int i = 0; i < sName.length(); i++)
            {
            buf.putChar(sName.charAt(i));
            }
        if (uuid != null)
            {
            buf.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
            }
        return buf.put((byte) 0).putLong(lId).putLong(0L); // CONNECT_NEW, unknown remote ID
        }

    private static class TestBus extends SocketMessageBus
        {
        TestBus(boolean fIdentity) throws IOException
            {
            this(driver(fIdentity));
            }

        private TestBus(SocketBusDriver driver) throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            setEventCollector(new Collector<Event>()
                {
                public void add(Event event)
                    {
                    if (event.getType() == Event.Type.CLOSE)
                        {
                        f_closed.countDown();
                        }
                    event.dispose();
                    }

                public void flush() {}
                });
            }

        private static SocketBusDriver driver(boolean fIdentity)
            {
            ResumableSelectionService service = new ResumableSelectionService(r ->
                {
                Thread thread = new Thread(r, "SocketBusCollisionTest");
                thread.setDaemon(true);
                return thread;
                });
            service.setIdleTimeout(10L);
            SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb").setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE).setSelectionService(service)
                    .setSocketReconnectLimit(-1), fIdentity
                            ? SocketBusDriver.PeerIdentityMode.ENABLED : SocketBusDriver.PeerIdentityMode.DISABLED);
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        boolean ready()
            {
            return getConnections().stream().anyMatch(Connection::isTransportReady);
            }

        @Override
        protected void scheduleUnsafeTask(SelectableChannel channel, Runnable task, long cMillis)
            {
            // Capture only a migration requested synchronously by the replay.
            // Never install the synthetic socket on a live connection.
            if (Thread.currentThread() == m_thread)
                {
                m_fMigration = true;
                return;
                }
            super.scheduleUnsafeTask(channel, task, cMillis);
            }

        private Thread  m_thread;
        private boolean m_fMigration;

        private final CountDownLatch f_closed = new CountDownLatch(1);
        }
    }
