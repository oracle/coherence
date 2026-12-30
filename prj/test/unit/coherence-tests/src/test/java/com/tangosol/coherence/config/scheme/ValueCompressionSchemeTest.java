/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.config.scheme;

import com.tangosol.coherence.config.CacheMapping;
import com.tangosol.coherence.config.builder.MapBuilder.Dependencies;
import com.tangosol.coherence.config.unit.Seconds;
import com.tangosol.coherence.config.unit.Units;
import com.tangosol.config.expression.LiteralExpression;
import com.tangosol.config.expression.NullParameterResolver;
import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheService;
import com.tangosol.net.cache.LocalCache;
import com.tangosol.util.Binary;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

/**
 * Per-cache policy realization and unsupported backing map combinations.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class ValueCompressionSchemeTest
    {
    @Test
    public void shouldValidatePublicLayoutsAgainstPackagedSchema() throws Exception
        {
        var factory = javax.xml.validation.SchemaFactory.newInstance(javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file,jar:file");
        var schema = factory.newSchema(ValueCompressionScheme.class.getResource("/coherence-cache-config.xsd"));
        for (String backing : new String[] {
                "<partitioned>false</partitioned><value-compression><enabled>true</enabled></value-compression><local-scheme/>",
                "<partitioned>true</partitioned><value-compression><enabled>true</enabled></value-compression><local-scheme/>",
                "<value-compression><enabled>true</enabled></value-compression><read-write-backing-map-scheme>"
                        + "<internal-cache-scheme><local-scheme/></internal-cache-scheme></read-write-backing-map-scheme>",
                "<value-compression><enabled>false</enabled></value-compression><journal-scheme/>"})
            {
            String xml = "<cache-config xmlns=\"http://xmlns.oracle.com/coherence/coherence-cache-config\">"
                    + "<caching-schemes><distributed-scheme><scheme-name>compressed</scheme-name>"
                    + "<backing-map-scheme>" + backing + "</backing-map-scheme>"
                    + "</distributed-scheme></caching-schemes></cache-config>";
            schema.newValidator().validate(new javax.xml.transform.stream.StreamSource(new java.io.StringReader(xml)));
            }
        }

    @Test
    public void shouldScopePolicyToOneMappingAndLeaf()
        {
        var leaf = new LocalScheme();
        leaf.setHighUnits(new LiteralExpression<>(new Units(321)));
        leaf.setExpiryDelay(new LiteralExpression<>(new Seconds(45)));
        var backing = scheme.getBackingMapScheme();
        backing.setInnerScheme(leaf);
        assertSame(dependencies, resolve());
        policy.setEnabled(new LiteralExpression<>("true"));
        policy.setMinimumSize(new LiteralExpression<>(new Units("4KB")));
        policy.setMinimumSaving(new LiteralExpression<>(new Units(256)));
        policy.setMinimumSavingPercent(new LiteralExpression<>("15.25"));
        var scoped = resolve();
        policy.setEnabled(new LiteralExpression<>("false"));
        assertSame(dependencies, resolve());
        assertEquals(LocalCache.class, leaf.realizeMap(resolver, dependencies).getClass());
        assertEquals(LocalCache.class, new LocalScheme().realizeMap(resolver, scoped).getClass());
        var map = (CompressedLocalCache) leaf.realizeMap(resolver, scoped);
        assertNull(map.getCompressionPolicy().writePolicy());
        assertEquals(321, map.getHighUnits());
        assertEquals(45000, map.getExpiryDelay());
        assertEquals("lz4-v1/67108864/4096/256/1525", map.getCompressionPolicy().journalProfile());
        assertFalse(map.getCompressionPolicy().store(new Binary(new byte[4095])).isCompressed());
        assertTrue(map.getCompressionPolicy().store(new Binary(new byte[4096])).isCompressed());
        }

    @Test
    public void shouldRejectBeforeStartingServiceOrPollingForCacheId()
        {
        policy.setEnabled(new LiteralExpression<>("true"));
        policy.setCodec(new LiteralExpression<>("unknown"));
        scheme.getBackingMapScheme().setValueCompression(policy);
        var mapping = new CacheMapping("orders-*", "orders");
        assertThrows(ValueCompressionScheme.InvalidConfiguration.class, () -> mapping.validateScheme(scheme));
        assertThrows(ValueCompressionScheme.InvalidConfiguration.class, () -> scheme.realizeCache(resolver, dependencies));
        }

    @Test
    public void shouldRejectInvalidThresholdsAndCodec()
        {
        policy.setEnabled(new LiteralExpression<>("maybe"));
        invalid();
        policy.setEnabled(new LiteralExpression<>("true"));
        policy.setCodec(new LiteralExpression<>("unknown"));
        invalid();
        policy.setCodec(new LiteralExpression<>("LZ4"));
        for (String value : new String[]{"100.01", "-1", "12.555", "NaN"})
            {
            policy.setMinimumSavingPercent(new LiteralExpression<>(value));
            invalid();
            }
        policy.setMinimumSavingPercent(new LiteralExpression<>("12.5"));
        for (long size : new long[]{0, -1, 67108865, Long.MAX_VALUE})
            {
            policy.setMinimumSize(new LiteralExpression<>(new Units(size)));
            invalid();
            }
        policy.setMinimumSize(new LiteralExpression<>(new Units(1024)));
        policy.setMinimumSaving(new LiteralExpression<>(new Units(-1)));
        invalid();
        }

    @Test
    public void shouldRejectUnsupportedMapsAndBackups()
        {
        policy.setEnabled(new LiteralExpression<>("true"));
        var backing = scheme.getBackingMapScheme();
        backing.setInnerScheme(new RamJournalScheme());
        invalid();
        backing.setInnerScheme(new JournalScheme());
        assertThrows(ValueCompressionScheme.InvalidConfiguration.class,
                () -> policy.resolve(resolver, dependencies, scheme, true));
        var local = new LocalScheme();
        backing.setInnerScheme(local);
        local.setCacheStoreScheme(new CacheStoreScheme());
        invalid();
        local.setCacheStoreScheme(null);
        ((DistributedScheme.BackupConfig) scheme.getBackupMapConfig()).setType(new LiteralExpression<>("off-heap"));
        invalid();
        }

    @Test
    public void shouldAllowExplicitAfterSerializationSelection()
        {
        policy.setEnabled(new LiteralExpression<>("true"));
        LocalScheme leaf = new LocalScheme();
        scheme.getBackingMapScheme().setInnerScheme(leaf);
        policy.setStreamingWrites(new LiteralExpression<>("false"));
        var map = (CompressedLocalCache) leaf.realizeMap(resolver, resolve());
        assertNull(map.getCompressionPolicy().writePolicy());
        assertTrue(map.getCompressionPolicy().store(new Binary(new byte[5000])).isCompressed());
        policy.setStreamingWrites(new LiteralExpression<>("true"));
        var streaming = (CompressedLocalCache) leaf.realizeMap(resolver, resolve());
        assertNotNull(streaming.getCompressionPolicy().writePolicy());
        policy.setStreamingWrites(new LiteralExpression<>("maybe"));
        invalid();
        }

    @Test
    public void shouldRejectLocalMapAndFederatedStorage()
        {
        policy.setEnabled(new LiteralExpression<>("true"));
        scheme.getBackingMapScheme().setInnerScheme(new LocalMapScheme());
        invalid();

        // CE has no FederatedScheme. Exercise the service type check with an otherwise valid backing map.
        var federated = new DistributedScheme()
            {
            @Override
            public String getServiceType()
                {
                return "FederatedCache";
                }
            };
        var failure = assertThrows(ValueCompressionScheme.InvalidConfiguration.class,
                () -> policy.resolve(resolver, dependencies, federated, false));
        assertEquals("A distributed binary backing map is required", failure.getCause().getMessage());
        }

    @Test
    public void shouldRejectMaterializationBeforeServiceStartup()
        {
        scheme.getBackingMapScheme().setInnerScheme(new JournalScheme());
        scheme.getBackingMapScheme().setValueCompression(policy);
        scheme.setMaterializationCache(new LiteralExpression<>(new com.tangosol.internal.util.MaterializationConfig(
                false, false, 0, com.tangosol.internal.util.Materializations.FIXED, null, null)));
        for (String enabled : new String[]{"true", "false"})
            {
            policy.setEnabled(new LiteralExpression<>(enabled));
            assertThrows(ValueCompressionScheme.InvalidConfiguration.class,
                    () -> scheme.validateValueCompression(resolver, "orders"));
            }
        }

    @Test
    public void shouldRejectIgnoredLegacyFactoryPolicy()
        {
        for (String enabled : new String[]{"true", "false"})
            {
            var xml = com.tangosol.run.xml.XmlHelper.loadXml("""
                    <cache-config><caching-schemes><distributed-scheme>
                      <scheme-name>orders</scheme-name><backing-map-scheme>
                        <value-compression><enabled>%s</enabled></value-compression>
                        <local-scheme/>
                      </backing-map-scheme>
                    </distributed-scheme></caching-schemes></cache-config>
                    """.formatted(enabled));
            assertThrows(com.tangosol.config.ConfigurationException.class,
                    () -> new com.tangosol.net.DefaultConfigurableCacheFactory(xml));
            }
        }

    private Dependencies resolve()
        {
        return policy.resolve(resolver, dependencies, scheme, false);
        }

    private void invalid()
        {
        var failure = assertThrows(ValueCompressionScheme.InvalidConfiguration.class, this::resolve);
        assertTrue(failure.getMessage().contains("orders"));
        }

    private final ValueCompressionScheme policy = new ValueCompressionScheme();
    private final DistributedScheme scheme = new DistributedScheme();
    private final NullParameterResolver resolver = new NullParameterResolver();
    private final Dependencies dependencies = new Dependencies(null, mock(BackingMapManagerContext.class),
            getClass().getClassLoader(), "orders", CacheService.TYPE_DISTRIBUTED);
    }
