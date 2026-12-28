/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.coherence.testing.AbstractFunctionalTest;
import com.oracle.coherence.testing.AbstractRollingRestartTest;
import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.net.*;
import com.tangosol.persistence.AbstractPersistenceManager;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Filters;
import com.tangosol.util.Processors;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Cross-partition progress, failure, drain and failover with a sealed file held open.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public class JournalCloseTests extends AbstractFunctionalTest
    {
    @Test
    public void shouldApplyOtherPartitionWhileCloseIsBlocked() throws Exception
        {
        exercise("progress");
        }

    @Test
    public void shouldPromoteBackupWhileCloseIsBlocked() throws Exception
        {
        exercise("failover");
        }

    @Test
    public void shouldWaitForPendingClosesBeforeCompletingDrain() throws Exception
        {
        exercise("drain");
        }

    @Test
    public void shouldStopServiceOnDelayedCloseFailure() throws Exception
        {
        exercise("failure");
        }

    @Test
    public void shouldHandleCloseFailureAfterPartitionsHaveDrained() throws Exception
        {
        exercise("drain-failure");
        }

    @Test
    public void shouldReplayAfterBackupProcessExitsWithPendingCloses() throws Exception
        {
        exercise("recovery");
        }

    private void exercise(String mode) throws Exception
        {
        File root = FileHelper.createTempDir();
        Properties original = (Properties) System.getProperties().clone();
        boolean draining = mode.startsWith("drain");
        String cluster = "journal-close-" + UUID.randomUUID();
        List<CoherenceClusterMember> members = new ArrayList<>();
        try
            {
            System.setProperty("coherence.cluster", cluster);
            System.setProperty("coherence.localhost", "127.0.0.1");
            System.setProperty("coherence.wka", "127.0.0.1");
            System.setProperty("coherence.ttl", "0");
            System.setProperty("coherence.distributed.localstorage", "false");
            System.setProperty("coherence.override", "journal-close-override.xml");
            System.setProperty("coherence.cacheconfig", "journal-close-cache-config.xml");
            CacheFactory.shutdown();
            for (int i = 0; i < (draining ? 3 : 2); i++)
                {
                Properties props = new Properties();
                for (String name : List.of("coherence.cluster", "coherence.localhost", "coherence.wka",
                        "coherence.ttl", "coherence.override"))
                    props.setProperty(name, System.getProperty(name));
                props.setProperty("coherence.distributed.localstorage", "true");
                props.setProperty("coherence.distribution.2server", "false");
                props.setProperty("coherence.management", "none");
                props.setProperty("coherence.log.level", "3");
                for (String role : List.of("active", "backup", "snapshot", "trash"))
                    props.setProperty("test.close." + role, new File(root, i + "/" + role).toString());
                members.add(startCacheServer("JournalClose-" + i, "persistence", "journal-close-cache-config.xml", props));
                }
            ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder()
                    .getConfigurableCacheFactory("journal-close-cache-config.xml", null);
            setFactory(factory);
            NamedCache<String, byte[]> cache = factory.ensureCache("close", null);
            DistributedCacheService service = (DistributedCacheService) cache.getCacheService();
            waitUntil(() -> service.getOwnershipEnabledMembers().size() == members.size());
            AbstractRollingRestartTest.waitForNoOrphans(service);
            AbstractRollingRestartTest.waitForBalanced(service);
            int backupId = members.get(1).getLocalMemberId();
            Map<Integer, List<String>> buckets = new TreeMap<>();
            // the client may see primary balance before receiving all backup assignments
            waitUntil(() ->
                {
                buckets.clear();
                for (int i = 0; i < 1000; i++)
                    {
                    String key = "key" + i;
                    int part = service.getKeyPartitioningStrategy().getKeyPartition(key);
                    Member owner = service.getBackupOwner(part, 1);
                    if (owner == null)
                        return false;
                    if (owner.getId() == backupId)
                        buckets.computeIfAbsent(part, p -> new ArrayList<>()).add(key);
                    }
                return true;
                });
            Iterator<Integer> partitions = buckets.keySet().iterator();
            int a = partitions.next();
            int b = buckets.keySet().stream().filter(p -> p != a
                    && service.getPartitionOwner(p).equals(service.getPartitionOwner(a))).findFirst().orElseThrow();
            String a1 = buckets.get(a).get(0), a2 = buckets.get(a).get(1), other = buckets.get(b).get(0);
            CoherenceClusterMember backup = members.get(1);
            int primaryId = service.getPartitionOwner(a).getId();
            CoherenceClusterMember primary = members.stream().filter(m -> m.getLocalMemberId() == primaryId).findFirst().orElseThrow();
            byte[] expected = value(128, 90);
            cache.put(other, value(128, 1));
            cache.putAll(Map.of(a1, value(300_000, 1), a2, value(300_000, 2)));
            waitUntil(() -> backup.invoke(() -> grid().getPartitionControl(b).getVersionCounter().get()) >= 1);
            long baseline = backup.invoke(() -> grid().getPartitionControl(b).getVersionCounter().get());
            backup.invoke(() ->
                {
                s_entered = new CountDownLatch(1);
                s_release = new CountDownLatch(1);
                s_fail = mode.endsWith("failure");
                s_armed.set(true);
                return true;
                });
            cache.putAll(Map.of(a1, value(300_000, 3), a2, value(300_000, 4)));
            waitUntil(() -> backup.invoke(() -> s_entered.getCount() == 0));
            cache.invoke(other, Processors.put(Filters.always(), expected));
            waitUntil(() -> backup.invoke(() -> grid().getPartitionControl(b).getVersionCounter().get()) > baseline);
            assertTrue(backup.invoke(() -> s_manager.hasPendingCloses()));
            assertEquals(1L, (long) backup.invoke(() -> s_release.getCount()));

            if ("failover".equals(mode))
                {
                stopCacheServer(primary.getName(), false);
                waitUntil(() -> service.getPartitionOwner(a) != null
                        && service.getPartitionOwner(a).getId() == backupId);
                assertArrayEquals(expected, cache.get(other));
                assertArrayEquals(value(300_000, 3), cache.get(a1));
                assertArrayEquals(value(300_000, 4), cache.get(a2));
                }
            if (draining)
                {
                backup.invoke(() ->
                    {
                    s_drain = CacheFactory.getCluster().getLocalMember().drain(Duration.ofSeconds(60));
                    return true;
                    });
                waitUntil(() -> backup.invoke(() -> grid().calculateThisOwnership(true) == 0
                        && grid().calculateThisOwnership(false) == 0));
                waitUntil(() -> backup.invoke(() -> s_drain.getStatus().getBlockers().stream()
                        .anyMatch(reason -> "JOURNAL_CLOSE_PENDING".equals(reason.code()))));
                assertFalse(backup.invoke(() -> s_drain.getStatus().isReadyToStop()));
                assertFalse(backup.invoke(() -> s_drain.whenDrained().toCompletableFuture().isDone()));
                }
            if ("recovery".equals(mode))
                {
                String directory = backup.invoke(() -> s_manager.getDataDirectory().getAbsolutePath());
                String storeA = backup.invoke(() -> grid().getBackupPersistentStore(a).getId());
                String storeB = backup.invoke(() -> grid().getBackupPersistentStore(b).getId());
                long extent = backup.invoke(() -> grid().getCacheId("close"));
                stopCacheServer(backup.getName(), false);
                JournalPersistenceManager replay = new JournalPersistenceManager(new File(directory), null, "replay");
                try
                    {
                    List<byte[]> recovered = new ArrayList<>();
                    for (String id : List.of(storeA, storeB))
                        {
                        com.oracle.coherence.persistence.PersistentStore<com.tangosol.io.ReadBuffer> store = replay.open(id, null);
                        store.iterate((e, k, v) ->
                            {
                            if (e == extent)
                                recovered.add(com.tangosol.util.ExternalizableHelper.fromBinary(v.toBinary(), service.getSerializer()));
                            return true;
                            });
                        }
                    assertEquals(3, recovered.size());
                    for (byte[] wanted : List.of(expected, value(300_000, 3), value(300_000, 4)))
                        assertTrue(recovered.stream().anyMatch(v -> Arrays.equals(wanted, v)));
                    }
                finally {replay.release();}
                return;
                }
            backup.invoke(() -> {s_release.countDown(); return true;});
            if (mode.endsWith("failure"))
                {
                waitUntil(() -> backup.invoke(() -> !s_grid.isRunning()));
                waitUntil(() -> service.getOwnershipEnabledMembers().size() == members.size() - 1);
                }
            else
                {
                waitUntil(() -> backup.invoke(() -> !s_manager.hasPendingCloses()));
                if (draining)
                    waitUntil(() -> backup.invoke(() -> s_drain.getStatus().isReadyToStop()
                            && s_drain.whenDrained().toCompletableFuture().isDone()));
                assertArrayEquals(expected, cache.get(other));
                assertArrayEquals(value(300_000, 3), cache.get(a1));
                assertArrayEquals(value(300_000, 4), cache.get(a2));
                }
            }
        finally
            {
            for (CoherenceClusterMember member : members)
                {
                if (member.isOperational())
                    {
                    try {member.invoke(() -> {s_release.countDown(); return true;});}
                    catch (Exception ignored) {}
                    }
                }
            stopAllApplications();
            CacheFactory.shutdown();
            System.setProperties(original);
            FileHelper.deleteDirSilent(root);
            }
        }

    public static class Environment extends JournalPersistenceEnvironment
        {
        public Environment(File active, File backup, File snapshot, File trash) throws IOException
            {
            super(active, backup, null, snapshot, trash);
            setJournalConfig(config());
            }

        @Override
        protected AbstractPersistenceManager openBackupInternal()
            {
            try
                {
                s_manager = new JournalPersistenceManager(getPersistenceBackupDirectory(), getPersistenceTrashDirectory(), "close-test")
                    {
                    @Override
                    protected void closeJournalFile(Closeable file) throws IOException
                        {
                        boolean hold = s_armed.compareAndSet(true, false);
                        try
                            {
                            if (hold)
                                {
                                s_grid = grid();
                                s_entered.countDown();
                                if (!s_release.await(90, TimeUnit.SECONDS)) throw new IOException("test close gate timed out");
                                }
                            }
                        catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new IOException(e);}
                        finally {file.close();}
                        if (hold && s_fail) throw new IOException("injected journal close failure");
                        }
                    };
                s_manager.setJournalConfig(config());
                return s_manager;
                }
            catch (IOException e) {throw new UncheckedIOException(e);}
            }
        }

    private static PartitionJournalConfig config()
        {
        return new PartitionJournalConfig().setMaximumFileSize(1024 * 1024).setCheckpointBytesThreshold(2 * 1024 * 1024);
        }

    private static PartitionedCache grid()
        {
        return (PartitionedCache) ((SafeService) CacheFactory.getService("JournalClose")).getRunningService();
        }

    private static byte[] value(int size, int seed)
        {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        return bytes;
        }

    private static void waitUntil(BooleanSupplier check) throws Exception
        {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (!check.getAsBoolean())
            {
            if (System.nanoTime() >= end) fail("timed out waiting for journal close condition");
            Thread.sleep(20);
            }
        }

    private static volatile JournalPersistenceManager s_manager;
    private static volatile PartitionedCache s_grid;
    private static volatile CountDownLatch s_entered = new CountDownLatch(1);
    private static volatile CountDownLatch s_release = new CountDownLatch(0);
    private static volatile MemberDrain s_drain;
    private static volatile boolean s_fail;
    private static final AtomicBoolean s_armed = new AtomicBoolean();
    }
