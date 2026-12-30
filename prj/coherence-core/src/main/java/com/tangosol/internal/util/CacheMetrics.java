/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.util;

/**
 * Read-only capacity for backing maps without a configurable cache policy.
 * Implementations do not expose cache-access statistics. Management must
 * retain this provider weakly, independently of its statistics adapter.
 * Units are entries, with factor one, not memory estimates.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public interface CacheMetrics
    {
    int getUnits();
    }
