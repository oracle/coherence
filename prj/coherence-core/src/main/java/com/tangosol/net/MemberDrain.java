/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * An explicit local-member drain. Normal completion of {@link #whenDrained()}
 * means successful evacuation. Unsuccessful attempts complete exceptionally
 * with a {@link DrainException}. No method terminates a service or JVM.
 * Cancelling a client future does not cancel the cluster operation.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public interface MemberDrain
    {
    /**
     * Return the operation ID shared by all attempts.
     *
     * @return the stable operation identity
     */
    UUID getId();

    /**
     * Read current progress and recheck readiness before stopping the member.
     *
     * @return the latest immutable progress and readiness observation
     */
    DrainStatus getStatus();

    /**
     * Return this attempt's successful evacuation stage. Placement exclusion
     * remains in effect until acknowledged cancellation or member departure.
     * The result is an observation at completion, not protection against future
     * independent failures. Earlier stages retain their outcomes after resume.
     *
     * @return successful drain status, or exceptional completion with diagnostics
     */
    CompletionStage<DrainStatus> whenDrained();

    /**
     * Withdraw drain intent. Already transferred data stays in place.
     *
     * @return acknowledged cancellation status
     * @throws IllegalStateException if shutdown has committed to member departure
     * @throws SecurityException if the caller lacks cancellation permissions
     */
    CompletionStage<DrainStatus> cancel();

    /**
     * Resume an attempt when {@link DrainStatus#canResume()} permits it.
     * Earlier stages retain their original outcomes.
     *
     * @param timeout  the finite timeout for the new attempt
     * @return the new attempt's successful evacuation stage
     * @throws IllegalStateException if this operation cannot be resumed
     * @throws IllegalArgumentException if the timeout is outside the supported range
     * @throws SecurityException if the caller lacks drain control permissions
     */
    CompletionStage<DrainStatus> resume(Duration timeout);
    }
