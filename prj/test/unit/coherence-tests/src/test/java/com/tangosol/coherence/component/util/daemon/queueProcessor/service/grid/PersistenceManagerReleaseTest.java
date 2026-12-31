/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.persistence.PersistenceManager;
import com.tangosol.io.ReadBuffer;
import com.tangosol.persistence.bdb.BerkeleyDBEnvironment;
import com.tangosol.util.Binary;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Service restarts must release every persistence role and allow fresh managers.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class PersistenceManagerReleaseTest
    {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void shouldReleaseAllServiceManagers()
        {
        var active = mock(PersistenceManager.class);
        var backup = mock(PersistenceManager.class);
        var events = mock(PersistenceManager.class);
        var control = control(active, backup, events);
        control.release();
        verify(active).release();
        verify(backup).release();
        verify(events).release();
        }

    @Test
    public void shouldReleaseOtherServiceManagersAfterFailure()
        {
        var active = mock(PersistenceManager.class);
        var backup = mock(PersistenceManager.class);
        var events = mock(PersistenceManager.class);
        var failure = new IllegalStateException("active release failed");
        doThrow(failure).when(active).release();
        var control = control(active, backup, events);
        assertSame(failure, assertThrows(IllegalStateException.class, control::release));
        verify(backup).release();
        verify(events).release();
        }

    @Test
    public void shouldCloseAllPersistenceRolesWhenEnvironmentIsReleased() throws Exception
        {
        var environment = environment();
        var active = environment.openActive();
        var backup = environment.openBackup();
        var events = environment.openEvents();
        var a = active.open("1-1-1-1", null);
        var b = backup.open("1-1-1-1", null);
        var e = events.open("1-1-1-1", null);
        for (var store : java.util.List.of(a, b, e))
            {
            store.ensureExtent(1);
            store.store(1, new Binary(new byte[] {1}), new Binary(new byte[] {2}), null);
            }
        try
            {
            environment.release();
            assertEquals("active store is still registered", 0, active.listOpen().length);
            assertThrows(com.oracle.coherence.persistence.PersistenceException.class,
                    () -> a.load(1, new Binary(new byte[] {1})));
            assertEquals("backup store is still registered", 0, backup.listOpen().length);
            assertThrows(com.oracle.coherence.persistence.PersistenceException.class,
                    () -> b.load(1, new Binary(new byte[] {1})));
            assertEquals("events store is still registered", 0, events.listOpen().length);
            assertThrows(com.oracle.coherence.persistence.PersistenceException.class,
                    () -> e.load(1, new Binary(new byte[] {1})));
            }
        finally {active.release(); backup.release(); events.release(); environment.release();}
        }

    @Test
    public void shouldReopenReleasedBackupManager() throws Exception
        {
        assertReopened(false);
        }

    @Test
    public void shouldReopenReleasedEventsManager() throws Exception
        {
        assertReopened(true);
        }

    @Test
    public void shouldReleaseSharedManagerOnlyOnce()
        {
        var manager = mock(PersistenceManager.class);
        control(manager, manager, manager).release();
        verify(manager, times(1)).release();
        }

    @Test
    public void shouldPreserveSnapshotFailureAndReleaseEveryManager()
        {
        var active = mock(PersistenceManager.class);
        var backup = mock(PersistenceManager.class);
        var events = mock(PersistenceManager.class);
        var snapshot = mock(PartitionedService.PersistenceControl.SnapshotController.class);
        var first = new IllegalStateException("snapshot release failed");
        var second = new IllegalStateException("backup release failed");
        doThrow(first).when(snapshot).release();
        doThrow(second).when(backup).release();
        var control = control(active, backup, events);
        control.setSnapshotController(snapshot);
        assertSame(first, assertThrows(IllegalStateException.class, control::release));
        assertArrayEquals(new Throwable[] {second}, first.getSuppressed());
        verify(active).release();
        verify(backup).release();
        verify(events).release();
        }

    @Test
    public void shouldPreserveEnvironmentFailureAndReleaseEveryRole() throws Exception
        {
        var active = mock(com.tangosol.persistence.AbstractPersistenceManager.class);
        var backup = mock(com.tangosol.persistence.AbstractPersistenceManager.class);
        var events = mock(com.tangosol.persistence.AbstractPersistenceManager.class);
        var first = new IllegalStateException("active release failed");
        var second = new IllegalStateException("backup release failed");
        doThrow(first).when(active).release();
        doThrow(second).when(backup).release();
        var environment = new BerkeleyDBEnvironment(folder.newFolder(), folder.newFolder(),
                folder.newFolder(), folder.newFolder(), folder.newFolder())
            {
            @Override protected com.tangosol.persistence.AbstractPersistenceManager openActiveInternal() {return active;}
            @Override protected com.tangosol.persistence.AbstractPersistenceManager openBackupInternal() {return backup;}
            @Override protected com.tangosol.persistence.AbstractPersistenceManager openEventsInternal() {return events;}
            };
        environment.openActive();
        environment.openBackup();
        environment.openEvents();
        assertSame(first, assertThrows(IllegalStateException.class, environment::release));
        assertArrayEquals(new Throwable[] {second}, first.getSuppressed());
        verify(active).release();
        verify(backup).release();
        verify(events).release();
        }

    private void assertReopened(boolean events) throws Exception
        {
        var environment = environment();
        PersistenceManager<ReadBuffer> old = events ? environment.openEvents() : environment.openBackup();
        PersistenceManager<ReadBuffer> current = null;
        try
            {
            var store = old.open("1-1-1-1", null);
            store.ensureExtent(1);
            var key = new Binary(new byte[] {1});
            var value = new Binary(new byte[] {2});
            store.store(1, key, value, null);
            old.release();
            current = events ? environment.openEvents() : environment.openBackup();
            assertNotSame("environment returned a released manager", old, current);
            assertEquals(value, current.open("1-1-1-1", null).load(1, key));
            }
        finally {old.release(); if (current != null) current.release(); environment.release();}
        }

    private BerkeleyDBEnvironment environment() throws Exception
        {
        return new BerkeleyDBEnvironment(folder.newFolder(), folder.newFolder(),
                folder.newFolder(), folder.newFolder(), folder.newFolder());
        }

    private static PartitionedService.PersistenceControl control(PersistenceManager active,
            PersistenceManager backup, PersistenceManager events)
        {
        var control = new PartitionedService.PersistenceControl()
            {
            @Override public void onInit() {}
            };
        control.setActiveManager(active);
        control.setBackupManager(backup);
        control.setEventsManager(events);
        return control;
        }
    }
