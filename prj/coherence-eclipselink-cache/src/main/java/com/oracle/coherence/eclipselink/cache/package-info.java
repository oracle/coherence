/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

/**
 * Id-only EclipseLink cache interceptor backed by a Coherence {@code NamedCache}.
 * Primary-key lookups use the local identity map, then the grid. A miss in both
 * places leaves EclipseLink to read the database. Queries that are not primary-key
 * lookups stay on the local map.
 *
 * @since 27.01
 */
package com.oracle.coherence.eclipselink.cache;
