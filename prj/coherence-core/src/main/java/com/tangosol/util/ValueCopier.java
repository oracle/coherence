/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

/**
 * Creates private working copies of materialized cache values. A cache
 * can configure one thread-safe copier per storage member. Never mutate
 * or retain the original. Preserve logical state and isolate all mutable
 * state, including nested collections. A null result, the original itself
 * or a runtime exception causes private deserialization instead.
 *
 * @param <T>  the cache value type
 *
 * @since 27.01
 */
@FunctionalInterface
public interface ValueCopier<T>
    {
    /**
     * Create a private copy for a potential update.
     *
     * @param original  the shared, non-null committed value
     *
     * @return an independent, non-null copy
     */
    T copyForUpdate(T original);
    }
