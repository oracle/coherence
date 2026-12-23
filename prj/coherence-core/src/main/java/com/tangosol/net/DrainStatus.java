/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import com.tangosol.net.partition.SimpleStrategyMBean.HAStatus;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An immutable observation of a member drain. Re-read {@link MemberDrain#getStatus()}
 * before stopping the member because membership or ownership can change after success.
 *
 * @since 27.01
 */
public interface DrainStatus
    {
    /** The observable phases of an attempt and its cancellation. */
    enum State
        {
        /** Admission or a new attempt is pending. */
        PENDING,
        /** A recoverable condition is preventing progress. */
        BLOCKED,
        /** Ownership is moving or the resulting placement is being verified. */
        DRAINING,
        /** Evacuation succeeded. Recheck current readiness before stopping. */
        DRAINED,
        /** The attempt deadline expired. */
        TIMED_OUT,
        /** Admission or the current attempt failed. */
        FAILED,
        /** Withdrawal is awaiting reconciliation. */
        CANCELLING,
        /** Withdrawal was acknowledged. */
        CANCELLED,
        /** The target incarnation left the cluster. */
        TARGET_LEFT
        }

    /**
     * A reason why a drain cannot progress.
     *
     * @param code     the stable reason code
     * @param message  additional diagnostic information
     */
    record DrainBlocker(String code, String message) {}

    /**
     * Progress for one partitioned service.
     *
     * @param remainingOwnership    number of primary and backup copies on the target
     * @param transferParticipants  number of participants in active transfers
     * @param requiredBackups       number of backups to preserve
     * @param requiredStrength      minimum protection level for final placement
     */
    record ServiceProgress(int remainingOwnership, int transferParticipants, int requiredBackups,
                           HAStatus requiredStrength) {}

    /**
     * Return the ID of the operation that produced this observation.
     *
     * @return the stable operation identifier
     */
    UUID getId();

    /**
     * Identify the specific member incarnation targeted by this operation.
     *
     * @return the target incarnation, matching {@link Member#getUuid()}
     */
    com.tangosol.util.UUID getTargetUuid();

    /**
     * Return the state at the time of this observation.
     *
     * @return the observed state
     */
    State getState();

    /**
     * Return the attempt number. Resuming an operation increments this number.
     *
     * @return the attempt number, starting at one
     */
    int getAttempt();

    /**
     * Return the elapsed time across all attempts.
     *
     * @return the elapsed time since the operation started
     */
    Duration getElapsedTime();

    /**
     * Return the time left before the current attempt expires.
     *
     * @return the remaining time for this attempt at the observation
     */
    Duration getRemainingTime();

    /**
     * Return an immutable list of blockers, empty when none were observed.
     *
     * @return the reasons this drain cannot currently progress
     */
    List<DrainBlocker> getBlockers();

    /**
     * Return an immutable snapshot of service ownership and transfer progress.
     *
     * @return the progress of the affected services, keyed by service name
     */
    Map<String, ServiceProgress> getServiceProgress();

    /**
     * Check whether this attempt has ended. Both success and failure end an attempt.
     *
     * @return whether this attempt has finished, even if another attempt is possible
     */
    boolean isAttemptComplete();

    /**
     * Check whether the caller can request a new attempt with {@link MemberDrain#resume(Duration)}.
     *
     * @return whether this operation can be resumed without a new admission request
     */
    boolean canResume();

    /**
     * Check whether there is pending or retained intent to withdraw with {@link MemberDrain#cancel()}.
     *
     * @return whether the operation can be cancelled
     */
    boolean canCancel();

    /**
     * Check that evacuation succeeded and its safety conditions still hold.
     *
     * @return whether evacuation was confirmed and still valid at this observation
     */
    boolean isReadyToStop();
    }
