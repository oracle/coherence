/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.internal.net.ResumableSelectionService;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.EndPoint;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.channels.SelectableChannel;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A migration unregisters the failed channel before queuing a separate reconnect.
 * Release or disconnect can finish between those two selector tasks.
 */
public class SocketBusReconnectTest
    {
    @Test
    public void shouldIgnoreReconnectAfterRelease() throws Exception
        {
        exercise(true);
        }

    @Test
    public void shouldIgnoreReconnectAfterDisconnect() throws Exception
        {
        exercise(false);
        }

    private void exercise(boolean fRelease) throws Exception
        {
        TestBus first  = new TestBus();
        TestBus second = new TestBus();
        try
            {
            first.open();
            second.open();
            first.connect(second.getLocalEndPoint());

            long lDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!first.active() || !second.active())
                {
                assertTrue(System.nanoTime() < lDeadline, "peers did not connect");
                Thread.sleep(5);
                }

            // Only the junior peer backs off on the first failure.
            TestBus bus  = first.junior(second.getLocalEndPoint()) ? first : second;
            TestBus peer = bus == first ? second : first;
            EndPoint end = peer.getLocalEndPoint();

            bus.m_fCapture = true;
            peer.close();
            Runnable reconnect = bus.f_reconnect.get(10, TimeUnit.SECONDS);
            if (fRelease)
                {
                bus.release(end);
                assertTrue(bus.f_released.await(10, TimeUnit.SECONDS));
                }
            else
                {
                bus.disconnect(end);
                assertTrue(bus.f_disconnected.await(10, TimeUnit.SECONDS));
                }

            // Run directly so any exception fails the test, not just the selector log.
            reconnect.run();
            }
        finally
            {
            first.close();
            second.close();
            assertTrue(first.f_closed.await(10, TimeUnit.SECONDS));
            assertTrue(second.f_closed.await(10, TimeUnit.SECONDS));
            }
        }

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
                            case DISCONNECT: f_disconnected.countDown(); break;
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
                    .setSocketReconnectDelayMillis(DELAY).setSocketReconnectLimit(5));
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        boolean active()
            {
            return getConnections().stream().anyMatch(c -> c.m_state == ConnectionState.ACTIVE);
            }

        boolean junior(EndPoint peer)
            {
            Connection conn = ensureConnection(peer);
            return comparePeerSeniority(peer, usesPeerIdentity(conn.getProtocolVersion()) ? conn.m_uuidPeer : null) > 0;
            }

        @Override
        protected void scheduleUnsafeTask(SelectableChannel channel, Runnable task, long cMillis)
            {
            if (m_fCapture && cMillis == DELAY)
                {
                if (m_channelFailed == channel)
                    {
                    m_fCapture = false;
                    f_reconnect.complete(task);
                    return;
                    }
                m_channelFailed = channel;
                cMillis = 0; // let the unregister task run on its normal selector
                }
            super.scheduleUnsafeTask(channel, task, cMillis);
            }

        private static final long DELAY = 1234L;

        private volatile boolean           m_fCapture;
        private volatile SelectableChannel m_channelFailed;

        final CompletableFuture<Runnable> f_reconnect    = new CompletableFuture<>();
        final CountDownLatch              f_disconnected = new CountDownLatch(1);
        final CountDownLatch              f_released     = new CountDownLatch(1);
        final CountDownLatch              f_closed       = new CountDownLatch(1);
        }
    }
