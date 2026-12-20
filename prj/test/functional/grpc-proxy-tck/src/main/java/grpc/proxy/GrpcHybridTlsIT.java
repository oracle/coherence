/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.proxy;

import com.google.protobuf.ByteString;

import com.oracle.bedrock.OptionsByType;
import com.oracle.bedrock.options.Timeout;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.CoherenceCacheServer;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.console.CapturingApplicationConsole;
import com.oracle.bedrock.runtime.java.ClassPathModifier;
import com.oracle.bedrock.runtime.java.options.ClassName;
import com.oracle.bedrock.runtime.java.options.SystemProperty;
import com.oracle.bedrock.runtime.options.Console;
import com.oracle.bedrock.runtime.options.DisplayName;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.messages.cache.v0.OptionalValue;
import com.oracle.coherence.grpc.proxy.common.GrpcServerController;
import com.oracle.coherence.grpc.services.cache.v0.NamedCacheServiceGrpc;
import com.oracle.coherence.grpc.v0.Requests;

import com.oracle.coherence.testing.BedrockInvocationProperties;
import com.oracle.coherence.testing.HybridTlsTestSupport;
import com.oracle.coherence.testing.util.KeyTool;

import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.DefaultCacheServer;
import com.tangosol.net.ProxyService;
import com.tangosol.net.grpc.GrpcAcceptorController;
import com.tangosol.net.grpc.GrpcDependencies;

import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.hamcrest.CoreMatchers.is;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies hybrid TLS key exchange on the Netty and Helidon gRPC proxy test stacks.
 */
