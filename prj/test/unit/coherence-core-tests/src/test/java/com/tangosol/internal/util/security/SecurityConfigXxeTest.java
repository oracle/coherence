/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util.security;

import org.junit.Test;

import org.w3c.dom.Document;

import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that the {@code DocumentBuilderFactory} used by {@link SecurityConfig}
 * to parse {@code META-INF/coherence/security-config.xml} is hardened against XML
 * External Entity (XXE) attacks: a DOCTYPE declaration is rejected, while a valid
 * security-config document still parses and validates against the schema.
 */
public class SecurityConfigXxeTest
    {
    private static final String NS =
            "http://xmlns.oracle.com/coherence/coherence-security-config";

    private static InputStream schema()
        {
        InputStream in =
                SecurityConfig.class.getResourceAsStream("/coherence-security-config.xsd");
        assertNotNull("coherence-security-config.xsd must be on the classpath", in);
        return in;
        }

    private static Document parse(String sXml) throws Exception
        {
        DocumentBuilderFactory factory =
                SecurityConfig.createHardenedDocumentBuilderFactory(schema());
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(
                new ByteArrayInputStream(sXml.getBytes(StandardCharsets.UTF_8)));
        }

    /**
     * A security-config that declares a DOCTYPE (the vehicle for an external
     * entity) must be rejected before any external resource is accessed. Without
     * the hardening in {@code createHardenedDocumentBuilderFactory}, the parser
     * would process the DOCTYPE and resolve the external entity (XXE); with it,
     * the parse fails because DOCTYPE declarations are disallowed.
     */
    @Test
    public void shouldRejectDoctypeDeclaration()
        {
        String sXml =
                "<?xml version='1.0'?>\n" +
                "<!DOCTYPE security-config [ <!ENTITY xxe SYSTEM" +
                " 'file:///nonexistent-xxe-target'> ]>\n" +
                "<security-config xmlns='" + NS + "' version='1.0'>\n" +
                "  <allowed-classes><class name='&xxe;' source='manual'/></allowed-classes>\n" +
                "</security-config>\n";

        SAXException e = assertThrows(SAXException.class, () -> parse(sXml));
        assertTrue(
                "expected a DOCTYPE-disallowed error, was: " + e.getMessage(),
                e.getMessage() != null && e.getMessage().contains("DOCTYPE"));
        }

    /**
     * A well-formed, schema-valid security-config must still parse under the
     * hardened factory (the hardening must not reject legitimate configuration).
     */
    @Test
    public void shouldParseValidSecurityConfig() throws Exception
        {
        String sXml =
                "<?xml version='1.0'?>\n" +
                "<security-config xmlns='" + NS + "' version='1.0'>\n" +
                "  <allowed-classes>\n" +
                "    <class name='com.example.Foo' source='manual'/>\n" +
                "    <class name='com.example.Bar' source='manual' executable='true'/>\n" +
                "  </allowed-classes>\n" +
                "</security-config>\n";

        Document document = parse(sXml);
        assertEquals(2, document.getElementsByTagNameNS(NS, "class").getLength());
        }
    }
