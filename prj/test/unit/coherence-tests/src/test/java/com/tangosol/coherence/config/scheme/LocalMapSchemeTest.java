/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.config.scheme;

import com.tangosol.coherence.config.builder.MapBuilder;
import com.tangosol.config.expression.NullParameterResolver;
import com.tangosol.config.expression.LiteralExpression;
import com.tangosol.internal.util.LocalMap;
import com.tangosol.net.*;
import com.tangosol.run.xml.XmlHelper;

import java.util.HashMap;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Configuration contracts for both cache factories.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapSchemeTest
    {
    @Test
    public void childCanReplaceLocalMapWithoutChangingItsParent()
        {
        String text = config("<local-map/>").replace("<scheme-ref>base</scheme-ref></distributed-scheme>",
                "<scheme-ref>base</scheme-ref><backing-map-scheme><local-scheme/>"
                        + "</backing-map-scheme></distributed-scheme>");
        var factory = new ExtensibleConfigurableCacheFactory(
                ExtensibleConfigurableCacheFactory.DependenciesHelper.newInstance(XmlHelper.loadXml(text)));
        var legacy = new DefaultConfigurableCacheFactory(XmlHelper.loadXml(text));
        try
            {
            var child = (DistributedScheme) factory.getCacheConfig().findSchemeByCacheName("test");
            assertTrue(child.getBackingMapScheme().getInnerScheme() instanceof LocalScheme);
            var parent = (DistributedScheme) factory.getCacheConfig().findSchemeBySchemeName("base");
            assertTrue(parent.getBackingMapScheme().getInnerScheme() instanceof LocalMapScheme);
            var info = legacy.findSchemeMapping("test");
            var context = mock(BackingMapManagerContext.class);
            assertTrue(legacy.configureBackingMap(info, legacy.resolveScheme(info), context,
                    getClass().getClassLoader(), new HashMap<>()) instanceof com.tangosol.net.cache.LocalCache);
            }
        finally
            {
            factory.dispose();
            legacy.dispose();
            }
        }

    @Test
    public void schemaAllowsOnlyTheBackingMapElement() throws Exception
        {
        var schema = javax.xml.validation.SchemaFactory.newInstance(javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(getClass().getClassLoader().getResource("coherence-cache-config.xsd"));
        String valid = config("<local-map/>").replace("<cache-config>",
                "<cache-config xmlns=\"http://xmlns.oracle.com/coherence/coherence-cache-config\">");
        schema.newValidator().validate(new javax.xml.transform.stream.StreamSource(new java.io.StringReader(valid)));
        for (String invalid : new String[]{valid.replace("<local-map/>", "<local-map><high-units>10</high-units></local-map>"),
                valid.replace("<local-map/>", "<local-map/><local-scheme/>"),
                valid.replace("<local-map/>", "<overflow-scheme><front-scheme><local-map/></front-scheme>"
                        + "<back-scheme><local-scheme/></back-scheme></overflow-scheme>")})
            {
            assertThrows(org.xml.sax.SAXException.class, () -> schema.newValidator().validate(
                    new javax.xml.transform.stream.StreamSource(new java.io.StringReader(invalid))));
            }
        }

    @Test
    public void bothFactoriesResolveInheritedBackingMap()
        {
        var xml = XmlHelper.loadXml(config("<local-map/>"));
        var modern = new ExtensibleConfigurableCacheFactory(
                ExtensibleConfigurableCacheFactory.DependenciesHelper.newInstance(xml));
        var legacy = new DefaultConfigurableCacheFactory(XmlHelper.loadXml(config("<local-map/>")));
        try
            {
            var resolver = new NullParameterResolver();
            var context = mock(BackingMapManagerContext.class);
            when(context.getCacheService()).thenReturn(mock(DistributedCacheService.class));
            var scheme = (DistributedScheme) modern.getCacheConfig().findSchemeByCacheName("test");
            var backing = scheme.getBackingMapScheme();
            assertTrue(backing.getInnerScheme() instanceof LocalMapScheme);
            assertFalse(backing.isPartitioned(resolver, true));
            assertTrue(backing.realizeMap(resolver, new MapBuilder.Dependencies(
                    modern, context, getClass().getClassLoader(), "test", CacheService.TYPE_DISTRIBUTED))
                    instanceof LocalMap);
            var info = legacy.findSchemeMapping("test");
            assertTrue(legacy.configureBackingMap(info, legacy.resolveScheme(info),
                    context, getClass().getClassLoader(), new HashMap<>()) instanceof LocalMap);
            assertFalse(DefaultConfigurableCacheFactory.isPutAllOptimized(new LocalMap()));
            }
        finally
            {
            modern.dispose();
            legacy.dispose();
            }
        }

    @Test
    public void rejectPartitioningAndSlidingExpiry()
        {
        var resolver = new NullParameterResolver();
        for (String partitioned : new String[]{"true", "observable"})
            {
            var scheme = new BackingMapScheme();
            scheme.setInnerScheme(new LocalMapScheme());
            scheme.setPartitioned(new LiteralExpression<>(partitioned));
            assertThrows(RuntimeException.class, () -> scheme.isPartitioned(resolver, false));
            }
        var scheme = new BackingMapScheme();
        scheme.setInnerScheme(new LocalMapScheme());
        scheme.setSlidingExpiry(new LiteralExpression<>(true));
        assertThrows(RuntimeException.class, () -> scheme.isPartitioned(resolver, false));
        }

    @Test
    public void rejectUnsupportedElementContentAndContexts()
        {
        for (String map : new String[]{"<local-map>ignored</local-map>",
                "<local-map><expiry-delay>1s</expiry-delay></local-map>",
                "<overflow-scheme><front-scheme><local-map/></front-scheme>"
                        + "<back-scheme><local-scheme/></back-scheme></overflow-scheme>",
                "<read-write-backing-map-scheme><internal-cache-scheme><local-map/>"
                        + "</internal-cache-scheme></read-write-backing-map-scheme>"})
            {
            assertThrows(RuntimeException.class, () -> ExtensibleConfigurableCacheFactory.DependenciesHelper
                    .newInstance(XmlHelper.loadXml(config(map))));
            }
        assertThrows(RuntimeException.class, () -> new LocalMapScheme().realizeMap(new NullParameterResolver(),
                new MapBuilder.Dependencies(null, null, getClass().getClassLoader(), "test", CacheService.TYPE_LOCAL)));
        var prefixed = XmlHelper.loadXml("<c:distributed-scheme xmlns:c=\"http://xmlns.oracle.com/coherence/coherence-cache-config\">"
                + "<c:backing-map-scheme><c:local-map/></c:backing-map-scheme></c:distributed-scheme>");
        assertNotNull(new com.tangosol.coherence.config.xml.processor.LocalMapProcessor()
                .process(null, prefixed.getElement("c:backing-map-scheme").getElement("c:local-map")));
        }

    private static String config(String map)
        {
        return """
                <cache-config>
                  <caching-scheme-mapping>
                    <cache-mapping><cache-name>test</cache-name><scheme-name>child</scheme-name></cache-mapping>
                  </caching-scheme-mapping>
                  <caching-schemes>
                    <distributed-scheme><scheme-name>base</scheme-name><service-name>LocalMapTest</service-name>
                      <backing-map-scheme>%s</backing-map-scheme>
                    </distributed-scheme>
                    <distributed-scheme><scheme-name>child</scheme-name><scheme-ref>base</scheme-ref></distributed-scheme>
                  </caching-schemes>
                </cache-config>
                """.formatted(map);
        }
    }
