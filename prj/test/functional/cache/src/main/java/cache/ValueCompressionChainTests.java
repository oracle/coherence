/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package cache;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.AbstractFunctionalTest;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.safeService.SafeCacheService;

import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.StoredValueTransfer.ExpiryDelta;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.cache.CacheMap;
import com.tangosol.net.cache.LocalCache;

import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.extractor.KeyExtractor;
import com.tangosol.util.extractor.ReflectionExtractor;
import com.tangosol.util.listener.SimpleMapListener;
import com.tangosol.util.processor.AbstractProcessor;

import java.io.Serializable;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.junit.BeforeClass;
import org.junit.Test;

import static cache.ValueCompressionTests.phase;

import static com.oracle.bedrock.deferred.DeferredHelper.within;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.*;

/**
 * Verify stored copies and index contents on a primary and both backup hops.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class ValueCompressionChainTests
        extends AbstractFunctionalTest
    {
    public ValueCompressionChainTests()
        {
        super(CONFIG);
        }

    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        AbstractFunctionalTest._startup();
        }

    /** Supply a known default delay when testing the service's sliding refresh. */
    public static LocalCache createBackingMap()
        {
        LocalCache heap = ValueCompressionTests.createBackingMap();
        if (Boolean.getBoolean("test.compression.sliding"))
            {
            heap.setExpiryDelay((int) TTL);
            }
        return heap;
        }

    @Test
    public void shouldReuseFramesForExpiryAndRebuildOnlyRequiredIndexes()
        {
        NamedCache<Integer, String> cache = getNamedCache(CACHE);
        PartitionedService service = (PartitionedService) cache.getCacheService();
        int local = service.getCluster().getLocalMember().getId();
        Properties properties = new Properties();
        boolean sliding = Boolean.getBoolean("test.compression.sliding");
        properties.setProperty("test.compression.partitioned", System.getProperty("test.compression.partitioned", "true"));
        properties.setProperty("test.compression.sliding", Boolean.toString(sliding));
        properties.setProperty("test.compression.async", System.getProperty("test.compression.async", "false"));
        properties.setProperty("test.compression.threads", System.getProperty("test.compression.threads", "4"));

        boolean runningB = false;
        boolean runningC = false;
        try
            {
            var b = startCacheServer("CompressionChain-B", "cache", CONFIG, properties);
            runningB = true;
            var c = startCacheServer("CompressionChain-C", "cache", CONFIG, properties);
            runningC = true;
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(3),
                    within(90, TimeUnit.SECONDS));
            waitForBalanced(cache.getCacheService());

            // Four keys per primary. The assignment strategy chooses the backup order.
            int[] keys = new int[12];
            int offset = 0;
            int idB = b.getLocalMemberId();
            for (int id : new int[] {idB, local, c.getLocalMemberId()})
                {
                int[] selected = IntStream.range(1, 10000).filter(k -> service.getKeyOwner(k).getId() == id)
                        .limit(4).toArray();
                assertEquals(4, selected.length);
                System.arraycopy(selected, 0, keys, offset, selected.length);
                offset += selected.length;
                }

            int firstBackup = service.getBackupOwner(
                    service.getKeyPartitioningStrategy().getKeyPartition(keys[0]), 1).getId();
            System.out.println("CHAIN_SLIDING " + sliding);
            phase("single");
            long initial = sliding ? service.getCluster().getTimeMillis() + TTL : 0L;
            cache.put(keys[0], value(keys[0]));
            phase("batch");
            Map<Integer, String> entries = new LinkedHashMap<>();
            for (int i = 1; i < keys.length; i++)
                {
                entries.put(keys[i], value(keys[i]));
                }
            cache.putAll(entries);
            if (service().isScheduledBackups())
                {
                // A touch can arrive before the pending insert is sent. Both
                // backups still need the entire value, with the latest TTL.
                initial = service.getCluster().getTimeMillis() + TTL;
                cache.invokeAll(Arrays.stream(keys).boxed().toList(), new Expire(TTL));
                }
            Inspect inspect = new Inspect(keys, 0);
            Eventually.assertDeferred(() -> inspect.call() != null, is(true), within(30, TimeUnit.SECONDS));
            Copies original = inspect.call();
            verifyCopies(inspect, original, initial, b, c);

            if (service().isScheduledBackups())
                {
                verifyScheduledBase(keys[4], keys[5]);
                }

            if (Boolean.getBoolean("test.compression.recovery"))
                {
                // Remove only the local backup of B's first key. A deadline
                // cannot recreate it. Reassignment must restore the full copy.
                var internal = service();
                Binary key = (Binary) internal.getBackingMapManager().getContext()
                        .getKeyToInternalConverter().convert(keys[0]);
                for (boolean batch : new boolean[] {false, true})
                    {
                    phase(batch ? "missing-batch" : "missing-single");
                    assertTrue(internal.isBackupOwner(internal.getKeyPartition(key)));
                    assertTrue(internal.getStorage(CACHE).getBackupMap().remove(key) instanceof StoredValue);
                    long delay = batch ? TTL * 3 / 4 : TTL;
                    long restored = service.getCluster().getTimeMillis() + delay;
                    if (batch)
                        {
                        cache.invokeAll(java.util.List.of(keys[0], keys[1]), new Expire(delay));
                        }
                    else
                        {
                        cache.invoke(keys[0], new Expire(delay));
                        }
                    // The default assignment strategy can wait 60 seconds
                    // between suggestions on a stable cluster.
                    Eventually.assertDeferred(() -> internal.getStorage(CACHE).getBackupMap().get(key)
                            instanceof StoredValue, is(true), within(90, TimeUnit.SECONDS));
                    verifyCopies(new Inspect(Arrays.copyOf(keys, batch ? 2 : 1), 0), original, restored, b, c);
                    waitForBalanced(cache.getCacheService());
                    }
                }

            // Both targets have B as primary. Replacing the value with a
            // mandatory deadline must not load the previous logical payload.
            phase("replace-batch");
            Inspect pair = new Inspect(Arrays.copyOf(keys, 2), 0);
            Map<Integer, String> replacements = new LinkedHashMap<>();
            replacements.put(keys[0], "y".repeat(65536));
            replacements.put(keys[1], "z".repeat(65536));
            long changed = service.getCluster().getTimeMillis() + TTL / 3;
            cache.invokeAll(replacements.keySet(), new Expire(TTL / 3, replacements));
            Eventually.assertDeferred(() ->
                {
                Copies copy = pair.call();
                return copy != null && !Arrays.equals(original.frames()[0], copy.frames()[0])
                        && !Arrays.equals(original.frames()[1], copy.frames()[1]);
                }, is(true), within(30, TimeUnit.SECONDS));
            verifyCopies(pair, pair.call(), changed, b, c);

            replacements.replaceAll((key, ignored) -> value(key));
            long restored = service.getCluster().getTimeMillis() + 2 * TTL / 3;
            cache.invokeAll(replacements.keySet(), new Expire(2 * TTL / 3, replacements));
            verifyCopies(pair, original, restored, b, c);

            phase("reset-default");
            long reset = sliding ? service.getCluster().getTimeMillis() + TTL : 0L;
            cache.invokeAll(replacements.keySet(), new Expire(CacheMap.EXPIRY_DEFAULT));
            verifyCopies(pair, original, reset, b, c);

            phase("expire-single");
            long deadline = service.getCluster().getTimeMillis() + TTL / 2;
            cache.invoke(keys[0], new Expire(TTL / 2));
            verifyCopies(new Inspect(new int[] {keys[0]}, 0), original, deadline, b, c);
            phase("expiry-read");
            long refreshed = service.getCluster().getTimeMillis() + TTL;
            long remaining = (long) cache.invoke(keys[0], new BinaryEntryExpiryTest.TestProcessor());
            assertTrue(remaining > TTL / 2 - 30_000 && remaining <= TTL / 2);
            verifyCopies(new Inspect(new int[] {keys[0]}, 0), original, sliding ? refreshed : deadline, b, c);

            phase("expiry-lite");
            var observed = new AtomicReference<MapEvent<?, ?>>();
            var listener = new SimpleMapListener<Integer, String>().addUpdateHandler(observed::set);
            cache.addMapListener(listener, keys[0], true);
            try
                {
                deadline = service.getCluster().getTimeMillis() + TTL / 4;
                cache.invoke(keys[0], new Expire(TTL / 4));
                verifyCopies(new Inspect(new int[] {keys[0]}, 0), original, deadline, b, c);
                Eventually.assertDeferred(() -> observed.get() != null, is(true), within(20, TimeUnit.SECONDS));
                assertEquals(keys[0], observed.get().getKey());
                assertNull(observed.get().getOldValue());
                assertNull(observed.get().getNewValue());
                }
            finally
                {
                cache.removeMapListener(listener, keys[0]);
                }

            phase("expiry-listener");
            observed.set(null);
            cache.addMapListener(listener, keys[0], false);
            try
                {
                deadline = service.getCluster().getTimeMillis() + TTL / 3;
                cache.invoke(keys[0], new Expire(TTL / 3));
                verifyCopies(new Inspect(new int[] {keys[0]}, 0), original, deadline, b, c);
                Eventually.assertDeferred(() -> observed.get() != null, is(true), within(20, TimeUnit.SECONDS));
                assertEquals(value(keys[0]), observed.get().getOldValue());
                assertEquals(value(keys[0]), observed.get().getNewValue());
                }
            finally
                {
                cache.removeMapListener(listener, keys[0]);
                }

            phase("expiry-batch");
            entries.put(keys[0], value(keys[0]));
            // Use a distinct deadline so a previous scheduled or sliding
            // refresh cannot satisfy the wait for this batch.
            deadline = service.getCluster().getTimeMillis() + TTL * 7 / 8;
            cache.invokeAll(entries.keySet(), new Expire(TTL * 7 / 8));
            verifyCopies(inspect, original, deadline, b, c);
            int missing = 50_000;
            cache.invoke(missing, new Expire(TTL));
            assertFalse(cache.containsKey(missing));

            phase("key-index");
            cache.addIndex(KEY, false, null);
            verifyCopies(new Inspect(keys, 1), original, deadline, b, c);
            phase("value-index");
            cache.addIndex(LENGTH, false, null);
            verifyCopies(new Inspect(keys, 2), original, deadline, b, c);

            if (Boolean.getBoolean("test.compression.traffic"))
                {
                System.out.println("FRAME_BYTES " + Arrays.stream(original.frames).mapToInt(frame -> frame.length).sum());
                // With only B advertising, each primary sees at least one
                // full-copy-only backup. Compare both paths on the same owners.
                try
                    {
                    advertiseExpiry(false, keys, b, c);
                    measureTraffic(cache, keys, original, false, true, b, c);
                    measureTraffic(cache, keys, original, true, true, b, c);
                    }
                finally
                    {
                    advertiseExpiry(true, keys, b, c);
                    }
                measureTraffic(cache, keys, original, false, false, b, c);
                measureTraffic(cache, keys, original, true, false, b, c);
                }

            phase("indexed-expiry");
            cache.invokeAll(entries.keySet(), new Expire(CacheMap.EXPIRY_NEVER));
            verifyCopies(new Inspect(keys, 2), original, 0L, b, c);
            deadline = service.getCluster().getTimeMillis() + TTL;
            cache.invokeAll(entries.keySet(), new Expire(TTL));
            verifyCopies(new Inspect(keys, 2), original, deadline, b, c);

            phase("key-promotion");
            cache.removeIndex(LENGTH);
            dump(b, 2);
            stopCacheServer("CompressionChain-B", false);
            runningB = false;
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(2),
                    within(90, TimeUnit.SECONDS));
            Eventually.assertDeferred(() -> service.getKeyOwner(keys[0]) != null
                    && service.getKeyOwner(keys[0]).getId() == firstBackup, is(true),
                    within(90, TimeUnit.SECONDS));
            verifyCopies(new Inspect(keys, 1), original, deadline, c);

            phase("re-add-index");
            cache.addIndex(LENGTH, false, null);
            verifyCopies(new Inspect(keys, 2), original, deadline, c);
            int localCount = (int) Arrays.stream(keys).filter(k -> service.getKeyOwner(k).getId() == local).count();
            assertTrue(localCount > 0 && localCount < keys.length);
            System.out.println("CHAIN_LOCAL " + localCount);

            phase("value-promotion");
            dump(c, 3);
            stopCacheServer("CompressionChain-C", false);
            runningC = false;
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(1),
                    within(90, TimeUnit.SECONDS));
            Eventually.assertDeferred(() -> cache.size(), is(keys.length), within(90, TimeUnit.SECONDS));
            verifyCopies(new Inspect(keys, 2), original, deadline);

            phase("final-get");
            assertEquals(value(keys[0]), cache.get(keys[0]));
            }
        finally
            {
            if (runningB)
                {
                stopCacheServer("CompressionChain-B");
                }
            if (runningC)
                {
                stopCacheServer("CompressionChain-C");
                }
            }
        }

    /** Model replacement between detaching a pending batch and taking the snapshot. */
    private static void verifyScheduledBase(int key, int other)
        {
        var storage = service().getStorage(CACHE);
        var converter = service().getBackingMapManager().getContext().getKeyToInternalConverter();
        Binary binKey = (Binary) converter.convert(key);
        Binary otherKey = (Binary) converter.convert(other);
        StoredValue current = leaf(binKey).snapshot(binKey).value();
        StoredValue stale = leaf(otherKey).snapshot(otherKey).value();
        assertTrue(storage.getTransferValue(binKey, false, true, current) instanceof ExpiryDelta);
        Object full = storage.getTransferValue(binKey, false, true, stale);
        assertTrue(full instanceof StoredValue);
        assertEquals(current.binary(), ((StoredValue) full).withoutTransferMetadata(false).binary());
        }

    private static void advertiseExpiry(boolean enabled, int[] keys, CoherenceClusterMember b, CoherenceClusterMember c)
        {
        var advertise = new Advertise(enabled);
        advertise.call();
        c.invoke(advertise);
        // Check each primary after the service configuration has propagated.
        Eventually.assertDeferred(() -> new Negotiated(keys[4]).call(), is(enabled), within(20, TimeUnit.SECONDS));
        Eventually.assertDeferred(() -> b.invoke(new Negotiated(keys[0])), is(enabled), within(20, TimeUnit.SECONDS));
        Eventually.assertDeferred(() -> c.invoke(new Negotiated(keys[8])), is(enabled), within(20, TimeUnit.SECONDS));
        }

    public record Advertise(boolean enabled) implements RemoteCallable<Boolean>
        {
        public Boolean call()
            {
            var service = service();
            var config = service.getThisMemberConfigMap();
            String name = "stored-expiry-v1-" + service.getStorage(CACHE).getCacheId();
            if (enabled)
                {
                config.put(name, Boolean.TRUE);
                }
            else
                {
                config.remove(name);
                }
            return enabled;
            }
        }

    public record Negotiated(int key) implements RemoteCallable<Boolean>
        {
        public Boolean call()
            {
            var service = service();
            Binary binKey = (Binary) service.getBackingMapManager().getContext().getKeyToInternalConverter().convert(key);
            int part = service.getKeyPartition(binKey);
            return service.getStorage(CACHE).canTransferExpiry(service.getBackupOwners(part), part);
            }
        }

    /** Measure the dedicated cache transport. Bedrock inspection traffic uses a separate connection. */
    private static void measureTraffic(NamedCache<Integer, String> cache, int[] keys, Copies original,
                                       boolean batch, boolean full, CoherenceClusterMember b, CoherenceClusterMember c)
        {
        String name = (full ? "full-" : "traffic-") + (batch ? "batch" : "single");
        Inspect inspect = new Inspect(batch ? keys : new int[]{keys[0]}, 2);
        var all = Arrays.stream(keys).boxed().toList();
        phase(name);
        int samples = Integer.getInteger("test.compression.samples", 1);
        assertTrue(samples > 0 && samples % 2 == 1);
        for (int trial = 0; trial < samples; trial++)
            {
            long[] before = sent(b, c);
            for (int i = 0; i < 8; i++)
                {
                // Wait for each distinct deadline on both backups, even in scheduled mode.
                long delay = i % 2 == 0 ? TTL / 2 : TTL;
                long deadline = cache.getCacheService().getCluster().getTimeMillis() + delay;
                if (batch)
                    {
                    cache.invokeAll(all, new Expire(delay));
                    }
                else
                    {
                    cache.invoke(keys[0], new Expire(delay));
                    }
                verifyCopies(inspect, original, deadline, b, c);
                }
            long[] after = sent(b, c);
            long total = 0;
            for (int i = 0; i < after.length; i++)
                {
                after[i] -= before[i];
                assertTrue(after[i] >= 0);
                total += after[i];
                }
            assertTrue(total > 0);
            System.out.printf("TRANSPORT_BYTES %s %d %d %d %d%n", name, after[0], after[1], after[2], total);
            }
        }

    private static long[] sent(CoherenceClusterMember b, CoherenceClusterMember c)
        {
        SentBytes counter = new SentBytes();
        return new long[]{counter.call(), b.invoke(counter), c.invoke(counter)};
        }

    public static class SentBytes implements RemoteCallable<Long>
        {
        @Override
        public Long call()
            {
            return service().getMessageHandler().getStatsBusBytesOut();
            }
        }

    private static CompressedLocalCache leaf(Binary key)
        {
        PartitionedCache service = service();
        var storage = service.getStorage(CACHE);
        boolean partitioned = Boolean.parseBoolean(System.getProperty("test.compression.partitioned", "true"));
        assertEquals(partitioned, storage.getPartitionAwareBackingMap() != null);
        return (CompressedLocalCache) storage.getConfigurableCacheMap(service.getKeyPartition(key));
        }

    private static PartitionedCache service()
        {
        return (PartitionedCache) ((SafeCacheService) CacheFactory.getCluster().getService("CompressionChain")).getService();
        }

    private static void dump(CoherenceClusterMember member, int number)
        {
        String prefix = System.getProperty("test.compression.jfr");
        if (prefix != null)
            {
            assertTrue(member.invoke(new ValueCompressionTests.DumpRecording(prefix + "-" + number + ".jfr")));
            }
        }

    private static String value(int key)
        {
        int length = 65_536 + key;
        if (!Boolean.getBoolean("test.compression.pattern"))
            {
            return "x".repeat(length);
            }
        StringBuilder pattern = new StringBuilder(8192);
        new java.util.Random(key).ints(8192, 32, 127).forEach(ch -> pattern.append((char) ch));
        return pattern.toString().repeat(9).substring(0, length);
        }

    private static void verifyCopies(Inspect inspect, Copies original, long deadline, CoherenceClusterMember... peers)
        {
        Eventually.assertDeferred(() -> inspect.matches(inspect.call(), original, deadline), is(true),
                within(30, TimeUnit.SECONDS));
        for (var peer : peers)
            {
            Eventually.assertDeferred(() -> inspect.matches(peer.invoke(inspect), original, deadline), is(true),
                    within(30, TimeUnit.SECONDS));
            }
        }

    public record Copies(byte[][] frames, long[] deadlines) implements Serializable
        {
        }

    /** Inspect storage and the actual forward indexes without reading logical values. */
    public record Inspect(int[] keys, int indexes) implements RemoteCallable<Copies>
        {
        @Override
        public Copies call()
            {
            var service = service();
            var storage = service.getStorage(CACHE);
            var converter = service.getBackingMapManager().getContext().getKeyToInternalConverter();
            Copies result = new Copies(new byte[keys.length][], new long[keys.length]);
            for (int i = 0; i < keys.length; i++)
                {
                int key = keys[i];
                Binary binKey = (Binary) converter.convert(key);
                int part = service.getKeyPartition(binKey);
                StoredValue stored;
                long expiry;
                if (service.isPrimaryOwner(part))
                    {
                    var snapshot = leaf(binKey).snapshot(binKey);
                    if (snapshot == null)
                        {
                        return null;
                        }
                    stored = snapshot.value();
                    expiry = snapshot.expiryMillis();
                    if (expiry > 0)
                        {
                        expiry = service.getClusterService().calcTimestamp(expiry);
                        }
                    var map = storage.getIndexMap(part);
                    if (indexes >= 1 && !indexed(map.get(KEY), binKey, key)
                            || indexes >= 2 && !indexed(map.get(LENGTH), binKey, 65_536 + key))
                        {
                        return null;
                        }
                    }
                else
                    {
                    if (!service.isBackupOwner(part)
                            || !(storage.getBackupMap().get(binKey) instanceof StoredValue backup))
                        {
                        return null;
                        }
                    stored = backup;
                    expiry = ExternalizableHelper.decodeExpiry(stored.binary());
                    }
                if (!stored.isCompressed())
                    {
                    return null;
                    }
                result.frames[i] = ExternalizableHelper.getUndecorated(stored.binary()).toByteArray();
                result.deadlines[i] = Math.max(0L, expiry);
                }
            return result;
            }

        private static boolean indexed(MapIndex index, Binary key, int expected)
            {
            return index != null && Integer.valueOf(expected).equals(index.get(key));
            }

        boolean matches(Copies result, Copies original, long deadline)
            {
            if (result == null || original == null)
                {
                return false;
                }
            for (int i = 0; i < keys.length; i++)
                {
                if (!Arrays.equals(result.frames[i], original.frames[i])
                        || Math.abs(result.deadlines[i] - deadline) > 2000L)
                    {
                    return false;
                    }
                }
            return true;
            }
        }

    public static class Expire extends AbstractProcessor<Integer, String, Void>
        {
        public Expire(long millis)
            {
            this(millis, null);
            }

        Expire(long millis, Map<Integer, String> replacements)
            {
            f_millis = millis;
            f_replacements = replacements;
            }

        @Override
        public Void process(InvocableMap.Entry<Integer, String> entry)
            {
            if (f_replacements != null)
                {
                entry.setValue(f_replacements.get(entry.getKey()), false);
                }
            ((BinaryEntry) entry).expire(f_millis);
            return null;
            }

        private final long f_millis;
        private final Map<Integer, String> f_replacements;
        }

    private static final ValueExtractor<String, Integer> KEY = new KeyExtractor<>();
    private static final ValueExtractor<String, Integer> LENGTH = new ReflectionExtractor<>("length");
    private static final long TTL = 600_000L;
    private static final String CONFIG = "value-compression-chain-cache-config.xml";
    private static final String CACHE = "chain-values";
    }
