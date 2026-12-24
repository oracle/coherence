/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.concurrent;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.net.BackingMapManager;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedMap;

/**
 * Keep observation-only operations usable with older members, remote
 * sessions and custom cache configurations that can load on a read.
 *
 * @author Aleks Seovic  2026.12.21
 * @since 27.01
 */
final class ReadOnlyProcessors
    {
    private ReadOnlyProcessors()
        {
        }

    static boolean isSupported(NamedMap<?, ?> map)
        {
        if (map.getService() instanceof DistributedCacheService service
                && (service instanceof SafeService safe && safe.getService() instanceof PartitionedCache cache
                    ? cache.isReadOnlyInvocationCompatible()
                    : service.isVersionCompatible(27, 1, 0, 0, 0)))
            {
            BackingMapManager manager = service.getBackingMapManager();
            return manager != null && !manager.mayWriteOnRead(map.getName());
            }
        return false;
        }
    }
