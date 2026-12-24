/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cdi.server;

import com.oracle.coherence.cdi.CoherenceExtension;
import com.oracle.coherence.cdi.Name;
import com.oracle.coherence.cdi.SessionInitializer;
import com.oracle.coherence.cdi.server.CoherenceServerExtension;
import com.oracle.coherence.cdi.server.ServerCoherenceProducer;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.SessionConfiguration;
import com.tangosol.net.events.CoherenceLifecycleEvent;
import com.tangosol.net.events.partition.TransferEvent;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.literal.NamedLiteral;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real server producer with a configuration-only test member. */
public class DrainConfigurationIT
    {
    @Test
    void shouldUseServerPropertyUnlessAnObserverSuppliesTheTimeout()
        {
        String previous = System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "15s");
        try
            {
            try (var container = initializer().initialize())
                {
                var config = CoherenceExtension.ensureCoherence(container.getBeanManager()).getConfiguration();
                assertEquals(Duration.ofSeconds(15), config.getDrainTimeout().orElseThrow());
                assertFalse(config.isShutdownHookEnabled());
                }
            try (var container = initializer().addBeanClasses(Policy.class).initialize())
                {
                var config = CoherenceExtension.ensureCoherence(container.getBeanManager()).getConfiguration();
                assertEquals(Duration.ofMinutes(2), config.getDrainTimeout().orElseThrow());
                assertFalse(config.isShutdownHookEnabled());
                }
            }
        finally
            {
            if (previous == null)
                {
                System.clearProperty(Coherence.PROP_DRAIN_TIMEOUT);
                }
            else
                {
                System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, previous);
                }
            }
        }

    @Test
    void shouldCustomizeOnlyTheAssembledServerBuilder()
        {
        try (var container = initializer().addBeanClasses(Policy.class, ExtraSession.class).initialize())
            {
            var config = CoherenceExtension.ensureCoherence(container.getBeanManager()).getConfiguration();
            assertEquals(Duration.ofMinutes(2), config.getDrainTimeout().orElseThrow());
            assertFalse(config.isShutdownHookEnabled());
            assertEquals(Coherence.DEFAULT_NAME, config.getName());
            assertTrue(config.getSessionConfigurations().containsKey(Coherence.DEFAULT_NAME));
            assertTrue(config.getSessionConfigurations().containsKey("extra"));
            assertEquals(2, StreamSupport.stream(config.getInterceptors().spliterator(), false).count());
            assertEquals(1, container.select(Policy.class).get().calls());
            }
        }

    @Test
    void shouldLeaveOrdinaryShutdownUnchanged()
        {
        try (var container = initializer().initialize())
            {
            var config = CoherenceExtension.ensureCoherence(container.getBeanManager()).getConfiguration();
            assertTrue(config.getDrainTimeout().isEmpty());
            assertTrue(config.isShutdownHookEnabled());
            }
        }

    @Test
    void shouldBuildAnExplicitReplacementOnceAndPreserveItsContents()
        {
        var builder = new Replacement();
        try (var container = initializer().addExtensions(builder).addBeanClasses(Policy.class, ExtraSession.class).initialize())
            {
            var config = CoherenceExtension.ensureCoherence(container.getBeanManager()).getConfiguration();
            assertEquals(1, builder.calls.get());
            assertEquals(1, container.select(Policy.class).get().calls());
            assertEquals(java.util.Set.of("custom"), config.getSessionConfigurations().keySet());
            assertEquals("custom", config.getDefaultSessionName());
            assertFalse(config.getInterceptors().iterator().hasNext());
            assertFalse(config.isShutdownHookEnabled());
            }
        }

    @Test
    void shouldFailDeploymentWhenConfigurationObserverThrows()
        {
        assertThrows(RuntimeException.class, () -> initializer().addBeanClasses(BrokenPolicy.class).initialize());
        assertTrue(Coherence.getInstances().isEmpty());
        }

    @Test
    void shouldRejectAmbiguousReplacementBuilders()
        {
        assertThrows(jakarta.enterprise.inject.AmbiguousResolutionException.class,
                () -> initializer().addExtensions(new Replacement(2)).initialize());
        assertTrue(Coherence.getInstances().isEmpty());
        }

    private SeContainerInitializer initializer()
        {
        return SeContainerInitializer.newInstance().disableDiscovery()
                .addProperty("org.jboss.weld.se.shutdownHook", false)
                .addExtensions(new CoherenceExtension(), new CoherenceServerExtension())
                .addBeanClasses(ProbeProducer.class);
        }

    @ApplicationScoped
    @Alternative
    @Priority(1)
    public static class ProbeProducer extends ServerCoherenceProducer
        {
        @Override
        @Produces
        @Singleton
        @Name(Coherence.DEFAULT_NAME)
        public Coherence createCoherence(BeanManager manager)
            {
            return Coherence.clusterMember(createConfiguration(manager));
            }
        }

    @ApplicationScoped
    @Named("extra")
    public static class ExtraSession implements SessionInitializer {}

    @ApplicationScoped
    public static class Policy
        {
        void configure(@Observes CoherenceConfiguration.Builder builder)
            {
            calls++;
            builder.named("ignored").withDrainOnShutdown(Duration.ofMinutes(2)).withShutdownHook(true);
            }

        void lifecycle(@Observes CoherenceLifecycleEvent event) {}
        void transfer(@Observes TransferEvent event) {}
        int calls() { return calls; }
        private int calls;
        }

    @ApplicationScoped
    public static class BrokenPolicy
        {
        void configure(@Observes CoherenceConfiguration.Builder builder)
            {
            throw new IllegalStateException("Invalid drain policy");
            }
        }

    static class Replacement implements Extension
        {
        Replacement() { this(1); }
        Replacement(int count) { this.count = count; }

        void register(@Observes AfterBeanDiscovery event)
            {
            for (int i = 0; i < count; i++)
                {
                event.addBean().id("replacement-" + i).types(CoherenceConfiguration.Builder.class)
                    .qualifiers(NamedLiteral.of(Coherence.DEFAULT_NAME))
                    .createWith(context ->
                        {
                        calls.incrementAndGet();
                        return CoherenceConfiguration.builder()
                                .withSession(SessionConfiguration.builder().named("custom").build())
                                .withDefaultSession("custom");
                        });
                }
            }

        final int count;
        final AtomicInteger calls = new AtomicInteger();
        }
    }
