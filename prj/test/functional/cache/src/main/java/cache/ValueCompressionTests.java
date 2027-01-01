/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package cache;

import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.TestHelper;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.safeService.SafeCacheService;

import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.cache.BinaryMemoryCalculator;
import com.tangosol.net.cache.LocalCache;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.stream.IntStream;
import java.util.concurrent.TimeUnit;

import jdk.jfr.FlightRecorder;

import org.junit.BeforeClass;
import org.junit.Test;

import static com.oracle.bedrock.deferred.DeferredHelper.within;

import static org.hamcrest.CoreMatchers.is;

import static org.junit.Assert.*;

/**
 * Exercise a compressed heap leaf with the regular PartitionedCache service
 * and inspect the stored representation on each side of an ownership change.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class ValueCompressionTests
        extends AbstractFunctionalTest
    {
    public ValueCompressionTests()
        {
        super(CONFIG);
        }

    @BeforeClass
    public static void _startup()
        {
        System.setProperty("coherence.distributed.localstorage", "true");
        AbstractFunctionalTest._startup();
        }

    /** Explicit leaf for the mixed-owner and sliding-expiry fixtures. */
    public static LocalCache createBackingMap()
        {
        CompressedLocalCache heap = new CompressedLocalCache(ValueCompression.ENABLED);
        heap.setUnitCalculator(BinaryMemoryCalculator.INSTANCE);
        return heap;
        }

    /** Only the first member opts in for this cache. */
    public static LocalCache createMixedBackingMap()
        {
        return Boolean.getBoolean("test.compression.legacy") ? new LocalCache() : createBackingMap();
        }

    @Test
    public void shouldPreserveValuesAcrossRedistributionAndPromotion()
        {
        NamedCache<Integer, byte[]> cache   = getNamedCache("compressed-values");
        NamedCache<Integer, byte[]> control = getNamedCache("ordinary-values");
        PartitionedService service = (PartitionedService) cache.getCacheService();
        Member local = service.getCluster().getLocalMember();

        assertEquals(service, control.getCacheService());
        assertEquals(LocalCache.class, TestHelper.getBackingMap(control).getClass());
        CompressedLocalCache heap = (CompressedLocalCache) TestHelper.getBackingMap(cache);

        byte[] first  = new byte[131_073];
        byte[] second = new byte[131_073];
        Arrays.fill(first, (byte) 3);
        Arrays.fill(second, (byte) 5);
        // accounting must charge retained bytes for raw/framed transitions
        var internal = (PartitionedCache) ((SafeCacheService) cache.getCacheService()).getService();
        int part = service.getKeyPartitioningStrategy().getKeyPartition(1);
        cache.put(1, first);
        var stats = internal.getPartitionControl(part).getStatistics();
        assertTrue(heap.getUnits() < 2048);
        assertEquals(heap.getUnits(), stats.getStorageSize());
        cache.put(1, new byte[3]);
        assertEquals(heap.getUnits(), stats.getStorageSize());
        cache.put(1, first);
        assertEquals(heap.getUnits(), stats.getStorageSize());
        cache.remove(1);
        assertEquals(0L, stats.getStorageSize());

        cache.putAll(Map.of(1, first, 2, second));
        control.put(1, second);
        assertArrayEquals(first, cache.get(1));
        assertArrayEquals(second, control.get(1));
        assertArrayEquals(first, cache.put(1, second, 600_000L));
        assertArrayEquals(second, cache.get(1));
        assertEquals(2, heap.size());
        for (Object key : heap.keySet())
            {
            var snapshot = heap.snapshot((Binary) key);
            assertTrue(snapshot.value().isCompressed());
            assertTrue(snapshot.value().binary().length() < 2048);
            assertEquals(heap.get(key), snapshot.value().logical());
            }

        phase("populate");
        // populate enough partitions to transfer actual compressed entries
        for (int i = 3; i <= 64; ++i)
            {
            cache.put(i, first);
            }
        var context = cache.getCacheService().getBackingMapManager().getContext();
        Map<Binary, Binary> frames = new HashMap<>();
        for (Object key : heap.keySet())
            {
            frames.put((Binary) key, heap.snapshot((Binary) key).value().binary());
            }
        String  server   = "ValueCompression-2";
        boolean fRunning = false;
        try
            {
            phase("redistribute");
            Properties properties = new Properties();
            properties.setProperty("test.compression.legacy", "true");
            properties.setProperty("test.compression.async", System.getProperty("test.compression.async", "false"));
            var member = startCacheServer(server, "cache", CONFIG, properties);
            fRunning = true;
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(2),
                    within(90, TimeUnit.SECONDS));
            waitForBalanced(cache.getCacheService());

            var storage = internal.getStorage(cache.getCacheName());
            Member remote = service.getOwnershipEnabledMembers().stream()
                    .filter(m -> !local.equals(m)).findFirst().orElseThrow();
            assertTrue(storage.canTransferStoredValues(remote));
            if (System.getProperty("test.compression.jfr") != null)
                {
                System.out.println("BACKUP_ASYNC " + internal.isAsyncBackup()
                        + " BACKUP_INTERVAL " + internal.getAsyncBackupInterval());
                }
            Map backups = CacheTestHelper.getBackupMap(cache);
            assertTrue(heap.size() > 0);
            assertTrue(backups.size() > 0);
            assertEquals(frames.size(), heap.size() + backups.size());
            for (var entry : frames.entrySet())
                {
                var snapshot = heap.snapshot(entry.getKey());
                StoredValue copy = snapshot == null ? (StoredValue) backups.get(entry.getKey()) : snapshot.value();
                assertNotNull(copy);
                assertTrue(copy.isCompressed());
                assertEquals(entry.getValue(), ExternalizableHelper.getUndecorated(copy.binary()));
                }

            int key = findRemoteKey(service, local);
            assertTrue(key >= 3);
            Binary binKey = (Binary) context.getKeyToInternalConverter().convert(key);
            phase("remote-get");
            assertArrayEquals(first, cache.get(key));

            int fresh = IntStream.range(1000, 2000)
                    .filter(k -> local.equals(service.getKeyOwner(k))).findFirst().orElseThrow();
            phase("blind-batch");
            cache.putAll(Map.of(key, second, fresh, first));
            Eventually.assertDeferred(() -> backups.get(binKey) instanceof StoredValue value
                    && !frames.get(binKey).equals(value.binary()), is(true), within(20, TimeUnit.SECONDS));
            StoredValue batch = (StoredValue) backups.get(binKey);
            assertTrue(batch.isCompressed());
            assertNotEquals(frames.get(binKey), batch.binary());

            phase("raw");
            byte[] raw = new byte[3];
            cache.putAll(Map.of(key, raw));
            Eventually.assertDeferred(() -> backups.get(binKey) instanceof StoredValue value
                    && !value.isCompressed(), is(true), within(20, TimeUnit.SECONDS));
            StoredValue small = (StoredValue) backups.get(binKey);
            assertFalse(small.isCompressed());
            assertEquals(context.getValueToInternalConverter().convert(raw), ExternalizableHelper.getUndecorated(small.binary()));

            phase("single-with-expiry");
            assertArrayEquals(raw, cache.put(key, second, 600_000L));
            Eventually.assertDeferred(() -> backups.get(binKey) instanceof StoredValue value
                    && value.isCompressed(), is(true), within(20, TimeUnit.SECONDS));
            StoredValue backup = (StoredValue) backups.get(binKey);
            assertTrue(backup.isCompressed());
            assertEquals(ExternalizableHelper.getUndecorated(batch.binary()), ExternalizableHelper.getUndecorated(backup.binary()));
            long expiry = ExternalizableHelper.decodeExpiry(backup.binary());
            assertTrue(expiry > internal.getClusterTime());

            // a failed savings test on the primary must not be retried on the backup
            phase("incompressible");
            int extra = IntStream.range(2000, 3000)
                    .filter(k -> !local.equals(service.getKeyOwner(k))).findFirst().orElseThrow();
            byte[] noise = new byte[131_073];
            new Random(211).nextBytes(noise);
            cache.put(extra, noise);
            Binary extraKey = (Binary) context.getKeyToInternalConverter().convert(extra);
            Eventually.assertDeferred(() -> backups.containsKey(extraKey), is(true), within(20, TimeUnit.SECONDS));
            StoredValue extraBackup = (StoredValue) backups.get(extraKey);
            assertFalse(extraBackup.isCompressed());
            assertEquals(context.getValueToInternalConverter().convert(noise), ExternalizableHelper.getUndecorated(extraBackup.binary()));

            phase("backup-get");
            assertEquals(context.getValueToInternalConverter().convert(second),
                    ExternalizableHelper.getUndecorated(storage.getFromBackup(binKey)));

            phase("remote-get-updated");
            assertArrayEquals(second, cache.get(key));
            phase("blind-delete");
            int deleted = IntStream.range(3000, 4000)
                    .filter(k -> !local.equals(service.getKeyOwner(k))).findFirst().orElseThrow();
            Binary deletedKey = (Binary) context.getKeyToInternalConverter().convert(deleted);
            cache.put(deleted, first);
            Eventually.assertDeferred(() -> backups.get(deletedKey) instanceof StoredValue,
                    is(true), within(20, TimeUnit.SECONDS));
            assertTrue(cache.keySet().remove(deleted));
            Eventually.assertDeferred(() -> backups.containsKey(deletedKey), is(false), within(20, TimeUnit.SECONDS));

            phase("mixed-cache");
            NamedCache<Integer, byte[]> mixed = getNamedCache("mixed-values");
            mixed.put(key, first);
            assertFalse(internal.getStorage(mixed.getCacheName()).canTransferStoredValues(remote));
            Map mixedBackups = CacheTestHelper.getBackupMap(mixed);
            Eventually.assertDeferred(() -> mixedBackups.containsKey(binKey), is(true), within(20, TimeUnit.SECONDS));
            assertEquals(context.getValueToInternalConverter().convert(first), mixedBackups.get(binKey));
            assertArrayEquals(first, mixed.remove(key));
            Eventually.assertDeferred(() -> mixedBackups.containsKey(binKey), is(false), within(20, TimeUnit.SECONDS));

            if (System.getProperty("test.compression.jfr") != null)
                {
                assertTrue(member.invoke(new DumpRecording(System.getProperty("test.compression.jfr"))));
                }
            phase("promote");

            // lose the remote primary without allowing a graceful handoff
            stopCacheServer(server, false);
            fRunning = false;
            // ownership is published before the backup entries finish moving to the primary
            Eventually.assertDeferred(() -> local.equals(service.getKeyOwner(key))
                    && !internal.getPartitionControl(service.getKeyPartitioningStrategy().getKeyPartition(key)).isLocked(),
                    is(true), within(90, TimeUnit.SECONDS));
            var promoted = heap.snapshot(binKey);
            assertNotNull(promoted);
            assertTrue(promoted.value().isCompressed());
            assertTrue(promoted.expiryMillis() > heap.getCurrentTimeMillis());
            assertEquals(ExternalizableHelper.getUndecorated(batch.binary()), promoted.value().binary());
            assertEquals(expiry, internal.getClusterService().calcTimestamp(promoted.expiryMillis()), 1000L);
            assertEquals(66, cache.size());
            assertFalse(heap.snapshot(extraKey).value().isCompressed());
            assertEquals(ExternalizableHelper.getUndecorated(extraBackup.binary()), heap.snapshot(extraKey).value().binary());
            assertFalse(mixed.containsKey(key));
            assertFalse(cache.containsKey(deleted));
            phase("promoted-get");
            assertArrayEquals(noise, cache.get(extra));
            assertArrayEquals(second, cache.get(key));
            phase("remove");
            assertArrayEquals(second, cache.remove(key));
            assertFalse(cache.containsKey(key));
            assertArrayEquals(second, control.get(1));
            }
        finally
            {
            if (fRunning)
                {
                stopCacheServer(server);
                }
            }
        }

    static void phase(String name)
        {
        if (System.getProperty("test.compression.jfr") != null)
            {
            // leave a gap for clock calibration between the independent JVMs
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15));
            System.out.println("CODEC_PHASE " + Instant.now() + " " + name);
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15));
            }
        }

    // the remote member will be forcibly stopped, so save its recording first
    public record DumpRecording(String file) implements RemoteCallable<Boolean>
        {
        @Override
        public Boolean call() throws Exception
            {
            var recording = FlightRecorder.getFlightRecorder().getRecordings().stream()
                    .filter(r -> r.getName().equals("heap-copy")).findFirst().orElseThrow();
            recording.dump(Path.of(file));
            return true;
            }
        }

    private static int findRemoteKey(PartitionedService service, Member local)
        {
        for (int key = 3; key <= 64; ++key)
            {
            Member owner = service.getKeyOwner(key);
            int    part  = service.getKeyPartitioningStrategy().getKeyPartition(key);
            if (owner != null && !local.equals(owner) && local.equals(service.getBackupOwner(part, 1)))
                {
                return key;
                }
            }
        return -1;
        }

    private static final String CONFIG = "value-compression-cache-config.xml";
    }
