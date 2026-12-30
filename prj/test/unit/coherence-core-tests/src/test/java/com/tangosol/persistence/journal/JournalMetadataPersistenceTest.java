/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistenceException;
import com.oracle.coherence.persistence.PersistentStore;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.PartitionJournal;
import com.tangosol.io.journal2.PartitionJournalConfig;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.SparseArray;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Metadata deduplication must retain the transaction's durability barrier. */
public class JournalMetadataPersistenceTest
    {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Before
    public void open() throws Exception
        {
        data = temporary.newFolder("data");
        manager = new ProbeManager(data);
        store = manager.open("metadata", null);
        }

    @After
    public void close()
        {
        manager.release();
        }

    @Test
    public void shouldNotAppendIdenticalDictionariesForNewExtents()
        {
        SparseArray<String> names = names(8);
        CachePersistenceHelper.storeCacheNames(store, names);
        long offset = manager.metadata.getCurrentOffset();
        for (long id = 1; id <= 8; id++)
            {
            store.ensureExtent(id);
            CachePersistenceHelper.storeCacheNames(store, names);
            assertEquals(offset, manager.metadata.getCurrentOffset());
            }
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        }

    @Test
    public void shouldPersistChangedAndRemovedNamesAcrossReopen()
        {
        SparseArray<String> names = names(2);
        CachePersistenceHelper.storeCacheNames(store, names);
        long offset = manager.metadata.getCurrentOffset();
        names.set(1, "renamed");
        names.remove(2);
        names.set(3, "new");
        CachePersistenceHelper.storeCacheNames(store, names);
        assertTrue(manager.metadata.getCurrentOffset() > offset);
        reopen();
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        manager.sync(store);
        offset = manager.metadata.getCurrentOffset();
        CachePersistenceHelper.storeCacheNames(store, names);
        assertEquals(offset, manager.metadata.getCurrentOffset());
        }

    @Test
    public void shouldRepairMissingDictionaryAndRecreatedMetadataExtent()
        {
        SparseArray<String> names = names(2);
        CachePersistenceHelper.storeCacheNames(store, names);
        store.erase(CachePersistenceHelper.META_EXTENT, CACHES, null);
        CachePersistenceHelper.storeCacheNames(store, names);
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        store.deleteExtent(CachePersistenceHelper.META_EXTENT);
        CachePersistenceHelper.storeCacheNames(store, names);
        reopen();
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        }

    @Test
    public void shouldNotShareDictionaryStateBetweenStores()
        {
        SparseArray<String> names = names(2);
        CachePersistenceHelper.storeCacheNames(store, names);
        PersistentStore<ReadBuffer> other = manager.open("other", null);
        CachePersistenceHelper.storeCacheNames(other, names);
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(other));
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        }

    @Test
    public void shouldRetryFailedSyncWithoutAppendingAgain()
        {
        assertRetryAfter(new IOException("injected sync failure"));
        }

    @Test
    public void shouldRetryInterruptedSyncWithoutAppendingAgain()
        {
        assertRetryAfter(new InterruptedIOException("injected interrupted sync"));
        }

    @Test
    public void shouldRetainSyncBarrierForUnchangedDictionary()
        {
        SparseArray<String> names = names(2);
        CachePersistenceHelper.storeCacheNames(store, names);
        long offset = manager.metadata.getCurrentOffset();
        manager.failure = new IOException("injected barrier failure");
        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.storeCacheNames(store, names));
        assertEquals(offset, manager.metadata.getCurrentOffset());
        int attempts = manager.attempts;
        CachePersistenceHelper.storeCacheNames(store, names);
        assertTrue(manager.attempts > attempts);
        }

    @Test
    public void shouldPreserveMetadataTransactionOrder()
        {
        store.ensureExtent(CachePersistenceHelper.META_EXTENT);
        Binary key = new Binary(new byte[] {1});
        Binary a = new Binary(new byte[] {2});
        Binary b = new Binary(new byte[] {3});
        Object token = store.begin();
        store.store(0, key, a, token);
        store.store(0, key, a, token);
        store.store(0, key, b, token);
        store.store(0, key, b, token);
        store.erase(0, key, token);
        store.store(0, key, b, token);
        store.commit(token);
        assertEquals(b, store.load(0, key));
        long offset = manager.metadata.getCurrentOffset();
        store.store(0, key, b, null);
        assertEquals(offset, manager.metadata.getCurrentOffset());
        reopen();
        assertEquals(b, store.load(0, key));
        }

    private void assertRetryAfter(IOException failure)
        {
        SparseArray<String> names = names(2);
        manager.failure = failure;
        assertThrows(PersistenceException.class, () -> CachePersistenceHelper.storeCacheNames(store, names));
        // the failed sync leaves readable data; equality alone is not durability
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        long offset = manager.metadata.getCurrentOffset();
        int attempts = manager.attempts;
        CachePersistenceHelper.storeCacheNames(store, names);
        assertTrue(manager.attempts > attempts);
        assertEquals(offset, manager.metadata.getCurrentOffset());
        reopen();
        assertEquals(names, CachePersistenceHelper.getCacheNamesForActiveRecovery(store));
        }

    private void reopen()
        {
        manager.release();
        try
            {
            manager = new ProbeManager(data);
            }
        catch (IOException e)
            {
            throw new AssertionError(e);
            }
        store = manager.open("metadata", null);
        }

    private static SparseArray<String> names(int count)
        {
        SparseArray<String> names = new SparseArray<>();
        for (int id = 1; id <= count; id++)
            {
            names.set(id, "cache-" + id);
            }
        return names;
        }

    private static class ProbeManager extends JournalPersistenceManager
        {
        ProbeManager(File data) throws IOException
            {
            super(data, null, null);
            setJournalConfig(new PartitionJournalConfig().setWriteSynchronous(true));
            }

        @Override
        protected void syncJournal(PartitionJournal journal) throws IOException
            {
            if (Long.parseLong(journal.getDirectory().getName()) == CachePersistenceHelper.META_EXTENT)
                {
                metadata = journal;
                attempts++;
                if (failure != null)
                    {
                    IOException problem = failure;
                    failure = null;
                    throw problem;
                    }
                }
            super.syncJournal(journal);
            }

        PartitionJournal metadata;
        IOException failure;
        int attempts;
        }

    private static final Binary CACHES = new Binary("CACHES".getBytes(StandardCharsets.UTF_8));
    private File data;
    private ProbeManager manager;
    private PersistentStore<ReadBuffer> store;
    }
