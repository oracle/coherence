/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import java.time.Duration;
import java.util.Optional;

/**
 * The member in this JVM, obtained from {@link Cluster#getLocalMember()}.
 * Administrative operations apply only to this incarnation. Transmitting a
 * member identity to another JVM does not transfer local control.
 *
 * @since 27.01
 */
public interface LocalMember extends Member
    {
    /**
     * Begin evacuating partitioned storage without shutting down the member.
     * The returned handle tracks admission, progress and subsequent attempts.
     * A timeout leaves installed placement exclusions in effect.
     *
     * @param timeout  the attempt timeout, from one millisecond to seven days
     * @return the drain operation
     * @throws IllegalArgumentException if the timeout is outside the supported range
     * @throws IllegalStateException if this incarnation is no longer running
     * @throws SecurityException if the caller lacks drain control permissions
     */
    MemberDrain drain(Duration timeout);

    /**
     * Return a pending or retained drain, including a completed or timed-out
     * operation. Rejected and cancelled operations are omitted.
     *
     * @return the current operation, if any
     */
    Optional<MemberDrain> getCurrentDrain();

    /**
     * Return whether drain intent excludes this member from new placement.
     * Successful evacuation retains that exclusion until cancellation or departure.
     *
     * @return whether the placement exclusion is in effect
     */
    boolean isDraining();
    }
