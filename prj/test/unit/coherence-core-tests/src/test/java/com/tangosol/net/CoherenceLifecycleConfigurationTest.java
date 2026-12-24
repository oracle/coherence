/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import java.time.Duration;
import org.junit.After;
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
    private final String previousTimeout = System.getProperty(Coherence.PROP_DRAIN_TIMEOUT);

    @After
    public void restoreTimeout()
        {
        if (previousTimeout == null)
            {
            System.clearProperty(Coherence.PROP_DRAIN_TIMEOUT);
            }
        else
            {
            System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, previousTimeout);
            }
        }

    @Test
    public void shouldResolveManagedPolicyOnceWithoutMutatingBuilder()
        {
        var builder = CoherenceConfiguration.builder().named("managed").withShutdownHook(true);
        var ordinary = builder.buildForManagedServer();
        System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "2m");
        var managed = builder.buildForManagedServer();
        System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "7d");

        assertTrue(ordinary.getDrainTimeout().isEmpty());
        assertTrue(ordinary.isShutdownHookEnabled());
        assertEquals("managed", managed.getName());
        assertEquals(Duration.ofMinutes(2), managed.getDrainTimeout().orElseThrow());
        assertFalse(managed.isShutdownHookEnabled());
        assertEquals(Duration.ofDays(7), builder.buildForManagedServer().getDrainTimeout().orElseThrow());
        assertTrue(builder.build().isShutdownHookEnabled());
        assertTrue(builder.build().getDrainTimeout().isEmpty());
        }

    @Test
    public void shouldRejectInvalidServerPropertiesUnlessOverridden()
        {
        for (String value : new String[] {"", "invalid", "-1s", "0", "1ns", "8d", "120"})
            {
            System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, value);
            var builder = CoherenceConfiguration.builder();
            var failure = assertThrows(IllegalArgumentException.class, builder::buildForManagedServer);
            assertTrue(failure.getMessage().contains(Coherence.PROP_DRAIN_TIMEOUT));
            var config = builder.withDrainOnShutdown(Duration.ofMillis(1)).buildForManagedServer();
            assertEquals(Duration.ofMillis(1), config.getDrainTimeout().orElseThrow());
            assertFalse(config.isShutdownHookEnabled());
            }
        }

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
