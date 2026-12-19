/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

/**
 * Helidon 3 requires the Interceptors 2.0 module name. Forward its reads to the
 * 2.1 API so both module names resolve to the same interceptor classes.
 */
module jakarta.interceptor.api
    {
    requires transitive jakarta.interceptor;
    }
