/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.coherence.config.ParameterMacroExpressionParser;
import com.tangosol.config.ConfigurationException;
import com.tangosol.config.expression.Expression;
import com.tangosol.config.expression.Parameter;
import com.tangosol.config.expression.ParameterResolver;
import com.tangosol.config.xml.DefaultProcessingContext;
import com.tangosol.config.xml.DocumentProcessor;
import com.tangosol.run.xml.XmlHelper;
import com.tangosol.util.Binary;

import org.junit.Test;

import static org.junit.Assert.*;

/** Tests for the isolated materialization-cache element, before scheme registration. */
public class MaterializationConfigTest
    {
    @Test
    public void emptyElementIsLazyUnlimitedAndDoesNotAssumeImmutability()
        {
        var config = parse("").evaluate(NONE);
        assertFalse(config.eager());
        assertFalse(config.assumeImmutable());
        assertSame(Materializations.FIXED, config.weigher());
        assertNull(config.newBudget());
        }

    @Test
    public void resolveEachCacheSeparately()
        {
        var scheme = parse("""
                <population>{mode lazy}</population>
                <high-units>{limit 100}</high-units>
                <assume-immutable>{immutable false}</assume-immutable>
                """);
        var first = scheme.evaluate(name -> switch (name)
            {
            case "mode"      -> new Parameter(name, "eager");
            case "limit"     -> new Parameter(name, 12);
            case "immutable" -> new Parameter(name, true);
            default          -> null;
            });
        var second = scheme.evaluate(NONE);
        assertTrue(first.eager());
        assertTrue(first.assumeImmutable());
        assertEquals(12, first.newBudget().limit());
        assertFalse(second.eager());
        assertFalse(second.assumeImmutable());
        assertEquals(100, second.newBudget().limit());
        }

    @Test
    public void identicalSettingsDoNotShareRetentionOrResize()
        {
        var config = parse("<high-units>2</high-units>").evaluate(NONE);
        var first  = config.newBudget();
        var second = config.newBudget();
        var state  = new Materializations(first, null);
        var key    = new Binary(new byte[] {1});
        assertTrue(state.publish(key, state.acquire(key), "value", 50, false));
        first.resize(1);
        assertEquals(1, first.units());
        assertEquals(0, second.units());
        assertEquals(2, second.limit());
        state.retire();
        }

    @Test
    public void binaryUsesSerializedLengthsAndAllowsLongLimits()
        {
        var config = parse("""
                <population>eager</population>
                <high-units>9223372036854775807</high-units>
                <unit-calculator>binary</unit-calculator>
                """).evaluate(NONE);
        var budget = config.newBudget();
        var state  = new Materializations(budget, null);
        var key    = new Binary(new byte[] {1, 2});
        assertTrue(config.eager());
        assertEquals(Long.MAX_VALUE, budget.limit());
        assertTrue(state.publish(key, state.acquire(key), "value", 50, false));
        assertEquals(64 + 2 + 50, budget.units());
        state.retire();
        }

    @Test
    public void neverTreatInvalidLimitsAsUnlimited()
        {
        for (String limit : new String[] {"", " ", "0", "-1", "1.2", "2M", "9223372036854775808",
                                          "{missing}", "{bad 0}"})
            {
            var error = assertThrows(ConfigurationException.class,
                    () -> parse("<high-units>" + limit + "</high-units>").evaluate(NONE));
            assertTrue(error.getProblem(), error.getProblem().contains("high-units"));
            }
        }

    @Test
    public void rejectUnknownDuplicateAndUnsupportedSettings()
        {
        for (String xml : new String[] {"unexpected text", "<high-unit>20</high-unit>",
                "<high-units>1</high-units><high-units>2</high-units>",
                "<population>soon</population>", "<assume-immutable>maybe</assume-immutable>",
                "<unit-calculator>unknown</unit-calculator>", "<unit-calculator><class-name>X</class-name></unit-calculator>",
                "<value-copier/>", "<assume-immutable>true</assume-immutable><value-copier/>"})
            {
            assertThrows(xml, ConfigurationException.class, () -> parse(xml).evaluate(NONE));
            }
        }

    private static Expression<MaterializationConfig> parse(String contents)
        {
        var deps = new DocumentProcessor.DefaultDependencies().setExpressionParser(ParameterMacroExpressionParser.INSTANCE);
        var xml  = XmlHelper.loadXml("<materialization-cache>" + contents + "</materialization-cache>");
        return new MaterializationConfig.Processor().process(new DefaultProcessingContext(deps), xml);
        }

    private static final ParameterResolver NONE = name -> null;
    }
