/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.tangosol.persistence.journal.JournalPersistenceManager.forStore;
import static org.junit.Assert.*;

/**
 * Verify offline recovery across a change of journal reader.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class JournalDowngradeTest
    {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void shouldExportCheckpointAndReplay() throws Exception
        {
        checkExport(true);
        }

    @Test
    public void shouldExportWithoutCheckpoints() throws Exception
        {
        checkExport(false);
        }

    @Test
    public void shouldAcceptMetadataAloneOnlyForUnusedRawStores() throws Exception
        {
        Path source = folder.newFolder().toPath();
        Path output = source.resolveSibling("legacy");
        var manager = new JournalPersistenceManager(source.toFile(), null, null);
        manager.open(ID, null);
        manager.release();

        Path store = source.resolve(ID);
        Files.deleteIfExists(store.resolve("extents.coh"));
        assertEquals(1, JournalDowngrade.rewrite(source, output));
        var legacy = new JournalPersistenceManager(output.toFile(), null, null);
        try
            {
            assertEquals(0, legacy.open(ID, null).extents().length);
            }
        finally
            {
            legacy.release();
            }

        Path rejected = source.resolveSibling("rejected");
        Files.createDirectory(store.resolve("extents"));
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, rejected));
        Files.delete(store.resolve("extents"));
        JournalFormat.enable(store.toFile());
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, rejected));
        assertFalse(Files.exists(rejected));
        }

    private void checkExport(boolean checkpoint) throws Exception
        {
        Path source = folder.newFolder().toPath();
        Path output = source.resolveSibling("legacy");
        var manager = new JournalPersistenceManager(source.toFile(), null, null);
        var store   = manager.open(ID, null);
        var value   = ValueCompression.ENABLED.store(ExternalizableHelper.decorate(
                new Binary(new byte[8192]), ExternalizableHelper.DECO_APP_1, Binary.TRUE))
                .withExpiry(2_000_000_000_123L);
        assertTrue(value.isCompressed());
        Binary deleted = new Binary(new byte[]{3});
        store.ensureExtent(0);
        store.ensureExtent(1);
        store.ensureExtent(-1);
        store.ensureExtent(7);
        store.store(0, Binary.TRUE, Binary.FALSE, null);
        store.store(-1, Binary.FALSE, Binary.TRUE, null);
        store.store(1, Binary.TRUE, forStore(store, value), null);
        store.store(1, Binary.FALSE, forStore(store, value), null);
        store.store(1, deleted, forStore(store, value), null);
        manager.close(ID);
        Path file = JournalPersistenceManager.extentDirectory(source.resolve(ID).toFile(), 1)
                .toPath().resolve("checkpoint.coh");
        byte[] prefix = Files.readAllBytes(file);
        store = manager.open(ID, null);
        // Raw user bytes can themselves be a valid frame.
        store.store(1, Binary.FALSE, value.binary(), null);
        store.erase(1, deleted, null);
        manager.release();
        if (checkpoint)
            {
            Files.write(file, prefix);
            }
        else
            {
            Files.delete(file);
            }
        var before = contents(source);
        var meta   = CachePersistenceHelper.readMetadata(source.resolve(ID).toFile());
        assertFalse(CachePersistenceHelper.isMetadataCompatible(meta, 0, "JOURNAL", 0));
        assertEquals(1, JournalDowngrade.rewrite(source, output));
        assertEquals(before, contents(source));
        var legacy = CachePersistenceHelper.readMetadata(output.resolve(ID).toFile());
        assertTrue(CachePersistenceHelper.isMetadataCompatible(legacy, 0, "JOURNAL", 0));
        assertFalse(JournalPersistenceManager.checkReaderRequirements(legacy));

        var target = new JournalPersistenceManager(output.toFile(), null, null);
        try
            {
            var copy = target.open(ID, null);
            assertEquals(4, copy.extents().length);
            assertEquals(Binary.FALSE, copy.load(0, Binary.TRUE));
            assertEquals(Binary.TRUE, copy.load(-1, Binary.FALSE));
            assertEquals(value.logical(), copy.load(1, Binary.TRUE));
            assertEquals(value.binary(), copy.load(1, Binary.FALSE));
            assertNull(copy.load(1, deleted));
            assertNull(copy.load(7, Binary.TRUE));
            }
        finally
            {
            target.release();
            }
        }

    @Test
    public void shouldRejectLiveStoresAndUnsafeDestinations() throws Exception
        {
        Path source = folder.newFolder().toPath();
        Path output = source.resolveSibling("legacy");
        var manager = new JournalPersistenceManager(source.toFile(), null, null);
        try
            {
            manager.open(ID, null).ensureExtent(1);
            assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, output));
            assertFalse(Files.exists(output));
            }
        finally
            {
            manager.release();
            }
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, source));
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, source.resolve("new")));
        Files.createDirectory(output);
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, output));
        assertTrue(Files.isDirectory(output));
        }

    @Test
    public void shouldExcludeManagersUntilExportReleasesItsLock() throws Exception
        {
        Path source = folder.newFolder().toPath();
        Path target = source.resolveSibling("legacy");
        var first = new JournalPersistenceManager(source.toFile(), null, null);
        var second = new JournalPersistenceManager(source.toFile(), null, null);
        first.open(ID, null).ensureExtent(1);
        first.release();
        try
            {
            assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, target));
            }
        finally
            {
            second.release();
            }
        try (var ignored = JournalDirectoryLock.acquire(source, true))
            {
            assertThrows(IOException.class, () -> new JournalPersistenceManager(source.toFile(), null, null));
            }
        assertEquals(1, JournalDowngrade.rewrite(source, target));
        }

    @Test
    public void shouldNeverPublishPartialInventory() throws Exception
        {
        Path source = folder.newFolder().toPath();
        Path output = source.resolveSibling("legacy");
        var manager = new JournalPersistenceManager(source.toFile(), null, null);
        var raw = manager.open(ID, null);
        raw.ensureExtent(1);
        raw.store(1, Binary.TRUE, Binary.FALSE, null);
        String second = "2-1-abcdef-1";
        var store = manager.open(second, null);
        store.ensureExtent(1);
        store.store(1, Binary.TRUE, forStore(store, ValueCompression.ENABLED.store(new Binary(new byte[4096]))), null);
        manager.release();
        var dir = source.resolve(second);
        var manifest = dir.resolve("extents.coh");
        byte[] bytes = Files.readAllBytes(manifest);
        Files.write(manifest, new byte[]{0, 0, 0, 0});
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, output));
        assertFalse(Files.exists(output));
        Files.write(manifest, bytes);
        Path data = JournalPersistenceManager.extentDirectory(dir.toFile(), 1).toPath().resolve("journal-000001.coh");
        Files.write(data, new byte[]{1, 2, 3});
        var before = contents(source);
        assertThrows(IOException.class, () -> JournalDowngrade.rewrite(source, output));
        assertFalse(Files.exists(output));
        assertEquals(before, contents(source));
        }

    private Map<Path, Binary> contents(Path root) throws IOException
        {
        var files = new TreeMap<Path, Binary>();
        try (var paths = Files.walk(root))
            {
            for (Path path : paths.filter(Files::isRegularFile).toList())
                {
                files.put(path, new Binary(Files.readAllBytes(path)));
                }
            }
        return files;
        }

    private static final String ID = "1-1-abcdef-1";
    }
