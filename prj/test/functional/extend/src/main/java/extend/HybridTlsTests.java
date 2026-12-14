/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package extend;

import com.oracle.bedrock.options.Timeout;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.common.net.InetAddresses;
import com.oracle.coherence.testing.HybridTlsTestSupport;

import com.tangosol.coherence.component.net.extend.connection.TcpConnection;
import com.tangosol.coherence.component.net.extend.remoteService.RemoteCacheService;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ProxyService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor;
import com.tangosol.coherence.component.util.safeService.SafeCacheService;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import java.nio.charset.StandardCharsets;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.BeforeClass;
import org.junit.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Verifies TLS 1.3 hybrid key exchange on a Java Extend cache connection.
 *
 * @author Aleks Seovic  2026.12.11
 * @since 27.01
 */
public class HybridTlsTests
        extends AbstractExtendTest
    {
    public HybridTlsTests()
        {
        super(CACHE_NAME, "client-cache-config-nameservice-ssl.xml");
        }

    @BeforeClass
    public static void _startup()
        {
        setupProps();
        // the inherited SystemPropertyIsolation class rule restores the prior cluster property
        System.setProperty("coherence.cluster", "HybridExtend-" + UUID.randomUUID().toString().substring(0, 8));
        }

    @Test
    public void shouldNegotiateHybridKeyExchange() throws Exception
        {
        String     server = "HybridTlsTests";
        Properties props  = new Properties();
        props.setProperty("javax.net.debug", "ssl:handshake");
        Path log = ensureOutputDir("extend").toPath().resolve(server + ".out");

        try
            {
            startCacheServerWithProxy(server, "extend", SERVER_CONFIG, props);
            try (NamedCache<String, String> cache = getFactory().ensureCache(getCacheName(), getClass().getClassLoader()))
                {
                cache.put("hybrid-key", "value");
                assertEquals("value", cache.get("hybrid-key"));
                }
            }
        finally
            {
            stopCacheServer(server);
            }

        assumeClientOffersHybrid(log);

        // only ServerHello contains server_share; ClientHello lists the offered shares
        assertTrue("Missing " + GROUP + " in the ServerHello key share in " + log,
                SERVER_SHARE.matcher(Files.readString(log)).find());
        }

    @Test
    public void shouldRenegotiateHybridKeyExchangeAfterRollingRestart() throws Exception
        {
        String sRun           = "HybridExtendRoll-" + UUID.randomUUID().toString().substring(0, 8);
        String sFirst         = sRun + "-first";
        String sSecond        = sRun + "-second";
        String sFirstRestart  = sRun + "-first-restarted";
        String sSecondRestart = sRun + "-second-restarted";

        Properties props = new Properties();
        props.setProperty("javax.net.debug", "ssl:handshake");
        try
            {
            startCacheServerWithProxy(sFirst, "extend", SERVER_CONFIG, props);
            try (NamedCache<String, String> cache = getFactory().ensureCache(getCacheName(), getClass().getClassLoader()))
                {
                cache.put("rolling-seed", "retained");
                assertEquals("retained", cache.get("rolling-seed"));
                assumeClientOffersHybrid(ensureOutputDir("extend").toPath().resolve(sFirst + ".out"));

                CoherenceClusterMember memberSecond = startCacheServerWithProxy(sSecond, "extend", SERVER_CONFIG, props);
                waitForBackups(memberSecond);
                stopCacheServer(sFirst, true);
                assertReconnect(cache, memberSecond);

                CoherenceClusterMember memberFirstRestart =
                        startCacheServerWithProxy(sFirstRestart, "extend", SERVER_CONFIG, props);
                waitForBackups(memberFirstRestart);
                stopCacheServer(sSecond, true);
                assertReconnect(cache, memberFirstRestart);

                CoherenceClusterMember memberSecondRestart =
                        startCacheServerWithProxy(sSecondRestart, "extend", SERVER_CONFIG, props);
                waitForBackups(memberSecondRestart);

                // force a new transport connection through the same handle while both replacements are online
                Path output    = ensureOutputDir("extend").toPath();
                Path logFirst  = output.resolve(sFirstRestart + ".out");
                Path logSecond = output.resolve(sSecondRestart + ".out");
                int  nFirst    = memberFirstRestart.invoke(HybridTlsTests::getProxyPort);
                int  nSecond   = memberSecondRestart.invoke(HybridTlsTests::getProxyPort);
                long cbFirst   = Files.size(logFirst);
                long cbSecond  = Files.size(logSecond);
                assertTrue("Expected two distinct replacement proxy ports", nFirst != nSecond);

                TcpConnection connectionBefore = getClientConnection(cache);
                connectionBefore.close();
                assertRetainedEntry(cache);
                TcpConnection connectionAfter = getClientConnection(cache);
                assertNotSame("The final cache operation must use a new connection", connectionBefore, connectionAfter);
                int nRemote = InetAddresses.getPort(connectionAfter.getSocket().getRemoteSocketAddress());
                assertTrue("The client must connect to a replacement proxy, but connected to port " + nRemote,
                        nRemote == nFirst || nRemote == nSecond);

                Path log = nRemote == nFirst ? logFirst : logSecond;
                long cbBefore = nRemote == nFirst ? cbFirst : cbSecond;
                Eventually.assertDeferred("Missing a fresh hybrid TLS ServerHello in " + log,
                        () -> hasNewHybridServerHello(log, cbBefore), is(true), ROLL_TIMEOUT);

                cache.put("after-roll", "new-value");
                assertEquals("new-value", cache.get("after-roll"));
                }
            }
        finally
            {
            stopCacheServer(sSecondRestart);
            stopCacheServer(sFirstRestart);
            stopCacheServer(sSecond);
            stopCacheServer(sFirst);
            }
        }

    private static void waitForBackups(CoherenceClusterMember member)
        {
        Eventually.assertDeferred("Storage backups must be ready before stopping the next member",
                () -> member.invoke(HybridTlsTests::hasBackupsOnBothMembers), is(true), ROLL_TIMEOUT);
        }

    private static boolean hasBackupsOnBothMembers()
        {
        PartitionedService service = (PartitionedService) CacheFactory.getCache(CACHE_NAME).getCacheService();
        if (service.getOwnershipEnabledMembers().size() != 2)
            {
            return false;
            }
        for (int nPartition = 0; nPartition < service.getPartitionCount(); nPartition++)
            {
            if (service.getPartitionOwner(nPartition) == null || service.getBackupOwner(nPartition, 1) == null)
                {
                return false;
                }
            }
        return true;
        }

    private static void assertReconnect(NamedCache<String, String> cache, CoherenceClusterMember member)
        {
        Eventually.assertDeferred(member::getClusterSize, is(1), ROLL_TIMEOUT);
        assertRetainedEntry(cache);
        }

    private static void assertRetainedEntry(NamedCache<String, String> cache)
        {
        Eventually.assertDeferred("The same cache handle should read the retained entry after reconnecting",
                () -> cache.get("rolling-seed"), is("retained"), ROLL_TIMEOUT);
        }

    private static TcpConnection getClientConnection(NamedCache<String, String> cache)
        {
        SafeCacheService safe = (SafeCacheService) cache.getCacheService();
        RemoteCacheService service = (RemoteCacheService) safe.getRunningCacheService();
        return (TcpConnection) service.getChannel().getConnection();
        }

    private static int getProxyPort()
        {
        SafeService service = (SafeService) CacheFactory.getService("ExtendTcpProxySSLService");
        ProxyService proxy = (ProxyService) service.getRunningService();
        return InetAddresses.getPort(((TcpAcceptor) proxy.getAcceptor()).getLocalAddress());
        }

    private static void assumeClientOffersHybrid(Path log)
        {
        AtomicReference<String> groups = new AtomicReference<>();
        Eventually.assertDeferred("Missing ClientHello supported_groups in " + log, () ->
            {
            try
                {
                String trace = Files.readString(log);
                int    start = trace.indexOf("Consuming ClientHello handshake message");
                if (start >= 0)
                    {
                    int     end     = trace.indexOf("javax.net.ssl|", start);
                    Matcher matcher = CLIENT_GROUPS.matcher(trace).region(start, end < 0 ? trace.length() : end);
                    if (matcher.find())
                        {
                        groups.set(matcher.group(1));
                        }
                    }
                return groups.get();
                }
            catch (IOException e)
                {
                throw new UncheckedIOException(e);
                }
            }, notNullValue(), ROLL_TIMEOUT);
        assumeTrue("JSSE ClientHello must offer " + GROUP + "; offered " + groups.get(),
                Arrays.stream(groups.get().split(",")).map(String::trim).anyMatch(GROUP::equalsIgnoreCase));
        }

    private static boolean hasNewHybridServerHello(Path log, long cbBefore)
        {
        try (InputStream in = Files.newInputStream(log))
            {
            in.skipNBytes(cbBefore);
            String sNewTrace = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return PRODUCED_HYBRID_SERVER_HELLO.matcher(sNewTrace).find();
            }
        catch (IOException e)
            {
            throw new UncheckedIOException(e);
            }
        }

    private static final String CACHE_NAME = "dist-extend-direct";
    private static final String SERVER_CONFIG = "server-cache-config-nameservice-ssl.xml";
    private static final String GROUP = HybridTlsTestSupport.GROUP;
    private static final Timeout ROLL_TIMEOUT = Timeout.after(1, TimeUnit.MINUTES);

    private static final Pattern CLIENT_GROUPS = Pattern.compile(
            "\"supported_groups \\(10\\)\": \\{\\R.*?\"(?:versions|named groups)\": \\[([^\\]]+)\\]");

    private static final Pattern PRODUCED_HYBRID_SERVER_HELLO = Pattern.compile(
            "Produced ServerHello handshake message \\(\\R(?:(?!javax\\.net\\.ssl\\|).)*?"
                    + "\"selected version\": \\[TLSv1\\.3\\](?:(?!javax\\.net\\.ssl\\|).)*?"
                    + "\"server_share\": \\{\\R[^\\r\\n]*\"named group\": " + GROUP + "\\b",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    // Bedrock adds a process and line number prefix to each line of JSSE output
    private static final Pattern SERVER_SHARE = Pattern.compile(
            "\"server_share\": \\{\\R.*?\"named group\": " + GROUP + "\\b", Pattern.CASE_INSENSITIVE);
    }
