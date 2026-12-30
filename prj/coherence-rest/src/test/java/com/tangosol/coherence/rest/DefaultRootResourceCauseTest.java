/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.rest;

import com.tangosol.coherence.rest.config.ResourceConfig;

import jakarta.ws.rs.NotFoundException;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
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
        IllegalStateException failure = new IllegalStateException("cache unavailable");
        ResourceConfig config = new ResourceConfig()
            {
            @Override
            public String getCacheName()
                {
                throw failure;
                }
            };
        try
            {
            new DefaultRootResource().instantiateCacheResourceInternal(config);
            fail("cache setup should fail");
            }
        catch (NotFoundException e)
            {
            assertSame(failure, e.getCause());
            assertEquals(failure.getMessage(), e.getMessage());
            assertEquals(404, e.getResponse().getStatus());
            }
        }
    }
