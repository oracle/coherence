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
import com.oracle.coherence.common.net.SelectionService;
import com.oracle.coherence.common.net.SocketSettings;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.EndPoint;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;
import com.oracle.coherence.common.net.exabus.util.UrlEndPoint;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.ServerSocketChannel;
import java.net.SocketOptions;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Tests current-owner execution across actual repeated transport handoffs.
 *
 * @author phf  2026.11.16
 */
public class SocketBusRepeatedHandoffTest
    {
    @Test
    public void shouldExecuteForwardedBacklogOnItsOwner() throws Exception
        {
        exercise(false);
        }

    @Test
    public void shouldSerializeDelayedMigrationWithActiveBacklogPayload() throws Exception
        {
        exercise(true);
        }

    private void exercise(boolean repeated) throws Exception
        {
        ControlledService one = new ControlledService();
        ControlledService two = new ControlledService();
        TestBus first = new TestBus(one);
        TestBus second = new TestBus(two);
        TestBus bus = first.getLocalEndPoint().getCanonicalName().compareTo(second.getLocalEndPoint().getCanonicalName()) > 0
                ? first : second;
        TestBus peer = bus == first ? second : first;
        ControlledService service = bus.f_service;
        EndPoint point = peer.getLocalEndPoint();
        EndPoint self = bus.getLocalEndPoint();
        try
            {
            first.open();
            second.open();
            bus.connect(point);
            until(() -> bus.ready(point) && peer.ready(self), "initial readiness");
            SelectableChannel old = bus.channel(point);
            service.arm(bus, point, old, repeated);
            service.invoke(old, () ->
                {
                service.f_oldPaused.countDown();
                await(service.f_resumeOld, "resume original owner");
                }, 0);
            await(service.f_oldPaused, "original owner paused");

            peer.migrateCurrent(self);
            until(() -> service.f_migrationsQueued.get() == 1, "first inbound migration queued");
            service.f_captureProducer.set(true);
            bus.send(point, new SingleBufferSequence(null, ByteBuffer.allocate(1024 * 1024)), "receipt");
            require(bus.scheduled(point), "public send did not schedule backlog command");
            require(bus.queued(point) > 2048, "public send did not retain a large batch");
            require(service.f_producerQueued.get(), "producer invocation was not captured");

            if (repeated)
                {
                // Failing the first outbound handshake queues a distinct second inbound
                // introduction against the still-paused original target transport.
                peer.migrateCurrent(self);
                until(() -> service.f_migrationsQueued.get() == 2, "second inbound migration queued");
                require(service.m_secondInbound != null, "second inbound channel was not captured");
                }
            else
                {
                service.f_continueAfterFirst.countDown();
                }

            service.f_resumeOld.countDown();
            if (repeated)
                {
                await(service.f_firstPublished, "first inbound replacement published");
                until(() -> bus.outboundHandshakeAfterFirst(point), "outbound replacement on new owner");
                observe("outboundChannelBeforeCommand", bus.channel(point));
                observe("outboundLaneBeforeCommand", service.owner(bus.channel(point)));
                service.f_continueAfterFirst.countDown();
                await(bus.f_payloadPaused, "actual backlog payload active");
                await(service.f_secondPaused, "delayed second migration task paused");
                require(bus.m_entryLane == bus.m_entryOwner, "forwarded payload did not start on current owner");
                require(bus.channel(point) == bus.m_entryChannel, "channel changed before releasing delayed task");

                // the real backlog command is active on its owner; resume only
                // the older queued migration, which legacy election must reject
                service.f_allowSecond.countDown();
                await(service.f_secondReturned, "old-lane migration attempt returned");
                require(bus.channel(point) == bus.m_entryChannel,
                        "delayed migration published while another owner payload was active");
                require(!service.m_secondInbound.isOpen(), "legacy stale second inbound channel was not rejected");
                }

            bus.f_releasePayload.countDown();
            await(service.f_producerReturned, "original producer wrapper returned");
            until(() -> bus.m_entryChannel != null && !bus.scheduled(point)
                    && bus.queued(point) == 0 && bus.f_receipts.get() == 1
                    && peer.f_messages.get() == 1, "actual command, message and receipt completion");
            if (repeated)
                {
                until(() -> bus.ready(point), "legacy replacement ready after payload returned");
                }
            observe("mode", repeated ? "repeated" : "single");
            observe("migrationTasksQueued", service.f_migrationsQueued.get());
            observe("payloadEntryChannel", bus.m_entryChannel);
            observe("payloadEntryLane", bus.m_entryLane);
            observe("payloadEntryExpectedOwner", bus.m_entryOwner);
            observe("payloadEntryOnOwner", bus.m_entryLane == bus.m_entryOwner);
            observe("payloadExitChannel", bus.m_exitChannel);
            observe("payloadExitLane", bus.m_exitLane);
            observe("payloadExitExpectedOwner", bus.m_exitOwner);
            observe("payloadExitOnOwner", bus.m_exitLane == bus.m_exitOwner);
            observe("productionBacklogged", bus.backlogged(point));
            observe("collectorBacklogged", bus.m_collectorBacklogged);
            observe("backlogHistory", bus.f_backlogHistory);
            observe("receipts", bus.f_receipts.get());
            observe("messages", peer.f_messages.get());
            observe("scheduled", bus.scheduled(point));
            observe("queuedBytes", bus.queued(point));
            require(bus.m_entryLane == bus.m_entryOwner, "positive execution-owner assertion failed at payload entry");
            require(bus.m_exitLane == bus.m_exitOwner, "PAYLOAD_OWNER_CHANGED_DURING_EXECUTION");
            require(!bus.f_wrongPublisher.get(), "migration publisher ran outside the current owner");
            require(!bus.backlogged(point) && !bus.m_collectorBacklogged, "COLLECTOR_BACKLOG_STATE_DIVERGED");
            observe("migrationPublishers", bus.f_publishers);
            System.out.println("RESULT PASS");
            }
        finally
            {
            service.f_resumeOld.countDown();
            service.f_continueAfterFirst.countDown();
            service.f_allowSecond.countDown();
            service.f_allowReplacement.countDown();
            bus.f_releasePayload.countDown();
            first.close();
            second.close();
            first.f_closed.await(10, TimeUnit.SECONDS);
            second.f_closed.await(10, TimeUnit.SECONDS);
            one.shutdown();
            two.shutdown();
            }
        }

    private static void require(boolean condition, String message)
        {
        if (!condition) throw new AssertionError(message);
        }

    private static void observe(String key, Object value)
        {
        System.out.println("OBS " + key + "=" + value);
        }

    private static void until(BooleanSupplier condition, String what) throws InterruptedException
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        require(condition.getAsBoolean(), "timeout: " + what);
        }

    private static void await(CountDownLatch latch, String what)
        {
        try
            {
            require(latch.await(10, TimeUnit.SECONDS), "timeout: " + what);
            }
        catch (InterruptedException error)
            {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
            }
        }

    private static SelectableChannel channelOf(Object connection)
        {
        try
            {
            java.lang.reflect.Field field = AbstractSocketBus.Connection.class.getDeclaredField("m_channel");
            field.setAccessible(true);
            return (SelectableChannel) field.get(connection);
            }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
        }

    private static class TestBus extends SocketMessageBus
        {
        TestBus(ControlledService service) throws IOException
            {
            this(driver(service), service);
            }

        private TestBus(SocketBusDriver driver, ControlledService service) throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            f_service = service;
            setEventCollector(new Collector<Event>()
                {
                public void add(Event event)
                    {
                    try
                        {
                        switch (event.getType())
                            {
                            case MESSAGE: f_messages.incrementAndGet(); break;
                            case RECEIPT: f_receipts.incrementAndGet(); break;
                            case CLOSE: f_closed.countDown(); break;
                            case BACKLOG_NORMAL:
                                f_backlogHistory.add("NORMAL");
                                m_collectorBacklogged = false;
                                f_normal.countDown();
                                break;
                            case BACKLOG_EXCESSIVE:
                                f_backlogHistory.add("EXCESSIVE");
                                m_collectorBacklogged = true;
                                break;
                            default: break;
                            }
                        }
                    finally { event.dispose(); }
                    }
                public void flush() {}
                });
            }

        private static SocketBusDriver driver(ControlledService service)
            {
            SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb").setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE)
                    .setSocketOptions(new SocketSettings(SocketBusDriver.DefaultDependencies.DEFAULT_OPTIONS)
                            .set(SocketOptions.SO_SNDBUF, 4096))
                    .setSelectionService(service).setAutoFlushThreshold(1024)
                    .setSocketReconnectDelayMillis(1).setSocketReconnectLimit(5));
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        protected Connection makeConnection(UrlEndPoint peer) { return new TestConnection(peer); }
        boolean ready(EndPoint peer)
            {
            return getConnections().stream().anyMatch(c -> c.getPeer().equals(peer) && c.getProtocolVersion() >= 0);
            }

        SelectableChannel channel(EndPoint peer)
            {
            return getConnections().stream().filter(c -> c.getPeer().equals(peer))
                    .map(c -> channelOf(c)).findFirst().orElse(null);
            }
        TestConnection connection(EndPoint peer) { return (TestConnection) ensureConnection(peer); }

        long queued(EndPoint peer) { return connection(peer).f_cbQueued.get(); }
        boolean scheduled(EndPoint peer) { return connection(peer).m_fBacklogScheduled.get(); }
        boolean backlogged(EndPoint peer) { return connection(peer).m_fBacklog; }
        void migrateCurrent(EndPoint peer)
            {
            Connection c = ensureConnection(peer);
            c.migrate(new IOException("test reconnect before handshake completion"));
            }
        boolean outboundHandshakeAfterFirst(EndPoint peer)
            {
            SelectableChannel channel = channel(peer);
            return channel != f_service.m_firstChannel && f_service.f_outboundChannels.contains(channel);
            }



        private class TestConnection extends MessageConnection
            {
            TestConnection(UrlEndPoint peer) { super(peer); }
            @Override
            public void onMigration()
                {
                int lane = CURRENT_LANE.get();
                int owner = f_service.owner(channelOf(this));
                f_publishers.add(channelOf(this) + ":" + lane + "/" + owner);
                if (lane != owner) f_wrongPublisher.set(true);
                super.onMigration();
                }
            protected long getBacklogExcessiveThreshold() { return 1024; }
            @Override
            protected boolean isValid()
                {
                boolean payload = false;
                for (StackTraceElement frame : Thread.currentThread().getStackTrace())
                    {
                    if (frame.getClassName().startsWith(BufferedSocketBus.class.getName() + "$BufferedConnection$")
                            && frame.getMethodName().equals("run"))
                        {
                        payload = true;
                        break;
                        }
                    }
                if (payload && f_observePayload.compareAndSet(true, false))
                    {
                    m_entryChannel = channelOf(this);
                    m_entryLane = CURRENT_LANE.get();
                    m_entryOwner = f_service.owner(m_entryChannel);
                    if (f_service.m_repeated)
                        {
                        f_payloadPaused.countDown();
                        await(f_releasePayload, "resume actual backlog payload");
                        }
                    m_exitChannel = channelOf(this);
                    m_exitLane = CURRENT_LANE.get();
                    m_exitOwner = f_service.owner(m_exitChannel);
                    }
                return super.isValid();
                }
            }

        private final ControlledService f_service;
        private final AtomicInteger f_messages = new AtomicInteger();
        private final AtomicInteger f_receipts = new AtomicInteger();
        private final List<String> f_backlogHistory = new CopyOnWriteArrayList<>();
        private final List<String> f_publishers = new CopyOnWriteArrayList<>();
        private final AtomicBoolean f_wrongPublisher = new AtomicBoolean();
        private final AtomicBoolean f_observePayload = new AtomicBoolean(true);
        private final CountDownLatch f_closed = new CountDownLatch(1);
        private final CountDownLatch f_payloadPaused = new CountDownLatch(1);
        private final CountDownLatch f_releasePayload = new CountDownLatch(1);
        private final CountDownLatch f_normal = new CountDownLatch(1);
        private volatile SelectableChannel m_entryChannel, m_exitChannel;
        private volatile int m_entryLane = -1, m_entryOwner = -1, m_exitLane = -1, m_exitOwner = -1;
        private volatile boolean m_collectorBacklogged;
        }

    private static class LaneService extends ResumableSelectionService
        {
        LaneService(int lane, List<Thread> threads)
            {
            super(task ->
                {
                Thread thread = new Thread(() ->
                    {
                    CURRENT_LANE.set(lane);
                    try { task.run(); } finally { CURRENT_LANE.remove(); }
                    }, "SocketBusRepeatedHandoffTest-lane-" + lane);
                thread.setDaemon(true);
                threads.add(thread);
                return thread;
                });
            f_lane = lane;
            setIdleTimeout(10);
            }
        final int f_lane;
        }

    private static class ControlledService extends AbstractStickySelectionService
        {
        ControlledService() { this(new AtomicInteger(), new CopyOnWriteArrayList<>()); }
        private ControlledService(AtomicInteger lanes, List<Thread> threads)
            {
            super(4, () -> new LaneService(lanes.getAndIncrement(), threads));
            f_threads = threads;
            }
        void arm(TestBus bus, EndPoint peer, SelectableChannel channel, boolean repeated)
            {
            m_bus = bus;
            m_peer = peer;
            m_old = channel;
            m_repeated = repeated;
            }
        int owner(SelectableChannel channel) { return ((LaneService) ensureService(channel)).f_lane; }
        protected SelectionService selectService(SelectableChannel channel)
            {
            if (channel instanceof ServerSocketChannel) return f_aServices[0];
            if (m_old == null) return f_aServices[1];
            int ordinal = f_replacementChannels.getAndIncrement();
            if (ordinal == 0) m_firstChannel = channel;
            return f_aServices[Math.min(3, 2 + ordinal)];
            }
        public void register(SelectableChannel channel, Handler handler) throws IOException
            {
            if (handler instanceof AbstractSocketBus.HandshakeHandler && f_handshakeChannels.addIfAbsent(channel))
                {
                AbstractSocketBus.HandshakeHandler handshake = (AbstractSocketBus.HandshakeHandler) handler;
                if (handshake.m_connection == null)
                    {
                    f_inboundChannels.add(channel);
                    if (f_inboundChannels.size() >= 2) m_secondInbound = f_inboundChannels.get(1);
                    }
                else f_outboundChannels.add(channel);
                }
            if (!m_repeated && handler != null && m_bus != null && channel != m_old
                    && channel == m_bus.channel(m_peer))
                {
                super.register(channel, ops ->
                    {
                    await(f_allowReplacement, "allow replacement readiness");
                    return handler.onReady(ops);
                    });
                }
            else super.register(channel, handler);
            }
        public void invoke(SelectableChannel channel, Runnable task, long delay) throws IOException
            {
            if (channel == m_old && f_captureProducer.compareAndSet(true, false))
                {
                f_producerQueued.set(true);
                super.invoke(channel, () ->
                    {
                    try { task.run(); }
                    finally
                        {
                        f_allowReplacement.countDown();
                        f_producerReturned.countDown();
                        }
                    }, delay);
                }
            else if (channel == m_old && task.getClass().getName().contains("$HandshakeHandler$"))
                {
                int ordinal = f_migrationsAssigned.incrementAndGet();
                super.invoke(channel, () ->
                    {
                    if (ordinal == 2)
                        {
                        f_secondPaused.countDown();
                        await(f_allowSecond, "allow delayed migration task");
                        }
                    task.run();
                    if (ordinal == 1)
                        {
                        f_firstPublished.countDown();
                        await(f_continueAfterFirst, "continue old lane after first migration");
                        }
                    if (ordinal == 2) f_secondReturned.countDown();
                    }, delay);
                f_migrationsQueued.incrementAndGet();
                }
            else super.invoke(channel, task, delay);
            }
        public void shutdown()
            {
            try
                {
                for (Thread thread : f_threads)
                    {
                    thread.join(1000);
                    require(!thread.isAlive(), "selector did not exit: " + thread.getName());
                    }
                }
            catch (InterruptedException error)
                {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
                }
            finally { super.shutdown(); }
            }
        private final List<Thread> f_threads;
        private final CopyOnWriteArrayList<SelectableChannel> f_handshakeChannels = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<SelectableChannel> f_outboundChannels = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<SelectableChannel> f_inboundChannels = new CopyOnWriteArrayList<>();
        private volatile TestBus m_bus;
        private volatile EndPoint m_peer;
        private volatile SelectableChannel m_old, m_firstChannel, m_secondInbound;
        private volatile boolean m_repeated;
        private final AtomicInteger f_migrationsQueued = new AtomicInteger();
        private final AtomicInteger f_migrationsAssigned = new AtomicInteger();
        private final AtomicInteger f_replacementChannels = new AtomicInteger();
        private final AtomicBoolean f_captureProducer = new AtomicBoolean();
        private final AtomicBoolean f_producerQueued = new AtomicBoolean();
        private final CountDownLatch f_oldPaused = new CountDownLatch(1);
        private final CountDownLatch f_resumeOld = new CountDownLatch(1);
        private final CountDownLatch f_firstPublished = new CountDownLatch(1);
        private final CountDownLatch f_continueAfterFirst = new CountDownLatch(1);
        private final CountDownLatch f_secondPaused = new CountDownLatch(1);
        private final CountDownLatch f_allowSecond = new CountDownLatch(1);
        private final CountDownLatch f_secondReturned = new CountDownLatch(1);
        private final CountDownLatch f_allowReplacement = new CountDownLatch(1);
        private final CountDownLatch f_producerReturned = new CountDownLatch(1);
        }

    private static final ThreadLocal<Integer> CURRENT_LANE = ThreadLocal.withInitial(() -> -1);
    }
