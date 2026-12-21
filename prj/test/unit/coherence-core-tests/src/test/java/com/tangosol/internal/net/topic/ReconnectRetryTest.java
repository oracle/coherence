/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.topic;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link ReconnectRetry}.
 */
public class ReconnectRetryTest
    {
    @Test
    public void testSleepRestoresInterruptAndReturns()
            throws Exception
        {
        AtomicBoolean fReturned = new AtomicBoolean();
        AtomicBoolean fFlag     = new AtomicBoolean();
        Thread        thread    = new Thread(() ->
            {
            try
                {
                ReconnectRetry.sleep(60_000L);
                fReturned.set(true);
                fFlag.set(Thread.currentThread().isInterrupted());
                }
            catch (InterruptedException e)
                {
                fFlag.set(Thread.currentThread().isInterrupted());
                }
            });

        thread.start();
        thread.interrupt();
        thread.join(5_000L);

        assertFalse(thread.isAlive());
        assertFalse(fReturned.get());
        assertTrue(fFlag.get());
        }
    }
