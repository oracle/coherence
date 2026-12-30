/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.tangosol.persistence.CachePersistenceHelper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * Reader-fence publication without directory handles on Windows.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class JournalFormatTest
    {
    @Test
    public void shouldAppendFenceWithoutReplacingExistingMetadata() throws Exception
        {
        Path store = createStore();
        Path file = store.resolve(CachePersistenceHelper.META_FILENAME);
        byte[] original = Files.readAllBytes(file);
        Object key = Files.readAttributes(file, BasicFileAttributes.class).fileKey();
        var metadata = CachePersistenceHelper.readMetadata(store.toFile());
        JournalFormat.setReaderRequirements(metadata);
        JournalFormat.appendRequirements(file, metadata);

        assertEquals(key, Files.readAttributes(file, BasicFileAttributes.class).fileKey());
        assertArrayEquals(original, Arrays.copyOf(Files.readAllBytes(file), original.length));
        var published = CachePersistenceHelper.readMetadata(store.toFile());
        assertEquals(metadata, published);
        assertTrue(JournalFormat.supports(published));
        assertTrue(JournalFormat.requiresCodec(published));
        assertFalse(CachePersistenceHelper.isMetadataCompatible(published, 0, "JOURNAL", 0));
        }

    @Test
    public void shouldNotCreateMissingMetadata() throws Exception
        {
        Path store = createStore();
        Path file = store.resolve(CachePersistenceHelper.META_FILENAME);
        var metadata = CachePersistenceHelper.readMetadata(store.toFile());
        JournalFormat.setReaderRequirements(metadata);
        Files.delete(file);
        assertThrows(IOException.class, () -> JournalFormat.appendRequirements(file, metadata));
        assertFalse(Files.exists(file));
        }

    @Test
    public void shouldRejectOldReadersWheneverAppendedVersionIsVisible() throws Exception
        {
        Path store = createStore();
        Path file = store.resolve(CachePersistenceHelper.META_FILENAME);
        byte[] original = Files.readAllBytes(file);
        var metadata = CachePersistenceHelper.readMetadata(store.toFile());
        JournalFormat.setReaderRequirements(metadata);
        JournalFormat.appendRequirements(file, metadata);
        byte[] complete = Files.readAllBytes(file);
        for (int length = original.length; length <= complete.length; length++)
            {
            Files.write(file, Arrays.copyOf(complete, length));
            var partial = CachePersistenceHelper.readMetadata(store.toFile());
            if (JournalFormat.requiresCodec(partial))
                {
                assertFalse("older reader accepted prefix " + length,
                        CachePersistenceHelper.isMetadataCompatible(partial, 0, "JOURNAL", 0));
                }
            // A partial duplicate key can add an unknown property. It does not
            // weaken the version fence, and no framed append is admitted until
            // the full synchronous publication and force have both completed.
            }
        }

    @Test
    public void shouldNotAppendJournalRecordsAfterMetadataForceFailure() throws Exception
        {
        Path root = folder.newFolder().toPath();
        Path agent = JournalCrashTest.createAgent(root);
        Path log = root.resolve("child.log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString(),
                "-Xmx192m", "-javaagent:" + agent, "-Dtest.journal.windows.metadata=true",
                "-cp", classpath, JournalCrashProcess.class.getName(), root.toString(),
                "first-force-failure", "metadata-append-force-error", "none", "false")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try
            {
            assertTrue("child timeout: " + log, process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(Files.readString(log), 0, process.exitValue());
            assertEquals("force-error\nforce-error\n", Files.readString(root.resolve("hit")));
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                assertTrue(process.waitFor(30, TimeUnit.SECONDS));
                }
            }
        }

    private Path createStore() throws IOException
        {
        Path root = folder.newFolder().toPath();
        var manager = new JournalPersistenceManager(root.toFile(), null, null);
        try
            {
            manager.open(JournalCrashProcess.STORE, null);
            }
        finally
            {
            manager.release();
            }
        return root.resolve(JournalCrashProcess.STORE);
        }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();
    }
