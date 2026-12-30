/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistentStore;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.internal.net.cache.ValueCompression.StoredValue;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.journal2.CheckpointFile;
import com.tangosol.io.journal2.JournalCompactor;
import com.tangosol.io.journal2.JournalEntry;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryRadixTree;
import com.tangosol.util.ExternalizableHelper;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.tangosol.persistence.AbstractPersistenceManagerTest.TEST_STORE_ID;
import static com.tangosol.persistence.journal.JournalPersistenceManager.forStore;
import static org.junit.Assert.*;

/**
 * Typed UP records keep their representation across replay, snapshots and promotion.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
public class JournalCompressionTest
    {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Before
    public void open() throws Exception
        {
        active = folder.newFolder();
        manager = new JournalPersistenceManager(active, null, null);
        store = manager.open(TEST_STORE_ID, null);
        store.ensureExtent(1);
        }

    @After
    public void close()
        {
        manager.release();
        }

    @Test
    public void shouldRemoveStoredBackupKeysWithoutLogicalLoads()
        {
        var leaf = new JournalBackingMap()
            {
            @Override public Binary remove(Object key) {throw new AssertionError("logical removal");}
            };
        leaf.setExtentId(1);
        leaf.setStore(store);
        var backup = leaf.new StoredBackup();
        var keys = backup.keySet();
        backup.putAll(Map.of(Binary.TRUE, FRAME, Binary.FALSE, FRAME));
        assertTrue(keys.remove(Binary.TRUE));
        assertFalse(keys.remove(Binary.TRUE));
        assertNull(store.load(1, Binary.TRUE));
        backup.put(Binary.TRUE, FRAME);
        var iterator = keys.iterator();
        while (iterator.hasNext()) {iterator.next(); iterator.remove();}
        assertTrue(backup.isEmpty());
        backup.putAll(Map.of(Binary.TRUE, FRAME, Binary.FALSE, FRAME));
        assertTrue(keys.removeAll(java.util.List.of(Binary.TRUE, Binary.FALSE)));
        assertTrue(backup.isEmpty());
        }

    @Test
    public void shouldShareReturnedOldValueWithJournalEvent()
        {
        var leaf = new JournalBackingMap();
        leaf.setExtentId(1);
        leaf.setStore(store);
        var context = org.mockito.Mockito.mock(com.tangosol.net.BackingMapManagerContext.class);
        var backing = org.mockito.Mockito.mock(com.tangosol.net.BackingMapManager.class);
        var service = org.mockito.Mockito.mock(com.tangosol.net.DistributedCacheService.class);
        org.mockito.Mockito.when(backing.getContext()).thenReturn(context);
        org.mockito.Mockito.when(context.getCacheService()).thenReturn(service);
        org.mockito.Mockito.when(service.getPartitionCount()).thenReturn(1);
        org.mockito.Mockito.when(backing.instantiateBackingMap(org.mockito.ArgumentMatchers.anyString())).thenReturn(leaf);
        var split = new com.tangosol.net.partition.PartitionSplittingBackingMap(backing, "compressed-events");
        var map = new CompressedJournalMap(split, ValueCompression.ENABLED);
        map.createPartition(0);
        assertNull(map.put(Binary.TRUE, VALUE));
        assertEquals(VALUE, map.put(Binary.TRUE, VALUE));
        var events = new java.util.ArrayList<com.tangosol.internal.net.cache.CompressedLocalCache.StoredEvent>();
        map.addMapListener(new com.tangosol.util.listener.SimpleMapListener<Binary, Binary>()
                .addEventHandler(event -> events.add((com.tangosol.internal.net.cache.CompressedLocalCache.StoredEvent) event)));
        Binary old = (Binary) map.put(Binary.TRUE, Binary.FALSE);
        assertEquals(VALUE, old);
        assertEquals(1, events.size());
        assertSame(old, events.get(0).getOldValue());
        assertEquals(Binary.FALSE, events.get(0).getNewValue());
        assertEquals(Binary.FALSE, map.get(Binary.TRUE));
        }

    @Test
    public void shouldKeepTheJournalLegacyReadableUntilAdmitted() throws Exception
        {
        var permitted = new java.util.concurrent.atomic.AtomicBoolean();
        manager.setJournalWriteGate(permitted::get);
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        assertEquals(VALUE, store.load(1, Binary.TRUE));
        assertFalse(JournalFormat.requiresCodec(metadata()));
        permitted.set(true);
        store.store(1, Binary.FALSE, forStore(store, FRAME), null);
        assertTrue(JournalFormat.requiresCodec(metadata()));
        permitted.set(false);
        reopen();
        assertEquals(VALUE, store.load(1, Binary.FALSE));
        assertEquals(VALUE, store.load(1, Binary.TRUE));
        assertTrue(JournalFormat.requiresCodec(metadata()));
        }

    @Test
    public void shouldIgnoreUnpublishedReaderMetadataAndForeignStores() throws Exception
        {
        var env = new JournalPersistenceEnvironment(active, null, null, folder.newFolder(), null);
        var dir = new File(active, TEST_STORE_ID).toPath();
        Files.writeString(dir.resolve("journal-reader-interrupted.tmp"), "implementation.version=1");
        var foreign = new File(active, "legacy");
        Files.createDirectory(foreign.toPath());
        var props = metadata();
        props.setProperty(CachePersistenceHelper.META_STORAGE_FORMAT, "BDB");
        props.setProperty(CachePersistenceHelper.META_IMPL_VERSION, "1");
        CachePersistenceHelper.writeMetadata(foreign, props);
        assertFalse(env.requiresJournalReader());
        store.store(1, Binary.FALSE, VALUE, null);
        reopen();
        assertEquals(VALUE, store.load(1, Binary.FALSE));
        assertFalse(JournalFormat.requiresCodec(metadata()));
        }

    @Test
    public void shouldDetectReaderRequirementOnEitherSideBeforeRecovery() throws Exception
        {
        File fresh = folder.newFolder();
        var activeEnvironment = new JournalPersistenceEnvironment(active, fresh, null, folder.newFolder(), null);
        var backupEnvironment = new JournalPersistenceEnvironment(fresh, active, null, folder.newFolder(), null);
        assertFalse(activeEnvironment.requiresJournalReader());
        assertFalse(backupEnvironment.requiresJournalReader());
        Object token = store.begin();
        store.store(1, Binary.TRUE, forStore(store, FRAME), token);
        store.abort(token);
        assertNull(store.load(1, Binary.TRUE));
        assertTrue(activeEnvironment.requiresJournalReader());
        assertTrue(backupEnvironment.requiresJournalReader());
        reopen();
        assertNull(store.load(1, Binary.TRUE));
        assertTrue(activeEnvironment.requiresJournalReader());
        }

    @Test
    public void shouldPromoteRawAndCompressedBackupsWithoutReapplyingThePolicy()
        {
        store.store(1, Binary.FALSE, VALUE, null);
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);

        var map = new JournalBackingMap();
        map.setExtentId(1);
        map.setStore(store);
        var backup = map.new StoredBackup();
        assertEquals(VALUE, backup.get(Binary.FALSE));
        assertTrue(backup.entrySet().stream().anyMatch(e ->
                Binary.FALSE.equals(e.getKey()) && VALUE.equals(e.getValue())));

        var entries = new HashMap<Binary, StoredValue>();
        backup.promotionIterator().forEachRemaining(e -> entries.put(e.getKey(), (StoredValue) e.getValue()));
        assertEquals(2, entries.size());
        assertFalse(entries.get(Binary.FALSE).isCompressed());
        assertEquals(VALUE, entries.get(Binary.FALSE).binary());
        assertTrue(entries.get(Binary.TRUE).isCompressed());
        assertEquals(FRAME.binary(), entries.get(Binary.TRUE).binary());
        }

    @Test
    public void shouldKeepRawLookalikesAndReplayBothKinds() throws Exception
        {
        // the same bytes are legal as an ordinary user value
        store.store(1, Binary.FALSE, FRAME.binary(), null);
        assertTrue(CachePersistenceHelper.isMetadataCompatible(metadata(), 0, "JOURNAL", 0));
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        assertFalse(CachePersistenceHelper.isMetadataCompatible(metadata(), 0, "JOURNAL", 0));
        assertCopies(store);
        reopen();
        assertCopies(store);
        assertFalse(CachePersistenceHelper.isMetadataCompatible(metadata(), 0, "JOURNAL", 0));
        store.erase(1, Binary.TRUE, null);
        reopen();
        assertNull(store.load(1, Binary.TRUE));
        assertEquals(FRAME.binary(), store.load(1, Binary.FALSE));
        }

    @Test
    public void shouldRetainTheFenceAndFramesOnSnapshotAndPromotion() throws Exception
        {
        var token = store.begin();
        store.store(1, Binary.TRUE, forStore(store, FRAME), token);
        store.store(1, Binary.FALSE, FRAME.binary(), token);
        store.commit(token);
        File snapshot = folder.newFolder();
        manager.createSnapshot(snapshot);
        store.erase(1, Binary.TRUE, null);

        var source = new JournalPersistenceManager(snapshot, null, null);
        File promoted = folder.newFolder();
        var target = new JournalPersistenceManager(promoted, null, null);
        try
            {
            var previous = source.open(TEST_STORE_ID, null);
            assertCopies(previous);
            var copy = target.open(TEST_STORE_ID, previous);
            assertCopies(copy);
            assertFalse(CachePersistenceHelper.isMetadataCompatible(
                    CachePersistenceHelper.readMetadata(new File(promoted, TEST_STORE_ID)), 0, "JOURNAL", 0));
            target.close(TEST_STORE_ID);
            assertCopies(target.open(TEST_STORE_ID, null));
            }
        finally
            {
            target.release();
            source.release();
            }
        }

    @Test
    public void shouldCompactWithoutChangingThePhysicalValue() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        store.store(1, Binary.FALSE, FRAME.binary(), null);
        var live = (JournalPersistenceManager.JournalPersistentStore) store;
        var journal = live.getJournal();
        var tree = live.getTree();
        long old = tree.get(Binary.TRUE);
        int file = journal.getCurrentFileId();
        journal.forceRotate();
        assertTrue(new JournalCompactor(journal, tree).compact(file + 1, 1.1d) > 0);
        long next = tree.get(Binary.TRUE);
        assertNotEquals(old, next);
        assertEquals(JournalEntry.TYPE_STORE_COMPRESSED, journal.readStoreEntry(next).getType());
        assertEquals(FRAME.binary(), journal.readStored(next).binary());
        reopen();
        assertCopies(store);
        }

    @Test
    public void shouldRejectUnsupportedProtectionBeforeOpening() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        manager.close(TEST_STORE_ID);
        var requirements = metadata();
        requirements.setProperty("journal.record.protection", "unsupported");
        CachePersistenceHelper.writeMetadata(new File(active, TEST_STORE_ID), requirements);
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertEquals("unsupported", metadata().getProperty("journal.record.protection"));
        }

    @Test
    public void shouldRejectMissingDeclaredData() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        manager.close(TEST_STORE_ID);
        var root = new File(active, TEST_STORE_ID).toPath();
        var extent = root.resolve("extents/0000000000000001");
        var copy = Files.move(extent, root.resolve("saved"));
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertFalse(Files.exists(extent));
        Files.move(copy, extent);
        var manifest = root.resolve("extents.coh");
        var saved = Files.move(manifest, root.resolve("saved.coh"));
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertFalse(Files.exists(manifest));
        Files.move(saved, manifest);
        assertEquals(VALUE, manager.open(TEST_STORE_ID, null).load(1, Binary.TRUE));
        }

    @Test
    public void shouldRejectTruncatedFrameWithoutTrimmingTheJournal() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        manager.close(TEST_STORE_ID);
        var file = new File(active, TEST_STORE_ID).toPath().resolve("extents/0000000000000001/journal-000001.coh");
        byte[] truncated = java.util.Arrays.copyOf(Files.readAllBytes(file), JournalEntry.STORE_HEADER_SIZE);
        Files.write(file, truncated);
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertArrayEquals(truncated, Files.readAllBytes(file));
        }

    @Test
    public void shouldRejectCorruptFrameWithValidRecordChecksum() throws Exception
        {
        StoredValue value = ValueCompression.ENABLED.store(new Binary(new byte[65536]));
        store.store(1, Binary.TRUE, forStore(store, value), null);
        manager.close(TEST_STORE_ID);
        var file = new File(active, TEST_STORE_ID).toPath().resolve("extents/0000000000000001/journal-000001.coh");
        byte[] bytes = Files.readAllBytes(file);
        int end = JournalEntry.computeValueOffset(Binary.TRUE.length()) + value.binary().length();
        bytes[end - 1] ^= 1;
        ByteBuffer.wrap(bytes).putInt(end, Base.toCrc(bytes, Integer.BYTES, end - Integer.BYTES, 0));
        assertTrue(JournalEntry.parseEntry(new Binary(bytes), 0).isValid());
        Files.write(file, bytes);
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        }

    @Test
    public void shouldKeepControlExtentsRaw() throws Exception
        {
        store.ensureExtent(0);
        assertThrows(IllegalArgumentException.class, () -> store.store(0, Binary.FALSE, forStore(store, FRAME), null));
        assertTrue(CachePersistenceHelper.isMetadataCompatible(metadata(), 0, "JOURNAL", 0));
        assertNull(store.load(0, Binary.FALSE));
        }

    @Test
    public void shouldBlockCorruptRecoveryEvenWithACheckpoint() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        manager.close(TEST_STORE_ID);
        try (var files = Files.walk(active.toPath()))
            {
            var file = files.filter(p -> p.getFileName().toString().startsWith("journal-") && p.toFile().length() > 0)
                    .findFirst().orElseThrow();
            byte[] bytes = Files.readAllBytes(file);
            bytes[JournalEntry.STORE_HEADER_SIZE + Binary.TRUE.length() + 1] ^= 1;
            Files.write(file, bytes);
            assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
            assertArrayEquals(bytes, Files.readAllBytes(file));
            }
        }

    @Test
    public void shouldReplayOnlyTheTailAndAccountForLiveBytes() throws Exception
        {
        verifyReplay(true);
        }

    @Test
    public void shouldRecoverAllRecordsWithoutCheckpoint() throws Exception
        {
        verifyReplay(false);
        }

    private void verifyReplay(boolean checkpoint) throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        store.store(1, Binary.FALSE, forStore(store, FRAME), null);
        Binary deleted = new Binary(new byte[]{42});
        store.store(1, deleted, forStore(store, FRAME), null);
        manager.close(TEST_STORE_ID);
        var file = dataDirectory().resolve("checkpoint.coh");
        byte[] prefix = Files.readAllBytes(file);
        store = manager.open(TEST_STORE_ID, null);
        var live = (JournalPersistenceManager.JournalPersistentStore) store;
        var journal = live.getJournal();
        int first = journal.getCurrentFileId();
        long originalSize = journal.readStoreEntry(live.getTree().get(Binary.TRUE)).getEntryLen();
        journal.forceRotate();
        int second = journal.getCurrentFileId();
        store.store(1, Binary.FALSE, Binary.TRUE, null);
        store.erase(1, deleted, null);
        long newSize = journal.readStoreEntry(live.getTree().get(Binary.FALSE)).getEntryLen();
        manager.close(TEST_STORE_ID);
        if (checkpoint)
            {
            Files.write(file, prefix);
            }
        else
            {
            Files.delete(file);
            }

        store = manager.open(TEST_STORE_ID, null);
        assertEquals(Map.of(Binary.TRUE, VALUE, Binary.FALSE, Binary.TRUE), materialized());
        assertEquals(VALUE, store.load(1, Binary.TRUE));
        assertNull(store.load(1, deleted));
        assertEquals(Binary.TRUE, store.load(1, Binary.FALSE));
        journal = ((JournalPersistenceManager.JournalPersistentStore) store).getJournal();
        assertEquals(originalSize, journal.getFileInfo(first).getLiveBytes());
        assertEquals(newSize, journal.getFileInfo(second).getLiveBytes());

        // an activated extent must never reuse the index after a mutation
        store.erase(1, Binary.TRUE, null);
        assertEquals(Map.of(Binary.FALSE, Binary.TRUE), materialized());
        }

    @Test
    public void shouldNotResurrectAnObsoletePrefixRecord() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        var live = (JournalPersistenceManager.JournalPersistentStore) store;
        long offset = live.getJournal().getCurrentOffset();
        int file = live.getJournal().getCurrentFileId();
        manager.close(TEST_STORE_ID);
        // simulate a compacted tombstone with a surviving historical STORE
        CheckpointFile.write(dataDirectory().resolve("checkpoint.coh").toFile(), file, offset, new BinaryRadixTree());
        store = manager.open(TEST_STORE_ID, null);
        assertTrue(materialized().isEmpty());
        assertNull(store.load(1, Binary.TRUE));
        }

    @Test
    public void shouldRejectObsoleteCorruptionBeforePublishingAnyValue() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        store.store(1, Binary.TRUE, Binary.FALSE, null);
        manager.close(TEST_STORE_ID);
        var file = dataDirectory().resolve("journal-000001.coh");
        byte[] bytes = Files.readAllBytes(file);
        bytes[JournalEntry.computeValueOffset(Binary.TRUE.length())] ^= 1;
        Files.write(file, bytes);
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        }

    @Test
    public void shouldRejectCheckpointInTheMiddleOfARecord() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        int file = ((JournalPersistenceManager.JournalPersistentStore) store).getJournal().getCurrentFileId();
        manager.close(TEST_STORE_ID);
        var checkpoint = dataDirectory().resolve("checkpoint.coh");
        CheckpointFile.write(checkpoint.toFile(), file, 16L, new BinaryRadixTree());
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        }

    @Test
    public void shouldRejectCheckpointTicketForAnotherKey() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        var live = (JournalPersistenceManager.JournalPersistentStore) store;
        long ticket = live.getTree().get(Binary.TRUE);
        long offset = live.getJournal().getCurrentOffset();
        int file = live.getJournal().getCurrentFileId();
        manager.close(TEST_STORE_ID);
        var checkpoint = dataDirectory().resolve("checkpoint.coh");
        CheckpointFile.write(checkpoint.toFile(), file, offset, new Binary[]{Binary.FALSE}, new long[]{ticket}, 1);
        byte[] bytes = Files.readAllBytes(checkpoint);
        assertThrows(RuntimeException.class, () -> manager.open(TEST_STORE_ID, null));
        assertArrayEquals(bytes, Files.readAllBytes(checkpoint));
        }

    @Test
    public void shouldMoveAndDiscardUnopenedIndexes() throws Exception
        {
        store.store(1, Binary.TRUE, forStore(store, FRAME), null);
        reopen();
        store.moveExtent(1, 2);
        store.ensureExtent(1);
        assertNull(store.load(1, Binary.TRUE));
        assertEquals(VALUE, store.load(2, Binary.TRUE));
        reopen();
        store.deleteExtent(2);
        store.ensureExtent(2);
        assertNull(store.load(2, Binary.TRUE));
        }

    private Map<Binary, Binary> materialized()
        {
        Map<Binary, Binary> entries = new HashMap<>();
        assertTrue(JournalPersistenceManager.tryIterateRecoveryMaterialized(store,
                (id, key, value) -> entries.put(key.toBinary(), value.toBinary()) == null));
        return entries;
        }

    private Path dataDirectory()
        {
        return new File(active, TEST_STORE_ID).toPath().resolve("extents/0000000000000001");
        }


    private void reopen()
        {
        manager.close(TEST_STORE_ID);
        store = manager.open(TEST_STORE_ID, null);
        }

    private java.util.Properties metadata() throws Exception
        {
        return CachePersistenceHelper.readMetadata(new File(active, TEST_STORE_ID));
        }

    private void assertCopies(PersistentStore<ReadBuffer> source)
        {
        assertEquals(VALUE, source.load(1, Binary.TRUE));
        assertEquals(FRAME.binary(), source.load(1, Binary.FALSE));
        Map<Binary, Binary> logical = new HashMap<>();
        source.iterate((extent, key, value) -> logical.put(key.toBinary(), value.toBinary()) == null);
        assertEquals(Map.of(Binary.TRUE, VALUE, Binary.FALSE, FRAME.binary()), logical);

        Map<Binary, Boolean> kinds = new HashMap<>();
        var visitor = new JournalPersistenceManager.StoredVisitor()
            {
            public boolean visit(long extent, ReadBuffer key, ReadBuffer value)
                {
                assertEquals(FRAME.binary(), value);
                kinds.put(key.toBinary(), false);
                return true;
                }

            public boolean visitStored(long extent, Binary key, StoredValue value)
                {
                assertEquals(FRAME.binary(), value.binary());
                kinds.put(key, value.isCompressed());
                return true;
                }
            };
        source.iterate(visitor);
        assertEquals(Map.of(Binary.TRUE, true, Binary.FALSE, false), kinds);
        kinds.clear();
        assertTrue(JournalPersistenceManager.tryIterateRecoveryMaterialized(source, visitor));
        assertEquals(Map.of(Binary.TRUE, true, Binary.FALSE, false), kinds);
        }

    private File active;
    private JournalPersistenceManager manager;
    private PersistentStore<ReadBuffer> store;
    private static final Binary VALUE = ExternalizableHelper.decorate(new Binary(new byte[65536]),
            ExternalizableHelper.DECO_APP_1, Binary.TRUE);
    private static final StoredValue FRAME = ValueCompression.ENABLED.store(VALUE);
    }
