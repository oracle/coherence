/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import com.tangosol.io.ReadBuffer;

/** Internal logical-buffer access for built-in value consumers. */
public interface ReadBufferEntry
    {
    ReadBuffer getValueReadBuffer();

    ReadBuffer getOriginalValueReadBuffer();
    }
