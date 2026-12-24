/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.Lease;

/** Compare the versions immediately before and after each counter wraps. */
public class LeaseWrapTrace
    {
    public static void main(String[] args)
        {
        for (boolean resource : new boolean[]{false, true})
            {
            var before = new Lease();
            var after  = new Lease();
            for (int i = 0; i < 255; i++)
                {
                increment(before, resource);
                }
            after.copyVersion(before);
            increment(after, resource);
            int previous = resource ? before.getResourceVersion() : before.getLeaseVersion();
            int current  = resource ? after.getResourceVersion() : after.getLeaseVersion();
            if (previous != 255 || current != 2 || before.compareTo(after) >= 0 || after.compareTo(before) <= 0)
                {
                throw new AssertionError("Incorrect circular version comparison");
                }
            System.out.println((resource ? "Resource" : "Lease") + " version 2 sorts after 255");
            }
        }

    private static void increment(Lease lease, boolean resource)
        {
        if (resource)
            {
            lease.incrementResourceVersion();
            }
        else
            {
            lease.incrementLeaseVersion();
            }
        }
    }
