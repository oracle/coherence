/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.internal.net.ResumableSelectionService;
import com.oracle.coherence.common.internal.net.RoundRobinSelectionService;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus.ConnectionState;
import com.oracle.coherence.common.io.BufferSequence;
import com.oracle.coherence.common.io.BufferSequenceInputStream;
import com.oracle.coherence.common.io.SingleBufferSequence;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.EndPoint;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;
import com.oracle.coherence.common.net.exabus.util.UrlEndPoint;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SocketChannel;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.Assert.*;

/**
 * Peer agreement, message integrity and reconnect liveness for legacy TMB.
 *
 * @author Aleks Seovic  2026.12.24
 */
public class LegacyMigrationTest
    {
    @Test
    public void shouldKeepOneWinnerAndDeliverPartialFrameAndReceipts() throws Exception
        {
        try (Pair pair = new Pair(0, 0))
            {
            TestBus senior = pair.senior;
            TestBus junior = pair.junior;
            TestConnection sender = junior.connection(senior);
            TestConnection receiver = senior.connection(junior);
            SocketChannel old = channel(receiver);

            byte[] large = payload(64 * 1024, 7);
            byte[] next  = payload(513, 8);
            byte[] reply = payload(673, 9);
            sender.m_writeAllowance = 4096;
            junior.sendTo(senior, large, "large");
            await(() -> receiver.m_partial.get() > 0, "partial frame on the original transport");
            assertTrue(receiver.m_partial.get() < large.length);
            assertNull(senior.messages.poll());

            senior.service.hold = junior.service.hold = true;
            sender.migrate(new IOException("replace test transport"));
            Registration outboundSenior = senior.service.take();
            Registration outboundJunior = junior.service.take();
            sender.m_writeAllowance = -1;

            assertSame(outboundSenior.channel, channel(receiver));
            assertSame(outboundJunior.channel, channel(sender));
            assertFalse(ready(receiver));
            assertFalse(ready(sender));
            junior.sendTo(senior, next, "next");
            senior.sendTo(junior, reply, "reply");
            assertNull(senior.messages.poll());
            assertNull(junior.messages.poll());

            senior.service.watchedChannel = outboundSenior.channel;
            junior.service.resume(outboundJunior);
            take(senior.service.handoffDecisions);
            assertSame(outboundSenior.channel, channel(receiver));
            assertTrue(outboundJunior.channel.isOpen());
            senior.service.resume(outboundSenior);

            pair.awaitReady();
            assertSame(outboundSenior.channel, channel(receiver));
            assertNotSame(old, channel(receiver));
            assertEquals(channel(receiver).getLocalAddress(), channel(sender).getRemoteAddress());
            assertEquals(channel(sender).getLocalAddress(), channel(receiver).getRemoteAddress());
            await(() -> !outboundJunior.channel.isOpen(), "losing outbound socket closes");
            AbstractSocketBus.HandshakeHandler superseded =
                    (AbstractSocketBus.HandshakeHandler) outboundJunior.handler;
            assertEquals(0, superseded.onAccept());
            superseded.close(new IOException("superseded handshake"));
            AbstractSocketBus.HandshakeHandler accepted =
                    (AbstractSocketBus.HandshakeHandler) outboundSenior.handler;
            assertEquals(0, accepted.onAccept());
            accepted.close(new IOException("completed handshake"));
            assertTrue(outboundSenior.channel.isOpen());
            assertArrayEquals(large, take(senior.messages));
            assertArrayEquals(next, take(senior.messages));
            assertArrayEquals(reply, take(junior.messages));
            assertEquals("large", take(junior.receipts));
            assertEquals("next", take(junior.receipts));
            assertEquals("reply", take(senior.receipts));
            pair.assertNoExtraEvents();
            }
        }

    @Test
    public void shouldRecoverOneSidedWithDelayedPeerRetry() throws Exception
        {
        try (Pair pair = new Pair(350, 0))
            {
            TestBus senior = pair.senior;
            TestBus junior = pair.junior;
            TestConnection initiator = senior.connection(junior);
            SocketChannel old = channel(initiator);
            senior.service.hold = true;
            initiator.migrate(new IOException("replace test transport"));
            Registration outbound = senior.service.take();
            byte[] message = payload(8192, 11);
            senior.sendTo(junior, message, "one-sided");
            senior.service.resume(outbound);
            pair.awaitReady();
            assertNotSame(old, channel(initiator));
            assertSame(outbound.channel, channel(initiator));
            assertEquals(channel(initiator).getLocalAddress(), channel(junior.connection(senior)).getRemoteAddress());
            assertArrayEquals(message, take(junior.messages));
            assertEquals("one-sided", take(senior.receipts));
            pair.assertNoExtraEvents();
            }
        }

    @Test
    public void shouldHonorFatalAckDeadlineDuringHandshake() throws Exception
        {
        try (Pair pair = new Pair(0, 700))
            {
            TestBus senior = pair.senior;
            TestBus junior = pair.junior;
            senior.service.hold = junior.service.hold = true;
            senior.connection(junior).migrate(new IOException("replace test transport"));
            Registration outbound = senior.service.take();
            junior.service.take();
            senior.sendTo(junior, payload(2048, 13), "stalled");

            Throwable cause = take(senior.disconnects);
            assertTrue(cause.toString(), cause.getMessage().contains("fatal ack timeout"));
            await(() -> !outbound.channel.isOpen(), "timed-out transport closed");
            assertNull(junior.messages.poll());
            }
        }

    private static byte[] payload(int size, int seed)
        {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        return bytes;
        }

    private static <T> T take(BlockingQueue<T> queue) throws InterruptedException
        {
        T event = queue.poll(8, TimeUnit.SECONDS);
        assertNotNull("expected event did not arrive", event);
        return event;
        }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException
        {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean())
            {
            assertTrue(message, System.nanoTime() < until);
            Thread.sleep(2);
            }
        }

    private static boolean ready(TestConnection connection)
        {
        return connection.m_state == ConnectionState.ACTIVE && connection.m_handler == connection
                && channel(connection).isConnected() && channel(connection).isOpen();
        }

    private static SocketChannel channel(TestConnection connection)
        {
        return socketField(connection, "m_channel");
        }

    private static SocketChannel socketField(TestConnection connection, String name)
        {
        synchronized (connection)
            {
            try
                {
                Field field = AbstractSocketBus.Connection.class.getDeclaredField(name);
                field.setAccessible(true);
                return (SocketChannel) field.get(connection);
                }
            catch (ReflectiveOperationException e)
                {
                throw new AssertionError(e);
                }
            }
        }

    private static class Pair implements AutoCloseable
        {
        Pair(long retryDelay, long fatalTimeout) throws Exception
            {
            TestBus left = new TestBus(retryDelay, fatalTimeout);
            TestBus right = new TestBus(retryDelay, fatalTimeout);
            senior = left.getLocalEndPoint().getCanonicalName()
                    .compareTo(right.getLocalEndPoint().getCanonicalName()) < 0 ? left : right;
            junior = senior == left ? right : left;
            senior.open();
            junior.open();
            senior.connect(junior.getLocalEndPoint());
            awaitReady();
            }

        void awaitReady() throws InterruptedException
            {
            await(() -> senior.readyFor(junior) && junior.readyFor(senior), "both peers ready");
            }

        void assertNoExtraEvents() throws InterruptedException
            {
            assertNull(senior.messages.poll(75, TimeUnit.MILLISECONDS));
            assertNull(junior.messages.poll());
            assertNull(senior.receipts.poll());
            assertNull(junior.receipts.poll());
            assertNull(senior.disconnects.poll());
            assertNull(junior.disconnects.poll());
            }

        @Override
        public void close() throws Exception
            {
            senior.close();
            junior.close();
            take(senior.closed);
            take(junior.closed);
            }

        final TestBus senior;
        final TestBus junior;
        }

    private static class TestBus extends SocketMessageBus
        {
        TestBus(long retryDelay, long fatalTimeout) throws IOException
            {
            this(new ControlledService(), retryDelay, fatalTimeout);
            }

        private TestBus(ControlledService service, long retryDelay, long fatalTimeout) throws IOException
            {
            this(service, driver(service, retryDelay, fatalTimeout));
            }

        private TestBus(ControlledService service, SocketBusDriver driver) throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            this.service = service;
            setEventCollector(new Collector<Event>()
                {
                @Override
                public void add(Event event)
                    {
                    try
                        {
                        switch (event.getType())
                            {
                            case MESSAGE:
                                BufferSequence body = (BufferSequence) event.getContent();
                                try (BufferSequenceInputStream in = new BufferSequenceInputStream(body))
                                    {
                                    byte[] bytes = new byte[(int) body.getLength()];
                                    in.readFully(bytes);
                                    messages.add(bytes);
                                    }
                                catch (IOException e)
                                    {
                                    throw new AssertionError(e);
                                    }
                                break;
                            case RECEIPT:
                                receipts.add(event.getContent());
                                break;
                            case DISCONNECT:
                                if (event.getContent() instanceof Throwable)
                                    {
                                    disconnects.add((Throwable) event.getContent());
                                    }
                                break;
                            case CLOSE:
                                closed.add(Boolean.TRUE);
                                break;
                            default:
                                break;
                            }
                        }
                    finally
                        {
                        event.dispose();
                        }
                    }

                @Override
                public void flush()
                    {
                    }
                });
            }

        private static SocketBusDriver driver(ControlledService service, long retryDelay, long fatalTimeout)
            {
            Logger logger = Logger.getAnonymousLogger();
            logger.setLevel(Level.OFF);
            SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb").setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE).setSelectionService(service)
                    .setLogger(logger).setSocketReconnectDelayMillis(retryDelay).setSocketReconnectLimit(3)
                    .setAckTimeoutMillis(0).setAckFatalTimeoutMillis(fatalTimeout)
                    .setHeartbeatMillis(0).setMaximumReceiptDelayMillis(0).isCrcEnabled(true));
            driver.setDepot(SimpleDepot.getInstance());
            return driver;
            }

        @Override
        protected Connection makeConnection(UrlEndPoint peer)
            {
            return new TestConnection(this, peer);
            }

        boolean readyFor(TestBus peer)
            {
            EndPoint point = peer.getLocalEndPoint();
            return getConnections().stream().anyMatch(c -> c.getPeer().equals(point) && ready((TestConnection) c));
            }

        TestConnection connection(TestBus peer)
            {
            return (TestConnection) ensureConnection(peer.getLocalEndPoint());
            }

        void sendTo(TestBus peer, byte[] bytes, String receipt)
            {
            send(peer.getLocalEndPoint(), new SingleBufferSequence(null, ByteBuffer.wrap(bytes)), receipt);
            flush();
            }

        final ControlledService service;
        final BlockingQueue<byte[]> messages = new LinkedBlockingQueue<>();
        final BlockingQueue<Object> receipts = new LinkedBlockingQueue<>();
        final BlockingQueue<Throwable> disconnects = new LinkedBlockingQueue<>();
        final BlockingQueue<Boolean> closed = new LinkedBlockingQueue<>();
        }

    private static class TestConnection extends SocketMessageBus.MessageConnection
        {
        TestConnection(TestBus bus, UrlEndPoint peer)
            {
            bus.super(peer);
            }

        @Override
        public long write(ByteBuffer[] buffers, int offset, int length) throws IOException
            {
            int allowance = m_writeAllowance;
            if (allowance < 0 || length == 0)
                {
                return super.write(buffers, offset, length);
                }
            if (allowance == 0)
                {
                return 0;
                }

            int end = offset;
            while (end < offset + length - 1 && buffers[end].remaining() < allowance)
                {
                allowance -= buffers[end++].remaining();
                }
            ByteBuffer tail = buffers[end];
            int limit = tail.limit();
            tail.limit(tail.position() + Math.min(tail.remaining(), allowance));
            try
                {
                long count = super.write(buffers, offset, end - offset + 1);
                m_writeAllowance -= (int) count;
                return count;
                }
            finally
                {
                tail.limit(limit);
                }
            }

        @Override
        protected int processReads(boolean ready) throws IOException
            {
            int interest = super.processReads(ready);
            ReadBatch batch = m_readBatch;
            if (batch != null && !batch.m_fHeader && batch.m_cbRequired > batch.m_cbReadable)
                {
                m_partial.set((int) batch.m_cbReadable);
                }
            return interest;
            }

        volatile int m_writeAllowance = -1;
        final AtomicInteger m_partial = new AtomicInteger();
        }

    private static class ControlledService extends RoundRobinSelectionService
        {
        ControlledService()
            {
            super(2, () ->
                {
                ResumableSelectionService service = new ResumableSelectionService(task ->
                    {
                    Thread thread = new Thread(task, "LegacyMigrationTest");
                    thread.setDaemon(true);
                    return thread;
                    });
                service.setIdleTimeout(10L);
                return service;
                });
            }

        @Override
        public void register(SelectableChannel channel, Handler handler) throws IOException
            {
            if (handler instanceof AbstractSocketBus.HandshakeHandler)
                {
                AbstractSocketBus.HandshakeHandler handshake = (AbstractSocketBus.HandshakeHandler) handler;
                if (hold && handshake.m_connection != null
                        && handshake.m_phase == AbstractSocketBus.HandshakePhase.NEGOTIATE)
                    {
                    outgoing.add(new Registration((SocketChannel) channel, handler));
                    return;
                    }
                }
            super.register(channel, handler);
            }

        @Override
        public void invoke(SelectableChannel channel, Runnable task, long delay) throws IOException
            {
            if (channel == watchedChannel)
                {
                watchedChannel = null;
                super.invoke(channel, () ->
                    {
                    task.run();
                    handoffDecisions.add(Boolean.TRUE);
                    }, delay);
                }
            else
                {
                super.invoke(channel, task, delay);
                }
            }

        Registration take() throws InterruptedException
            {
            return LegacyMigrationTest.take(outgoing);
            }

        void resume(Registration registration) throws IOException
            {
            hold = false;
            super.register(registration.channel, registration.handler);
            }

        volatile boolean hold;
        final BlockingQueue<Registration> outgoing = new LinkedBlockingQueue<>();
        volatile SocketChannel watchedChannel;
        final BlockingQueue<Boolean> handoffDecisions = new LinkedBlockingQueue<>();
        }

    private static class Registration
        {
        Registration(SocketChannel channel, com.oracle.coherence.common.net.SelectionService.Handler handler)
            {
            this.channel = channel;
            this.handler = handler;
            }

        final SocketChannel channel;
        final com.oracle.coherence.common.net.SelectionService.Handler handler;
        }
    }
