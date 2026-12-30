/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.config.scheme;

import com.tangosol.config.ConfigurationException;
import com.tangosol.config.expression.ParameterResolver;
import com.tangosol.internal.util.MaterializationConfig;
import com.tangosol.internal.util.Materializations;
import com.tangosol.net.DefaultConfigurableCacheFactory;
import com.tangosol.net.ExtensibleConfigurableCacheFactory;
import com.tangosol.run.xml.XmlHelper;

import org.junit.Test;

import static org.junit.Assert.*;

/** Scheme resolution must agree across the extensible and legacy factories. */
public class MaterializationSchemeTest
    {
    @Test
    public void localMapPopulationAndLimitsAgreeAcrossFactories()
        {
        for (String population : new String[]{"lazy", "eager"})
            {
            for (boolean bounded : new boolean[]{false, true})
                {
                verify("<local-map/>", "<materialization-cache><population>" + population + "</population>"
                        + (bounded ? "<high-units>{size 500}</high-units>" : "") + "</materialization-cache>", provider ->
                    {
                    assertNull(provider.getMaterializationConfig("off"));
                    var inherited = provider.getMaterializationConfig("inherited");
                    assertEquals(population.equals("eager"), inherited.eager());
                    assertEquals(bounded ? 200 : 0, inherited.highUnits());
                    assertEquals(bounded ? 500 : 0, provider.getMaterializationConfig("sibling").highUnits());
                    var reset = provider.getMaterializationConfig("reset");
                    assertFalse(reset.eager());
                    assertNull(reset.newBudget());
                    });
                }
            }
        }

    @Test
    public void inheritReplaceAndResolvePerMapping()
        {
        verify(HEAP, """
                <materialization-cache>
                  <population>eager</population>
                  <unit-calculator>binary</unit-calculator>
                  <high-units>{size 500}</high-units>
                </materialization-cache>
                """, provider ->
            {
            assertNull(provider.getMaterializationConfig("off"));
            var inherited = provider.getMaterializationConfig("inherited");
            var sibling = provider.getMaterializationConfig("sibling");
            assertTrue(inherited.eager());
            assertSame(Materializations.BINARY, inherited.weigher());
            assertEquals(200, inherited.highUnits());
            assertEquals(500, sibling.highUnits());
            var reset = provider.getMaterializationConfig("reset");
            assertFalse(reset.eager());
            assertNull(reset.newBudget());
            assertSame(Materializations.FIXED, reset.weigher());
            });
        }

    @Test
    public void rejectInvalidLimitsAfterMacroResolution()
        {
        verify(HEAP, "<materialization-cache><high-units>{size -1}</high-units></materialization-cache>",
                provider ->
                    {
                    assertThrows(ConfigurationException.class, () -> provider.getMaterializationConfig("sibling"));
                    assertEquals(200, provider.getMaterializationConfig("inherited").highUnits());
                    });
        }

    @Test
    public void rejectUnsupportedMapsOnlyWhenEnabled()
        {
        for (String backing : new String[] {"<local-scheme/>", "<partitioned>true</partitioned>" + HEAP,
                "<class-scheme><class-name>java.util.HashMap</class-name></class-scheme>",
                "<partitioned>true</partitioned><local-map/>", "<sliding-expiry>true</sliding-expiry><local-map/>"})
            {
            verify(backing, "<materialization-cache/>", provider ->
                {
                assertNull(provider.getMaterializationConfig("off"));
                assertThrows(ConfigurationException.class, () -> provider.getMaterializationConfig("inherited"));
                });
            }
        }

    @Test
    public void rejectInvalidMappingBeforeServiceCreation()
        {
        var xml = XmlHelper.loadXml(config(HEAP, "<materialization-cache><high-units>0</high-units></materialization-cache>"));
        var factory = new ExtensibleConfigurableCacheFactory(ExtensibleConfigurableCacheFactory.DependenciesHelper.newInstance(xml));
        try
            {
            assertThrows(ConfigurationException.class, () -> factory.ensureCache("sibling", getClass().getClassLoader()));
            }
        finally
            {
            factory.dispose();
            }
        }

    @Test
    public void resolveBuildersOncePerStorageAndRejectConflictingSettings()
        {
        String instance = "<instance><class-name>" + TestPolicy.class.getName() + "</class-name></instance>";
        String copy     = "<value-copier>" + instance + "</value-copier>";
        String cost     = "<unit-calculator>" + instance + "</unit-calculator>";
        String limit    = "<high-units>4</high-units>";

        verify(HEAP, "<materialization-cache>" + copy + cost + limit + "</materialization-cache>", provider ->
            {
            TestPolicy.count = 0;
            var cfg = provider.getMaterializationConfig("inherited");
            assertEquals(0, TestPolicy.count);
            ClassLoader loader = getClass().getClassLoader();
            assertTrue(cfg.newCopier(loader) instanceof TestPolicy);
            assertEquals(4, cfg.newBudget(loader).limit());
            assertEquals(2, TestPolicy.count);
            assertNull(provider.getMaterializationConfig("reset").newCopier(loader));
            });

        for (String invalid : new String[]{copy + "<assume-immutable>true</assume-immutable>", cost})
            {
            verify(HEAP, "<materialization-cache>" + invalid + "</materialization-cache>", provider ->
                    assertThrows(ConfigurationException.class, () -> provider.getMaterializationConfig("inherited")));
            }
        }

    @Test
    public void enforcePolicyBeforeConstruction()
        {
        org.junit.Assume.assumeTrue(com.tangosol.io.internal.SerializationAllowlist.isProdMode());
        String instance = "<instance><class-name>" + Unlisted.class.getName() + "</class-name></instance>";
        for (String map : new String[] {HEAP, "<local-map/>", "<journal-scheme/>"})
            {
            verify(map, "<materialization-cache><value-copier>" + instance + "</value-copier>"
                    + "<unit-calculator>" + instance + "</unit-calculator><high-units>4</high-units>"
                    + "</materialization-cache>", provider ->
                {
                TestPolicy.count = 0;
                var cfg = provider.getMaterializationConfig("inherited");
                assertThrows(RuntimeException.class, () -> cfg.newCopier(getClass().getClassLoader()));
                assertThrows(RuntimeException.class, () -> cfg.newBudget(getClass().getClassLoader()));
                assertEquals(0, TestPolicy.count);
                });
            }
        }

    public static class Unlisted extends TestPolicy {}

    public static class TestPolicy implements com.tangosol.util.ValueCopier<Object>,
            com.tangosol.util.MaterializationUnitCalculator<Object>
        {
        public TestPolicy() { count++; }
        public Object copyForUpdate(Object value) { return new Object(); }
        public long calculateUnits(Object value) { return 2L; }
        static int count;
        }

    private void verify(String map, String settings, java.util.function.Consumer<MaterializationConfig.Provider> test)
        {
        String xml = config(map, settings);
        var legacy = new DefaultConfigurableCacheFactory(XmlHelper.loadXml(xml));
        var factory = new ExtensibleConfigurableCacheFactory(
                ExtensibleConfigurableCacheFactory.DependenciesHelper.newInstance(XmlHelper.loadXml(xml)));
        try
            {
            if (!map.contains("<journal-scheme"))
                {
                test.accept(legacy.new Manager());
                }
            test.accept(new ExtensibleConfigurableCacheFactory.Manager(factory)
                {
                @Override
                protected ParameterResolver getResolver(String cacheName)
                    {
                    return factory.getParameterResolver(cacheName, getClass().getClassLoader(), null);
                    }
                });
            }
        finally
            {
            factory.dispose();
            legacy.dispose();
            }
        }

    private static String config(String map, String settings)
        {
        return """
                <cache-config>
                  <caching-scheme-mapping>
                    <cache-mapping><cache-name>off</cache-name><scheme-name>base</scheme-name></cache-mapping>
                    <cache-mapping>
                      <cache-name>inherited</cache-name><scheme-name>child</scheme-name>
                      <init-params><init-param><param-name>size</param-name><param-value>200</param-value></init-param></init-params>
                    </cache-mapping>
                    <cache-mapping><cache-name>sibling</cache-name><scheme-name>child</scheme-name></cache-mapping>
                    <cache-mapping><cache-name>reset</cache-name><scheme-name>reset</scheme-name></cache-mapping>
                  </caching-scheme-mapping>
                  <caching-schemes>
                    <distributed-scheme>
                      <scheme-name>base</scheme-name><service-name>TestMaterialization</service-name>
                      <backing-map-scheme>%s</backing-map-scheme>
                    </distributed-scheme>
                    <distributed-scheme><scheme-name>parent</scheme-name><scheme-ref>base</scheme-ref>%s</distributed-scheme>
                    <distributed-scheme><scheme-name>child</scheme-name><scheme-ref>parent</scheme-ref></distributed-scheme>
                    <distributed-scheme>
                      <scheme-name>reset</scheme-name><scheme-ref>child</scheme-ref><materialization-cache/>
                    </distributed-scheme>
                  </caching-schemes>
                </cache-config>
                """.formatted(map, settings);
        }

    private static final String HEAP = "<class-scheme><class-name>com.tangosol.util.ObservableHashMap</class-name></class-scheme>";
    }
