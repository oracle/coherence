/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.internal.net.AbstractStickySelectionService;
import com.oracle.coherence.common.internal.net.ResumableSelectionService;
import com.oracle.coherence.common.io.SingleBufferSequence;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.SocketSettings;
import com.oracle.coherence.common.net.exabus.EndPoint;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;
import com.oracle.coherence.common.net.exabus.util.UrlEndPoint;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.ServerSocketChannel;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises logical commands queued behind an inbound physical transport handoff.
 *
 * @author phf  2026.11.14
 */
public class SocketBusCommandOwnershipTest
    {
    @BeforeAll
    public static void enableAdaptiveDirectSend()
        {
        // this module uses a separate JVM for each test class
        s_previousAdaptive = System.setProperty("coherence.socketbus.adaptiveDirectSend", "true");
        }

    @AfterAll
    public static void restoreAdaptiveDirectSend()
        {
        if (s_previousAdaptive == null)
            {
            System.clearProperty("coherence.socketbus.adaptiveDirectSend");
            }
        else
            {
            System.setProperty("coherence.socketbus.adaptiveDirectSend", s_previousAdaptive);
            }
        }

    @Test
    public void shouldMoveProducerBacklogCheckToReplacementOwner()
            throws Exception
        {
        assertTrue(Boolean.getBoolean("coherence.socketbus.adaptiveDirectSend"),
                "run this regression with adaptive direct send enabled");

        ControlledService service = new ControlledService();
        ControlledService servicePeer = new ControlledService();
        TestBus bus = new TestBus(service);
        TestBus peer = new TestBus(servicePeer);
        try
            {
            bus.open();
            peer.open();
            EndPoint pointPeer = peer.getLocalEndPoint();
            EndPoint pointBus = bus.getLocalEndPoint();
            bus.connect(pointPeer);
            await(() -> bus.ready(pointPeer) && peer.ready(pointBus));

            SelectableChannel channelOld = bus.channel(pointPeer);
            service.arm(bus, pointPeer, channelOld);
            service.invoke(channelOld, () ->
                {
                service.f_oldPaused.countDown();
                await(service.f_resumeOld);
                }, 0L);
            await(service.f_oldPaused);

            // A real inbound introduction queues migration on the paused old owner.
            peer.migrate(pointBus);
            await(service.f_migrationQueued);

            // The public send path queues its backlog command behind that migration.
            service.f_captureProducer.set(true);
            bus.send(pointPeer, new SingleBufferSequence(null, ByteBuffer.allocate(1024 * 1024)), "receipt");
            assertTrue(bus.backlogScheduled(pointPeer), "producer did not queue the backlog check");
            assertTrue(bus.queuedBytes(pointPeer) > 2 * 1024, "producer did not retain a large write batch");
            assertTrue(service.f_producerQueued.get(), "producer command was not captured");

            service.f_resumeOld.countDown();
            await(service.f_producerReturned);
            assertNotSame(channelOld, bus.channel(pointPeer), "inbound migration did not replace the channel");
            assertFalse(service.f_staleBacklogCheck.get(),
                    "producer backlog check ran on the retired channel's selector after inbound migration");

            await(() -> bus.ready(pointPeer) && peer.ready(pointBus)
                    && bus.queuedBytes(pointPeer) == 0L && bus.f_receipts.get() == 1
                    && peer.f_messages.get() == 1 && !bus.backlogScheduled(pointPeer));
            assertFalse(bus.backlogged(pointPeer), "backlog did not clear after the migrated send");
            }
        finally
            {
            service.f_resumeOld.countDown();
            service.f_allowReplacement.countDown();
            bus.close();
            peer.close();
            bus.f_closed.await(10, TimeUnit.SECONDS);
            peer.f_closed.await(10, TimeUnit.SECONDS);
            service.shutdown();
            servicePeer.shutdown();
            }
        }

    @Test
    public void shouldPreserveReceiptDrainBatching()
            throws Exception
        {
        ControlledService service = new ControlledService();
        TestBus bus = new TestBus(service);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()))
            {
            bus.open();
            EndPoint point = bus.getSocketDriver().resolveSocketEndPoint(
                    "tmb://127.0.0.1:" + server.getLocalPort());
            bus.connect(point);
            for (int i = 0; i < 3; ++i)
                {
                bus.send(point, new SingleBufferSequence(null, ByteBuffer.allocate(8)), i);
                }
            bus.release(point);
            await(() -> bus.f_receipts.get() == 3 && bus.f_maxReceiptBatch.get() >= 3);
            assertEquals(3, bus.f_maxReceiptBatch.get(), "receipt drain was split into individual flushes");
            }
        finally
            {
            bus.close();
            bus.f_closed.await(10, TimeUnit.SECONDS);
            service.shutdown();
            }
        }

    private static void await(BooleanSupplier condition)
            throws InterruptedException
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline)
            {
            Thread.sleep(10L);
            }
        assertTrue(condition.getAsBoolean(), "timed out waiting for socket bus progress");
        }

    private static void await(CountDownLatch latch)
        {
        try
            {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "timed out waiting for selector handoff");
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
            }
        }

    private static class TestBus
            extends SocketMessageBus
        {
        TestBus(ControlledService service)
                throws IOException
            {
            this(driver(service), service);
            }

        private TestBus(SocketBusDriver driver, ControlledService service)
                throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            f_service = service;
            setEventCollector(new Collector<>()
                {
                public void add(Event event)
                    {
                    try
                        {
                        switch (event.getType())
                            {
                            case MESSAGE: f_messages.incrementAndGet(); break;
                            case RECEIPT:
                                f_receipts.incrementAndGet();
                                f_receiptsSinceFlush.incrementAndGet();
                                break;
                            case CLOSE: f_closed.countDown(); break;
                            default: break;
                            }
                        }
                    finally
                        {
                        event.dispose();
                        }
                    }

                public void flush()
                    {
                    f_maxReceiptBatch.accumulateAndGet(f_receiptsSinceFlush.getAndSet(0), Math::max);
                    }
                });
            }

        private static SocketBusDriver driver(ControlledService service)
            {
            SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb")
                    .setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE)
                    .setSocketOptions(new SocketSettings(SocketBusDriver.DefaultDependencies.DEFAULT_OPTIONS)
                            .set(SocketOptions.SO_SNDBUF, 4096))
                    .setSelectionService(service)
                    .setAutoFlushThreshold(1024L)
                    .setSocketReconnectDelayMillis(1L)
                    .setSocketReconnectLimit(3));
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        @Override
        protected Connection makeConnection(UrlEndPoint point)
            {
            return new TestConnection(point);
            }

        boolean ready(EndPoint point)
            {
            return getConnections().stream().anyMatch(connection ->
                    connection.getPeer().equals(point) && connection.isTransportReady());
            }

        SelectableChannel channel(EndPoint point)
            {
            return getConnections().stream().filter(connection -> connection.getPeer().equals(point))
                    .map(connection -> connection.getTransportEpoch().f_channel).findFirst().orElse(null);
            }

        boolean backlogScheduled(EndPoint point)
            {
            return ((TestConnection) ensureConnection(point)).m_fBacklogScheduled.get();
            }

        long queuedBytes(EndPoint point)
            {
            return ((TestConnection) ensureConnection(point)).f_cbQueued.get();
            }

        boolean backlogged(EndPoint point)
            {
            return ((TestConnection) ensureConnection(point)).m_fBacklog;
            }

        void migrate(EndPoint point)
            {
            Connection connection = ensureConnection(point);
            connection.migrate(connection.getReadyTransportGeneration(), new IOException("test inbound migration"));
            }

        private class TestConnection
                extends MessageConnection
            {
            TestConnection(UrlEndPoint point)
                {
                super(point);
                }

            @Override
            protected long getBacklogSignalExcessiveThreshold()
                {
                return 1024L;
                }

            @Override
            protected long getBacklogSignalBytes()
                {
                if (f_service.f_inProducer.get() && m_transportEpoch.f_channel != f_service.m_channelOld)
                    {
                    f_service.f_staleBacklogCheck.set(true);
                    }
                return super.getBacklogSignalBytes();
                }
            }

        private final ControlledService f_service;
        private final AtomicInteger f_messages = new AtomicInteger();
        private final AtomicInteger f_receipts = new AtomicInteger();
        private final AtomicInteger f_receiptsSinceFlush = new AtomicInteger();
        private final AtomicInteger f_maxReceiptBatch = new AtomicInteger();
        private final CountDownLatch f_closed = new CountDownLatch(1);
        }

    /**
     * Uses real selectors, placing a replacement socket on a different selector.
     * Only the old selector and replacement readiness are paused; socket I/O,
     * handshake, migration, producer batching and backlog checks are production code.
     */
    private static class ControlledService
            extends AbstractStickySelectionService
        {
        ControlledService()
            {
            this(new CopyOnWriteArrayList<>());
            }

        private ControlledService(List<Thread> threads)
            {
            super(3, () -> new ResumableSelectionService(task ->
                {
                Thread thread = new Thread(task, "SocketBusCommandOwnershipTest");
                thread.setDaemon(true);
                threads.add(thread);
                return thread;
                }).setIdleTimeout(10L));
            f_threads = threads;
            }

        @Override
        public void shutdown()
            {
            try
                {
                // let closed channels leave the selectors before closing idle services
                for (Thread thread : f_threads)
                    {
                    thread.join(1000L);
                    assertFalse(thread.isAlive(), "socket bus selector did not stop after CLOSE");
                    }
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
                }
            finally
                {
                super.shutdown();
                }
            }

        void arm(TestBus bus, EndPoint point, SelectableChannel channel)
            {
            m_bus = bus;
            m_point = point;
            m_channelOld = channel;
            }

        @Override
        protected com.oracle.coherence.common.net.SelectionService selectService(SelectableChannel channel)
            {
            return f_aServices[channel instanceof ServerSocketChannel ? 0 : m_channelOld == null ? 1 : 2];
            }

        @Override
        public void register(SelectableChannel channel, Handler handler)
                throws IOException
            {
            if (handler != null && m_bus != null && channel != m_channelOld && channel == m_bus.channel(m_point))
                {
                super.register(channel, ops ->
                    {
                    await(f_allowReplacement);
                    return handler.onReady(ops);
                    });
                }
            else
                {
                super.register(channel, handler);
                }
            }

        @Override
        public void invoke(SelectableChannel channel, Runnable task, long delay)
                throws IOException
            {
            if (channel == m_channelOld && f_captureProducer.compareAndSet(true, false))
                {
                f_producerQueued.set(true);
                super.invoke(channel, () ->
                    {
                    f_inProducer.set(true);
                    try
                        {
                        task.run();
                        }
                    finally
                        {
                        f_inProducer.remove();
                        f_allowReplacement.countDown();
                        f_producerReturned.countDown();
                        }
                    }, delay);
                }
            else
                {
                super.invoke(channel, task, delay);
                if (channel == m_channelOld && task.getClass().getName().contains("$HandshakeHandler$"))
                    {
                    f_migrationQueued.countDown();
                    }
                }
            }

        private volatile TestBus m_bus;
        private volatile EndPoint m_point;
        private volatile SelectableChannel m_channelOld;
        private final List<Thread> f_threads;
        private final ThreadLocal<Boolean> f_inProducer = ThreadLocal.withInitial(() -> false);
        private final AtomicBoolean f_captureProducer = new AtomicBoolean();
        private final AtomicBoolean f_producerQueued = new AtomicBoolean();
        private final AtomicBoolean f_staleBacklogCheck = new AtomicBoolean();
        private final CountDownLatch f_oldPaused = new CountDownLatch(1);
        private final CountDownLatch f_resumeOld = new CountDownLatch(1);
        private final CountDownLatch f_migrationQueued = new CountDownLatch(1);
        private final CountDownLatch f_producerReturned = new CountDownLatch(1);
        private final CountDownLatch f_allowReplacement = new CountDownLatch(1);
        }

    private static String s_previousAdaptive;
    }
