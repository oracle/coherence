/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.testing;

import com.oracle.bedrock.runtime.console.CapturingApplicationConsole;

import java.security.NoSuchAlgorithmException;

import java.util.Arrays;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;

/**
 * Checks for hybrid TLS key exchange in JSSE handshake traces.
 */
public final class HybridTlsTestSupport
    {
    private HybridTlsTestSupport()
        {
        }

    /**
     * Return whether the default JSSE provider supports the hybrid group.
     *
     * @return whether the hybrid group is supported
     *
     * @throws NoSuchAlgorithmException if the default SSL context is unavailable
     */
    public static boolean supportsHybridGroup() throws NoSuchAlgorithmException
        {
        String[] asGroup = SSLContext.getDefault().getSupportedSSLParameters().getNamedGroups();
        return asGroup != null && Arrays.stream(asGroup).anyMatch(GROUP::equalsIgnoreCase);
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

    // ClientHello contains client_shares. Only ServerHello has a server_share.
    private static final Pattern SERVER_SHARE = Pattern.compile(
            "\"server_share\": \\{\\R.*?\"named group\": " + GROUP + "\\b",
            Pattern.CASE_INSENSITIVE);
    }
