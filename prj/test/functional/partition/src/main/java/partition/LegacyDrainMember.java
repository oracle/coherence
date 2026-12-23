/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.tangosol.net.CacheFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A cluster-only member that can run against an artifact predating the drain API.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class LegacyDrainMember
    {
    public static void main(String[] args) throws Exception
        {
        CacheFactory.ensureCluster();
        Files.writeString(Path.of(System.getProperty("prototype.dir"), "ready-L"), "ready=true");
        while (true)
            {
            Thread.sleep(1000);
            }
        }
    }
