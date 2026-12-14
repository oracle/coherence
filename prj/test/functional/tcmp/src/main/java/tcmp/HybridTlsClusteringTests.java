/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package tcmp;

import com.oracle.bedrock.OptionsByType;
import com.oracle.bedrock.options.Timeout;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.CoherenceCacheServer;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.console.CapturingApplicationConsole;
import com.oracle.bedrock.runtime.java.options.ClassName;
import com.oracle.bedrock.runtime.java.options.SystemProperty;
import com.oracle.bedrock.runtime.options.Console;
import com.oracle.bedrock.runtime.options.DisplayName;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.BedrockInvocationProperties;
import com.oracle.coherence.testing.HybridTlsTestSupport;

import com.tangosol.net.DefaultCacheServer;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Resources;

import java.net.URL;

import java.util.concurrent.TimeUnit;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Verifies hybrid TLS key exchange between two Coherence cluster members.
 */
public class HybridTlsClusteringTests
    {
    @Test
    public void shouldNegotiateHybridKeyExchange() throws Exception
        {
        LocalPlatform platform = LocalPlatform.get();
        String sCluster = "HybridTcmp-" + System.nanoTime();
        int nPort = platform.getAvailablePorts().next();
        URL url = Resources.findFileOrResource("keystore.jks", getClass().getClassLoader());
        assertNotNull("Missing TCMP test keystore", url);

        OptionsByType options = BedrockInvocationProperties.inherit(OptionsByType.of(
                ClassName.of(DefaultCacheServer.class),
                ClusterName.of(sCluster),
                SystemProperty.of("coherence.localhost", "127.0.0.1"),
                SystemProperty.of("coherence.ttl", "0"),
                SystemProperty.of("coherence.wka", "127.0.0.1"),
                SystemProperty.of("coherence.wka.port", nPort),
                SystemProperty.of("coherence.clusterport", nPort),
                SystemProperty.of("test.multicast.port", nPort),
                SystemProperty.of("coherence.socketprovider", "ssl"),
                SystemProperty.of("coherence.security.keystore", url.toExternalForm()),
                SystemProperty.of("coherence.security.password", "password"),
                SystemProperty.of("javax.net.debug", "ssl:handshake")));

        try (CapturingApplicationConsole consoleOne = new CapturingApplicationConsole(4000);
             CapturingApplicationConsole consoleTwo = new CapturingApplicationConsole(4000);
             CoherenceClusterMember memberOne = platform.launch(CoherenceCacheServer.class,
                     options.addAll(DisplayName.of("HybridTcmpOne"), Console.of(consoleOne)).asArray()))
            {
            Eventually.assertDeferred(memberOne::getClusterSize, is(1), Timeout.after(1, TimeUnit.MINUTES));
            try (CoherenceClusterMember memberTwo = platform.launch(CoherenceCacheServer.class,
                    options.addAll(DisplayName.of("HybridTcmpTwo"), Console.of(consoleTwo)).asArray()))
                {
                Eventually.assertDeferred(memberTwo::getClusterSize, is(2), Timeout.after(1, TimeUnit.MINUTES));
                assertEquals(2, memberOne.getClusterSize());

                NamedCache<String, String> cacheOne = memberOne.getCache("dist-hybrid-tcmp");
                NamedCache<String, String> cacheTwo = memberTwo.getCache("dist-hybrid-tcmp");
                cacheOne.put("hybrid-key", "value");
                assertEquals("value", cacheTwo.get("hybrid-key"));
                assumeTrue("JSSE ClientHello must offer " + HybridTlsTestSupport.GROUP,
                        HybridTlsTestSupport.clientOfferedHybridGroup(consoleOne, consoleTwo));

                Eventually.assertDeferred(() -> HybridTlsTestSupport.hasHybridServerShare(consoleOne)
                                || HybridTlsTestSupport.hasHybridServerShare(consoleTwo), is(true),
                        Timeout.after(30, TimeUnit.SECONDS));
                }
            }
        }
    }
