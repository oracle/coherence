/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package extend;

import com.tangosol.net.NamedCache;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;

import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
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
        super("dist-extend-direct", "client-cache-config-nameservice-ssl.xml");
        }

    @BeforeClass
    public static void _startup()
        {
        setupProps();
        }

    @Test
    public void shouldNegotiateHybridKeyExchange() throws Exception
        {
        String[] groups = SSLContext.getDefault().getSupportedSSLParameters().getNamedGroups();
        assumeTrue("JSSE must support " + GROUP,
                groups != null && Arrays.stream(groups).anyMatch(GROUP::equalsIgnoreCase));

        String     server = "HybridTlsTests";
        Properties props  = new Properties();
        props.setProperty("javax.net.debug", "ssl:handshake");
        Path log = ensureOutputDir("extend").toPath().resolve(server + ".out");

        try
            {
            startCacheServerWithProxy(server, "extend", "server-cache-config-nameservice-ssl.xml", props);
            NamedCache<String, String> cache = getFactory().ensureCache(getCacheName(), getClass().getClassLoader());
            cache.put("hybrid-key", "value");
            assertEquals("value", cache.get("hybrid-key"));
            }
        finally
            {
            stopCacheServer(server);
            }

        // only ServerHello contains server_share; ClientHello lists the offered shares
        assertTrue("Missing " + GROUP + " in the ServerHello key share in " + log,
                SERVER_SHARE.matcher(Files.readString(log)).find());
        }

    private static final String GROUP = "X25519MLKEM768";

    // Bedrock adds a process and line number prefix to each line of JSSE output
    private static final Pattern SERVER_SHARE = Pattern.compile(
            "\"server_share\": \\{\\R.*?\"named group\": " + GROUP + "\\b", Pattern.CASE_INSENSITIVE);
    }
