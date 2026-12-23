/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.guides.drain;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;

import java.time.Duration;

/**
 * Run a storage member and drain it before shutdown. Coherence owns JVM hooks,
 * process lifetime and lifecycle threads. An unsuccessful drain retains storage.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class PlannedMemberRemoval
    {
    public static void main(String[] args)
        {
        var timeout = Duration.ofMillis(args.length == 0 ? 120000 : Long.parseLong(args[0]));
        System.out.println("Storage member PID: " + ProcessHandle.current().pid());
        // tag::drain[]
        var config = CoherenceConfiguration.builder()
                .withDrainOnShutdown(timeout)
                .build();
        Coherence.clusterMember(config).run();
        // end::drain[]
        }
    }
