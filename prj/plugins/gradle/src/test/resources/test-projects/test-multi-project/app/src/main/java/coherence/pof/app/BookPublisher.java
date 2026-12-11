/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package coherence.pof.app;

import coherence.pof.support.Publisher;

import com.tangosol.io.pof.schema.annotation.Portable;
import com.tangosol.io.pof.schema.annotation.PortableType;

/**
 * The app's portableTypes task must resolve Publisher from the core project's jar.
 */
@PortableType(id = 1001)
public class BookPublisher extends Publisher
    {
    @Portable public int edition = 1;
    }
