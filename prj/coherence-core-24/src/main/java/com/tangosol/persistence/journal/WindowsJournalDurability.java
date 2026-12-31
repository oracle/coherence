/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_CHAR;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * Checked Win32 volume flushes for offline import. This is deliberately separate
 * from FileChannel.force, whose Windows implementation ignores access denied.
 * No raw volume data operation or privilege adjustment is exposed here.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
final class WindowsJournalDurability
    {
    static JournalVolumeDurability.Access access() throws IOException
        {
        if (Runtime.version().feature() < 25)
            throw new IOException("Durable Windows journal import requires JDK 25 or later");
        try
            {
            return Holder.ACCESS;
            }
        catch (RuntimeException | LinkageError e)
            {
            throw new IOException("Cannot initialize Windows journal durability; enable native access "
                    + "for the Coherence module (or ALL-UNNAMED on the class path)", e);
            }
        }

    private static final class Holder
        {
        private static final NativeAccess ACCESS = new NativeAccess();
        }

    private static final class NativeAccess implements JournalVolumeDurability.Access
        {
        NativeAccess()
            {
            linker = Linker.nativeLinker();
            symbols = SymbolLookup.libraryLookup("Kernel32.dll", Arena.global());
            errorLayout = Linker.Option.captureStateLayout();
            errorOffset = errorLayout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement("GetLastError"));
            bind("GetVolumePathNameW", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
            bind("GetVolumeNameForVolumeMountPointW", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
            bind("GetDriveTypeW", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            bind("GetVolumeInformationW", FunctionDescriptor.of(JAVA_INT,
                    ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));
            bind("CreateFileW", FunctionDescriptor.of(ADDRESS,
                    ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS));
            bind("FlushFileBuffers", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            bind("CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            }

        @Override
        public String volume(Path directory) throws IOException
            {
            try (Arena arena = Arena.ofConfined())
                {
                MemorySegment mount = arena.allocate(CHARS * 2L, 2);
                checked("GetVolumePathNameW", arena, wide(arena, directory.toString()), mount, CHARS);
                if ((int) call("GetDriveTypeW", arena, mount).value() != 3)
                    throw new IOException("Windows journal import requires a local fixed NTFS volume: " + directory);
                MemorySegment name = arena.allocate(CHARS * 2L, 2);
                checked("GetVolumeNameForVolumeMountPointW", arena, mount, name, CHARS);
                String volume = text(name);
                if (!volume.startsWith("\\\\?\\Volume{") || !volume.endsWith("}\\"))
                    throw new IOException("unexpected Windows volume identity " + volume);
                try { UUID.fromString(volume.substring(11, volume.length() - 2)); }
                catch (IllegalArgumentException e) { throw new IOException("invalid Windows volume identity " + volume, e); }
                MemorySegment filesystem = arena.allocate(64, 2);
                checked("GetVolumeInformationW", arena, name, MemorySegment.NULL, 0,
                        MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, filesystem, 32);
                if (!"NTFS".equals(text(filesystem)))
                    throw new IOException("Windows journal import currently requires NTFS: " + directory);
                return volume.substring(0, volume.length() - 1);
                }
            }

        @Override
        public JournalVolumeDurability.Volume open(String volume) throws IOException
            {
            MemorySegment handle;
            try (Arena arena = Arena.ofConfined())
                {
                // GENERIC_WRITE, shared read/write, OPEN_EXISTING; never CREATE or TRUNCATE
                Result result = call("CreateFileW", arena, wide(arena, volume), 0x40000000, 3,
                        MemorySegment.NULL, 3, 0, MemorySegment.NULL);
                handle = (MemorySegment) result.value();
                if (handle.address() == -1L || handle.address() == 0)
                    throw failure("CreateFileW(volume); run the offline importer as an elevated operator", result.error());
                }
            MemorySegment opened = handle;
            return new JournalVolumeDurability.Volume()
                {
                @Override public void force() throws IOException
                    {
                    try (Arena arena = Arena.ofConfined())
                        {
                        checked("FlushFileBuffers", arena, opened);
                        }
                    }
                @Override public void close() throws IOException
                    {
                    try (Arena arena = Arena.ofConfined())
                        {
                        checked("CloseHandle", arena, opened);
                        }
                    }
                };
            }

        private void bind(String name, FunctionDescriptor descriptor)
            {
            functions.put(name, linker.downcallHandle(symbols.find(name).orElseThrow(), descriptor,
                    Linker.Option.captureCallState("GetLastError")));
            }

        private Result call(String name, Arena arena, Object... arguments) throws IOException
            {
            MemorySegment state = arena.allocate(errorLayout);
            Object[] actual = new Object[arguments.length + 1];
            actual[0] = state;
            System.arraycopy(arguments, 0, actual, 1, arguments.length);
            try
                {
                Object value = functions.get(name).invokeWithArguments(actual);
                return new Result(value, state.get(JAVA_INT, errorOffset));
                }
            catch (Throwable e)
                {
                if (e instanceof Error error) throw error;
                throw new IOException("Windows journal durability call failed: " + name, e);
                }
            }

        private void checked(String name, Arena arena, Object... arguments) throws IOException
            {
            Result result = call(name, arena, arguments);
            if ((int) result.value() == 0)
                throw failure(name, result.error());
            }

        private static IOException failure(String operation, int error)
            {
            return new IOException(operation + " failed (Windows error " + Integer.toUnsignedString(error) + ")");
            }

        private static MemorySegment wide(Arena arena, String text)
            {
            return arena.allocateFrom(JAVA_CHAR, JournalVolumeDurability.nativeCharacters(text));
            }

        private static String text(MemorySegment buffer)
            {
            return buffer.getString(0, StandardCharsets.UTF_16LE);
            }

        private record Result(Object value, int error) {}
        private final Linker linker;
        private final SymbolLookup symbols;
        private final java.lang.foreign.StructLayout errorLayout;
        private final long errorOffset;
        private final Map<String, MethodHandle> functions = new HashMap<>();
        private static final int CHARS = 32768;
        }
    }
