/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.net;

import org.junit.Test;

import java.io.IOException;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * SDP address resolution must keep the availability failure.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class SdpSocketProviderTest
    {
    @Test
    public void resolveAddressKeepsIoCause()
        {
        String sProperty = "java.net.preferIPv4Stack";
        String sPrevious = System.setProperty(sProperty, "false");
        try
            {
            assertIoCause(SdpSocketProvider.INSTANCE::resolveAddress);
            assertIoCause(SdpSocketProvider.MULTIPLEXED::resolveAddress);
            }
        finally
            {
            if (sPrevious == null)
                {
                System.clearProperty(sProperty);
                }
            else
                {
                System.setProperty(sProperty, sPrevious);
                }
            }
        }

    private static void assertIoCause(Consumer<String> resolve)
        {
        try
            {
            resolve.accept("127.0.0.1");
            fail("SDP address resolution should fail when SDP is unavailable");
            }
        catch (IllegalArgumentException e)
            {
            assertTrue(e.getCause() instanceof IOException);
            assertEquals(e.getCause().getMessage(), e.getMessage());
            }
        }
    }
