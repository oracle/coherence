/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionRecoverCleanup;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.PartitionRecoverRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;

import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.VersionedOwnership;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exercise the final automatic recovery poll and its cleanup receiver with journal stores.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
public class PartitionRecoverCleanupTest
    {
    @Rule
    public final TemporaryFolder m_folder = new TemporaryFolder();

    @Before
    public void setup() throws IOException
        {
        File trash = m_folder.newFolder("trash");
        m_active = new JournalPersistenceManager(m_folder.newFolder("active"), trash, "active");
        m_backup = new JournalPersistenceManager(m_folder.newFolder("backup"), trash, "backup");
        seed(m_active, RECOVERED_STORE);
        seed(m_backup, RECOVERED_STORE);
        seed(m_backup, FAILED_STORE);
        }

    @After
    public void teardown()
        {
        if (m_backup != null)
            {
            m_backup.release();
            }
        if (m_active != null)
            {
            m_active.release();
            }
        }

    @Test
    public void shouldPreserveFailedPartitionsOnlyBackupForRetry()
        {
        Receiver service = new Receiver(0);
        assertFalse(contains(m_active, FAILED_STORE));
        assertReadable(m_backup, FAILED_STORE);

        service.onPartitionRecoverCleanup(mixedCleanup(service));

        assertFalse("obsolete active store for recovered partition", contains(m_active, RECOVERED_STORE));
        assertFalse("obsolete backup for recovered partition", contains(m_backup, RECOVERED_STORE));
        assertReadable(m_backup, FAILED_STORE);
        }

    @Test
    public void shouldSkipCleanupWhenAllPartitionsFail()
        {
        assertNull(complete(new Receiver(0), partitions(0, 1)));
        assertReadable(m_active, RECOVERED_STORE);
        assertReadable(m_backup, FAILED_STORE);
        }

    @Test
    public void shouldKeepBackupsDuringPrimaryOnlyCleanup()
        {
        Receiver service = new Receiver(0);
        PartitionRecoverCleanup cleanup = mixedCleanup(service);
        cleanup.setPrimary(true);
        service.onPartitionRecoverCleanup(cleanup);

        assertFalse(contains(m_active, RECOVERED_STORE));
        assertReadable(m_backup, RECOVERED_STORE);
        assertReadable(m_backup, FAILED_STORE);
        }

    @Test
    public void shouldKeepStoreStillNamedInBackupOwnership()
        {
        Receiver service = new Receiver(FORMER_OWNER);
        // include partition 1 in cleanup to exercise the backup ownership guard independently
        PartitionRecoverCleanup cleanup = complete(service, partitions());
        assertEquals(partitions(0, 1), cleanup.getPartitions());
        service.onPartitionRecoverCleanup(cleanup);

        assertFalse(contains(m_backup, RECOVERED_STORE));
        assertReadable(m_backup, FAILED_STORE);
        }

    private static PartitionRecoverCleanup mixedCleanup(Receiver service)
        {
        PartitionRecoverCleanup cleanup = complete(service, partitions(1));
        assertNotNull(cleanup);
        assertEquals(45, cleanup.getMessageType());
        assertEquals(partitions(0), cleanup.getPartitions());
        assertFalse(cleanup.isPrimary());
        return cleanup;
        }

    private static PartitionRecoverCleanup complete(Receiver service, PartitionSet failed)
        {
        PartitionRecoverRequest request = new PartitionRecoverRequest(null, service, false);
        request.setPartsRecoveryRequested(partitions(0, 1));
        // supply the aggregate data failures that would have arrived over the network
        request.setPartsRecovered(failed);
        service.m_orphans = failed;
        service.getPersistenceControl().getActiveRecoveryRequests().set(1);
        new PartitionRecoverRequest.Poll(null, request, false) {}.onCompletion();
        return service.m_cleanup;
        }

    private static PartitionSet partitions(int... ids)
        {
        PartitionSet parts = new PartitionSet(2);
        for (int id : ids)
            {
            parts.add(id);
            }
        return parts;
        }

    private static boolean contains(JournalPersistenceManager manager, String guid)
        {
        return Arrays.stream(manager.listStoreInfo()).anyMatch(info -> guid.equals(info.getId()));
        }

    private static void seed(JournalPersistenceManager manager, String guid)
        {
        var store = manager.open(guid, null);
        store.ensureExtent(1);
        store.store(1, KEY, VALUE, null);
        manager.close(guid);
        }

    private static void assertReadable(JournalPersistenceManager manager, String guid)
        {
        assertTrue("retained store must still be discoverable for retry: " + guid, contains(manager, guid));
        var store = manager.open(guid, null);
        try
            {
            assertEquals(VALUE, store.load(1, KEY));
            }
        finally
            {
            manager.close(guid);
            }
        }

    private class Receiver extends PartitionedCache
        {
        Receiver(int backupOwner)
            {
            m_backupOwner = backupOwner;
            m_local.setId(1);
            Member primary = new Member();
            primary.setId(2);
            ServiceMemberSet members = new ServiceMemberSet();
            members.add(m_local);
            members.add(primary);
            members.setServiceJoinTime(1, 100L);
            members.setServiceJoinTime(2, 200L);
            setServiceMemberSet(members);
            setPartitionCount(2);
            setPersistenceControl(new PersistenceControl()
                {
                @Override
                public void onInit()
                    {
                    setActiveManager(m_active);
                    setBackupManager(m_backup);
                    setSnapshotController(new SnapshotController(null, this, false)
                        {
                        @Override
                        public void onRecoveryCompleted(String name, PartitionSet data, PartitionSet events)
                            {
                            }
                        });
                    }
                });
            }

        @Override
        public PartitionSet collectOrphanPartitions()
            {
            return m_orphans;
            }

        @Override
        public VersionedOwnership getPartitionConfig(int part)
            {
            VersionedOwnership owners = new VersionedOwnership(1, 2);
            if (part == 0)
                {
                owners.setPrimaryOwner(2);
                }
            else
                {
                owners.setOwner(1, m_backupOwner);
                }
            return owners;
            }

        @Override
        public Member getThisMember()
            {
            return m_local;
            }

        @Override
        public MemberSet getOwnershipMemberSet()
            {
            return getServiceMemberSet();
            }

        @Override
        public boolean isActivePersistence()
            {
            return true;
            }

        @Override
        public boolean isSuspended()
            {
            // suppress background redistribution while completing the poll
            return true;
            }

        @Override
        public void post(Message message)
            {
            m_cleanup = (PartitionRecoverCleanup) message;
            }

        private final Member m_local = new Member();
        private final int m_backupOwner;
        private PartitionRecoverCleanup m_cleanup;
        private PartitionSet m_orphans;
        }

    // partition, version, service join time and former owner
    private static final int FORMER_OWNER = 3;
    private static final String RECOVERED_STORE = "0-1-1-3";
    private static final String FAILED_STORE = "1-1-1-3";
    private static final Binary KEY = new Binary(new byte[] {1});
    private static final Binary VALUE = new Binary(new byte[] {2});

    private JournalPersistenceManager m_active;
    private JournalPersistenceManager m_backup;
    }
