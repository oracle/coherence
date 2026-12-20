/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.dev.component;

import java.io.ByteArrayOutputStream;

import java.io.InvalidClassException;
import java.io.ObjectOutputStream;

import javax.management.BadAttributeValueExpException;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link Property} deserialization.
 *
 * @author Sebastien Tardif  2026.12.15
 * @since 27.01
 */
public class PropertyTest
    {
    @Test
    public void testReadSerializableRejectsDeniedClass()
            throws Exception
        {
        byte[] ab = serialize(new BadAttributeValueExpException("coherence-property-filter-test"));

        try
            {
            Property.readSerializable(ab);
            fail("expected the serialization filter to reject BadAttributeValueExpException");
            }
        catch (InvalidClassException e)
            {
            assertNotNull(e.getMessage());
            }
        }

    @Test
    public void testReadSerializableAllowsString()
            throws Exception
        {
        assertEquals("ok", Property.readSerializable(serialize("ok")));
        }

    private static byte[] serialize(Object o)
            throws Exception
        {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ObjectOutputStream    out = new ObjectOutputStream(raw);
        try
            {
            out.writeObject(o);
            }
        finally
            {
            out.close();
            }
        return raw.toByteArray();
        }
    }
