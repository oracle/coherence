/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.cdi.server;

import com.oracle.coherence.cdi.CoherenceProducer;
import com.oracle.coherence.cdi.Name;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;

import jakarta.annotation.Priority;

import jakarta.enterprise.context.ApplicationScoped;

import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.BeanManager;

import jakarta.inject.Singleton;

/**
 * A CDI server-side {@link Coherence} bean producer.
 * <p>
 * This bean is a higher priority alternative to the {@link CoherenceProducer}
 * bean in the CDI common module.
 *
 * @author Jonathan Knight  2020.12.15
 * @since 20.12
 */
@ApplicationScoped
@Alternative
@Priority(1)
public class ServerCoherenceProducer
        extends CoherenceProducer
    {
    /**
     * Create the default {@link Coherence} bean.
     * <p>
     * By default the {@link Coherence} bean will be run in {@link Coherence.Mode#ClusterMember} mode.
     * <p>
     * Observe {@link CoherenceConfiguration.Builder} synchronously to customize
     * the assembled server configuration before the member starts.
     *
     * @param beanManager  the CDI bean manager
     * @return the default cluster member
     */
    @Produces
    @Singleton
    @Name(Coherence.DEFAULT_NAME)
    public Coherence createCoherence(BeanManager beanManager)
        {
        return startServer(beanManager, createConfiguration(beanManager));
        }

    @Override
    protected CoherenceConfiguration createConfiguration(BeanManager beanManager)
        {
        CoherenceConfiguration.Builder builder = createConfigurationBuilder(beanManager, true);
        beanManager.getEvent().fire(builder);
        return builder.named(Coherence.DEFAULT_NAME).buildForManagedServer();
        }
    }
