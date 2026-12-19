/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.config.xml.processor;

import com.tangosol.coherence.config.builder.ParameterizedBuilder;
import com.tangosol.coherence.config.builder.SSLSocketProviderDependenciesBuilder.HostnameVerifierBuilder;
import com.tangosol.coherence.config.xml.preprocessor.SSLHostnameVerifierPreprocessor;

import com.tangosol.config.ConfigurationException;
import com.tangosol.config.xml.ElementProcessor;
import com.tangosol.config.xml.ProcessingContext;
import com.tangosol.config.xml.XmlSimpleName;

import com.tangosol.run.xml.XmlElement;
import com.tangosol.run.xml.XmlHelper;
import com.tangosol.run.xml.XmlValue;

import javax.net.ssl.HostnameVerifier;

/**
 * An {@link ElementProcessor} that will parse and produce a
 * {@link HostnameVerifier} based on hostname-verifier configuration element.
 *
 * @author jf  2015.11.11
 * @since Coherence 12.2.1.1
 */
@XmlSimpleName("hostname-verifier")
public class SSLHostnameVerifierProcessor
        implements ElementProcessor<HostnameVerifierBuilder>
    {
    /**
     * {@inheritDoc}
     */
    @Override
    public HostnameVerifierBuilder process(ProcessingContext context, XmlElement xmlElement)
            throws ConfigurationException
        {
        if (XmlHelper.hasElement(xmlElement, "hostname-verifier"))
            {
            xmlElement = xmlElement.getElement("hostname-verifier");
            }
        HostnameVerifierBuilder builder = new HostnameVerifierBuilder();
        context.inject(builder, xmlElement);
        builder.setBuilder((ParameterizedBuilder<HostnameVerifier>)
                                   ElementProcessorHelper.processParameterizedBuilder(context, xmlElement));
        XmlElement xmlAction = xmlElement.getElement("action");
        if (xmlAction != null)
            {
            builder.setSystemPropertyDefault(xmlAction.getAttribute(
                    SSLHostnameVerifierPreprocessor.ATTR_SYSTEM_PROPERTY_DEFAULT) != null);
            XmlValue xmlMode = xmlAction.getAttribute("mode");
            if (xmlMode != null)
                {
                String sMode = xmlMode.getString().trim();
                if (!"all".equals(sMode) && !"compatibility".equals(sMode))
                    {
                    throw new ConfigurationException("Invalid hostname verifier action mode '" + sMode + "'.",
                            "Use 'compatibility' or 'all'.");
                    }
                builder.setAllowInHardenedMode("all".equals(sMode));
                }
            }
        return builder;
        }
    }
