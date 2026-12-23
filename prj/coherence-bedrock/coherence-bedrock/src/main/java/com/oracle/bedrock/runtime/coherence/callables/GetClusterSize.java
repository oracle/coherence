/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.bedrock.runtime.coherence.callables;

import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.tangosol.net.CacheFactory;

public class GetClusterSize
        implements RemoteCallable<Integer>
    {
    @Override
    public Integer call() throws Exception
        {
        com.tangosol.net.Cluster cluster = CacheFactory.getCluster();

        // this callable also runs on older members where getLocalMember() has a different return type
        return cluster == null || !cluster.isRunning() ? -1 : cluster.getMemberSet().size();
        }
    }
