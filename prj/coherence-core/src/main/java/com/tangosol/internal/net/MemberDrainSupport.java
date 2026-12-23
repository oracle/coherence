/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net;

import com.tangosol.net.LocalMember;
import com.tangosol.net.MemberDrain;

import java.util.UUID;

/**
 * Management operations scoped to the current local incarnation.
 *
 * @since 27.01
 */
public interface MemberDrainSupport extends LocalMember
    {
    /** Start or reattach using the caller's idempotency key. */
    MemberDrain startDrain(DrainOptions options);

    /** Return the operation for this incarnation, or null if unknown. */
    MemberDrain getDrain(UUID operationId);
    }
