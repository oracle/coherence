/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/**
 * Options for explicitly draining the local storage member before termination.
 * A timeout never terminates the member or withdraws its drain intent.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public final class DrainOptions
    {
    private DrainOptions(Duration timeout, UUID requestId)
        {
        f_timeout = validateTimeout(timeout);
        f_requestId = Objects.requireNonNull(requestId, "requestId");
        }

    /**
     * Create options with a fresh request identity.
     *
     * @param timeout  the finite timeout for this attempt
     * @return the options
     */
    public static DrainOptions of(Duration timeout)
        {
        return new DrainOptions(timeout, UUID.randomUUID());
        }

    /**
     * Use a caller-supplied identity for idempotent retries.
     *
     * @param requestId  the request identity
     * @return new options with the same timeout
     */
    public DrainOptions withRequestId(UUID requestId)
        {
        return new DrainOptions(f_timeout, requestId);
        }

    /** Validate the shared application and management timeout bounds. */
    public static Duration validateTimeout(Duration timeout)
        {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.compareTo(Duration.ofMillis(1)) < 0 || timeout.compareTo(Duration.ofDays(7)) > 0)
            {
            throw new IllegalArgumentException("Drain timeout must be between one millisecond and seven days");
            }
        return timeout;
        }

    /** @return the attempt timeout */
    public Duration getTimeout()
        {
        return f_timeout;
        }

    /** @return the idempotent request identity */
    public UUID getRequestId()
        {
        return f_requestId;
        }

    private final Duration f_timeout;
    private final UUID f_requestId;
    }
