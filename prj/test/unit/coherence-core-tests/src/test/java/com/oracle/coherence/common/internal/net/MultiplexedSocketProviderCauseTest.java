/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;

import java.net.ServerSocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * An interrupted multiplexed accept must keep that interrupt.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class MultiplexedSocketProviderCauseTest
    {
    @Test
    public void interruptedAcceptKeepsCause()
            throws Exception
        {
        MultiplexedSocketProvider provider = new MultiplexedSocketProvider(
                new MultiplexedSocketProvider.DefaultDependencies());
        BoundChannel channel = new BoundChannel(provider);
        channel.configureBlocking(true);
        Thread.currentThread().interrupt();
        try
            {
            channel.accept();
            fail("an interrupted accept should fail");
            }
        catch (InterruptedIOException e)
            {
            assertTrue(e.getCause() instanceof InterruptedException);
            assertEquals(e.getCause().getMessage(), e.getMessage());
            }
        finally
            {
            Thread.interrupted();
            channel.close();
            channel.socket().close();
            channel.m_socket.close();
            }
        }

    /**
     * Report a bound socket without opening a multiplexed listener.
     * Accept still waits on the channel queue.
     */
    private static class BoundChannel
            extends MultiplexedSocketProvider.MultiplexedServerSocketChannel
        {
        private final ServerSocket f_bound;

        private BoundChannel(MultiplexedSocketProvider provider)
                throws IOException
            {
            super(provider);
            f_bound = new ServerSocket()
                {
                @Override
                public boolean isBound()
                    {
                    return true;
                    }

                @Override
                public int getSoTimeout()
                    {
                    return 2000;
                    }
                };
            }

        @Override
        public ServerSocket socket()
            {
            return f_bound;
            }
        }
    }
