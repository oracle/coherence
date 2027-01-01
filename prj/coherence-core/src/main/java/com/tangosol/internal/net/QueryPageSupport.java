/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net;

import java.util.Map;

/**
 * Internal provider contract for bounded ordered query selection.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
public interface QueryPageSupport
    {
    /**
     * Check the current storage owners and return the identity of this local
     * cache incarnation. Transparent wrappers must return their delegate's
     * identity; a replacement service or cache must return a different object.
     *
     * @return the identity, compared by reference only
     * @throws UnsupportedOperationException if required owners lack support
     */
    Object getQueryPageIdentity();

    static boolean isMemberCompatible(Map<?, ?> config)
        {
        Object version = config == null ? null : config.get(MEMBER_CONFIG_KEY);
        return version instanceof Integer && (Integer) version >= MEMBER_CONFIG_VERSION;
        }

    String MEMBER_CONFIG_KEY = "ordered-query-page-version";
    int MEMBER_CONFIG_VERSION = 1;
    }
