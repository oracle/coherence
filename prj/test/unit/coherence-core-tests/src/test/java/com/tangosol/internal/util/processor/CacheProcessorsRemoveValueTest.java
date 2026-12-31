/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util.processor;

import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.SimpleMapEntry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.Arrays;
import java.util.Collection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests presence-sensitive conditional removal, including read-through entries.
 *
 * @author Aleksandar Seovic  2026.12.30
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class CacheProcessorsRemoveValueTest
    {
    public CacheProcessorsRemoveValueTest(String sFormat)
        {
        f_sFormat = sFormat;
        }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> formats()
        {
        return Arrays.asList(new Object[][] {{"direct"}, {"java"}, {"pof"}});
        }

    @Test
    public void shouldNotRemoveMissingNullMapping()
        {
        TestEntry entry = new TestEntry(false, null);
        assertFalse(processor(null).process(entry));
        assertFalse(processor(null).process(entry));
        assertFalse(entry.isPresent());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldNotRemoveMissingNonNullMapping()
        {
        TestEntry entry = new TestEntry(false, null);
        assertFalse(processor("value").process(entry));
        assertFalse(entry.isPresent());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldRemovePresentNullMappingOnce()
        {
        TestEntry entry = new TestEntry(true, null);
        assertTrue(processor(null).process(entry));
        assertFalse(entry.isPresent());
        assertFalse(processor(null).process(entry));
        assertEquals(1, entry.m_cRemoves);
        }

    @Test
    public void shouldRemoveMatchingValueOnce()
        {
        TestEntry entry = new TestEntry(true, "value");
        assertTrue(processor("value").process(entry));
        assertFalse(entry.isPresent());
        assertFalse(processor(null).process(entry));
        assertFalse(processor("value").process(entry));
        assertEquals(1, entry.m_cRemoves);
        }

    @Test
    public void shouldRetainNullMappingOnMismatch()
        {
        TestEntry entry = new TestEntry(true, null);
        assertFalse(processor("value").process(entry));
        assertTrue(entry.isPresent());
        assertNull(entry.getValue());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldRetainValueWhenExpectedIsNull()
        {
        TestEntry entry = new TestEntry(true, "value");
        assertFalse(processor(null).process(entry));
        assertTrue(entry.isPresent());
        assertEquals("value", entry.getValue());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldRetainDifferentValue()
        {
        TestEntry entry = new TestEntry(true, "value");
        assertFalse(processor("other").process(entry));
        assertTrue(entry.isPresent());
        assertEquals("value", entry.getValue());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldLoadBeforeCheckingPresence()
        {
        TestEntry entry = new TestEntry(false, null)
            {
            @Override
            public String getValue()
                {
                m_fPresent = true;
                return "loaded";
                }
            };
        assertTrue(processor("loaded").process(entry));
        assertFalse(entry.isPresent());
        assertEquals(1, entry.m_cRemoves);
        }

    @Test
    public void shouldRetainLoadedValueOnMismatch()
        {
        TestEntry entry = new TestEntry(false, null)
            {
            @Override
            public String getValue()
                {
                m_fPresent = true;
                return "loaded";
                }
            };
        assertFalse(processor(null).process(entry));
        assertTrue(entry.isPresent());
        assertEquals("loaded", entry.getValue());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldNotRemoveAfterLoadMiss()
        {
        int[] cLoads = {0};
        TestEntry entry = new TestEntry(false, null)
            {
            @Override
            public String getValue()
                {
                cLoads[0]++;
                return null;
                }
            };
        assertFalse(processor(null).process(entry));
        assertEquals(1, cLoads[0]);
        assertFalse(entry.isPresent());
        assertEquals(0, entry.m_cRemoves);
        }

    @Test
    public void shouldPropagateLoadFailure()
        {
        RuntimeException failure = new IllegalStateException("load failed");
        TestEntry entry = new TestEntry(false, null)
            {
            @Override
            public String getValue()
                {
                throw failure;
                }
            };
        try
            {
            processor(null).process(entry);
            fail("Expected the load failure");
            }
        catch (RuntimeException e)
            {
            assertSame(failure, e);
            }
        assertFalse(entry.isPresent());
        assertEquals(0, entry.m_cRemoves);
        }

    private InvocableMap.EntryProcessor<String, String, Boolean> processor(String sValue)
        {
        InvocableMap.EntryProcessor<String, String, Boolean> processor = CacheProcessors.remove(sValue);
        if ("direct".equals(f_sFormat))
            {
            return processor;
            }
        Serializer serializer = "java".equals(f_sFormat)
                ? new DefaultSerializer() : new ConfigurablePofContext("coherence-pof-config.xml");
        return ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(processor, serializer), serializer);
        }

    private static class TestEntry
            extends SimpleMapEntry<String, String>
        {
        TestEntry(boolean fPresent, String sValue)
            {
            super("key", sValue);
            m_fPresent = fPresent;
            }

        @Override
        public boolean isPresent()
            {
            return m_fPresent;
            }

        @Override
        public void remove(boolean fSynthetic)
            {
            assertFalse(fSynthetic);
            m_cRemoves++;
            m_fPresent = false;
            super.setValue(null);
            }

        protected boolean m_fPresent;
        private int       m_cRemoves;
        }

    private final String f_sFormat;
    }
