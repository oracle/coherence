/*
 * Copyright (c) 2024, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

/**
 * A JPA implementation of the Coherence CacheLoader and CacheStore interface.
 * Use these classes as a full load and store implementation.
 * It can use any JPA implementation to load and store entities to and from a data store.
 * Single and bulk loads bypass the provider shared cache. Bulk reads group
 * distinct ids into chunks of up to 1000. A factory created here requests
 * shared-cache mode NONE. Successful writes and erases evict only the
 * affected keys.
 * <p>
 * Note: The persistence unit is assumed to be set to use RESOURCE_LOCAL transactions.
 *
 * @author jf  2024.12.04
 * @since 25.03
 */
package com.oracle.coherence.jpa;