public class GrpcHybridTlsIT
    {
    @Test
    public void shouldNegotiateHybridKeyExchange(@TempDir Path dir) throws Exception
        {
        KeyTool.KeyAndCert ca = KeyTool.createCACert(dir.toFile(), "hybrid-ca", "JKS");
        KeyTool.KeyAndCert identity = KeyTool.createKeyCertPair(dir.toFile(), ca, "localhost");

        LocalPlatform platform = LocalPlatform.get();
        String sCluster = "HybridGrpc-" + System.nanoTime();
        int nClusterPort = platform.getAvailablePorts().next();
        OptionsByType options = BedrockInvocationProperties.inherit(OptionsByType.of(
                ClassName.of(DefaultCacheServer.class),
                DisplayName.of("HybridGrpcProxy"),
                ClusterName.of(sCluster),
                SystemProperty.of("coherence.localhost", "127.0.0.1"),
                SystemProperty.of("coherence.ttl", "0"),
                SystemProperty.of("coherence.wka", "127.0.0.1"),
                SystemProperty.of("coherence.clusterport", nClusterPort),
                // The shared test override uses these properties for discovery and member binding.
                SystemProperty.of("test.multicast.port", nClusterPort),
                SystemProperty.of("test.unicast.port", 0),
                SystemProperty.of("coherence.cacheconfig", "coherence-config.xml"),
                SystemProperty.of("coherence.grpc.enabled", "true"),
                SystemProperty.of("coherence.grpc.server.address", "127.0.0.1"),
                SystemProperty.of("coherence.grpc.server.port", "0"),
                SystemProperty.of("coherence.grpc.server.socketprovider", "ssl"),
                SystemProperty.of("coherence.grpc.server.secure-transport", "required"),
                SystemProperty.of("coherence.security.clientauth", "none"),
                SystemProperty.of("coherence.security.keystore", identity.getP12KeystoreURI()),
                SystemProperty.of("coherence.security.keystore.type", "PKCS12"),
                SystemProperty.of("coherence.security.password", identity.getKeyPass()),
                SystemProperty.of("coherence.security.truststore", ca.getKeystoreURI()),
                SystemProperty.of("coherence.security.truststore.type", "JKS"),
                SystemProperty.of("coherence.security.truststore.password", ca.getKeyPass()),
                SystemProperty.of("javax.net.debug", "ssl:handshake")));

        if (File.separatorChar == '\\')
            {
            options.add(pathArgumentFiles(dir));
            }

        try (CapturingApplicationConsole console = new CapturingApplicationConsole(4000);
             CoherenceClusterMember member = platform.launch(CoherenceCacheServer.class,
                     options.add(Console.of(console)).asArray()))
            {
            int nPort;
            try
                {
                nPort = member.invoke(() ->
                    {
                    GrpcServerController controller = GrpcServerController.INSTANCE;
                    controller.whenStarted().toCompletableFuture().get(1, TimeUnit.MINUTES);
                    return controller.getPort();
                    }, Timeout.after(1, TimeUnit.MINUTES));
                }
            catch (RuntimeException e)
                {
                // Include the member's startup log in the Failsafe report.
                console.getCapturedOutputLines().forEach(System.err::println);
                throw e;
                }

            assertTrue(nPort > 0, "The gRPC server must report its bound port");
            int nActualClusterPort = member.invoke(() -> CacheFactory.getCluster().getDependencies().getGroupPort());
            assertEquals(nClusterPort, nActualClusterPort, "Unexpected cluster discovery port");

            String sController = member.invoke(GrpcHybridTlsIT::getControllerName);
            assertEquals(System.getProperty("test.grpc.expectedController"), sController,
                    "Unexpected gRPC acceptor controller");
            ManagedChannel channel = Grpc.newChannelBuilderForAddress("127.0.0.1", nPort,
                    TlsChannelCredentials.newBuilder().trustManager(ca.getCert()).build()).build();
            try
                {
                assertCacheRoundTrip(channel);
                assumeTrue(HybridTlsTestSupport.clientOfferedHybridGroup(console),
                        "JSSE ClientHello must offer " + HybridTlsTestSupport.GROUP);
                Eventually.assertDeferred(() -> HybridTlsTestSupport.hasHybridServerShare(console), is(true),
                        Timeout.after(30, TimeUnit.SECONDS));
                System.out.println(sController + " negotiated " + HybridTlsTestSupport.GROUP + " using JSSE");
                }
            finally
                {
                channel.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
                }
            }
        }

    /**
     * Keep the resolved class and module paths off the Windows process command line.
     * Bedrock calls the modifier once for each path it passes to the Java launcher.
     */
    private static ClassPathModifier pathArgumentFiles(Path dir)
        {
        return new ClassPathModifier(false)
            {
            @Override
            public String modify(String sPath)
                {
                try
                    {
                    Path file = Files.createTempFile(dir, "proxy-path-", ".args");
                    String sQuoted = "\"" + sPath.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
                    Files.writeString(file, sQuoted, Charset.forName(System.getProperty("native.encoding")));
                    return "@" + file.toAbsolutePath();
                    }
                catch (IOException e)
                    {
                    throw new UncheckedIOException("Cannot write proxy launch path", e);
                    }
                }
            };
        }

    private static String getControllerName()
        {
        ProxyService service = (ProxyService) CacheFactory.getCluster().getService(GrpcDependencies.SCOPED_PROXY_SERVICE_NAME);
        return service.getResourceRegistry().getResource(GrpcAcceptorController.class).getClass().getName();
        }

    private static void assertCacheRoundTrip(ManagedChannel channel)
        {
        String sScope = GrpcDependencies.DEFAULT_SCOPE;
        String sCacheName = "hybrid-grpc";
        NamedCacheServiceGrpc.NamedCacheServiceBlockingStub stub = NamedCacheServiceGrpc.newBlockingStub(channel)
                .withDeadlineAfter(30, TimeUnit.SECONDS);
        ConfigurablePofContext serializer = new ConfigurablePofContext("test-pof-config.xml");
        ByteString key = BinaryHelper.toByteString("hybrid-key", serializer);
        ByteString value = BinaryHelper.toByteString("value", serializer);
        stub.put(Requests.put(sScope, sCacheName, "pof", key, value));
        OptionalValue result = stub.get(Requests.get(sScope, sCacheName, "pof", key));
        assertTrue(result.getPresent());
        assertEquals(value, result.getValue());
        }
    }
