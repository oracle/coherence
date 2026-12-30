/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.rest;

import jakarta.ws.rs.NotFoundException;

import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A failed REST cache setup must keep the failure that rejected it.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class DefaultRootResourceCauseTest
    {
    @Test
    public void cacheSetupKeepsCause()
        {
        DefaultRootResource resource = new DefaultRootResource();
        try
            {
            resource.instantiateCacheResourceInternal(null);
            fail("cache setup should fail");
            }
        catch (NotFoundException e)
            {
            assertTrue(e.getCause() instanceof NullPointerException);
            }
        }
    }
