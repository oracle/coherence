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
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionControl;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.persistence.AbstractPersistenceManager;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;
import com.tangosol.persistence.journal.JournalPersistenceManager;

import java.io.File;
import java.io.IOException;
import java.io.SyncFailedException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Direct journal backup progress, ordering, promotion and sync failure handling.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
public class JournalBackupIoTests extends AbstractFunctionalTest
    {
    @Test public void shouldApplyOtherPartitionWhileSingleSyncIsPending() throws Exception
        {exercise("put", "progress");}
    @Test public void shouldApplyOtherPartitionWhileBulkSyncIsPending() throws Exception
        {exercise("putAll", "progress");}
    @Test public void shouldApplyOtherPartitionWhileRemoveSyncIsPending() throws Exception
        {exercise("remove", "progress");}
    @Test public void shouldApplyOtherPartitionWithoutServiceWorkers() throws Exception
        {exercise("put", "no-workers");}
    @Test public void shouldCompletePendingBackupBeforePromotion() throws Exception
        {exercise("putAll", "promotion");}
    @Test public void shouldCompleteSingleBackupBeforeGracefulRetirement() throws Exception
        {exercise("put", "retirement");}
    @Test public void shouldCompleteBulkBackupBeforeGracefulRetirement() throws Exception
        {exercise("putAll", "retirement");}
    @Test public void shouldStopServiceWithoutAdvancingVersionOnSyncFailure() throws Exception
        {exercise("put", "failure");}
    @Test public void shouldStopDirectStorageWhenFailureModeDisablesPersistence() throws Exception
        {exercise("putAll", "disabled-failure");}

    private void exercise(String operation, String mode) throws Exception
        {
        File root = FileHelper.createTempDir();
        Properties original = (Properties) System.getProperties().clone();
        String cluster = "journal-backup-io-" + UUID.randomUUID();
        List<CoherenceClusterMember> members = new ArrayList<>();
        try
            {
            CacheFactory.shutdown();
            System.setProperty("coherence.cluster", cluster);
            System.setProperty("coherence.localhost", "127.0.0.1");
            System.setProperty("coherence.wka", "127.0.0.1");
            System.setProperty("coherence.ttl", "0");
            System.setProperty("coherence.distributed.localstorage", "false");
            System.setProperty("coherence.override", "journal-backup-io-override.xml");
            System.setProperty("coherence.cacheconfig", "journal-backup-io-cache-config.xml");
            for (int i = 0; i < 2; i++)
                {
                Properties props = new Properties();
                for (String key : List.of("coherence.cluster", "coherence.localhost", "coherence.wka",
                        "coherence.ttl", "coherence.override"))
                    props.setProperty(key, System.getProperty(key));
                props.setProperty("coherence.distributed.localstorage", "true");
                props.setProperty("coherence.distribution.2server", "false");
                props.setProperty("coherence.management", "none");
                props.setProperty("coherence.log.level", "3");
                props.setProperty("test.backup.io.threads", mode.equals("no-workers") ? "0" : "6");
                props.setProperty("test.backup.io.failure-mode",
                        mode.equals("disabled-failure") ? "stop-persistence" : "stop-service");
                for (String role : List.of("active", "backup", "snapshot", "trash"))
                    props.setProperty("test.backup.io."+role, new File(root, i+"/"+role).toString());
                members.add(startCacheServer(cluster+"-"+i, "persistence", "journal-backup-io-cache-config.xml", props));
                }
            ConfigurableCacheFactory factory = CacheFactory.getCacheFactoryBuilder()
                    .getConfigurableCacheFactory("journal-backup-io-cache-config.xml", null);
            setFactory(factory);
            NamedCache<String, String> cache = factory.ensureCache("backup-io", null);
            DistributedCacheService service = (DistributedCacheService) cache.getCacheService();
            waitUntil(() -> service.getOwnershipEnabledMembers().size() == 2);
            AbstractRollingRestartTest.waitForNoOrphans(service);
            AbstractRollingRestartTest.waitForBalanced(service);
            CoherenceClusterMember backup = members.get(1);
            int backupId = backup.getLocalMemberId();
            Map<Integer, List<String>> keys = new TreeMap<>();
            for (int i = 0; i < 2000; i++)
                {
                String key = "key"+i;
                int part = service.getKeyPartitioningStrategy().getKeyPartition(key);
                if (service.getBackupOwner(part, 1).getId() == backupId)
                    keys.computeIfAbsent(part, ignored -> new ArrayList<>()).add(key);
                }
            Iterator<Integer> parts = keys.keySet().iterator();
            int a = parts.next(), b = parts.next();
            String first = keys.get(a).get(0), witness = keys.get(a).get(1), other = keys.get(b).get(0);
            int primaryId = service.getPartitionOwner(a).getId();
            CoherenceClusterMember primary = members.stream().filter(m -> m.getLocalMemberId() == primaryId)
                    .findFirst().orElseThrow();
            cache.putAll(Map.of(first, "old", witness, "witness", other, "other-old"));
            long initialA = primary.invoke(() -> grid().getPartitionControl(a).getVersionCounter().get());
            long initialB = primary.invoke(() -> grid().getPartitionControl(b).getVersionCounter().get());
            waitUntil(() -> backup.invoke(() -> serviceVersion(a)) == initialA
                    && backup.invoke(() -> serviceVersion(b)) == initialB);
            backup.invoke(() ->
                {
                s_grid = grid();
                s_control = s_grid.getPartitionControl(a);
                s_partition = a;
                s_entered = new CountDownLatch(1);
                s_release = new CountDownLatch(1);
                s_synced = new CountDownLatch(1);
                s_fail = mode.endsWith("failure");
                s_armed.set(true);
                return true;
                });
            CompletableFuture<?> firstWrite = switch (operation)
                {
                case "put" -> cache.async().put(first, "fresh");
                case "remove" -> cache.async().remove(first);
                default -> cache.async().putAll(Map.of(first, "fresh", witness, "witness-fresh"));
                };
            waitUntil(() -> backup.invoke(() -> s_entered.getCount() == 0));
            assertFalse("journal sync ran on service thread", backup.invoke(() -> s_onService));
            firstWrite.get(10, TimeUnit.SECONDS);
            assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));

            if (mode.equals("progress") || mode.equals("no-workers"))
                {
                CompletableFuture<?> second = cache.async().put(first, "last");
                cache.async().put(other, "other-fresh").get(10, TimeUnit.SECONDS);
                waitUntil(() -> backup.invoke(() -> serviceVersion(b)) > initialB);
                assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));
                assertEquals(1L, (long) backup.invoke(() -> s_release.getCount()));
                backup.invoke(() -> {s_release.countDown(); return true;});
                second.get(10, TimeUnit.SECONDS);
                waitUntil(() -> backup.invoke(() -> serviceVersion(a)) == initialA + 2);
                assertEquals("last", cache.get(first));
                assertEquals("other-fresh", cache.get(other));
                // Read promoted data, not just the primary's already-updated heap.
                stopCacheServer(primary.getName(), false);
                waitUntil(() -> service.getPartitionOwner(a) != null
                        && service.getPartitionOwner(a).getId() == backupId);
                assertEquals("last", cache.get(first));
                assertEquals(operation.equals("putAll") ? "witness-fresh" : "witness", cache.get(witness));
                assertEquals("other-fresh", cache.get(other));
                }
            else if (mode.equals("retirement"))
                {
                backup.invoke(() ->
                    {
                    CompletableFuture<Void> notified = new CompletableFuture<>();
                    s_grid.getContinuations().wrapAsMessage(ignored ->
                        {
                        s_grid.shutdown();
                        // fence the shutdown notification on the service queue
                        s_grid.getContinuations().wrapAsMessage(result ->
                                notified.complete(null)).proceed(null);
                        }).proceed(null);
                    notified.get(10, TimeUnit.SECONDS);
                    return true;
                    });
                assertEquals("shutdown notification must wait for pending backup I/O",
                        PartitionedCache.SERVICE_STARTED,
                        (int) backup.invoke(() -> s_grid.getServiceState()));
                assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));
                backup.invoke(() -> {s_release.countDown(); return true;});
                waitUntil(() -> backup.invoke(() -> s_grid.getServiceState() == PartitionedCache.SERVICE_STOPPED));
                assertEquals(initialA + 1, (long) backup.invoke(() -> s_control.getVersionCounter().get()));
                assertEquals(0L, (long) backup.invoke(() -> s_synced.getCount()));
                assertEquals("fresh", cache.get(first));
                assertEquals(operation.equals("putAll") ? "witness-fresh" : "witness", cache.get(witness));
                }
            else if (mode.equals("promotion"))
                {
                stopCacheServer(primary.getName(), false);
                waitUntil(() -> backup.invoke(() -> CacheFactory.getCluster().getMemberSet().size()) == 2);
                // The service still processes callbacks while ownership reconciliation is deferred.
                assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));
                assertEquals(1L, (long) backup.invoke(() -> s_release.getCount()));
                backup.invoke(() -> {s_release.countDown(); return true;});
                waitUntil(() -> service.getPartitionOwner(a) != null
                        && service.getPartitionOwner(a).getId() == backupId);
                assertEquals("fresh", cache.get(first));
                assertEquals("witness-fresh", cache.get(witness));
                assertEquals(0L, (long) backup.invoke(() -> s_synced.getCount()));
                }
            else
                {
                backup.invoke(() -> {s_release.countDown(); return true;});
                waitUntil(() -> backup.invoke(() -> !s_grid.isRunning()));
                assertEquals(initialA, (long) backup.invoke(() -> s_control.getVersionCounter().get()));
                assertEquals(1L, (long) backup.invoke(() -> s_synced.getCount()));
                assertEquals("fresh", cache.get(first));
                assertEquals(operation.equals("putAll") ? "witness-fresh" : "witness", cache.get(witness));
                }
            }
        finally
            {
            for (CoherenceClusterMember member : members)
                if (member.isOperational())
                    try {member.invoke(() -> {s_release.countDown(); return true;});}
                    catch (Exception ignored) {}
            stopAllApplications();
            CacheFactory.shutdown();
            System.setProperties(original);
            FileHelper.deleteDirSilent(root);
            }
        }

    /** Return a version through a service-thread callback, proving the dispatcher is responsive. */
    private static long serviceVersion(int partition) throws Exception
        {
        PartitionedCache service = grid();
        CompletableFuture<Long> result = new CompletableFuture<>();
        service.getContinuations().wrapAsMessage(ignored ->
                result.complete(service.getPartitionControl(partition).getVersionCounter().get())).proceed(null);
        return result.get(10, TimeUnit.SECONDS);
        }

    public static class Environment extends JournalPersistenceEnvironment
        {
        public Environment(File active, File backup, File snapshot, File trash) throws IOException
            {
            super(active, backup, null, snapshot, trash);
            setJournalConfig(config());
            }

        @Override protected AbstractPersistenceManager openBackupInternal()
            {
            try
                {
                JournalPersistenceManager manager = new JournalPersistenceManager(
                        getPersistenceBackupDirectory(), getPersistenceTrashDirectory(), "backup-io-test")
                    {
                    @Override protected void syncJournal(PartitionJournal journal) throws IOException
                        {
                        File extent = journal.getDirectory();
                        String guid = extent.getParentFile().getParentFile().getName();
                        boolean hold = guid.startsWith(s_partition+"-") && Long.parseLong(extent.getName()) > 0
                                && s_armed.compareAndSet(true, false);
                        if (hold)
                            {
                            s_onService = Thread.currentThread() == s_grid.getThread();
                            s_entered.countDown();
                            try
                                {
                                if (!s_release.await(90, TimeUnit.SECONDS)) throw new IOException("sync gate timed out");
                                }
                            catch (InterruptedException e)
                                {Thread.currentThread().interrupt(); throw new IOException(e);}
                            if (s_fail) throw new SyncFailedException("injected backup sync failure");
                            }
                        super.syncJournal(journal);
                        if (hold) s_synced.countDown();
                        }
                    };
                manager.setJournalConfig(config());
                return manager;
                }
            catch (IOException e) {throw new UncheckedIOException(e);}
            }
        }

    private static PartitionJournalConfig config()
        {
        return new PartitionJournalConfig().setBlockSize(4096).setBufferedAppendThreshold(4096)
                .setMaximumFileSize(8L * 1024 * 1024).setWriteSynchronous(true);
        }

    private static PartitionedCache grid()
        {return (PartitionedCache) ((SafeService) CacheFactory.getService("JournalBackupIo")).getRunningService();}

    private static void waitUntil(BooleanSupplier check) throws Exception
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (!check.getAsBoolean())
            {
            if (System.nanoTime() >= deadline) fail("timed out waiting for journal backup I/O condition");
            Thread.sleep(20);
            }
        }

    private static volatile PartitionedCache s_grid;
    private static volatile PartitionControl s_control;
    private static volatile int s_partition = -1;
    private static volatile boolean s_fail;
    private static volatile boolean s_onService;
    private static volatile CountDownLatch s_entered = new CountDownLatch(1);
    private static volatile CountDownLatch s_release = new CountDownLatch(0);
    private static volatile CountDownLatch s_synced = new CountDownLatch(1);
    private static final AtomicBoolean s_armed = new AtomicBoolean();
    }
