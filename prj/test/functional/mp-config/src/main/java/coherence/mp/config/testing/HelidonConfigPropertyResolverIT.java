/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package coherence.mp.config.testing;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Cluster;
import com.tangosol.net.Coherence;

import io.helidon.config.Config;
import io.helidon.config.ConfigSources;
import io.helidon.config.MapConfigSource;
import io.helidon.config.spi.ConfigSource;
import io.helidon.microprofile.server.Server;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Properties;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * This test is for GitHub issue https://github.com/oracle/coherence/issues/35
 *
 * @author Jonathan Knight  2020.12.03
 */
class HelidonConfigPropertyResolverIT
    {
    @Test
    void testPropertyInHelidonServer()
        {
        String previous = System.clearProperty("coherence.cluster");
        try
            {
            verifyServerShutdown();
            }
        finally
            {
            if (previous != null)
                {
                System.setProperty("coherence.cluster", previous);
                }
            }
        }

    private void verifyServerShutdown()
        {
        String     sClusterName = "HelidonConfig-" + UUID.randomUUID();
        Properties properties   = new Properties();

        properties.setProperty("coherence.cluster", sClusterName);
        properties.setProperty("coherence.localhost", "127.0.0.1");
        properties.setProperty("coherence.wka", "127.0.0.1");
        properties.setProperty("coherence.ttl", "0");
        properties.setProperty("coherence.distributed.localstorage", "false");
        properties.setProperty("server.port", "0");

        // Use a custom config to start the server to ensure that Coherence
        // is configured from properties in this source
        ConfigSource source = MapConfigSource.create(properties);
        Config       config = Config.create(source, ConfigSources.classpath("drain-server.yaml"));
        Server       server = Server.builder().config(config).build();

        server.start();
        Coherence member;

        try
            {
            Cluster cluster = CacheFactory.getCluster();
            assertThat(cluster.getClusterName(), is(sClusterName));
            member = Coherence.getInstance(Coherence.DEFAULT_NAME);
            assertThat(member.isStarted(), is(true));
            assertThat(member.getConfiguration().getDrainTimeout().orElseThrow(), is(Duration.ofMinutes(2)));
            assertThat(member.getConfiguration().isShutdownHookEnabled(), is(false));
            }
        finally
            {
            server.stop();
            }
        assertThat(member.isClosed(), is(true));
        }
    }
