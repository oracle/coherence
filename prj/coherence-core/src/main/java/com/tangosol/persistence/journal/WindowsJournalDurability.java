/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import java.io.IOException;

/**
 * Baseline refusal; the multi-release implementation supplies the native calls.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
final class WindowsJournalDurability
    {
    static JournalVolumeDurability.Access access() throws IOException
        {
        throw new IOException("Durable Windows journal import requires JDK 25 or later, "
                + "native access and an elevated operator on local NTFS volumes");
        }
    }
