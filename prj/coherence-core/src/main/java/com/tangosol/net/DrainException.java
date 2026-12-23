/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

/**
 * An unsuccessful drain attempt. The immutable diagnostic observation is also
 * included in the exception message. Failure never authorizes termination.
 *
 * @author Aleks Seovic  2026.11.10
 * @since 27.01
 */
public class DrainException extends RuntimeException
    {
    /**
     * Construct a failure for an observed attempt.
     *
     * @param status  the terminal or invalidated observation
     */
    public DrainException(DrainStatus status)
        {
        super("Member drain did not succeed: " + status);
        f_status = status;
        }

    /**
     * Return the status of the unsuccessful attempt.
     *
     * @return the diagnostic observation associated with this failure
     */
    public DrainStatus getStatus() { return f_status; }

    /** The immutable observation at failure. */
    private final DrainStatus f_status;
    }
