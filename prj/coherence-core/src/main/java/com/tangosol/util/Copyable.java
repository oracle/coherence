/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

/**
 * A value that can supply a private working copy to a writable entry
 * processor. A configured {@link ValueCopier} takes precedence. The source
 * may be shared by concurrent readers and must not be modified. The copy
 * must preserve logical state and isolate every mutable subgraph, including
 * nested collections. Immutable state may be shared.
 *
 * @param <T>  the cache value type
 *
 * @since 27.01
 */
@FunctionalInterface
public interface Copyable<T>
    {
    /**
     * Create a private copy for a potential update.
     *
     * @return an independent, non-null copy of this value
     */
    T copyForUpdate();
    }
