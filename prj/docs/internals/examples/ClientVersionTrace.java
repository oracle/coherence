/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.extend.RemoteNamedCache;
import com.tangosol.coherence.component.util.SafeNamedCache;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;

import java.util.Objects;

/** Run this class in a separate JVM for each client and for the proxy. */
public class ClientVersionTrace
    {
    public static void main(String[] args) throws Exception
        {
        if (args[0].equals("proxy"))
            {
            try (var member = Coherence.clusterMember())
                {
                member.startAndWait();
                System.out.println("PROXYREADY");
                System.in.read();
                }
            return;
            }
        try
            {
            var cache = CacheFactory.<String, String>getCache("mixed");
            var channel = ((RemoteNamedCache) ((SafeNamedCache) cache).getNamedCache()).getChannel();
            int version = channel.getMessageFactory().getVersion();
            var old = cache.put("sky", args[0]);
            var seen = cache.get("sky");
            System.out.printf("CLIENT %s factory=%d old=%s seen=%s%n", args[0], version, old, seen);
            String expected = args[1].equals("absent") ? null : args[1];
            if (!Objects.equals(expected, old) || !args[0].equals(seen) || version != Integer.parseInt(args[2]))
                {
                throw new AssertionError("Check the cache factory version and both values");
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }
    }
