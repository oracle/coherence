/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Whole-volume namespace barriers for the offline importer. The native adapter
 * exposes no raw volume reads, writes, locking or dismount operations.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
final class JournalVolumeDurability
    {
    static void force(List<Path> directories, Access access) throws IOException
        {
        var volumes = new LinkedHashSet<String>();
        // resolve every directory before opening any volume
        for (Path path : directories)
            {
            if (!path.isAbsolute() || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("missing absolute import directory " + path);
            volumes.add(access.volume(path));
            }
        for (String name : volumes)
            try (Volume volume = access.open(name))
                {
                volume.force();
                }
        }

    /**
     * Preserve the exact Windows UTF-16 path, including unpaired surrogates.
     * Charset conversion would silently replace those valid path code units.
     */
    static char[] nativeCharacters(String text)
        {
        char[] characters = new char[text.length() + 1];
        text.getChars(0, text.length(), characters, 0);
        return characters;
        }

    interface Access
        {
        String volume(Path directory) throws IOException;
        Volume open(String volume) throws IOException;
        }

    interface Volume extends AutoCloseable
        {
        void force() throws IOException;
        @Override void close() throws IOException;
        }
    }
