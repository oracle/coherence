/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.config.xml.processor;

import com.tangosol.coherence.config.scheme.LocalMapScheme;
import com.tangosol.config.ConfigurationException;
import com.tangosol.config.xml.ElementProcessor;
import com.tangosol.config.xml.ProcessingContext;
import com.tangosol.config.xml.XmlSimpleName;
import com.tangosol.run.xml.XmlElement;

/**
 * Process the backing-map-only local-map element.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@XmlSimpleName("local-map")
public class LocalMapProcessor implements ElementProcessor<LocalMapScheme>
    {
    @Override
    public LocalMapScheme process(ProcessingContext context, XmlElement element)
        {
        XmlElement parent = element.getParent();
        XmlElement service = parent == null ? null : parent.getParent();
        if (parent == null || !"backing-map-scheme".equals(parent.getQualifiedName().getLocalName())
                || service == null || !("distributed-scheme".equals(service.getQualifiedName().getLocalName())
                        || "federated-scheme".equals(service.getQualifiedName().getLocalName()))
                || !element.getElementList().isEmpty() || !element.getString().trim().isEmpty())
            {
            throw new ConfigurationException("local-map is an empty distributed backing-map element",
                    "Use <backing-map-scheme><local-map/></backing-map-scheme>.");
            }
        return new LocalMapScheme();
        }
    }
