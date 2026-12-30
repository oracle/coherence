/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.dslquery.internal;

import com.tangosol.coherence.dslquery.CoherenceQueryLanguage;
import com.tangosol.coherence.dsltools.termtrees.NodeTerm;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

/**
 * CohQL object construction must keep the failure that rejected it.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class UpdateSetListMakerCauseTest
    {
    @Test
    public void objectConstructionKeepsCause()
        {
        IllegalArgumentException failure = new IllegalArgumentException("invalid constructor");
        UpdateSetListMaker maker = new UpdateSetListMaker(null, null, new CoherenceQueryLanguage())
            {
            @Override
            protected Object reflectiveMakeObject(boolean fUseNew, Object oExtractor)
                {
                throw failure;
                }
            };
        maker.setExtendedLanguage(true);
        try
            {
            maker.makeObjectForKey(new NodeTerm(".object."), new Object());
            fail("object construction should fail");
            }
        catch (RuntimeException e)
            {
            assertSame(failure, e.getCause());
            assertEquals(RuntimeException.class, e.getClass());
            assertEquals(failure.getMessage(), e.getMessage());
            }
        }
    }
