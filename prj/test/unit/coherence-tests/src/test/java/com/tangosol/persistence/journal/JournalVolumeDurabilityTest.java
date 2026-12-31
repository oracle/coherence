/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Namespace barriers must propagate every native failure and close owned handles.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
public class JournalVolumeDurabilityTest
    {
    @Test
    public void shouldPreserveEveryWindowsPathCodeUnit()
        {
        String path = "C:\\journal-\u00e9-\ud83d\ude00-\ud800-\udfff";
        char[] actual = JournalVolumeDurability.nativeCharacters(path);
        assertEquals(path.length() + 1, actual.length);
        assertEquals(path, new String(actual, 0, actual.length - 1));
        assertEquals('\0', actual[actual.length - 1]);
        }

    @Test
    public void shouldTerminateAnEmptyNativeString()
        {
        assertArrayEquals(new char[] {'\0'}, JournalVolumeDurability.nativeCharacters(""));
        }

    @Test
    public void shouldFlushEachResolvedVolumeOnce() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            var access = access(calls, null);
            JournalVolumeDurability.force(List.of(paths.get(0), paths.get(0), paths.get(1)), access);
            assertEquals(List.of("resolve:a", "resolve:a", "resolve:b", "open:a", "force:a", "close:a",
                    "open:b", "force:b", "close:b"), calls);
            });
        }

    @Test
    public void shouldCoalesceDifferentDirectoriesOnOneVolume() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            var delegate = access(calls, null);
            var access = new JournalVolumeDurability.Access()
                {
                public String volume(Path path) { return "shared"; }
                public JournalVolumeDurability.Volume open(String name) throws IOException
                    {
                    return delegate.open(name);
                    }
                };
            JournalVolumeDurability.force(paths, access);
            assertEquals(List.of("open:shared", "force:shared", "close:shared"), calls);
            });
        }

    @Test
    public void shouldResolveAllVolumesBeforeOpeningAny() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            IOException failure = assertThrows(IOException.class,
                    () -> JournalVolumeDurability.force(paths, access(calls, "resolve:b")));
            assertEquals("resolve:b", failure.getMessage());
            assertEquals(List.of("resolve:a", "resolve:b"), calls);
            });
        }

    @Test
    public void shouldPropagateOpenFailureWithoutFlushingOrClosingInvalidHandle() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            IOException failure = assertThrows(IOException.class,
                    () -> JournalVolumeDurability.force(paths, access(calls, "open:a")));
            assertEquals("open:a", failure.getMessage());
            assertEquals(List.of("resolve:a", "resolve:b", "open:a"), calls);
            });
        }

    @Test
    public void shouldCloseHandleAfterFailedFlushAndStop() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            IOException failure = assertThrows(IOException.class,
                    () -> JournalVolumeDurability.force(paths, access(calls, "force:a")));
            assertEquals("force:a", failure.getMessage());
            assertEquals(List.of("resolve:a", "resolve:b", "open:a", "force:a", "close:a"), calls);
            });
        }

    @Test
    public void shouldNotReportSuccessWhenCloseFails() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            IOException failure = assertThrows(IOException.class,
                    () -> JournalVolumeDurability.force(paths, access(calls, "close:a")));
            assertEquals("close:a", failure.getMessage());
            assertFalse(calls.contains("open:b"));
            });
        }

    @Test
    public void shouldPreserveFlushFailureWhenCloseAlsoFails() throws Exception
        {
        withDirectories(paths ->
            {
            IOException flush = new IOException("flush failure");
            IOException close = new IOException("close failure");
            var access = new JournalVolumeDurability.Access()
                {
                public String volume(Path path) { return "volume"; }
                public JournalVolumeDurability.Volume open(String name)
                    {
                    return new JournalVolumeDurability.Volume()
                        {
                        public void force() throws IOException { throw flush; }
                        public void close() throws IOException { throw close; }
                        };
                    }
                };
            assertSame(flush, assertThrows(IOException.class, () -> JournalVolumeDurability.force(paths, access)));
            assertArrayEquals(new Throwable[] {close}, flush.getSuppressed());
            });
        }

    @Test
    public void shouldRejectMissingDirectoryBeforeResolvingIt() throws Exception
        {
        withDirectories(paths ->
            {
            var calls = new ArrayList<String>();
            assertThrows(IOException.class, () -> JournalVolumeDurability.force(
                    List.of(paths.get(0).resolve("missing")), access(calls, null)));
            assertTrue(calls.isEmpty());
            });
        }

    @Test
    public void shouldRejectRelativePathBeforeResolvingIt() throws Exception
        {
        var calls = new ArrayList<String>();
        assertThrows(IOException.class, () -> JournalVolumeDurability.force(List.of(Path.of(".")), access(calls, null)));
        assertTrue(calls.isEmpty());
        }

    private static JournalVolumeDurability.Access access(List<String> calls, String failure)
        {
        return new JournalVolumeDurability.Access()
            {
            private void step(String call) throws IOException
                {
                calls.add(call);
                if (call.equals(failure)) throw new IOException(call);
                }
            public String volume(Path path) throws IOException
                {
                String name = path.getFileName().toString();
                step("resolve:" + name);
                return name;
                }
            public JournalVolumeDurability.Volume open(String name) throws IOException
                {
                step("open:" + name);
                return new JournalVolumeDurability.Volume()
                    {
                    public void force() throws IOException { step("force:" + name); }
                    public void close() throws IOException { step("close:" + name); }
                    };
                }
            };
        }

    private static void withDirectories(Check check) throws Exception
        {
        Path root = Files.createTempDirectory("journal-volume-barrier-").toRealPath();
        Path first = Files.createDirectory(root.resolve("a"));
        Path second = Files.createDirectory(root.resolve("b"));
        try { check.run(List.of(first, second)); }
        finally
            {
            Files.delete(second);
            Files.delete(first);
            Files.delete(root);
            }
        }

    @FunctionalInterface private interface Check { void run(List<Path> paths) throws Exception; }
    }
