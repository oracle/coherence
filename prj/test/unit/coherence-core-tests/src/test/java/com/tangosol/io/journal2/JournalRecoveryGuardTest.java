/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.journal2;

import com.oracle.coherence.persistence.PersistentStoreInfo;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.SparseArray;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * Evidence, content, and wire controls for journal recovery refusal.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public class JournalRecoveryGuardTest
    {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test public void shouldRefuseDifferentMaximumCopies()
        {
        assertNotNull(reason(candidate("0-4-1-1", 1), candidate("0-4-2-2", 2)));
        }

    @Test public void shouldRefuseSameGuidDifferentPhysicalCopies()
        {
        assertNotNull(reason(candidate("0-4-1-1", 1), candidate("0-4-1-1", 2)));
        }

    @Test public void shouldAllowEquivalentMaximumCopies()
        {
        assertNull(reason(candidate("0-4-1-1", 1), candidate("0-4-2-2", 1)));
        }

    @Test public void shouldRetainOrdinaryVersionOrdering()
        {
        assertNull(reason(candidate("0-3-1-1", 1), candidate("0-4-2-2", 2)));
        }

    @Test public void shouldIgnoreLowerDivergentGenerations()
        {
        assertNull(JournalRecoveryGuard.refusal(Map.of(1, List.of(candidate("0-3-1-1", 1),
                candidate("0-3-2-1", 2)), 2, List.of(candidate("0-4-3-2", 3))), new int[]{1,2}, parts()));
        }

    @Test public void shouldRefuseCrossRoleDivergenceWithoutAnEqualVersionTie()
        {
        var primary = candidate("0-3-1-1", 2);
        var backup = new JournalRecoveryGuard.Candidate("0-4-2-2", true, candidate("0-4-2-2", 1).fingerprint());
        assertNotNull(reason(primary, backup));
        }

    @Test public void shouldAllowMatchingPrimaryAndBackupGenerations()
        {
        var primary = candidate("0-3-1-1", 2);
        var backup = new JournalRecoveryGuard.Candidate("0-4-2-2", true, primary.fingerprint());
        assertNull(reason(primary, backup));
        }

    @Test public void shouldIgnoreOlderPrimaryWhenComparingRoles()
        {
        var primary = candidate("0-3-1-1", 2);
        var backup = new JournalRecoveryGuard.Candidate("0-4-2-2", true, primary.fingerprint());
        assertNull(JournalRecoveryGuard.refusal(Map.of(1,
                List.of(candidate("0-2-1-1", 1), primary), 2, List.of(backup)), new int[]{1,2}, parts()));
        }

    @Test public void shouldRequireEveryStorageMemberEvidence()
        {
        assertNotNull(JournalRecoveryGuard.refusal(Map.of(1, List.of()), new int[]{1,2}, parts()));
        }

    @Test public void shouldAcceptCompleteEmptyInventories()
        {
        assertNull(JournalRecoveryGuard.refusal(Map.of(1, List.of(), 2, List.of()), new int[]{1,2}, parts()));
        }

    @Test public void shouldRefuseUnverifiableTie()
        {
        assertNotNull(reason(new JournalRecoveryGuard.Candidate("0-4-1-1", null), candidate("0-4-2-2", 1)));
        }

    @Test public void shouldLeaveSingleCorruptCandidateToNormalRecoveryFailureHandling()
        {
        assertNull(JournalRecoveryGuard.refusal(Map.of(1,
                List.of(new JournalRecoveryGuard.Candidate("0-4-1-1", null))), new int[]{1}, parts()));
        }

    @Test public void shouldIgnoreUnrequestedPartition()
        {
        assertNull(reason(candidate("1-4-1-1", 1), candidate("1-4-2-2", 2)));
        }

    @Test public void shouldRoundTripEvidence() throws Exception
        {
        var expected = List.of(candidate("0-4-1-1", 1), new JournalRecoveryGuard.Candidate("1-4-2-2", true, null));
        var buffer = new ByteArrayWriteBuffer(128);
        JournalRecoveryGuard.write(buffer.getBufferOutput(), expected);
        assertEquals(expected, JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        }

    @Test public void shouldDistinguishAbsentAndEmptyEvidence() throws Exception
        {
        var buffer = new ByteArrayWriteBuffer(32);
        assertNull(JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        JournalRecoveryGuard.write(buffer.getBufferOutput(), List.of());
        assertEquals(List.of(), JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        }

    @Test public void shouldRejectTruncatedEvidence() throws Exception
        {
        var buffer = new ByteArrayWriteBuffer(32);
        buffer.getBufferOutput().write(1);
        assertThrows(IOException.class, () -> JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        }

    @Test public void shouldRejectInvalidEvidenceCount() throws Exception
        {
        var buffer = new ByteArrayWriteBuffer(32);
        JournalRecoveryGuard.write(buffer.getBufferOutput(), List.of());
        buffer.getBufferOutput(5).writeInt(Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        }

    @Test public void shouldCanonicalizeCacheIdsOrderAndQuorum() throws Exception
        {
        assertEquals(fingerprint(create("a", 1, false, false, false)),
                fingerprint(create("b", 7, true, false, false)));
        }

    @Test public void shouldCanonicalizeLazilyAllocatedEmptyCaches() throws Exception
        {
        Binary empty = fingerprint(createEmpty("uninitialized", false, false));
        assertEquals(empty, fingerprint(createEmpty("named", true, false)));
        assertEquals(empty, fingerprint(createEmpty("allocated", true, true)));
        assertNotEquals(empty, fingerprint(create("populated", 1, false, false, false)));
        }

    @Test public void shouldDistinguishUpdates() throws Exception
        {
        assertNotEquals(fingerprint(create("a", 1, false, false, false)),
                fingerprint(create("b", 1, false, true, false)));
        }

    @Test public void shouldDistinguishDeletes() throws Exception
        {
        assertNotEquals(fingerprint(create("a", 1, false, false, false)),
                fingerprint(create("b", 1, false, false, true)));
        }

    @Test public void shouldMatchFullReplayAfterUpdatesAndDeletes() throws Exception
        {
        Path store = create("replay", 1, false, false, false);
        Path checkpoint = store.resolve("extents/0000000000000001/checkpoint.coh");
        byte[] oldCheckpoint = Files.readAllBytes(checkpoint);
        var manager = new JournalPersistenceManager(store.getParent().toFile(), null, "active");
        try
            {
            var opened = manager.open(store.getFileName().toString(), null);
            opened.store(1, new Binary(new byte[]{5}), text("updated"), null);
            opened.erase(1, new Binary(new byte[]{6}), null);
            opened.store(1, new Binary(new byte[]{7}), text("intermediate"), null);
            opened.store(1, new Binary(new byte[]{7}), Binary.EMPTY, null);
            manager.close(store.getFileName().toString());
            }
        finally {manager.release();}
        Binary expected = fingerprint(store);
        assertEquals(collect(store).getFirst(), stored(store));

        // exercise both a checkpoint plus a replay tail and a complete journal replay
        Files.write(checkpoint, oldCheckpoint);
        assertEquals(expected, fingerprint(store));
        assertEquals(collect(store).getFirst(), stored(store));
        Map<Binary, Binary> eager = new java.util.HashMap<>();
        Map<Binary, Binary> streamed = new java.util.HashMap<>();
        JournalRecovery.iterateRecoveredEntries(checkpoint.getParent().toFile(), 1,
                (key, value) -> {eager.put(key, value); return true;});
        JournalRecovery.iterateRecoveredEntries(checkpoint.getParent().toFile(), 1, false,
                (key, value) -> {streamed.put(key, value); return true;});
        assertEquals(eager, streamed);
        assertEquals(text("updated"), streamed.get(new Binary(new byte[]{5})));
        assertFalse(streamed.containsKey(new Binary(new byte[]{6})));
        assertEquals(Binary.EMPTY, streamed.get(new Binary(new byte[]{7})));

        try (var files = Files.walk(store))
            {
            for (Path file : files.filter(p -> p.getFileName().toString().equals("checkpoint.coh")).toList())
                Files.delete(file);
            }
        assertEquals(expected, fingerprint(store));
        assertEquals(collect(store).getFirst(), stored(store));
        }

    @Test public void shouldIgnoreFilesystemClockAndMtime() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Binary before = fingerprint(store);
        try (var files = Files.walk(store))
            {
            for (Path file : files.filter(Files::isRegularFile).toList())
                Files.setLastModifiedTime(file, FileTime.fromMillis(1));
            }
        assertEquals(before, fingerprint(store));
        }

    @Test public void shouldRejectCorruptStoreRecord() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Path extent = store.resolve("extents/0000000000000001");
        int fileId = JournalUtils.discoverFileIds(extent.toFile()).getFirst();
        Path file = JournalUtils.toJournalFile(extent.toFile(), fileId).toPath();
        byte[] bytes = Files.readAllBytes(file);
        bytes[JournalEntry.computeValueOffset(1)] ^= 1;
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> fingerprint(store));
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertTrue(collect(store).isEmpty());
        }

    @Test public void shouldExcludeMissingDataExtentOnlyWithWorkerRejection() throws Exception
        {
        Path store = create("missing-data", 1, false, false, false);
        assertMissingExtentRejected(store, 1);
        }

    @Test public void shouldExcludeMissingMetadataExtentOnlyWithWorkerRejection() throws Exception
        {
        Path store = create("missing-metadata-extent", 1, false, false, false);
        assertMissingExtentRejected(store, 0);
        }

    @Test public void shouldRetainUnreadableExtentAsUnknown() throws Exception
        {
        Path store = create("unreadable-extent", 1, false, false, false);
        Path extent = store.resolve("extents/0000000000000001");
        Files.move(extent, store.getParent().resolve("saved-extent"));
        Files.write(extent, new byte[]{1});
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertNull(collect(store).getFirst().fingerprint());
        }

    private void assertMissingExtentRejected(Path store, long id) throws Exception
        {
        Path extent = store.resolve("extents/" + String.format("%016d", id));
        Files.move(extent, store.getParent().resolve("saved-extent"));
        byte[] table = Files.readAllBytes(store.resolve("extents.coh"));
        assertThrows(IOException.class, () -> fingerprint(store));
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertTrue(collect(store).isEmpty());
        assertFalse(Files.exists(extent));
        assertArrayEquals(table, Files.readAllBytes(store.resolve("extents.coh")));
        }

    @Test public void shouldExcludeUnsealedSourceOnlyWithWorkerRejection() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        var manager = new JournalPersistenceManager(store.getParent().toFile(), null, "active");
        try
            {
            CachePersistenceHelper.unsealForActiveRecovery(manager.open(store.getFileName().toString(), null));
            }
        finally {manager.release();}
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertTrue(collect(store).isEmpty());
        }

    @Test public void shouldValidateCompleteSourceWithoutChangingFiles() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Map<Path, byte[]> before = new java.util.HashMap<>();
        try (var files = Files.walk(store))
            {
            for (Path file : files.filter(Files::isRegularFile).toList())
                before.put(file, Files.readAllBytes(file));
            }
        JournalRecoveryGuard.validateRecoverySource(store, () -> {});
        for (var entry : before.entrySet())
            assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
        assertNotNull(collect(store).getFirst().fingerprint());
        }

    @Test public void shouldReadQuorumWithPartitionCountValidation() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        assertEquals(text("a"), JournalRecoveryGuard.readQuorum(store, 2));
        assertThrows(IOException.class, () -> JournalRecoveryGuard.readQuorum(store, 3));
        }

    @Test public void shouldLeaveNegativeExtentCountToNormalOpenFailure() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Files.write(store.resolve("extents.coh"), new byte[]{-1,-1,-1,-1});
        assertTrue(collect(store).isEmpty());
        }

    @Test public void shouldLeaveTruncatedExtentTableToNormalOpenFailure() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Files.write(store.resolve("extents.coh"), new byte[]{0});
        assertTrue(collect(store).isEmpty());
        var manager = new JournalPersistenceManager(store.getParent().toFile(), null, "active");
        try { assertThrows(RuntimeException.class, () -> manager.open(store.getFileName().toString(), null)); }
        finally { manager.release(); }
        }

    @Test public void shouldLeaveTruncatedIdentifierListToNormalOpenFailure() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Files.write(store.resolve("extents.coh"), new byte[]{0,0,0,2,0,0,0,0,0,0,0,0});
        assertTrue(collect(store).isEmpty());
        }

    @Test public void shouldNotTreatMissingExtentTableAsProvenUnreadable() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Files.delete(store.resolve("extents.coh"));
        assertNull(collect(store).getFirst().fingerprint());
        }

    @Test public void shouldExcludeMissingMetadataOnlyWithWorkerRejection() throws Exception
        {
        Path store = create("a", 1, false, false, false);
        Files.delete(store.resolve("meta.properties"));
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertTrue(collect(store).isEmpty());
        assertFalse(Files.exists(store.resolve("meta.properties")));
        }

    @Test public void shouldRecoverFromBackupDespiteUnpublishedPrimary() throws Exception
        {
        Path backup = create("backup", 1, false, false, false);
        Path primary = Files.createDirectory(folder.newFolder("primary").toPath().resolve("0-4-1-1"));
        Path temporary = primary.resolve("meta.properties123.tmp");
        byte[] metadata = Files.readAllBytes(backup.resolve("meta.properties"));
        Files.write(temporary, metadata);
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(primary, () -> {}));
        List<JournalRecoveryGuard.Candidate> candidates = JournalRecoveryGuard.collect(backup.getParent().toFile(),
                new PersistentStoreInfo[]{new PersistentStoreInfo("0-4-1-1", false)}, parts(), true, () -> {});
        assertEquals(1, candidates.size());
        assertNotNull(candidates.getFirst().fingerprint());
        assertTrue(collect(primary).isEmpty());
        assertNull(JournalRecoveryGuard.refusal(Map.of(1, collect(primary), 2, candidates), new int[]{1,2}, parts()));
        assertArrayEquals(metadata, Files.readAllBytes(temporary));
        try (var files = Files.list(primary))
            {
            assertEquals(List.of(temporary), files.toList());
            }
        }

    @Test public void shouldRetainUnreadableMetadataAsUnknown() throws Exception
        {
        Path store = create("unreadable-metadata", 1, false, false, false);
        Files.delete(store.resolve("meta.properties"));
        Files.createDirectory(store.resolve("meta.properties"));
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertNull(collect(store).getFirst().fingerprint());
        }

    @Test public void shouldRetainUnsupportedFormatAsUnknown() throws Exception
        {
        Path store = create("unsupported-format", 1, false, false, false);
        Files.writeString(store.resolve("meta.properties"), "storage.format=FUTURE\n");
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertNull(collect(store).getFirst().fingerprint());
        }

    @Test public void shouldAllowPrimaryAuthoritativeRegistrations() throws Exception
        {
        Path primary = create("primary-index", 1, false, false, false);
        Path backup = create("backup-index", 9, false, false, false);
        metadata(primary, store -> CachePersistenceHelper.registerIndex(store, 1, text("extractor"), text("comparator"), null));
        var p = JournalRecoveryGuard.fingerprints(primary, () -> {});
        var b = JournalRecoveryGuard.fingerprints(backup, () -> {});
        assertEquals(p.replicated(), b.replicated());
        assertNotEquals(p.registrations(), b.registrations());
        assertNull(reason(new JournalRecoveryGuard.Candidate("0-1-a-1", false, p.replicated(), p.registrations()),
                new JournalRecoveryGuard.Candidate("0-2-b-2", true, b.replicated(), b.registrations())));
        // an empty primary registration set is authoritative too; do not resurrect removed indexes
        assertNull(reason(new JournalRecoveryGuard.Candidate("0-3-a-1", false, b.replicated(), b.registrations()),
                new JournalRecoveryGuard.Candidate("0-4-b-2", true, p.replicated(), p.registrations())));
        assertNotNull(reason(new JournalRecoveryGuard.Candidate("0-4-a-1", false, p.replicated(), p.registrations()),
                new JournalRecoveryGuard.Candidate("0-4-b-2", false, b.replicated(), b.registrations())));
        assertNotNull(reason(new JournalRecoveryGuard.Candidate("0-4-a-1", true, p.replicated(), p.registrations()),
                new JournalRecoveryGuard.Candidate("0-4-b-2", true, b.replicated(), b.registrations())));
        }

    @Test public void shouldCanonicalizeAllRegistrationCacheIds() throws Exception
        {
        Path first = create("metadata-one", 1, false, false, false);
        Path second = create("metadata-two", 9, true, false, false);
        for (int i = 0; i < 2; i++)
            {
            long id = i == 0 ? 1 : 9;
            metadata(i == 0 ? first : second, store ->
                {
                CachePersistenceHelper.registerListener(store, id, text("key"), 100, false, null);
                CachePersistenceHelper.registerLock(store, id, text("key"), 100, 200, null);
                CachePersistenceHelper.registerIndex(store, id, text("extractor"), text("comparator"), null);
                CachePersistenceHelper.registerTrigger(store, id, text("trigger"), null);
                CachePersistenceHelper.registerContinuousAggregation(store, id, 1, text("definition"), null);
                });
            }
        assertEquals(fingerprint(first), fingerprint(second));
        metadata(second, store -> CachePersistenceHelper.registerListener(store, 9, text("key"), 100, true, null));
        assertNotEquals(JournalRecoveryGuard.fingerprints(first, () -> {}).replicated(),
                JournalRecoveryGuard.fingerprints(second, () -> {}).replicated());
        }

    @Test public void shouldRetainLocksAndPartitionStateInAgreement() throws Exception
        {
        Path first = create("state-one", 1, false, false, false);
        Path second = create("state-two", 1, false, false, false);
        metadata(first, store -> CachePersistenceHelper.registerLock(store, 1, text("key"), 100, 200, null));
        assertNotEquals(JournalRecoveryGuard.fingerprints(first, () -> {}).replicated(),
                JournalRecoveryGuard.fingerprints(second, () -> {}).replicated());
        metadata(second, store -> CachePersistenceHelper.registerLock(store, 1, text("key"), 100, 200, null));
        assertEquals(fingerprint(first), fingerprint(second));
        metadata(first, store -> CachePersistenceHelper.registerContinuousAggregationState(
                store, 1, 1, 0, 1, 1, text("definition"), text("state"), null));
        assertNotEquals(JournalRecoveryGuard.fingerprints(first, () -> {}).replicated(),
                JournalRecoveryGuard.fingerprints(second, () -> {}).replicated());
        }

    @Test public void shouldRoundTripDistinctRegistrationEvidence() throws Exception
        {
        var expected = List.of(new JournalRecoveryGuard.Candidate("0-1-a-1", false,
                candidate("0-1-a-1", 1).fingerprint(), candidate("0-1-a-1", 2).fingerprint()));
        var buffer = new ByteArrayWriteBuffer(128);
        JournalRecoveryGuard.write(buffer.getBufferOutput(), expected);
        assertEquals(expected, JournalRecoveryGuard.read(buffer.getReadBuffer().getBufferInput()));
        var truncated = buffer.getReadBuffer().getReadBuffer(0, buffer.length() - 1);
        assertThrows(IOException.class, () -> JournalRecoveryGuard.read(truncated.getBufferInput()));
        }

    @Test public void shouldIgnoreUnresolvableRegistrationKeysAfterExtentMove() throws Exception
        {
        Path recovered = create("moved-index", 1, false, false, false);
        metadata(recovered, store ->
            {
            CachePersistenceHelper.registerIndex(store, 1, text("extractor"), text("comparator"), null);
            CachePersistenceHelper.moveExtents(store, 1, 9);
            var names = new SparseArray<String>();
            names.set(9, "cache");
            CachePersistenceHelper.storeCacheNames(store, names);
            CachePersistenceHelper.registerIndex(store, 9, text("extractor"), text("comparator"), null);
            });
        Path fresh = create("fresh-index", 9, false, false, false);
        metadata(fresh, store -> CachePersistenceHelper.registerIndex(store, 9, text("extractor"), text("comparator"), null));
        assertEquals(fingerprint(fresh), fingerprint(recovered));
        metadata(recovered, store -> CachePersistenceHelper.unregisterIndex(store, 9, text("extractor"), null));
        metadata(fresh, store -> CachePersistenceHelper.unregisterIndex(store, 9, text("extractor"), null));
        assertEquals("an obsolete key must not resurrect the removed registration",
                fingerprint(fresh), fingerprint(recovered));
        }

    private void metadata(Path path, java.util.function.Consumer<com.oracle.coherence.persistence.PersistentStore> action) throws IOException
        {
        var manager = new JournalPersistenceManager(path.getParent().toFile(), null, "active");
        try
            {
            var store = manager.open(path.getFileName().toString(), null);
            action.accept(store);
            manager.close(store.getId());
            }
        finally
            {
            manager.release();
            }
        }

    @Test
    public void shouldCompareTypedValuesAndFallBackToLogicalAgreement() throws Exception
        {
        Path first = createCopy("first", true, 0);
        Path same = createCopy("same", true, 0);
        Path different = createCopy("different", true, 1);
        Path raw = createCopy("raw-equivalent", false, 0);
        assertNull(reason(stored(first), stored(same)));
        assertNotNull(reason(stored(first), stored(different)));
        assertNotNull(reason(collect(first).getFirst(), collect(different).getFirst()));

        // A raw copy of the logical payload must agree on the second round.
        assertNotNull(reason(stored(first), stored(raw)));
        assertNull(reason(collect(first).getFirst(), collect(raw).getFirst()));
        // A retry explicitly names the disputed partition. Other partitions
        // must continue comparing stored representations.
        var stores = new PersistentStoreInfo[]{new PersistentStoreInfo(first.getFileName().toString(), false)};
        assertEquals(collect(raw), JournalRecoveryGuard.collect(first.getParent().toFile(),
                stores, parts(), false, () -> {}, parts()));
        assertEquals(storedCandidates(first), JournalRecoveryGuard.collect(first.getParent().toFile(),
                stores, parts(), false, () -> {}, new PartitionSet(2, 1)));

        // The identical bytes tagged as ordinary user data must never agree.
        Path lookalike = createEmpty("frame-as-data", true, true);
        Binary frame = ValueCompression.ENABLED.store(new Binary(new byte[8192])).binary();
        metadata(lookalike, store -> store.store(1, text("key"), frame, null));
        assertNotNull(reason(stored(first), stored(lookalike)));
        assertNotNull(reason(collect(first).getFirst(), collect(lookalike).getFirst()));
        }

    @Test
    public void shouldLimitLogicalRetryToDisputedLiveGenerations()
        {
        var first = List.of(candidate("0-2-1-1", 1), candidate("1-4-1-1", 1), candidate("2-1-1-1", 1));
        var second = List.of(candidate("0-2-2-2", 2), candidate("1-4-2-2", 1), candidate("2-2-2-2", 2));
        var requested = new PartitionSet(3, 0, 1, 2);
        var inventory = Map.of(1, first, 2, second);
        assertEquals(new PartitionSet(3, 0), JournalRecoveryGuard.logicalComparisons(
                inventory, new int[]{1, 2}, requested));
        assertNotNull(JournalRecoveryGuard.refusal(inventory, new int[]{1, 2}, requested));
        assertNotNull(JournalRecoveryGuard.refusal(inventory, new int[]{1, 2, 3}, requested));
        }

    @Test
    public void shouldRejectDamagedSupersededFrameDuringStoredComparison() throws Exception
        {
        Path store = createCopy("old-frame", true, 0);
        Path extent = store.resolve("extents/0000000000000001");
        Path file = JournalUtils.toJournalFile(extent.toFile(), JournalUtils.discoverFileIds(extent.toFile()).getFirst()).toPath();
        metadata(store, opened -> opened.store(1, text("key"), text("new"), null));
        assertNotNull(stored(store).fingerprint());
        byte[] image = Files.readAllBytes(file);
        image[JournalEntry.computeValueOffset(text("key").length())] ^= 1;
        Files.write(file, image);
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(store, () -> {}));
        assertTrue(storedCandidates(store).isEmpty());
        }

    @Test
    public void shouldRecheckEachInventoryEvenWhenSizeAndTimestampMatch() throws Exception
        {
        Path first = createCopy("prior", true, 1);
        Path next = createCopy("next", true, 2);
        var prior = stored(first);
        Path file = first.resolve("extents/0000000000000001/journal-000001.coh");
        Path replacement = next.resolve(first.relativize(file));
        FileTime time = Files.getLastModifiedTime(file);
        assertEquals(Files.size(file), Files.size(replacement));
        Files.write(file, Files.readAllBytes(replacement));
        Files.setLastModifiedTime(file, time);
        assertEquals(stored(next), stored(first));
        assertNotEquals(prior, stored(first));
        }

    private JournalRecoveryGuard.Candidate stored(Path store)
        {
        var candidate = storedCandidates(store).getFirst();
        assertNotNull(candidate.fingerprint());
        return candidate;
        }

    private List<JournalRecoveryGuard.Candidate> storedCandidates(Path store)
        {
        return JournalRecoveryGuard.collect(store.getParent().toFile(), new PersistentStoreInfo[]{
                new PersistentStoreInfo(store.getFileName().toString(), false)}, parts(), false, () -> {},
                new PartitionSet(2));
        }

    private List<JournalRecoveryGuard.Candidate> collect(Path store)
        {
        return JournalRecoveryGuard.collect(store.getParent().toFile(), new PersistentStoreInfo[]{
                new PersistentStoreInfo(store.getFileName().toString(), false)}, parts(), false, () -> {});
        }

    private Path create(String name, long extent, boolean reverse, boolean changed, boolean deleted) throws Exception
        {
        Path root = folder.newFolder(name).toPath();
        var manager = new JournalPersistenceManager(root.toFile(), null, "active");
        String guid = "0-4-1-1";
        try
            {
            var store = manager.open(guid, null);
            store.ensureExtent(0);
            store.store(0, text("SEAL"), text("SEAL"), null);
            store.store(0, text("PARTITION_COUNT"), ExternalizableHelper.toBinary(2), null);
            store.store(0, text("SERVICE_VERSION"), ExternalizableHelper.toBinary("" + CachePersistenceHelper.PERSISTENCE_VERSION), null);
            store.store(0, text("QUORUM"), text(name), null);
            var names = new SparseArray<String>();
            names.set(extent, "cache");
            CachePersistenceHelper.storeCacheNames(store, names);
            store.ensureExtent(extent);
            for (int i = 0; i < 10; i++)
                {
                int key = reverse ? 9-i : i;
                store.store(extent, new Binary(new byte[]{(byte) key}),
                        new Binary(new byte[]{(byte) (changed && key == 5 ? 89 : 55)}), null);
                }
            if (deleted) store.erase(extent, new Binary(new byte[]{5}), null);
            manager.close(guid);
            }
        finally { manager.release(); }
        return root.resolve(guid);
        }

    @Test
    public void shouldCompareLogicalContentsAcrossRawAndCompressedCopies() throws Exception
        {
        Path raw = createCopy("raw", false, 0);
        Path compressed = createCopy("compressed", true, 0);
        Path changed = createCopy("changed", true, 1);

        JournalRecoveryGuard.validateRecoverySource(compressed, () -> {});
        assertEquals(fingerprint(raw), fingerprint(compressed));
        assertNotEquals(fingerprint(raw), fingerprint(changed));

        Files.writeString(compressed.resolve("meta.properties"), "\njournal.value.codec=unknown\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> fingerprint(compressed));
        assertNull(storedCandidates(compressed).getFirst().fingerprint());
        assertThrows(IOException.class, () -> JournalRecoveryGuard.validateRecoverySource(compressed, () -> {}));
        }

    private Path createCopy(String name, boolean compressed, int marker) throws Exception
        {
        Path path = createEmpty(name, true, true);
        var manager = new JournalPersistenceManager(path.getParent().toFile(), null, "active");
        try
            {
            String guid = path.getFileName().toString();
            var store = manager.open(guid, null);
            byte[] bytes = new byte[8192];
            bytes[0] = (byte) marker;
            Binary raw = new Binary(bytes);
            var stored = ValueCompression.ENABLED.store(raw);
            assertTrue(stored.isCompressed());
            store.store(1, text("key"), compressed ? JournalPersistenceManager.forStore(store, stored) : raw, null);
            manager.close(guid);
            }
        finally
            {
            manager.release();
            }
        return path;
        }

    private Path createEmpty(String name, boolean named, boolean allocated) throws Exception
        {
        Path root = folder.newFolder(name).toPath();
        var manager = new JournalPersistenceManager(root.toFile(), null, "active");
        String guid = "0-4-1-1";
        try
            {
            var store = manager.open(guid, null);
            store.ensureExtent(0);
            store.store(0, text("SEAL"), text("SEAL"), null);
            store.store(0, text("PARTITION_COUNT"), ExternalizableHelper.toBinary(2), null);
            store.store(0, text("SERVICE_VERSION"),
                    ExternalizableHelper.toBinary("" + CachePersistenceHelper.PERSISTENCE_VERSION), null);
            if (named)
                {
                var names = new SparseArray<String>();
                names.set(1, "cache");
                CachePersistenceHelper.storeCacheNames(store, names);
                }
            if (allocated)
                store.ensureExtent(1);
            manager.close(guid);
            }
        finally { manager.release(); }
        return root.resolve(guid);
        }

    private static Binary fingerprint(Path store) throws IOException
        {
        return JournalRecoveryGuard.fingerprint(store, () -> {});
        }

    private static Binary text(String value)
        {
        return new Binary(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }

    private static JournalRecoveryGuard.Candidate candidate(String guid, int value)
        {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) value);
        return new JournalRecoveryGuard.Candidate(guid, new Binary(bytes));
        }

    private static PartitionSet parts()
        {
        var parts = new PartitionSet(2);
        parts.add(0);
        return parts;
        }

    private static String reason(JournalRecoveryGuard.Candidate a, JournalRecoveryGuard.Candidate b)
        {
        return JournalRecoveryGuard.refusal(Map.of(1, List.of(a), 2, List.of(b)), new int[]{1,2}, parts());
        }
    }
