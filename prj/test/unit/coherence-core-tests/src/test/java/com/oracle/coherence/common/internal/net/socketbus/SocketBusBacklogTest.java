/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.socketbus;

import com.oracle.coherence.common.base.Collector;
import com.oracle.coherence.common.io.SingleBufferSequence;
import com.oracle.coherence.common.net.SelectionService;
import com.oracle.coherence.common.net.TcpSocketProvider;
import com.oracle.coherence.common.net.exabus.Event;
import com.oracle.coherence.common.net.exabus.util.SimpleDepot;
import com.oracle.coherence.common.net.exabus.util.UrlEndPoint;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static com.oracle.coherence.common.net.exabus.Event.Type.BACKLOG_EXCESSIVE;
import static com.oracle.coherence.common.net.exabus.Event.Type.BACKLOG_NORMAL;

import static java.nio.channels.SelectionKey.OP_WRITE;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A selector follow-up can drain the final batch before the producer that
 * published it has requested write progression.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
public class SocketBusBacklogTest
    {
    @ParameterizedTest
    @ValueSource(ints = {0, NORMAL - 1, NORMAL, NORMAL + 1})
    public void shouldClearBacklogOnDirectDrainBeforeContendedCallback(int cbPending) throws Exception
        {
        SocketBusDriver driver = new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                .setMessageBusProtocol("tmb")
                .setMemoryBusProtocol("trb")
                .setSocketProvider(TcpSocketProvider.INSTANCE)
                .setMaxWriteBatchBytes(2 * NORMAL)
                .setProducerBackpressureThresholdBytes(2 * NORMAL)
                .setReceiptRequestThreshold(1024 * 1024));
        driver.setDepot(SimpleDepot.getInstance());

        SocketMessageBus bus = new SocketMessageBus(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
        try (SocketChannel channel = SocketChannel.open())
            {
            TestConnection conn = new TestConnection(bus, driver.resolveSocketEndPoint("tmb://127.0.0.1:1"), channel);
            try
                {
                // force two batches and cross the excessive threshold on the queued path
                conn.publish(NORMAL + 1);
                conn.publish(NORMAL + 1);
                conn.coordinatePostSend(false, false);
                conn.f_tasks.remove().run();
                assertEquals(List.of(BACKLOG_EXCESSIVE), conn.f_events);
                assertTrue(conn.f_cbQueued.get() > 2 * NORMAL);

                // Pause the producer between publication and coordinatePostSend.
                // processWrites sees exactly NORMAL pending, then its follow-up writes it directly.
                conn.publish(NORMAL);
                conn.m_cbPublish = cbPending;
                conn.writable();
                assertEquals(1, conn.m_cProgressDirect);
                assertEquals(0, conn.f_cbQueued.get());
                assertEquals(cbPending, conn.getProducerPendingBytes());
                boolean fBacklog = conn.m_fBacklog;

                // Resume the producer before the next writable callback. With no pending
                // bytes the callback drops write interest and the scheduled pass is empty.
                conn.coordinatePostSend(false, false);
                assertTrue(conn.isWriterActive());
                assertEquals(0, conn.writable() & OP_WRITE);
                conn.f_tasks.remove().run();

                assertTrue(conn.f_tasks.isEmpty());
                assertFalse(conn.isWriterActive());
                assertEquals(0, conn.m_nWriteProgressionRequest.get());
                assertEquals(cbPending == 0 ? 1 : 0, conn.m_cProgressNoWork);
                assertNull(conn.m_batchWriteUnflushed);
                assertEquals(0, conn.getBacklogSignalBytes());
                assertEquals(List.of(BACKLOG_EXCESSIVE, BACKLOG_NORMAL), conn.f_events);
                assertFalse(conn.m_fBacklog);
                assertTrue(conn.m_fNormalOnOwner, "NORMAL must be emitted by the READY owner with the writer ticket");
                assertEquals(cbPending >= NORMAL, fBacklog, "backlog after the first direct drain");
                assertEquals(cbPending < NORMAL ? cbPending : 0, conn.m_cbAtNormal);
                }
            finally
                {
                conn.dispose();
                }
            }
        finally
            {
            bus.halt();
            }
        }

    /**
     * Drive the real epoch handler and scheduled commands in a fixed order.
     * Complete each socket write in full, independent of kernel buffer sizes.
     */
    private static class TestConnection
            extends SocketMessageBus.MessageConnection
        {
        TestConnection(SocketMessageBus bus, UrlEndPoint peer, SocketChannel channel)
            {
            bus.super(peer);
            lock();
            try
                {
                setProtocolVersion(5);
                TransportEpoch epoch = createTransportEpoch(1L, channel, true, AbstractSocketBus.TransportPhase.READY);
                publishTransportEpoch(epoch, epoch.f_handler);
                m_state = AbstractSocketBus.ConnectionState.ACTIVE;
                }
            finally
                {
                unlock();
                }

            bus.setEventCollector(new Collector<Event>()
                {
                public void add(Event event)
                    {
                    f_events.add(event.getType());
                    if (event.getType() == BACKLOG_NORMAL)
                        {
                        TransportEpoch epoch = getReadyTransportEpoch();
                        m_fNormalOnOwner = epoch != null && m_epochWriterActive.get() == epoch
                                && AbstractSocketBus.isTransportOwner(TestConnection.this, epoch);
                        m_cbAtNormal = getBacklogSignalBytes();
                        }
                    event.dispose();
                    }

                public void flush()
                    {
                    }
                });
            }

        void publish(int cb)
            {
            SingleBufferSequence body = new SingleBufferSequence(null, ByteBuffer.allocate(cb - getMessageHeaderSize()));
            enqueue(new SocketMessageBus.SendEntry(prepareHeader(body), body, null, cb));
            }

        int writable()
            {
            SelectionService.Handler handler = m_handlerReady;
            assertNotNull(handler, "expected write interest to have been registered");
            m_handlerReady = null;
            return handler.onReady(OP_WRITE);
            }

        @Override
        protected void invokeTransport(TransportEpoch epoch, Runnable task)
            {
            f_tasks.add(task);
            }

        @Override
        protected boolean wakeup(TransportEpoch epoch)
            {
            m_handlerReady = epoch.f_handler;
            return true;
            }

        @Override
        protected boolean progressQueuedWrites(TransportEpoch epoch, boolean fSocketWrite, boolean fAuto)
            {
            boolean fDone = super.progressQueuedWrites(epoch, fSocketWrite, fAuto);
            if (m_cbPublish > 0)
                {
                // race another publication with the selector's final backlog check
                publish(m_cbPublish);
                m_cbPublish = 0;
                }
            return fDone;
            }

        @Override
        protected long write(TransportEpoch epoch, ByteBuffer[] aBuffer, int of, int cBuffer)
            {
            long cb = 0;
            for (int i = of; i < of + cBuffer; ++i)
                {
                ByteBuffer buffer = aBuffer[i];
                cb += buffer.remaining();
                buffer.position(buffer.limit());
                }
            return cb;
            }

        final Queue<Runnable>  f_tasks  = new ArrayDeque<>();
        final List<Event.Type> f_events = new ArrayList<>();

        SelectionService.Handler m_handlerReady;
        int                      m_cbPublish;
        boolean                  m_fNormalOnOwner;
        long                     m_cbAtNormal;
        }

    private static final int NORMAL = 64 * 1024;
    }
