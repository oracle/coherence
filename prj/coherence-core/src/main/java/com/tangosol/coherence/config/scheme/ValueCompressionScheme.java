/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.config.scheme;

import com.tangosol.coherence.config.builder.MapBuilder;
import com.tangosol.coherence.config.builder.MapBuilder.Dependencies;
import com.tangosol.coherence.config.unit.Units;
import com.tangosol.config.ConfigurationException;
import com.tangosol.config.annotation.Injectable;
import com.tangosol.config.expression.Expression;
import com.tangosol.config.expression.LiteralExpression;
import com.tangosol.config.expression.ParameterResolver;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.net.CacheService;

import java.math.BigDecimal;

/**
 * Per-cache compression of serialized values in partitioned backing maps.
 * Each backing map receives an immutable policy scoped to its cache mapping.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public final class ValueCompressionScheme
    {
    /** Enable new compressed writes. The default is false. */
    @Injectable("enabled")
    public void setEnabled(Expression<String> enabled)
        {
        m_enabled = enabled;
        }

    /** Permit negotiated streaming object puts; other operations keep ordinary output. */
    @Injectable("streaming-writes")
    public void setStreamingWrites(Expression<String> streaming)
        {
        m_streaming = streaming;
        }

    /** Select the codec for new writes. Only LZ4 is supported. */
    @Injectable("codec")
    public void setCodec(Expression<String> codec)
        {
        m_codec = codec;
        }

    /** Set the minimum eligible serialized payload size. */
    @Injectable("minimum-size")
    public void setMinimumSize(Expression<Units> size)
        {
        m_minimum = size;
        }

    /** Set the minimum absolute saving after framing. */
    @Injectable("minimum-saving")
    public void setMinimumSaving(Expression<Units> saving)
        {
        m_saving = saving;
        }

    /** Set the minimum saving as a percentage with up to two decimal places. */
    @Injectable("minimum-saving-percent")
    public void setMinimumSavingPercent(Expression<String> percent)
        {
        m_percent = percent;
        }

    /**
     * Resolve this policy without modifying the scheme shared by other caches.
     *
     * @param resolver       cache mapping parameters
     * @param dependencies   dependencies for the primary backing map
     * @param scheme         owning distributed scheme
     * @param partitioned    whether the map uses one leaf per partition
     * @return dependencies scoped to this map
     */
    public Dependencies resolve(ParameterResolver resolver, Dependencies dependencies,
            DistributedScheme scheme, boolean partitioned)
        {
        ValueCompression policy = policy(resolver, scheme, partitioned, dependencies.getCacheName());
        if (policy == null)
            {
            return dependencies;
            }
        if (!dependencies.isBinary() || dependencies.isBackup())
            {
            throw new InvalidConfiguration(dependencies.getCacheName(),
                    new IllegalArgumentException("A distributed binary backing map is required"));
            }
        CachingScheme primary = scheme.getBackingMapScheme().getInnerScheme();
        return new ScopedDependencies(dependencies,
                primary instanceof ReadWriteBackingMapScheme rw ? rw.getInternalScheme() : primary, policy);
        }

    /** Check a cache mapping before starting the service or requesting its cache ID. */
    void validate(ParameterResolver resolver, DistributedScheme scheme, String cache)
        {
        policy(resolver, scheme, scheme.getBackingMapScheme().isPartitioned(resolver, false), cache);
        }

    private ValueCompression policy(ParameterResolver resolver, DistributedScheme scheme,
            boolean partitioned, String cache)
        {
        try
            {
            String enabled = m_enabled.evaluate(resolver).trim();
            boolean reader = scheme != null && scheme.getBackingMapScheme().getInnerScheme() instanceof JournalScheme;
            if ((reader || "true".equalsIgnoreCase(enabled) || "1".equals(enabled))
                    && scheme != null && scheme.isMaterializationEnabled())
                {
                throw new IllegalArgumentException("value-compression cannot be combined with materialization-cache");
                }
            if ("false".equalsIgnoreCase(enabled) || "0".equals(enabled))
                {
                // Disabling new writes must keep a typed view of existing journal values.
                return scheme != null && scheme.getBackingMapScheme().getInnerScheme() instanceof JournalScheme
                        ? new ValueCompression(false, 1024, 64, 1250, ValueCompression.MAX_DECODED_SIZE, false) : null;
                }
            if (!"true".equalsIgnoreCase(enabled) && !"1".equals(enabled))
                {
                throw new IllegalArgumentException("enabled must be true or false");
                }
            if (!"lz4".equalsIgnoreCase(m_codec.evaluate(resolver).trim()))
                {
                throw new IllegalArgumentException("Only the lz4 codec is supported");
                }
            if (scheme == null || !CacheService.TYPE_DISTRIBUTED.equals(scheme.getServiceType()))
                {
                throw new IllegalArgumentException("A distributed binary backing map is required");
                }
            CachingScheme primary = scheme.getBackingMapScheme().getInnerScheme();
            int backup = scheme.getBackupMapConfig().resolveType(resolver, primary);
            if (backup != BackingMapScheme.ON_HEAP && backup != BackingMapScheme.JOURNAL)
                {
                throw new IllegalArgumentException("Use heap or Unified Persistence Journal backups");
                }
            CachingScheme leaf = primary;
            if (primary instanceof ReadWriteBackingMapScheme rw)
                {
                if (rw.getClass() != ReadWriteBackingMapScheme.class || rw.getCustomBuilder() != null)
                    {
                    throw new IllegalArgumentException("Custom read-write backing maps are unsupported");
                    }
                leaf = rw.getInternalScheme();
                }
            if (leaf instanceof LocalScheme local && local.getClass() == LocalScheme.class)
                {
                if (local.getCustomBuilder() != null || local.getCacheStoreScheme() != null)
                    {
                    throw new IllegalArgumentException("Use a built-in local-scheme and configure stores on the read-write backing map");
                    }
                }
            else if (!(leaf instanceof JournalScheme journal) || primary != leaf || partitioned
                    || journal.getClass() != JournalScheme.class || journal.getCustomBuilder() != null)
                {
                throw new IllegalArgumentException("Use local-scheme, a local read-write cache, or a direct journal-scheme");
                }

            BigDecimal percent = new BigDecimal(m_percent.evaluate(resolver).trim());
            int basisPoints = percent.movePointRight(2).intValueExact();
            String streaming = m_streaming.evaluate(resolver).trim();
            if (!"true".equalsIgnoreCase(streaming) && !"false".equalsIgnoreCase(streaming)
                    && !"1".equals(streaming) && !"0".equals(streaming))
                {
                throw new IllegalArgumentException("streaming-writes must be true or false");
                }
            ValueCompression policy = new ValueCompression(true,
                    Math.toIntExact(m_minimum.evaluate(resolver).getUnitCount()),
                    Math.toIntExact(m_saving.evaluate(resolver).getUnitCount()),
                    basisPoints, ValueCompression.MAX_DECODED_SIZE,
                    "true".equalsIgnoreCase(streaming) || "1".equals(streaming));
            ValueCompression.requireDecoder();
            return policy;
            }
        catch (RuntimeException e)
            {
            throw new InvalidConfiguration(cache, e);
            }
        }

    static ValueCompression policyFor(Dependencies dependencies, MapBuilder builder)
        {
        return dependencies instanceof ScopedDependencies scoped && scoped.f_leaf == builder
                ? scoped.f_policy : null;
        }

    /**
     * Failure to realize an explicitly selected compression policy must
     * propagate to the caller instead of falling back to a default map.
     */
    public static final class InvalidConfiguration extends ConfigurationException
        {
        public InvalidConfiguration(String cache, RuntimeException cause)
            {
            super("Invalid value-compression configuration for cache " + cache,
                    "Check the storage scheme, codec and compression thresholds", cause);
            }
        }

    private static final class ScopedDependencies extends Dependencies
        {
        ScopedDependencies(Dependencies source, MapBuilder leaf, ValueCompression policy)
            {
            super(source.getConfigurableCacheFactory(), source.getBackingMapManagerContext(),
                    source.getClassLoader(), source.getCacheName(), source.getServiceType(),
                    source.getMapListenersRegistry());
            setBlind(source.isBlind());
            f_leaf   = leaf;
            f_policy = policy;
            }

        private final MapBuilder       f_leaf;
        private final ValueCompression f_policy;
        }

    private Expression<String> m_enabled = new LiteralExpression<>("false");
    private Expression<String> m_streaming = new LiteralExpression<>("false");
    private Expression<String> m_codec   = new LiteralExpression<>("lz4");
    private Expression<Units>  m_minimum = new LiteralExpression<>(new Units(1024));
    private Expression<Units>  m_saving  = new LiteralExpression<>(new Units(64));
    private Expression<String> m_percent = new LiteralExpression<>("12.5");
    }
