/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

/**
 * Estimates logical units for a materialized value. A calculator is shared
 * by concurrent callers on a storage member. Do not modify or retain the
 * value. Returning a non-positive cost or throwing a runtime exception
 * prevents retention without failing the read.
 *
 * @param <T>  the cache value type
 *
 * @since 27.01
 */
@FunctionalInterface
public interface MaterializationUnitCalculator<T>
    {
    /**
     * Estimate the cost of retaining a value.
     *
     * @param value  the deserialized value
     *
     * @return the positive cost in the same units as the configured limit
     */
    long calculateUnits(T value);
    }
