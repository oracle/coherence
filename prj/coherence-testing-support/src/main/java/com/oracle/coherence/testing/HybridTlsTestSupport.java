/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.testing;

import com.oracle.bedrock.options.Timeout;
import com.oracle.bedrock.runtime.console.CapturingApplicationConsole;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.CoreMatchers.notNullValue;

/**
 * Checks for hybrid TLS key exchange in JSSE handshake traces.
 */
public final class HybridTlsTestSupport
    {
    private HybridTlsTestSupport()
        {
        }

    /**
     * Return whether JSSE advertised the hybrid group in an actual ClientHello.
     *
     * @param aConsole  the consoles capturing both ends or the receiving end of the handshake
     *
     * @return whether the ClientHello offered the hybrid group
     */
    public static boolean clientOfferedHybridGroup(CapturingApplicationConsole... aConsole)
        {
        // Java 17 exposes the supported groups in the ClientHello trace.
        AtomicReference<String> groups = new AtomicReference<>();
        Eventually.assertDeferred("Missing ClientHello supported_groups", () ->
            {
            String sGroups = findClientGroups(aConsole);
            groups.set(sGroups);
            return sGroups;
            }, notNullValue(), Timeout.after(30, TimeUnit.SECONDS));
        return Arrays.stream(groups.get().split(",")).map(String::trim).anyMatch(GROUP::equalsIgnoreCase);
        }

    private static String findClientGroups(CapturingApplicationConsole[] aConsole)
        {
        for (CapturingApplicationConsole console : aConsole)
            {
            String sTrace = String.join("\n", console.getCapturedErrorLines());
            int ofStart = sTrace.indexOf("Consuming ClientHello handshake message");
            if (ofStart >= 0)
                {
                int ofEnd = sTrace.indexOf("javax.net.ssl|", ofStart);
                Matcher groups = CLIENT_GROUPS.matcher(sTrace).region(ofStart, ofEnd < 0 ? sTrace.length() : ofEnd);
                if (groups.find())
                    {
                    return groups.group(1);
                    }
                }
            }
        return null;
        }

    /**
     * Check the trace from a JVM launched with {@code -Djavax.net.debug=ssl:handshake}.
     *
     * @param console  the console capturing the JVM's standard error
     *
     * @return whether the ServerHello selected the hybrid group
     */
    public static boolean hasHybridServerShare(CapturingApplicationConsole console)
        {
        String sTrace = String.join("\n", console.getCapturedErrorLines());
        return SERVER_SHARE.matcher(sTrace).find();
        }

    public static final String GROUP = "X25519MLKEM768";

    private static final Pattern CLIENT_GROUPS = Pattern.compile(
            "\"supported_groups \\(10\\)\": \\{\\R.*?\"(?:versions|named groups)\": \\[([^\\]]+)\\]");

    // ClientHello contains client_shares. Only ServerHello has a server_share.
    private static final Pattern SERVER_SHARE = Pattern.compile(
            "\"server_share\": \\{\\R.*?\"named group\": " + GROUP + "\\b",
            Pattern.CASE_INSENSITIVE);
    }
