/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net.ssl;

import com.oracle.coherence.common.net.SSLSocketProvider;

import org.junit.Test;

import java.io.IOException;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * An interrupted SSL connect must keep that interrupt.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class SSLSocketCauseTest
    {
    @Test
    public void interruptedConnectKeepsCause()
            throws Exception
        {
        // Let the real timeout handle an interrupt without relying on a live peer.
        try (Socket plain = new Socket()
                {
                @Override
                public void connect(SocketAddress address, int cMillis)
                    {
                    }
                })
            {
            SSLSocket socket = new HandshakeSkippedSocket(plain, new SSLSocketProvider());
            try
                {
                socket.connect(new InetSocketAddress("127.0.0.1", 443), 1000);
                fail("an interrupted connect should fail");
                }
            catch (SocketTimeoutException e)
                {
                assertTrue(e.getCause() instanceof InterruptedException);
                assertEquals(e.getCause().getMessage(), e.getMessage());
                }
            finally
                {
                Thread.interrupted();
                }
            }
        }

    /**
     * Skip the handshake. The interrupt is observed when the connect
     * timeout closes, before a peer certificate exists.
     */
    private static class HandshakeSkippedSocket
            extends SSLSocket
        {
        private HandshakeSkippedSocket(Socket socket, SSLSocketProvider provider)
                throws IOException
            {
            super(socket, provider);
            }

        @Override
        public javax.net.ssl.SSLSocket wrapSocket(Socket delegate, boolean fClientMode)
            {
            Thread.currentThread().interrupt();
            return null;
            }
        }
    }
