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
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.Binary;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static com.tangosol.persistence.journal.JournalCrashProcess.*;
import static org.junit.Assert.*;

/**
 * Deterministic process interruption at journal I/O boundaries, with the real
 * writer and recovery implementation. Incomplete records remain invalid and
 * unchanged; an independent intact copy remains recoverable. These tests do not
 * simulate lost filesystem caches or power failure.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class JournalCrashTest
    {
    public JournalCrashTest(String operation, String point, String cut, boolean checkpoint)
        {
        f_operation = operation;
        f_point = point;
        f_cut = cut;
        f_checkpoint = checkpoint;
        }

    @Parameterized.Parameters(name = "{0}/{1}/{2}/checkpoint={3}")
    public static Collection<Object[]> cases()
        {
        var cases = new ArrayList<Object[]>();
        for (boolean checkpoint : new boolean[]{false, true})
            {
            if (!System.getProperty("os.name").startsWith("Windows"))
                for (String point : new String[]{"metadata-temporary-after", "metadata-sync-before", "metadata-sync-after",
                    "metadata-publish-before", "metadata-publish-after",
                    "metadata-directory-before", "metadata-directory-after"})
                {
                cases.add(new Object[]{"first", point, "none", checkpoint});
                }
            for (String point : new String[]{"metadata-append-open-before", "metadata-append-open-after",
                    "metadata-append-write-before", "metadata-append-write-after",
                    "metadata-append-force-before", "metadata-append-force-after", "metadata-append-close-after"})
                {
                cases.add(new Object[]{"first", point, "none", checkpoint});
                }
            for (String operation : new String[]{"first", "first-stream", "buffer", "stream", "rotated"})
                {
                for (String cut : new String[]{"length", "header", "value", "crc", "padding", "complete"})
                    {
                    cases.add(new Object[]{operation, "append-prefix", cut, checkpoint});
                    }
                cases.add(new Object[]{operation, "append-index-before", "none", checkpoint});
                cases.add(new Object[]{operation, "append-index-after", "none", checkpoint});
                }
            cases.add(new Object[]{"batch", "append-prefix", "batch", checkpoint});
            for (String point : new String[]{"rotate-before", "rotate-seal-after", "rotate-create-before", "rotate-create-after"})
                {
                cases.add(new Object[]{"rotate", point, "none", checkpoint});
                }
            for (String point : new String[]{"compaction-start-after", "compaction-copy-before", "compaction-copy-after",
                    "compaction-discard-before", "compaction-discard-after"})
                {
                cases.add(new Object[]{"compact", point, "none", checkpoint});
                }
            cases.add(new Object[]{"compact", "append-prefix", "value", checkpoint});
            for (String point : new String[]{"checkpoint-header-after", "checkpoint-sync-before", "checkpoint-sync-after",
                    "checkpoint-publish-before", "checkpoint-publish-after"})
                {
                cases.add(new Object[]{"checkpoint", point, "none", checkpoint});
                }
            }
        return cases;
        }

    @Test
    public void shouldPreserveRecoveryAtInterruptedPublication() throws Exception
        {
        Path root = folder.newFolder().toPath();
        Path agent = createAgent(root);
        Path log = root.resolve("child.log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString(),
                "-Xmx192m", "-javaagent:" + agent,
                "-Dtest.journal.windows.metadata=" + f_point.startsWith("metadata-append-"),
                "-Dcoherence.cluster=journal-crash-" + root.getFileName(),
                "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.wka=127.0.0.1",
                "-cp", classpath, JournalCrashProcess.class.getName(), root.toString(),
                f_operation, f_point, f_cut, Boolean.toString(f_checkpoint))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try
            {
            assertTrue("child timeout: " + log, process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(Files.readString(log), JournalCrashAgent.EXIT_CODE, process.exitValue());
            assertEquals(f_point + "\n", Files.readString(root.resolve("hit")));
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                assertTrue(process.waitFor(30, TimeUnit.SECONDS));
                }
            }

        Path active = root.resolve("active");
        boolean incomplete = f_point.equals("append-prefix") && !f_cut.equals("complete");
        boolean first = f_operation.startsWith("first");
        boolean published = !first || !(f_point.startsWith("metadata-temporary") || f_point.startsWith("metadata-sync") || f_point.equals("metadata-publish-before"));
        if (f_point.startsWith("metadata-append-"))
            {
            published = !(f_point.startsWith("metadata-append-open") || f_point.equals("metadata-append-write-before"));
            }
        assertEquals("reader metadata publication", published,
                JournalFormat.requiresCodec(CachePersistenceHelper.readMetadata(active.resolve(STORE).toFile())));
        Map<String, byte[]> before = contents(active);
        var manager = new JournalPersistenceManager(active.toFile(), null, null);
        try
            {
            if (incomplete)
                {
                assertThrows("a partial record must not silently discard data", RuntimeException.class,
                        () -> manager.open(STORE, null));
                assertContents(before, contents(active));
                }
            else
                {
                boolean changed = f_operation.equals("checkpoint") || f_point.startsWith("append-");
                var store = manager.open(STORE, null);
                verify(store, first, changed);
                // the next append and second restart must preserve the recovered prefix
                store.store(1, EXTRA, OLD, null);
                manager.close(STORE);
                store = manager.open(STORE, null);
                assertEquals(OLD, store.load(1, EXTRA));
                assertNull(store.load(1, ERASED));
                assertEquals(changed ? VALUE : OLD, store.load(1, CHANGE));
                }
            }
        finally
            {
            manager.release();
            }
        if (incomplete)
            {
            assertContents(before, contents(active));
            }

        // recovery from an independent, intact source must never edit the failed source
        Path backup = root.resolve("backup");
        Map<String, byte[]> backupBefore = contents(backup);
        Path working = root.resolve("backup-working");
        copy(backup, working);
        var source = new JournalPersistenceManager(working.toFile(), null, null);
        var target = new JournalPersistenceManager(root.resolve("promoted").toFile(), null, null);
        try
            {
            var store = source.open(STORE, null);
            verify(store, first, false);
            verify(target.open(STORE, store), first, false);
            target.close(STORE);
            verify(target.open(STORE, null), first, false);
            }
        finally
            {
            target.release();
            source.release();
            }
        assertContents(backupBefore, contents(backup));
        if (incomplete)
            {
            assertContents(before, contents(active));
            }
        }

    private static void verify(PersistentStore<ReadBuffer> store, boolean first, boolean changed)
        {
        StoredValue frame = ValueCompression.ENABLED.store(VALUE);
        Map<Binary, StoredValue> actual = new HashMap<>();
        var visitor = new JournalPersistenceManager.StoredVisitor()
            {
            public boolean visit(long extent, ReadBuffer key, ReadBuffer value)
                {
                throw new AssertionError("logical fallback");
                }

            public boolean visitStored(long extent, Binary key, StoredValue value)
                {
                actual.put(key, value);
                return true;
                }
            };
        store.iterate(visitor);
        assertEquals(2, actual.size());
        assertEquals(first ? OLD : frame.binary(), actual.get(KEEP).binary());
        assertEquals(!first, actual.get(KEEP).isCompressed());
        assertEquals(changed ? frame.binary() : OLD, actual.get(CHANGE).binary());
        assertEquals(changed, actual.get(CHANGE).isCompressed());
        assertNull(store.load(1, ERASED));
        assertEquals(first ? OLD : VALUE, store.load(1, KEEP));
        assertEquals(changed ? VALUE : OLD, store.load(1, CHANGE));
        }

    private static Map<String, byte[]> contents(Path root) throws Exception
        {
        Map<String, byte[]> result = new HashMap<>();
        try (var files = Files.walk(root))
            {
            for (Path path : files.filter(Files::isRegularFile).toList())
                {
                result.put(root.relativize(path).toString(), Files.readAllBytes(path));
                }
            }
        return result;
        }

    private static void assertContents(Map<String, byte[]> expected, Map<String, byte[]> actual)
        {
        assertEquals(expected.keySet(), actual.keySet());
        expected.forEach((path, bytes) -> assertArrayEquals(path, bytes, actual.get(path)));
        }

    public static Path createAgent(Path directory) throws Exception
        {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", JournalCrashAgent.class.getName());
        Path jar = directory.resolve("journal-crash-agent.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest))
            {
            // ASM and the agent helpers are on the child test classpath
            String resource = JournalCrashAgent.class.getName().replace('.', '/') + ".class";
            out.putNextEntry(new JarEntry(resource));
            try (var in = JournalCrashAgent.class.getClassLoader().getResourceAsStream(resource))
                {
                in.transferTo(out);
                }
            out.closeEntry();
            }
        return jar;
        }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();
    private final String f_operation;
    private final String f_point;
    private final String f_cut;
    private final boolean f_checkpoint;
    }
