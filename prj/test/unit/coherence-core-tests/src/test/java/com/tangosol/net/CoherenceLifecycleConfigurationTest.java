/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import java.time.Duration;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Configuration defaults and drain timeout validation.
 *
 * @author Aleks Seovic  2026.11.10
 * @since 27.01
 */
public class CoherenceLifecycleConfigurationTest
    {
    @Test
    public void shouldPreserveOrdinaryShutdownByDefault()
        {
        var config = CoherenceConfiguration.create();
        assertTrue(config.isShutdownHookEnabled());
        assertTrue(config.getDrainTimeout().isEmpty());
        }

    @Test
    public void shouldFreezeTimeoutAndLifecycleOwnership()
        {
        var builder = CoherenceConfiguration.builder().withDrainOnShutdown(Duration.ofSeconds(12)).withShutdownHook(false);
        var first = builder.build();
        var second = builder.withDrainOnShutdown(Duration.ofSeconds(30)).withShutdownHook(true).build();
        assertEquals(Duration.ofSeconds(12), first.getDrainTimeout().orElseThrow());
        assertFalse(first.isShutdownHookEnabled());
        assertTrue(second.isShutdownHookEnabled());
        assertEquals(Duration.ofSeconds(30), second.getDrainTimeout().orElseThrow());
        }

    @Test
    public void shouldRejectUnboundedAndInvalidTimeouts()
        {
        var builder = CoherenceConfiguration.builder();
        assertThrows(NullPointerException.class, () -> builder.withDrainOnShutdown(null));
        assertThrows(IllegalArgumentException.class, () -> builder.withDrainOnShutdown(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> builder.withDrainOnShutdown(Duration.ofNanos(1)));
        assertThrows(IllegalArgumentException.class, () -> builder.withDrainOnShutdown(Duration.ofDays(8)));
        }
    }
