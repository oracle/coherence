/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionRecoverRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.VersionedOwnership;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.nio.file.Files;
import java.util.Arrays;

/** Feed a recovery poll's cleanup message to a receiver with disposable journal stores. */
public class RecoveryCleanupTrace
    {
    // partition, version, service join time and former member ID
    private static final String SUCCESS = "0-1-1-3";
    private static final String FAILED  = "1-1-1-3";

    private static final Binary KEY   = new Binary(new byte[] {1});
    private static final Binary VALUE = new Binary(new byte[] {2});

    public static void main(String[] args) throws Exception
        {
        System.setProperty("coherence.log.level", "2");
        for (var scenario : Scenario.values())
            {
            run(scenario);
            }
        }

    private enum Scenario { ALL_FAILED, PRIMARY_ONLY, STILL_OWNED, MIXED, BACKUP_ONLY }

    private static void run(Scenario scenario) throws Exception
        {
        var root = Files.createTempDirectory("cleanup-trace-");
        try
            {
            var trash = root.resolve("trash").toFile();
            var active = new JournalPersistenceManager(root.resolve("active").toFile(), trash, "active");
            var backup = new JournalPersistenceManager(root.resolve("backup").toFile(), trash, "backup");
            try
                {
                seed(active, SUCCESS);
                if (scenario != Scenario.BACKUP_ONLY)
                    {
                    seed(active, FAILED);
                    }
                seed(backup, SUCCESS);
                seed(backup, FAILED);
                var service = new Receiver(active, backup, scenario);
                var request = new PartitionRecoverRequest(null, service, false);
                var requested = new PartitionSet(2);
                requested.fill();
                request.setPartsRecoveryRequested(requested);
                // supply the aggregate data failures that onResponse would have collected
                request.setPartsRecovered(service.collectOrphanPartitions());
                service.getPersistenceControl().getActiveRecoveryRequests().set(1);
                new Completion(request).onCompletion();

                var cleanup = service.cleanup;
                if (scenario == Scenario.ALL_FAILED)
                    {
                    if (cleanup != null)
                        {
                        throw new AssertionError("Expected no cleanup");
                        }
                    }
                else
                    {
                    if (cleanup == null || cleanup.getMessageType() != 45
                            || cleanup.getPartitions().cardinality() != 1
                            || !cleanup.getPartitions().contains(0) || cleanup.isPrimary())
                        {
                        throw new AssertionError("Expected automatic cleanup for partition 0 alone");
                        }
                    if (scenario == Scenario.PRIMARY_ONLY)
                        {
                        cleanup.setPrimary(true);
                        }
                    service.onPartitionRecoverCleanup(cleanup);
                    }

                boolean oldActive = contains(active, SUCCESS);
                boolean failedActive = contains(active, FAILED);
                boolean oldBackup = contains(backup, SUCCESS);
                boolean keepOldBackup = cleanup == null || cleanup.isPrimary() || scenario == Scenario.STILL_OWNED;
                if (oldActive != (cleanup == null) || failedActive != (scenario != Scenario.BACKUP_ONLY)
                        || oldBackup != keepOldBackup)
                    {
                    throw new AssertionError("Unexpected cleanup result for " + scenario);
                    }
                if (oldBackup)
                    {
                    assertReadable(backup, SUCCESS);
                    }
                assertReadable(backup, FAILED);
                System.out.printf("%s active[0]=%s backup[0]=%s active[1]=%s backup[1]=readable%n",
                        scenario, oldActive, oldBackup, failedActive);
                }
            finally
                {
                backup.release();
                active.release();
                }
            }
        finally
            {
            FileHelper.deleteDir(root.toFile());
            }
        }

    private static boolean contains(JournalPersistenceManager manager, String guid)
        {
        return Arrays.stream(manager.listStoreInfo()).anyMatch(info -> guid.equals(info.getId()));
        }

    private static void assertReadable(JournalPersistenceManager manager, String guid)
        {
        if (!contains(manager, guid))
            {
            throw new AssertionError("Backup missing after cleanup " + guid);
            }
        var store = manager.open(guid, null);
        try
            {
            if (!VALUE.equals(store.load(1, KEY)))
                {
                throw new AssertionError("Backup lost its value " + guid);
                }
            }
        finally
            {
            manager.close(guid);
            }
        }

    private static void seed(JournalPersistenceManager manager, String guid)
        {
        var store = manager.open(guid, null);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        manager.close(guid);
        if (!contains(manager, guid))
            {
            throw new AssertionError("Missing seed " + guid);
            }
        }

    private static class Completion extends PartitionRecoverRequest.Poll
        {
        Completion(PartitionRecoverRequest request)
            {
            super(null, request, false);
            }

        @Override
        public void onCompletion()
            {
            super.onCompletion();
            }
        }

    @SuppressWarnings("unchecked")
    private static class Receiver extends PartitionedCache
        {
        private final Member local = new Member();
        private final Scenario scenario;
        private PartitionRecoverCleanup cleanup;

        Receiver(JournalPersistenceManager active, JournalPersistenceManager backup, Scenario scenario)
            {
            this.scenario = scenario;
            local.setId(1);
            var members = new ServiceMemberSet();
            members.add(local);
            members.setServiceJoinTime(1, 100L);
            var primary = new Member();
            primary.setId(2);
            members.add(primary);
            members.setServiceJoinTime(2, 200L);
            setServiceMemberSet(members);
            setPartitionCount(2);
            var control = new PersistenceControl()
                {
                @Override
                public void onInit()
                    {
                    setActiveManager(active);
                    setBackupManager(backup);
                    // no running service or snapshot coordinator
                    setSnapshotController(new SnapshotController(null, this, false)
                        {
                        @Override
                        public void onRecoveryCompleted(String name, PartitionSet data, PartitionSet events)
                            {
                            }
                        });
                    }
                };
            setPersistenceControl(control);
            }

        @Override
        public PartitionSet collectOrphanPartitions()
            {
            var failed = new PartitionSet(2);
            failed.add(1);
            if (scenario == Scenario.ALL_FAILED)
                {
                failed.add(0);
                }
            return failed;
            }

        @Override
        public VersionedOwnership getPartitionConfig(int part)
            {
            var owners = new VersionedOwnership(1, 2);
            if (part == 0)
                {
                owners.setOwner(0, 2);
                if (scenario == Scenario.STILL_OWNED)
                    {
                    owners.setOwner(1, 3);
                    }
                }
            return owners;
            }

        @Override public Member getThisMember() { return local; }
        @Override public MemberSet getOwnershipMemberSet() { return getServiceMemberSet(); }
        @Override public boolean isActivePersistence() { return true; }
        // suppress the background redistribution timer while completing the poll
        @Override public boolean isSuspended() { return true; }
        @Override public void post(Message message) { cleanup = (PartitionRecoverCleanup) message; }
        }
    }
