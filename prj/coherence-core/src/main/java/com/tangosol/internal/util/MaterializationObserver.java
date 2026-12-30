/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.util.Binary;

/** Mutation boundary for an observed primary backing map. */
public interface MaterializationObserver
    {
    void invalidate(Binary key);

    void retire();

    boolean retired();
    }
