/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.pof.PofContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.NullImplementation;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Two-process fixture for observing gRPC conversion counters and storage bytes.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class LiveMemberFixture
    {
    private static final String CACHE_CONFIG = "grpc/client/interop/conversion/cache-config.xml";

    private LiveMemberFixture()
        {
        }

    public static void main(String[] args) throws Exception
        {
        run((factory, line) ->
            {
            throw new IllegalArgumentException("Unexpected command: " + line);
            });
        }

    /** Allow an external fixture to provide extra commands via standard input. */
    public static void run(BiFunction<ConfigurableCacheFactory, String, String> extension) throws Exception
        {
        String role = System.getProperty("fixture.role", "");
        if (!role.equals("storage") && !role.equals("proxy"))
            {
            throw new IllegalArgumentException("fixture.role must be storage or proxy");
            }

        System.setProperty("coherence.cluster", required("coherence.cluster"));
        System.setProperty("coherence.ttl", "0");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.distributed.localstorage", Boolean.toString(role.equals("storage")));
        System.setProperty("coherence.grpc.enabled", Boolean.toString(role.equals("proxy")));

        System.setProperty("coherence.cacheconfig", CACHE_CONFIG);
        System.setProperty("coherence.pof.config", "grpc/client/interop/conversion/pof-config.xml");
        System.setProperty("coherence.grpc.server.address", "127.0.0.1");
        try (Coherence coherence = Coherence.clusterMember())
            {
            coherence.start().get(60, TimeUnit.SECONDS);
            ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder()
                    .getConfigurableCacheFactory(LiveMemberFixture.class.getClassLoader());
            boolean storage = role.equals("storage");
            checkService(factory, "pof-account", storage, true);
            checkService(factory, "java-account", storage, false);

            // calculate control bytes before resetting the measured counters
            var serializer = binaryCache(factory, "java-account").getCacheService().getSerializer();
            String first  = hex(ExternalizableHelper.toBinary(new Account("Ada", 42L, "EUR"), serializer));
            String second = hex(ExternalizableHelper.toBinary(new Account("Ada", 43L, "EUR"), serializer));
            CodecCounters.reset();
            reply("INTEROP READY");
            readCommands(factory, storage, extension, first, second);
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void readCommands(ConfigurableCacheFactory factory, boolean storage,
            BiFunction<ConfigurableCacheFactory, String, String> extension, String first, String second) throws Exception
        {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)))
            {
            String line;
            while ((line = reader.readLine()) != null)
                {
                String[] parts = line.trim().split("\\s+");
                if (parts.length == 0 || parts[0].isEmpty())
                    {
                    continue;
                    }
                switch (parts[0])
                    {
                    case "reset" ->
                        {
                        CodecCounters.reset();
                        reply("INTEROP OK");
                        }
                    case "counts" ->
                        {
                        CodecCounters.Snapshot c = CodecCounters.snapshot();
                        reply("INTEROP COUNTS " + c.pofReads() + " " + c.pofWrites() + " "
                                + c.javaReads() + " " + c.javaWrites());
                        }
                    case "observe" ->
                        {
                        if (!storage || parts.length != 3)
                            {
                            throw new IllegalArgumentException("observe CACHE KEY is storage-only");
                            }
                        NamedCache<Binary, Binary> cache = binaryCache(factory, parts[1]);
                        Binary key = ExternalizableHelper.toBinary(parts[2], cache.getCacheService().getSerializer());
                        ReadBuffer stored = cache.get(key);
                        reply("INTEROP VALUE " + (stored == null ? "-" : hex(ExternalizableHelper.getUndecorated(stored))));
                        }
                    case "stop" ->
                        {
                        reply("INTEROP OK");
                        return;
                        }
                    case "reference" -> reply("INTEROP REFERENCE " + first + " " + second);
                    default -> reply(extension.apply(factory, line));
                    }
                }
            }
        }

    private static NamedCache<Binary, Binary> binaryCache(ConfigurableCacheFactory factory, String name)
        {
        return factory.ensureCache(name, NullImplementation.getClassLoader());
        }

    private static void checkService(ConfigurableCacheFactory factory, String name, boolean storage, boolean pof)
        {
        var service = (DistributedCacheService) binaryCache(factory, name).getCacheService();
        if (service.isLocalStorageEnabled() != storage || service.getOwnershipEnabledMembers().size() != 1
                || (service.getSerializer() instanceof PofContext) != pof)
            {
            throw new AssertionError("Unexpected storage role, owner count or serializer for " + name + ": " + service);
            }
        }

    private static String required(String property)
        {
        String value = System.getProperty(property);
        if (value == null || value.isBlank())
            {
            throw new IllegalArgumentException("Missing -D" + property);
            }
        return value;
        }

    private static String hex(ReadBuffer buffer)
        {
        return HexFormat.of().formatHex(buffer.toByteArray());
        }

    private static void reply(String line)
        {
        System.out.println(line);
        System.out.flush();
        }
    }
