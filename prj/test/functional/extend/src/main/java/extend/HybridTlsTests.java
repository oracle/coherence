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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

        // Java 17 exposes the named groups offered by JSSE in the ClientHello trace
        String trace = Files.readString(log);
        int    start = trace.indexOf("Consuming ClientHello handshake message");
        assertTrue("Missing ClientHello in " + log, start >= 0);
        int     end    = trace.indexOf("javax.net.ssl|", start);
        Matcher groups = CLIENT_GROUPS.matcher(trace).region(start, end < 0 ? trace.length() : end);
        assertTrue("Missing ClientHello supported_groups in " + log, groups.find());
        assumeTrue("JSSE ClientHello must offer " + GROUP + "; offered " + groups.group(1),
                Arrays.stream(groups.group(1).split(",")).map(String::trim).anyMatch(GROUP::equalsIgnoreCase));

        // only ServerHello contains server_share; ClientHello lists the offered shares
        assertTrue("Missing " + GROUP + " in the ServerHello key share in " + log,
                SERVER_SHARE.matcher(trace).find());
        }

    private static final String GROUP = "X25519MLKEM768";

    // Bedrock adds a process and line number prefix to each line of JSSE output
    private static final Pattern CLIENT_GROUPS = Pattern.compile(
            "\"supported_groups \\(10\\)\": \\{\\R.*?\"(?:versions|named groups)\": \\[([^\\]]+)\\]");

    private static final Pattern SERVER_SHARE = Pattern.compile(
            "\"server_share\": \\{\\R.*?\"named group\": " + GROUP + "\\b", Pattern.CASE_INSENSITIVE);
    }
