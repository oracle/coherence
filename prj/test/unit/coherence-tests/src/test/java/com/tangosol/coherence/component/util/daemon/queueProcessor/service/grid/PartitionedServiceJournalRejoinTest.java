/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;

import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.io.ReadBuffer;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.SafePersistenceWrappers.SafePersistenceManager;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Retirement requires a complete live replacement and a fenced old incarnation.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class PartitionedServiceJournalRejoinTest
    {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Before
    public void setup() throws Exception
        {
        active = spy(new JournalPersistenceManager(folder.newFolder("active"), folder.newFolder("active-trash"), "active"));
        backup = spy(new JournalPersistenceManager(folder.newFolder("backup"), folder.newFolder("backup-trash"), "backup"));
        PartitionedService.PersistenceControl control = new PartitionedService.PersistenceControl()
            {
            @Override
            public void onInit() {}
            };
        control.setActiveManager(active);
        control.setBackupManager(new SafePersistenceManager(backup));
        service = mock(PartitionedService.class);
        when(service.getPersistenceControl()).thenReturn(control);
        when(service.getPersistenceManager()).thenReturn(active);
        when(service.getPartitionCount()).thenReturn(17);
        members = mock(ServiceMemberSet.class);
        when(members.getServiceJoinTime(4)).thenReturn(200L);
        when(members.getServiceJoinTime(5)).thenReturn(300L);
        when(service.getServiceMemberSet()).thenReturn(members);
        partition = mock(PartitionedService.PartitionControl.class);
        when(service.getPartitionControl(3)).thenReturn(partition);
        doCallRealMethod().when(service).retireSupersededJournalBackups(eq(3), any(), anyBoolean());
        replacement = create(backup, REPLACEMENT);
        when(partition.getPersistentBackupStore()).thenReturn(replacement);
        }

    @After
    public void cleanup()
        {
        if (active != null) active.release();
        if (backup != null) backup.release();
        }

    @Test
    public void shouldRetireTiedAndOlderBackupsOnlyAfterSynchronizingReplacement()
        {
        create(backup, OLD);
        create(backup, "3-1-64-3");
        service.retireSupersededJournalBackups(3, replacement, true);
        assertFalse(backup.contains(OLD));
        assertFalse(backup.contains("3-1-64-3"));
        assertTrue(backup.contains(REPLACEMENT));
        var order = inOrder(backup);
        order.verify(backup).sync(replacement);
        order.verify(backup, times(2)).delete(anyString(), eq(false));
        }

    @Test
    public void shouldPreserveLiveIncarnationsNewerGenerationsAndOtherPartitions()
        {
        for (String id : new String[] {"3-2-12c-5", "3-3-64-3", "7-2-64-3"}) create(backup, id);
        service.retireSupersededJournalBackups(3, replacement, true);
        assertEquals(4, backup.listStoreInfo().length);
        verify(backup, never()).sync(any());
        verify(backup, never()).delete(anyString(), anyBoolean());
        }

    @Test
    public void shouldDistinguishReusedMemberIdFromLiveIncarnation()
        {
        create(backup, OLD);
        when(members.getServiceJoinTime(3)).thenReturn(400L);
        service.retireSupersededJournalBackups(3, replacement, true);
        assertFalse(backup.contains(OLD));
        }

    @Test
    public void shouldRetireAfterCompletePrimaryTransferWithoutDeletingAttachedBackup()
        {
        create(backup, OLD);
        PersistentStore<ReadBuffer> primary = create(active, "3-3-c8-4");
        service.retireSupersededJournalBackups(3, primary, false);
        assertFalse(backup.contains(OLD));
        assertTrue(backup.contains(REPLACEMENT));
        verify(active).sync(primary);
        }

    @Test
    public void shouldPreserveOldCopyWhenReplacementIsNotSealed()
        {
        create(backup, OLD);
        CachePersistenceHelper.unsealForActiveRecovery(replacement);
        service.retireSupersededJournalBackups(3, replacement, true);
        assertTrue(backup.contains(OLD));
        verify(backup, never()).sync(any());
        }

    @Test
    public void shouldPreserveOldCopyWhenReplacementSynchronizationFails()
        {
        create(backup, OLD);
        doThrow(new PersistenceException("injected sync failure")).when(backup).sync(replacement);
        assertThrows(PersistenceException.class,
                () -> service.retireSupersededJournalBackups(3, replacement, true));
        assertTrue(backup.contains(OLD));
        verify(backup, never()).delete(anyString(), anyBoolean());
        }

    @Test
    public void shouldPropagateFailedRetirementAndPreserveBothCopies()
        {
        create(backup, OLD);
        doReturn(false).when(backup).delete(OLD, false);
        assertThrows(PersistenceException.class,
                () -> service.retireSupersededJournalBackups(3, replacement, true));
        assertTrue(backup.contains(OLD));
        assertTrue(backup.contains(REPLACEMENT));
        }

    private PersistentStore<ReadBuffer> create(JournalPersistenceManager manager, String id)
        {
        PersistentStore<ReadBuffer> store = manager.open(id, null);
        store.ensureExtent(1);
        store.store(1, new Binary(new byte[] {1}), new Binary(new byte[] {2}), null);
        CachePersistenceHelper.seal(store, service, null);
        return store;
        }

    private JournalPersistenceManager active;
    private JournalPersistenceManager backup;
    private PartitionedService service;
    private ServiceMemberSet members;
    private PartitionedService.PartitionControl partition;
    private PersistentStore<ReadBuffer> replacement;
    private static final String REPLACEMENT = "3-2-c8-4";
    private static final String OLD = "3-2-64-3";
    }
