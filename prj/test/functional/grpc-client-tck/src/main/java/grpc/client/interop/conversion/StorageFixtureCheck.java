/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.PofContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.NullImplementation;

import java.util.Map;
import java.util.UUID;

/**
 * Check the storage observer on a single isolated member before introducing a gRPC proxy.
 * Run in its own JVM. Only the binary observations are included in the zero-conversion check.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class StorageFixtureCheck
    {
    private StorageFixtureCheck()
        {
        }

    public static void main(String[] args)
        {
        System.setProperty("coherence.cluster", "grpc-interop-storage-" + UUID.randomUUID());
        System.setProperty("coherence.ttl", "0");
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        try
            {
            var factory = CacheFactory.getCacheFactoryBuilder().getConfigurableCacheFactory(
                    "grpc/client/interop/conversion/cache-config.xml", StorageFixtureCheck.class.getClassLoader());
            try
                {
                checkService(factory, "pof-account", true);
                checkService(factory, "java-account", false);
                }
            finally
                {
                factory.dispose();
                }
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }

    private static void checkService(ConfigurableCacheFactory factory, String name, boolean pof)
        {
        NamedCache<String, Account> cache = factory.ensureCache(name, StorageFixtureCheck.class.getClassLoader());
        NamedCache<Binary, Binary> binary = factory.ensureCache(name, NullImplementation.getClassLoader());
        Serializer serializer = cache.getCacheService().getSerializer();
        if ((serializer instanceof PofContext) != pof)
            {
            throw new AssertionError("Unexpected serializer for " + name + ": " + serializer);
            }

        Account original = new Account("Ada", 42L, "EUR");
        Account updated  = new Account("Ada", 43L, "EUR");
        cache.put("a", original);
        observe(binary, serializer, "a", original);
        if (!original.equals(cache.put("a", updated)))
            {
            throw new AssertionError("Overwrite lost previous value in " + name);
            }
        observe(binary, serializer, "a", updated);

        var entries = Map.of("a", original, "b", updated);
        cache.putAll(entries);
        if (!entries.equals(cache.getAll(entries.keySet())))
            {
            throw new AssertionError("Bulk round trip failed for " + name);
            }
        entries.forEach((key, value) -> observe(binary, serializer, key, value));
        System.out.println("Verified " + name + " logical bytes after put, overwrite and putAll");
        }

    private static void observe(NamedCache<Binary, Binary> binary, Serializer serializer, String key, Account value)
        {
        Binary binaryKey = ExternalizableHelper.toBinary(key, serializer);
        Binary expected  = ExternalizableHelper.toBinary(value, serializer);
        CodecCounters.reset();
        ReadBuffer stored = binary.get(binaryKey);
        var counts = CodecCounters.snapshot();
        if (stored == null || !expected.equals(ExternalizableHelper.getUndecorated(stored)))
            {
            throw new AssertionError("Logical bytes differ for " + binary.getCacheName() + "/" + key);
            }
        if (!counts.equals(new CodecCounters.Snapshot(0, 0, 0, 0)))
            {
            throw new AssertionError("Observer invoked application serialization: " + counts);
            }
        }
    }
