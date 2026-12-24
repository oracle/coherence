/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Compare the operation guide's first column with the active names across registries. */
final class MessageOperations
    {
    static void check(Path guide, Set<String> registered) throws IOException
        {
        var documented = new TreeSet<String>();
        var name       = Pattern.compile("`(\\w+)`");
        for (String line : Files.readAllLines(guide))
            {
            if (line.startsWith("| `"))
                {
                int end = line.indexOf('|', 1);
                var match = name.matcher(line.substring(1, end));
                while (match.find())
                    {
                    documented.add(match.group(1));
                    }
                assertFalse("Missing purpose in " + line, line.substring(end + 1).replace("|", "").isBlank());
                }
            }
        var missing = new TreeSet<>(registered);
        missing.removeAll(documented);
        documented.removeAll(registered);
        assertTrue("Update " + guide + ", missing " + missing + ", obsolete " + documented,
                missing.isEmpty() && documented.isEmpty());
        }
    }
