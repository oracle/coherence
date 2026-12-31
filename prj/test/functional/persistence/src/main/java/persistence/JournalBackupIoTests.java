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
import com.tangosol.util.Filters;
import com.tangosol.util.Processors;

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

    @Test public void shouldWaitForJournalCommitWithTransientPrimary() throws Exception
        {exercise("all", "commit");}
    @Test public void shouldWaitForJournalCommitWithPersistentPrimaryAndBusOptimizationDisabled() throws Exception
        {exercise("all", "commit-persistent");}
    @Test public void shouldForceSyncAndWaitForLastBackupInChain() throws Exception
        {exercise("all", "commit-chain");}
    @Test public void shouldRejectDeliveryOnlyAndUnassignedBackups() throws Exception
        {exercise("put", "commit-mixed");}
    @Test public void shouldFailSingleWriteWhenBackupSyncFails() throws Exception
        {exercise("put", "commit-failure");}
    @Test public void shouldFailBulkWriteWhenBackupSyncFails() throws Exception
        {exercise("putAll", "commit-failure");}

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
            int backups = mode.equals("commit-chain") ? 2 : 1;
            System.setProperty("test.backup.io.count", Integer.toString(backups));
            System.setProperty("test.backup.io.transient", Boolean.toString(!mode.equals("commit-persistent")));
            for (int i = 0; i <= backups; i++)
                {
                Properties props = new Properties();
                for (String key : List.of("coherence.cluster", "coherence.localhost", "coherence.wka",
                        "coherence.ttl", "coherence.override", "test.backup.io.count", "test.backup.io.transient"))
                    props.setProperty(key, System.getProperty(key));
                props.setProperty("coherence.distributed.localstorage", "true");
                props.setProperty("coherence.distribution.2server", "false");
                props.setProperty("coherence.management", "none");
                props.setProperty("coherence.distributed.requireJournalBackup", Boolean.toString(
                        mode.startsWith("commit") && (!mode.equals("commit-mixed") || i == 0)));
                if (mode.equals("commit-persistent"))
                    {
                    props.setProperty("coherence.distributed.busOptimizedBackup", "false");
                    }
                if (mode.equals("commit-chain") || mode.equals("commit-mixed") && i == 1)
                    {
                    // without the explicit commit option, this peer confirms delivery only
                    props.setProperty("test.backup.io.write-sync", "false");
                    }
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
            waitUntil(() -> service.getOwnershipEnabledMembers().size() == backups + 1);
            AbstractRollingRestartTest.waitForNoOrphans(service);
            AbstractRollingRestartTest.waitForBalanced(service);
            if (mode.equals("commit-mixed"))
                {
                CoherenceClusterMember backup = members.get(1);
                List<String> keys = keysByPartition(service, 1, backup.getLocalMemberId()).values().iterator().next();
                String first = keys.get(0), second = keys.get(1);
                assertUnconfirmed(() -> cache.put(first, "delivery-only"));
                assertEquals("delivery-only", cache.get(first));

                stopCacheServer(backup.getName(), false);
                waitUntil(() -> service.getOwnershipEnabledMembers().size() == 1);
                assertUnconfirmed(() -> cache.put(first, "unassigned"));
                assertUnconfirmed(() -> cache.putAll(Map.of(first, "bulk", second, "bulk")));
                return;
                }
            if (mode.startsWith("commit"))
                {
                for (CoherenceClusterMember member : members)
                    {
                    checkCommit(cache, service, member, backups, operation);
                    if (mode.endsWith("failure")) break;
                    }
                return;
                }
            CoherenceClusterMember backup = members.get(1);
            int backupId = backup.getLocalMemberId();
            Map<Integer, List<String>> keys = keysByPartition(service, 1, backupId);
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
            arm(backup, a, mode.endsWith("failure"));
            CompletableFuture<?> firstWrite = switch (operation)
                {
                case "put" -> cache.async().put(first, "fresh");
                case "remove" -> cache.async().remove(first);
                default -> cache.async().putAll(Map.of(first, "fresh", witness, "witness-fresh"));
                };
            waitUntil(() -> backup.invoke(() -> s_entered.getCount() == 0));
            assertFalse("journal sync ran on service thread", backup.invoke(() -> s_onService));
            assertThrows(TimeoutException.class, () -> firstWrite.get(300, TimeUnit.MILLISECONDS));
            assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));

            if (mode.equals("progress") || mode.equals("no-workers"))
                {
                CompletableFuture<?> second = cache.async().put(first, "last");
                cache.async().put(other, "other-fresh").get(10, TimeUnit.SECONDS);
                waitUntil(() -> backup.invoke(() -> serviceVersion(b)) > initialB);
                assertEquals(initialA, (long) backup.invoke(() -> serviceVersion(a)));
                assertEquals(1L, (long) backup.invoke(() -> s_release.getCount()));
                backup.invoke(() -> {s_release.countDown(); return true;});
                firstWrite.get(10, TimeUnit.SECONDS);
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
                firstWrite.get(10, TimeUnit.SECONDS);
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
                firstWrite.get(10, TimeUnit.SECONDS);
                assertEquals("witness-fresh", cache.get(witness));
                assertEquals(0L, (long) backup.invoke(() -> s_synced.getCount()));
                }
            else
                {
                backup.invoke(() -> {s_release.countDown(); return true;});
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> firstWrite.get(30, TimeUnit.SECONDS));
                assertUnconfirmedCause(failure);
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

    private static Map<Integer, List<String>> keysByPartition(DistributedCacheService service, int index, int id)
        {
        Map<Integer, List<String>> keys = new TreeMap<>();
        for (int i = 0; i < 2000; i++)
            {
            String key = "key" + i;
            int part = service.getKeyPartitioningStrategy().getKeyPartition(key);
            if (service.getBackupOwner(part, index).getId() == id)
                keys.computeIfAbsent(part, ignored -> new ArrayList<>()).add(key);
            }
        return keys;
        }

    private static void assertUnconfirmed(Runnable action)
        {
        try
            {
            action.run();
            fail("write returned without a confirmed journal backup");
            }
        catch (RuntimeException expected)
            {
            assertUnconfirmedCause(expected);
            }
        }

    private static void assertUnconfirmedCause(Throwable failure)
        {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            {
            if (String.valueOf(cause.getMessage()).contains("Journal backup commit was not confirmed"))
                {
                return;
                }
            }
        throw new AssertionError("unexpected failure", failure);
        }

    private static void arm(CoherenceClusterMember backup, int partition, boolean fail)
        {
        backup.invoke(() ->
            {
            s_grid = grid();
            s_control = s_grid.getPartitionControl(partition);
            s_partition = partition;
            s_entered = new CountDownLatch(1);
            s_release = new CountDownLatch(1);
            s_synced = new CountDownLatch(1);
            s_fail = fail;
            s_armed.set(true);
            return true;
            });
        }

    /** Exercise synchronous client calls while the last backup is inside the real commit. */
    private static void checkCommit(NamedCache<String, String> cache, DistributedCacheService service,
            CoherenceClusterMember backup, int index, String operation) throws Exception
        {
        int id = backup.getLocalMemberId();
        Map<Integer, List<String>> keys = keysByPartition(service, index, id);
        Iterator<Integer> parts = keys.keySet().iterator();
        int a = parts.next(), b = parts.next();
        String first = keys.get(a).get(0), witness = keys.get(a).get(1), other = keys.get(b).get(0);
        boolean failure = !operation.equals("all");
        List<String> operations = failure ? List.of(operation) : List.of("put", "invoke", "putAll", "remove");
        for (String op : operations)
            {
            String value = op + "-" + id;
            cache.putAll(Map.of(first, "old", witness, "old"));
            long initial = backup.invoke(() -> serviceVersion(a));
            arm(backup, a, failure);
            CompletableFuture<Void> call = CompletableFuture.runAsync(() ->
                {
                switch (op)
                    {
                    case "put" -> cache.put(first, value);
                    case "invoke" -> cache.invoke(first, Processors.put(Filters.always(), value));
                    case "putAll" -> cache.putAll(Map.of(first, value, witness, value));
                    case "remove" -> cache.remove(first);
                    default -> throw new AssertionError(op);
                    }
                });
            try
                {
                waitUntil(() -> backup.invoke(() -> s_entered.getCount() == 0) || call.isDone());
                assertEquals("backup never reached sync for " + op, 0L, (long) backup.invoke(() -> s_entered.getCount()));
                assertFalse(backup.invoke(() -> s_onService));
                cache.async().put(other, value).get(10, TimeUnit.SECONDS);
                try
                    {
                    call.get(300, TimeUnit.MILLISECONDS);
                    fail(op + " returned while the backup sync was blocked");
                    }
                catch (TimeoutException expected) {}
                assertEquals(initial, (long) backup.invoke(() -> serviceVersion(a)));
                assertEquals(1L, (long) backup.invoke(() -> s_release.getCount()));
                }
            finally
                {
                backup.invoke(() -> {s_release.countDown(); return true;});
                }
            if (failure)
                {
                try
                    {
                    call.get(30, TimeUnit.SECONDS);
                    fail("backup departure was treated as a successful commit");
                    }
                catch (ExecutionException expected)
                    {
                    assertUnconfirmedCause(expected);
                    }
                assertEquals(1L, (long) backup.invoke(() -> s_synced.getCount()));
                assertEquals(initial, (long) backup.invoke(() -> s_control.getVersionCounter().get()));
                }
            else
                {
                call.get(10, TimeUnit.SECONDS);
                assertEquals(0L, (long) backup.invoke(() -> s_synced.getCount()));
                assertEquals(initial + 1, (long) backup.invoke(() -> serviceVersion(a)));
                assertEquals(op.equals("remove") ? null : value, cache.get(first));
                assertEquals(op.equals("putAll") ? value : "old", cache.get(witness));
                }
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
                .setMaximumFileSize(8L * 1024 * 1024).setWriteSynchronous(
                        Boolean.parseBoolean(System.getProperty("test.backup.io.write-sync", "true")));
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
