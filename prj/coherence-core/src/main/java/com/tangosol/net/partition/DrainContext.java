/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net.partition;

import com.tangosol.net.Member;
import com.tangosol.net.partition.SimpleStrategyMBean.HAStatus;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable drain constraints for a partition assignment analysis. Excluded
 * members retain live replicas and may still be needed for orphan recovery.
 *
 * @since 27.01
 */
public final class DrainContext
    {
    /** No member is excluded from placement. */
    public static final DrainContext EMPTY = new DrainContext(Set.of(), true, HAStatus.NODE_SAFE);

    /**
     * Capture the constraints for one assignment analysis.
     *
     * @param members   members excluded from final placement
     * @param allowed   whether planned evacuation may progress
     * @param strength  minimum protection for the resulting placement
     */
    public DrainContext(Set<Member> members, boolean allowed, HAStatus strength)
        {
        f_members  = Set.copyOf(members);
        f_allowed  = allowed;
        f_strength = Objects.requireNonNull(strength);
        }

    /**
     * Return the immutable set of members that retain a placement exclusion.
     *
     * @return the members excluded from final placement
     */
    public Set<Member> getDrainingMembers()
        {
        return f_members;
        }

    /**
     * Check whether planned transfers can proceed. Recovery remains enabled while paused.
     *
     * @return whether evacuation may proceed
     */
    public boolean isEvacuationAllowed()
        {
        return f_allowed;
        }

    /**
     * Return the minimum protection required for the final placement.
     *
     * @return the minimum admitted protection level
     */
    public HAStatus getRequiredStrength()
        {
        return f_strength;
        }

    private final Set<Member> f_members;
    private final boolean f_allowed;
    private final HAStatus f_strength;
    }
