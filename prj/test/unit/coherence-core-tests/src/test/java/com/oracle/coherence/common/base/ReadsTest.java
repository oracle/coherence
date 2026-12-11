/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.base;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Tests for {@link Reads}.
 */
public class ReadsTest
    {
    @Before
    public void clearTimeoutProperties()
        {
        m_sConnectTimeout = System.clearProperty(PROP_CONNECT_TIMEOUT);
        m_sReadTimeout = System.clearProperty(PROP_READ_TIMEOUT);
        }

    @After
    public void restoreTimeoutProperties()
        {
        restoreTimeoutProperty(PROP_CONNECT_TIMEOUT, m_sConnectTimeout);
        restoreTimeoutProperty(PROP_READ_TIMEOUT, m_sReadTimeout);
        }

    @Test
    public void testUrlReadUsesDefaultTimeouts()
            throws IOException
        {
        assertTimeouts(30_000, 30_000);
        }

    @Test
    public void testUrlReadUsesDifferentConfiguredTimeouts()
            throws IOException
        {
        System.setProperty(PROP_CONNECT_TIMEOUT, "2s");
        System.setProperty(PROP_READ_TIMEOUT, "500ms");
        assertTimeouts(2000, 500);
        }

    @Test
    public void testUrlReadDefaultsEachTimeoutIndependently()
            throws IOException
        {
        System.setProperty(PROP_CONNECT_TIMEOUT, "2s");
        assertTimeouts(2000, 30_000);

        System.clearProperty(PROP_CONNECT_TIMEOUT);
        System.setProperty(PROP_READ_TIMEOUT, "500ms");
        assertTimeouts(30_000, 500);
        }

    @Test
    public void testUrlReadCanDisableEachTimeoutIndependently()
            throws IOException
        {
        System.setProperty(PROP_CONNECT_TIMEOUT, "0");
        assertTimeouts(0, 30_000);

        System.clearProperty(PROP_CONNECT_TIMEOUT);
        System.setProperty(PROP_READ_TIMEOUT, "0");
        assertTimeouts(30_000, 0);
        }

    @Test
    public void testUrlReadRoundsPositiveTimeoutUpToMilliseconds()
            throws IOException
        {
        System.setProperty(PROP_CONNECT_TIMEOUT, "1us");
        assertTimeouts(1, 30_000);
        }

    @Test
    public void testUrlReadCapsTimeoutAtConnectionLimit()
            throws IOException
        {
        System.setProperty(PROP_READ_TIMEOUT, "600h");
        assertTimeouts(30_000, Integer.MAX_VALUE);
        }

    /**
     * A server that accepts and then sends nothing must not hold the read open.
     */
    @Test
    public void testHttpReadTimesOutWhenServerStalls()
            throws Exception
        {
        System.setProperty(PROP_READ_TIMEOUT, "500ms");
        CountDownLatch  finish = new CountDownLatch(1);
        ExecutorService pool   = Executors.newFixedThreadPool(2);

        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
            {
            Future<?> acceptor = pool.submit(() ->
                {
                try (Socket socket = server.accept())
                    {
                    finish.await();
                    }
                return null;
                });
            try
                {
                URL            url    = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/").toURL();
                Future<byte[]> future = pool.submit(() -> Reads.read(url));

                ExecutionException e = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
                assertThat(e.getCause(), instanceOf(SocketTimeoutException.class));
                }
            finally
                {
                finish.countDown();
                }
            acceptor.get(5, TimeUnit.SECONDS);
            }
        finally
            {
            pool.shutdownNow();
            }
        }

    /**
     * Check both timeouts at the first operation that can initiate I/O.
     */
    @SuppressWarnings("deprecation")
    private void assertTimeouts(int cConnectMillis, int cReadMillis)
            throws IOException
        {
        byte[] ab = {42};
        URL    url = new URL(null, "test://reads", new URLStreamHandler()
            {
            @Override
            protected URLConnection openConnection(URL url)
                {
                return new URLConnection(url)
                    {
                    @Override
                    public void connect()
                        {
                        }

                    @Override
                    public int getContentLength()
                        {
                        assertEquals(cConnectMillis, getConnectTimeout());
                        assertEquals(cReadMillis, getReadTimeout());
                        return ab.length;
                        }

                    @Override
                    public InputStream getInputStream()
                        {
                        return new ByteArrayInputStream(ab);
                        }
                    };
                }
            });
        assertArrayEquals(ab, Reads.read(url));
        }

    private static void restoreTimeoutProperty(String sName, String sValue)
        {
        if (sValue == null)
            {
            System.clearProperty(sName);
            }
        else
            {
            System.setProperty(sName, sValue);
            }
        }

    private static final String PROP_CONNECT_TIMEOUT = "coherence.url.connect.timeout";

    private static final String PROP_READ_TIMEOUT = "coherence.url.read.timeout";

    private String m_sConnectTimeout;

    private String m_sReadTimeout;
    }
