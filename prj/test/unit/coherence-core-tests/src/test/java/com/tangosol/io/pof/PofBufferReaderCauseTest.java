/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof;

import com.tangosol.io.ByteArrayReadBuffer;

import org.junit.Test;

import java.io.StreamCorruptedException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * An unknown POF user type must keep the serializer lookup failure.
 *
 * @author Sebastien Tardif  2026.12.29
 * @since 27.01
 */
public class PofBufferReaderCauseTest
    {
    @Test
    public void unknownUserTypeKeepsSerializerCause()
            throws Exception
        {
        PofBufferReader reader = new PofBufferReader(
                new ByteArrayReadBuffer(new byte[0]).getBufferInput(),
                new SimplePofContext());
        try
            {
            reader.readAsObject(1000);
            fail("an unregistered user type should be rejected");
            }
        catch (StreamCorruptedException e)
            {
            assertTrue(e.getCause() instanceof IllegalArgumentException);
            assertEquals("unknown user type: 1000", e.getCause().getMessage());
            assertEquals(e.getCause().getMessage(), e.getMessage());
            }
        }
    }
