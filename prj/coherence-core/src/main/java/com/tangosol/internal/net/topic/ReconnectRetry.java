/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.topic;

/**
 * Pause used by topic reconnect loops.
 */
public final class ReconnectRetry
    {
    private ReconnectRetry()
        {
        }

    /**
     * Pause before another reconnect attempt.
     *
     * @param cMillis  the delay in milliseconds
     *
     * @throws InterruptedException if the calling thread is interrupted
     */
    public static void sleep(long cMillis)
            throws InterruptedException
        {
        try
            {
            Thread.sleep(cMillis);
            }
        catch (InterruptedException e)
            {
            Thread.currentThread().interrupt();
            throw e;
            }
        }
    }
