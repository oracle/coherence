/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.guides.compression;

import com.tangosol.net.CacheFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValueCompressionExampleTest
    {
    @ParameterizedTest(name = "partitioned={0}, streaming={1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void verifiesValuesAndCounters(boolean partitioned, boolean streaming) throws Exception
        {
        System.setProperty("example.partitioned", Boolean.toString(partitioned));
        System.setProperty("example.streaming", Boolean.toString(streaming));
        var result = ValueCompressionExample.run();
        assertEquals(18, result.entries());
        assertEquals("Active", result.compressed().get("CompressionState"));
        assertEquals("NotConfigured", result.raw().get("CompressionState"));
        long accepted = ((Number) result.compressed().get("CompressionAcceptedCount")).longValue();
        long received = ((Number) result.compressed().get("CompressionReceivedCount")).longValue();
        assertEquals(16, accepted + received);
        if (streaming)
            {
            assertEquals(16, received);
            }
        else
            {
            assertEquals(16, accepted);
            assertEquals(1, ((Number) result.compressed().get("CompressionRejectedCount")).longValue());
            assertTrue(((Number) result.compressed().get("CompressionSkippedCount")).longValue() >= 1);
            assertTrue(((Number) result.compressed().get("CompressionSavings")).doubleValue() > 0.8);
            }
        assertTrue(((Number) result.compressed().get("DecompressionBlockCount")).longValue() >= 16);
        result.raw().forEach((name, value) ->
            {
            if (value instanceof Number number) assertEquals(0.0, number.doubleValue(), name);
            });
        result.afterReset().forEach((name, value) ->
            {
            if (value instanceof Number number) assertEquals(0.0, number.doubleValue(), name);
            });
        assertEquals("Active", result.afterReset().get("CompressionState"));
        }

    @Test
    void validatesConfigurationAgainstPackagedSchema() throws Exception
        {
        var factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file,jar:file");
        var loader = ValueCompressionExample.class.getClassLoader();
        var schema = factory.newSchema(loader.getResource("coherence-cache-config.xsd"));
        try (var xml = loader.getResourceAsStream("compression-cache-config.xml"))
            {
            schema.newValidator().validate(new StreamSource(xml));
            }
        }

    @AfterEach
    void stopCluster()
        {
        // the standalone example closes its Coherence instance; reset the shared test JVM too
        CacheFactory.shutdown();
        System.clearProperty("example.partitioned");
        System.clearProperty("example.streaming");
        }
    }
