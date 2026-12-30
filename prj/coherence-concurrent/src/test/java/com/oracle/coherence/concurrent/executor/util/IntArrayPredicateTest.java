/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.concurrent.executor.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A bad integer list must keep the failure that rejected it.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
class IntArrayPredicateTest
    {
    @Test
    void nullElementKeepsCause()
        {
        List<Integer> values = new ArrayList<>();
        values.add(null);
        try
            {
            new IntArrayPredicate(values);
            fail("a null element should be rejected");
            }
        catch (IllegalArgumentException e)
            {
            assertTrue(e.getCause() instanceof NullPointerException);
            assertEquals(e.getCause().getMessage(), e.getMessage());
            }
        }
    }
