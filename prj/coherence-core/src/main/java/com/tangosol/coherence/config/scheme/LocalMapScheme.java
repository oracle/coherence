/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.config.scheme;

import com.tangosol.config.expression.ParameterResolver;
import com.tangosol.internal.util.LocalMap;

/**
 * Build a direct, non-expiring binary primary backing map.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class LocalMapScheme extends AbstractLocalCachingScheme<LocalMap>
    {
    @Override
    public LocalMap realizeMap(ParameterResolver resolver, Dependencies dependencies)
        {
        if (!dependencies.isBinary() || dependencies.isBackup() || getCustomBuilder() != null)
            {
            throw new LocalMap.ConfigurationException("local-map is only a distributed primary backing map",
                    "Use <backing-map-scheme><local-map/></backing-map-scheme>.");
            }
        return new LocalMap();
        }
    }
