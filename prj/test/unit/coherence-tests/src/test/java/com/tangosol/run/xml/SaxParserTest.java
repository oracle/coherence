/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.run.xml;

import com.oracle.coherence.testing.util.CoherenceModeHelper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import javax.xml.transform.Source;
import javax.xml.transform.Result;
import javax.xml.transform.stream.StreamSource;

import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import javax.xml.validation.ValidatorHandler;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.w3c.dom.ls.LSResourceResolver;

import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.DocumentHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.Parser;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;

import static org.hamcrest.CoreMatchers.anyOf;
import static org.hamcrest.CoreMatchers.containsString;
import static org.junit.Assert.*;

/**
 * Test class for SaxParser.
 *
 * @author pp  2011.02.01
 */
public class SaxParserTest
    {
    @Rule
    public TemporaryFolder m_tempFolder = new TemporaryFolder();

    @Before
    public void setup()
        {
        m_sOldMode = System.getProperty("coherence.mode");
        }

    @After
    public void cleanup()
        {
        CoherenceModeHelper.restore(m_sOldMode);
        SaxParser.resetForTesting();
        }

    // ----- test methods ---------------------------------------------------

    /**
     * Simple test to ensure that parsing and validation works.
     *
     * @throws Exception  if an exception is thrown while parsing
     *
     */
    @Test
    public void testValidateXsd()
            throws Exception
        {
        parseWithRootElement(LOCAL_LOCATION);
        parseWithRootElement(HTTP_LOCATION);
        parseWithRootElement(NO_LOCATION);
        }

    @Test
    public void testValidateTcpAcceptorBufferPools()
            throws Exception
        {
        validateTcpAcceptorBufferPools("8", "0");
        }

    @Test
    public void testValidateNegativeTcpAcceptorBufferPoolCapacity()
            throws Exception
        {
        validateTcpAcceptorBufferPools("-1", "0");
        }

    @Test
    public void testValidateXsdWithStrictCatalogUsesLocalResolver()
            throws Exception
        {
        String sOldResolve = System.getProperty("javax.xml.catalog.resolve");

        try
            {
            System.setProperty("javax.xml.catalog.resolve", "strict");
            try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
                {
                parseWithRootElement(LOCAL_LOCATION);
                parseWithRootElement(HTTP_LOCATION);
                }
            }
        finally
            {
            if (sOldResolve == null)
                {
                System.clearProperty("javax.xml.catalog.resolve");
                }
            else
                {
                System.setProperty("javax.xml.catalog.resolve", sOldResolve);
                }
            }
        }

    @Test
    public void testLegacyValidateXsdStillUsesRealParserAndLocalSchemas()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityCompatibility())
            {
            parseWithRootElement(LOCAL_LOCATION);
            parseWithRootElement(HTTP_LOCATION);
            }
        }

    /**
     * Test the {@link SaxParser#resolveSchemaSources(java.util.List)} to
     * ensure that HTTP URLs are converted to local resources.
     *
     * @throws Exception
     */
    @Test
    public void testResolveSchemaSources()
            throws Exception
        {
        SaxParser parser = new SaxParser();
        String[]  asUri  = new String[] {"coherence-cache-config.xsd",
                                         "http://xmlns.oracle.com/coherence/coherence-cache-config.xsd"};

        Source[] aSources = parser.resolveSchemaSources(Arrays.asList(asUri));
        assertEquals(2, aSources.length);
        for (int i = 0; i < aSources.length; i++)
            {
            String sUri = aSources[i].getSystemId();
            assertTrue(sUri.endsWith("coherence-cache-config.xsd"));
            assertFalse(sUri.startsWith("http"));
            }
        }

    @Test
    public void testResolveSchemaSourcesClosesOpenedStreamWhenLaterUriIsMissing()
            throws Exception
        {
        checkSchemaStreamCleanup("coherence-missing-schema.xsd", false);
        }

    @Test
    public void testResolveSchemaSourcesPreservesOpenFailure()
            throws Exception
        {
        // a valid file URL whose stream cannot be opened
        checkSchemaStreamCleanup(new File(m_tempFolder.getRoot(), "missing.xsd").toURI().toString(), true);
        }

    /**
     * Track close calls directly, independently of file locking and garbage collection.
     */
    @SuppressWarnings("deprecation")
    private void checkSchemaStreamCleanup(String sMissing, boolean fFailClose)
            throws Exception
        {
        AtomicInteger cOpened = new AtomicInteger();
        AtomicInteger cClosed = new AtomicInteger();
        IOException   eClose  = new IOException("first close failed");
        URL           url     = new URL(null, "file:/tracked-schema.xsd", new URLStreamHandler()
            {
            @Override
            protected URLConnection openConnection(URL url)
                {
                return new URLConnection(url)
                    {
                    @Override
                    public void connect()
                        {
                        }

                    @Override
                    public InputStream getInputStream()
                        {
                        cOpened.incrementAndGet();
                        return new ByteArrayInputStream(new byte[] {'<'})
                            {
                            @Override
                            public void close() throws IOException
                                {
                                if (cClosed.incrementAndGet() == 1 && fFailClose)
                                    {
                                    throw eClose;
                                    }
                                }
                            };
                        }
                    };
                }
            });

        Thread      thread = Thread.currentThread();
        ClassLoader loader = thread.getContextClassLoader();
        String      sLocal = "coherence-tracked-schema.xsd";
        try
            {
            thread.setContextClassLoader(new ClassLoader(loader)
                {
                @Override
                protected URL findResource(String sName)
                    {
                    return sLocal.equals(sName) ? url : null;
                    }
                });

            SaxParser   parser = new SaxParser();
            IOException e      = expectIOException(() -> parser.resolveSchemaSources(
                    Arrays.asList(sLocal, sLocal, sMissing)));
            assertThat(e.getMessage(), containsString(sMissing));
            assertEquals(2, cOpened.get());
            assertEquals(2, cClosed.get());
            if (fFailClose)
                {
                assertTrue(e.getCause() instanceof IOException);
                assertArrayEquals(new Throwable[] {eClose}, e.getSuppressed());
                }

            Source[] aSources = parser.resolveSchemaSources(Arrays.asList(sLocal));
            try (InputStream in = ((StreamSource) aSources[0]).getInputStream())
                {
                assertEquals(3, cOpened.get());
                assertEquals(2, cClosed.get());
                assertEquals('<', in.read());
                }
            assertEquals(3, cClosed.get());
            }
        finally
            {
            thread.setContextClassLoader(loader);
            }
        }

    @Test
    public void testProdValidateXsdDoesNotDereferenceJarHttpSchemaLocation()
            throws Exception
        {
        try (LoopbackRequestCounter counter = new LoopbackRequestCounter();
             CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            IOException e = expectIOException(() -> validateXmlWithSchemaLocation(
                    "jar:http://127.0.0.1:" + counter.getPort() + "/evil.jar!/external.xsd"));

            assertThat(e.getMessage(), containsString("external.xsd"));
            assertEquals(0, counter.getRequestCount());
            }
        }

    @Test
    public void testProdValidateXsdPreservesLocalJarFileSchemaLocation()
            throws Exception
        {
        File fileJar = m_tempFolder.newFile("schemas.jar");

        try (JarOutputStream out = new JarOutputStream(new FileOutputStream(fileJar)))
            {
            out.putNextEntry(new JarEntry("schema.xsd"));
            out.write(TEST_SCHEMA.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            }

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            validateXmlWithSchemaLocation("jar:" + fileJar.toURI().toURL() + "!/schema.xsd");
            }
        }

    /**
     * Test to ensure that parse exceptions are thrown.
     */
    @Test
    public void testParseException()
            throws Exception
        {
        String sXml = "<?xml version=\"1.0\"?>"
            + LOCAL_LOCATION
            + "  <distributed-scheme>"
            + "  </distributed-scheme>"
            + "  <caching-schemes>"
            + "    <distributed-scheme>"
            + "    </distributed-scheme>"
            + "  </caching-schemes>"
            + "</cache-config>";

        SaxParser    saxParser    = new SaxParser();
        SimpleParser simpleParser = new SimpleParser(false);
        XmlDocument  xml          = simpleParser.parseXml(sXml);

        try
            {
            saxParser.validateXsd(sXml, xml);
            fail("Expected parse error");
            }
        catch (Exception e)
            {
            }
        }

    @Test
    public void testDevAndProdRejectDoctype()
            throws Exception
        {
        assertDevAndProdRejectXml("<!DOCTYPE root [<!ELEMENT root ANY>]><root/>");
        }

    @Test
    public void testDevAndProdRejectExternalGeneralEntity()
            throws Exception
        {
        assertDevAndProdRejectXml("<!DOCTYPE root [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><root>&xxe;</root>");
        }

    @Test
    public void testDevAndProdRejectExternalParameterEntity()
            throws Exception
        {
        assertDevAndProdRejectXml("<!DOCTYPE root [<!ENTITY % xxe SYSTEM \"file:///etc/passwd\">%xxe;]><root/>");
        }

    @Test
    public void testDevFailsClosedWhenParserProtectionUnsupported()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(
                    () -> SaxParser.configureRequiredParserProtections(new UnsupportedParser()));
            assertThat(e.getMessage(), containsString(FEATURE_DISALLOW_DOCTYPE));
            }
        }

    @Test
    public void testLegacyContinuesWhenParserProtectionUnsupported()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityCompatibility())
            {
            SaxParser.configureRequiredParserProtections(new UnsupportedParser());
            }
        }

    @Test
    public void testDevFailsClosedWhenSchemaFactoryProtectionUnsupported()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(
                    () -> SaxParser.configureRequiredSchemaFactoryProtections(new UnsupportedSchemaFactory()));
            assertThat(e.getMessage(), containsString(XML_ACCESS_EXTERNAL_DTD));
            }
        }

    @Test
    public void testDevFailsClosedWhenValidatorProtectionUnsupported()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(
                    () -> SaxParser.configureRequiredValidatorProtections(new UnsupportedValidator()));
            assertThat(e.getMessage(), containsString(XML_ACCESS_EXTERNAL_DTD));
            }
        }

    @Test
    public void testUnsupportedSchemaFactoryRetriesWithJdk()
            throws Exception
        {
        File fileSchema = m_tempFolder.newFile();
        Files.writeString(fileSchema.toPath(), TEST_SCHEMA);
        SchemaFactory schemaFactory = new UnsupportedSchemaFactory()
            {
            @Override
            public void setProperty(String sName, Object oValue)
                    throws SAXNotSupportedException
                {
                assertEquals("", oValue);
                if (XML_ACCESS_EXTERNAL_SCHEMA.equals(sName))
                    {
                    throw new SAXNotSupportedException(sName);
                    }
                assertEquals(XML_ACCESS_EXTERNAL_DTD, sName);
                }
            };
        AtomicInteger cRetries = new AtomicInteger();

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            new SaxParser().validateXsd("<root xmlns=\"urn:test\">value</root>",
                    List.of(fileSchema.getAbsolutePath()), schemaFactory, () ->
                        {
                        cRetries.incrementAndGet();
                        return SchemaFactory.newDefaultInstance();
                        });
            assertEquals(1, cRetries.get());
            }
        }

    @Test
    public void testUnsupportedValidatorReopensSchemaSourcesForJdk()
            throws Exception
        {
        SchemaFactory schemaFactory = schemaFactoryWithValidator(new UnsupportedValidator());
        AtomicInteger cOpened = new AtomicInteger();
        AtomicBoolean fFirstClosed = new AtomicBoolean();
        SaxParser parser = new SaxParser()
            {
            @Override
            protected Source[] resolveSchemaSources(List<String> listSchemaUris)
                {
                if (cOpened.incrementAndGet() == 1)
                    {
                    return new Source[] {new StreamSource(new StringReader(TEST_SCHEMA)
                        {
                        @Override
                        public void close()
                            {
                            fFirstClosed.set(true);
                            super.close();
                            }
                        })};
                    }
                assertTrue("The first schema source must be closed before reopening", fFirstClosed.get());
                return new Source[] {new StreamSource(new StringReader(TEST_SCHEMA))};
                }
            };

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            parser.validateXsd("<root xmlns=\"urn:test\">value</root>",
                    List.of("schema.xsd"), schemaFactory, SchemaFactory::newDefaultInstance);
            assertEquals(2, cOpened.get());
            }
        }

    @Test
    public void testSchemaValidationFailsClosedWhenFallbackRejectsProperty()
            throws Exception
        {
        AtomicInteger cRetries = new AtomicInteger();
        SaxParser parser = new SaxParser()
            {
            @Override
            protected Source[] resolveSchemaSources(List<String> listSchemaUris)
                {
                throw new AssertionError("Schema sources must only be opened after applying both properties");
                }
            };

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(() -> parser.validateXsd("<root/>",
                    List.of("unused.xsd"), new UnsupportedSchemaFactory(), () ->
                        {
                        cRetries.incrementAndGet();
                        return new UnsupportedSchemaFactory();
                        }));
            assertEquals(1, cRetries.get());
            assertThat(e.getMessage(), containsString(XML_ACCESS_EXTERNAL_DTD));
            assertTrue(e.getCause() instanceof SAXNotRecognizedException);
            assertEquals(1, e.getSuppressed().length);
            assertTrue(e.getSuppressed()[0].getCause() instanceof SAXNotRecognizedException);
            }
        }

    @Test
    public void testSchemaValidationFailsClosedWhenFallbackValidatorRejectsProperty()
            throws Exception
        {
        File fileSchema = m_tempFolder.newFile();
        Files.writeString(fileSchema.toPath(), TEST_SCHEMA);

        SAXNotRecognizedException rejection = new SAXNotRecognizedException(XML_ACCESS_EXTERNAL_SCHEMA);
        RecordingValidator validator = new RecordingValidator()
            {
            @Override
            public void setProperty(String sName, Object oValue)
                    throws SAXNotRecognizedException
                {
                super.setProperty(sName, oValue);
                if (XML_ACCESS_EXTERNAL_SCHEMA.equals(sName))
                    {
                    throw rejection;
                    }
                }

            @Override
            public void validate(Source source, Result result)
                {
                fail("Document validation must stop when the fallback validator rejects a required property");
                }
            };
        AtomicInteger cRetries = new AtomicInteger();

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(() -> new SaxParser().validateXsd(
                    "<root xmlns=\"urn:test\">value</root>", List.of(fileSchema.getAbsolutePath()),
                    new UnsupportedSchemaFactory(), () ->
                        {
                        cRetries.incrementAndGet();
                        return schemaFactoryWithValidator(validator);
                        }));
            assertThat(e.getMessage(), containsString(XML_ACCESS_EXTERNAL_SCHEMA));
            assertSame(rejection, e.getCause());
            assertEquals(Map.of(XML_ACCESS_EXTERNAL_DTD, "", XML_ACCESS_EXTERNAL_SCHEMA, ""),
                    validator.m_mapProperties);
            assertEquals(1, cRetries.get());
            }
        }

    @Test
    public void testSchemaValidationDoesNotRetryInvalidXml()
            throws Exception
        {
        File fileSchema = m_tempFolder.newFile();
        Files.writeString(fileSchema.toPath(), TEST_SCHEMA);

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            expectSaxException(() -> new SaxParser().validateXsd("<unknown xmlns=\"urn:test\"/>",
                    List.of(fileSchema.getAbsolutePath()), SchemaFactory.newDefaultInstance(), () ->
                        {
                        throw new AssertionError("Schema validation errors must not trigger a provider fallback");
                        }));
            }
        }

    @Test
    public void testRequiredProtectionSetAppliesToParserAndValidatorPaths()
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            RecordingParser parser = new RecordingParser();
            RecordingValidator validator = new RecordingValidator();

            SaxParser.configureRequiredParserProtections(parser);
            SaxParser.configureRequiredValidatorProtections(validator);

            assertEquals(Boolean.TRUE, parser.m_mapFeatures.get(FEATURE_DISALLOW_DOCTYPE));
            assertEquals(Boolean.FALSE, parser.m_mapFeatures.get(FEATURE_EXTERNAL_GENERAL_ENTITIES));
            assertEquals(Boolean.FALSE, parser.m_mapFeatures.get(FEATURE_EXTERNAL_PARAMETER_ENTITIES));
            assertEquals(Boolean.FALSE, parser.m_mapFeatures.get(FEATURE_LOAD_EXTERNAL_DTD));
            assertEquals("", validator.m_mapProperties.get(XML_ACCESS_EXTERNAL_DTD));
            assertEquals("", validator.m_mapProperties.get(XML_ACCESS_EXTERNAL_SCHEMA));
            }
        }

    @Test
    public void testParserCacheIsSecurityHardeningAware()
            throws Exception
        {
        Parser parserCompatibility;
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityCompatibility())
            {
            parserCompatibility = SaxParser.getParser();
            }

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            Parser parserHardened = SaxParser.getParser();
            assertNotSame(parserCompatibility, parserHardened);
            }
        }

    @Test
    public void testValidateXsdBlocksExternalSchemaInDev()
            throws Exception
        {
        File fileSchema = m_tempFolder.newFile("external-schema.xsd");
        Files.writeString(fileSchema.toPath(),
                "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" "
                + "targetNamespace=\"urn:test\" elementFormDefault=\"qualified\">"
                + "<xs:include schemaLocation=\"http://127.0.0.1:9/external.xsd\"/>"
                + "<xs:element name=\"root\" type=\"xs:string\"/>"
                + "</xs:schema>");

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(() -> validateXmlWithSchema(fileSchema));
            assertThat(e.getMessage(), containsString("accessExternalSchema"));
            }
        }

    @Test
    public void testValidateXsdBlocksExternalDtdInDev()
            throws Exception
        {
        File fileSchema = m_tempFolder.newFile("external-dtd.xsd");
        Files.writeString(fileSchema.toPath(),
                "<!DOCTYPE xs:schema SYSTEM \"http://127.0.0.1:9/external.dtd\">"
                + "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" "
                + "targetNamespace=\"urn:test\" elementFormDefault=\"qualified\">"
                + "<xs:element name=\"root\" type=\"xs:string\"/>"
                + "</xs:schema>");

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SAXException e = expectSaxException(() -> validateXmlWithSchema(fileSchema));
            assertExternalDtdBlocked(e);
            }
        }

    // ----- helper methods -------------------------------------------------

    /**
     * Parse a Coherence configuration XML document with the given
     * root element.  This element contains the XSD schema location
     * which is used to load the XSD for validation.
     *
     * @param sRootElement  the root element used in the test XML doc
     *
     * @throws Exception  if an exception is thrown while parsing
     */
    protected void parseWithRootElement(String sRootElement)
            throws Exception
        {
        String sXml = "<?xml version=\"1.0\"?>"
            + sRootElement
            + "  <caching-scheme-mapping>"
            + "    <cache-mapping>"
            + "      <cache-name>*</cache-name>"
            + "      <scheme-name>partitioned</scheme-name>"
            + "    </cache-mapping>"
            + "  </caching-scheme-mapping>"
            + "  <caching-schemes>"
            + "    <distributed-scheme>"
            + "      <scheme-name>partitioned</scheme-name>"
            + "      <backing-map-scheme>"
            + "        <local-scheme />"
            + "      </backing-map-scheme>"
            + "    </distributed-scheme>"
            + "  </caching-schemes>"
            + "</cache-config>";

        SaxParser    saxParser    = new SaxParser();
        SimpleParser simpleParser = new SimpleParser(false);
        XmlDocument  xml          = simpleParser.parseXml(sXml);

        saxParser.validateXsd(sXml, xml);
        }

    /**
     * Validate a cache configuration containing TCP acceptor buffer pools.
     *
     * @param sIncomingCapacity  the incoming buffer pool capacity
     * @param sOutgoingCapacity  the outgoing buffer pool capacity
     *
     * @throws Exception  if an exception is thrown while parsing
     */
    protected void validateTcpAcceptorBufferPools(String sIncomingCapacity, String sOutgoingCapacity)
            throws Exception
        {
        String sXml = "<?xml version=\"1.0\"?>"
            + LOCAL_LOCATION
            + "  <caching-schemes>"
            + "    <proxy-scheme>"
            + "      <scheme-name>tcp-proxy</scheme-name>"
            + "      <acceptor-config>"
            + "        <tcp-acceptor>"
            + "          <incoming-buffer-pool>"
            + "            <buffer-size>8KB</buffer-size>"
            + "            <buffer-type>heap</buffer-type>"
            + "            <capacity>" + sIncomingCapacity + "</capacity>"
            + "          </incoming-buffer-pool>"
            + "          <outgoing-buffer-pool>"
            + "            <buffer-size>16KB</buffer-size>"
            + "            <buffer-type>direct</buffer-type>"
            + "            <capacity>" + sOutgoingCapacity + "</capacity>"
            + "          </outgoing-buffer-pool>"
            + "        </tcp-acceptor>"
            + "      </acceptor-config>"
            + "    </proxy-scheme>"
            + "  </caching-schemes>"
            + "</cache-config>";

        SaxParser    saxParser    = new SaxParser();
        SimpleParser simpleParser = new SimpleParser(false);
        XmlDocument  xml          = simpleParser.parseXml(sXml);

        saxParser.validateXsd(sXml, xml);
        }

    private static void assertDevAndProdRejectXml(String sXml)
            throws Exception
        {
        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SaxParser.resetForTesting();
            expectSaxException(() -> new SaxParser().parseXml(sXml));
            }

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            SaxParser.resetForTesting();
            expectSaxException(() -> new SaxParser().parseXml(sXml));
            }
        }

    private static void assertExternalDtdBlocked(SAXException e)
        {
        String sMessage = e.getMessage();
        assertThat(sMessage, anyOf(
                containsString("accessExternalDTD"),
                containsString("CatalogResolver is enabled")));
        }

    private void validateXmlWithSchema(File fileSchema)
            throws Exception
        {
        validateXmlWithSchemaLocation(fileSchema.getAbsolutePath());
        }

    private void validateXmlWithSchemaLocation(String sSchemaLocation)
            throws Exception
        {
        String sXml = "<root xmlns=\"urn:test\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
                + "xsi:schemaLocation=\"urn:test " + sSchemaLocation + "\">value</root>";
        SimpleParser simpleParser = new SimpleParser(false);
        XmlDocument  xml          = simpleParser.parseXml(sXml);

        new SaxParser().validateXsd(sXml, xml);
        }

    private static SchemaFactory schemaFactoryWithValidator(Validator validator)
        {
        return new UnsupportedSchemaFactory()
            {
            @Override
            public void setProperty(String sName, Object oValue)
                {
                f_mapProperties.put(sName, oValue);
                }

            @Override
            public Schema newSchema(Source[] aSchemas)
                {
                assertEquals(Map.of(XML_ACCESS_EXTERNAL_DTD, "", XML_ACCESS_EXTERNAL_SCHEMA, ""), f_mapProperties);
                return new Schema()
                    {
                    @Override
                    public Validator newValidator()
                        {
                        return validator;
                        }

                    @Override
                    public ValidatorHandler newValidatorHandler()
                        {
                        throw new UnsupportedOperationException();
                        }
                    };
                }

            private final Map<String, Object> f_mapProperties = new HashMap<>();
            };
        }

    private static SAXException expectSaxException(CheckedRunnable runnable)
            throws Exception
        {
        try
            {
            runnable.run();
            fail("Expected SAXException");
            return null;
            }
        catch (SAXException e)
            {
            return e;
            }
        }

    private static IOException expectIOException(CheckedRunnable runnable)
            throws Exception
        {
        try
            {
            runnable.run();
            fail("Expected IOException");
            return null;
            }
        catch (IOException e)
            {
            return e;
            }
        }

    private interface CheckedRunnable
        {
        void run()
                throws Exception;
        }


    private static class UnsupportedParser
            implements Parser
        {
        @Override
        public void setLocale(java.util.Locale locale)
            {
            }

        @Override
        public void setEntityResolver(EntityResolver resolver)
            {
            }

        @Override
        public void setDTDHandler(DTDHandler handler)
            {
            }

        @Override
        public void setDocumentHandler(DocumentHandler handler)
            {
            }

        @Override
        public void setErrorHandler(ErrorHandler handler)
            {
            }

        @Override
        public void parse(InputSource input)
            {
            }

        @Override
        public void parse(String sSystemId)
            {
            }
        }


    private static class RecordingParser
            extends UnsupportedParser
            implements XMLReader
        {
        @Override
        public boolean getFeature(String sName)
            {
            Boolean FValue = m_mapFeatures.get(sName);
            return FValue != null && FValue;
            }

        @Override
        public void setFeature(String sName, boolean fValue)
            {
            m_mapFeatures.put(sName, fValue);
            }

        @Override
        public Object getProperty(String sName)
            {
            return null;
            }

        @Override
        public void setProperty(String sName, Object oValue)
            {
            }

        @Override
        public void setEntityResolver(EntityResolver resolver)
            {
            }

        @Override
        public EntityResolver getEntityResolver()
            {
            return null;
            }

        @Override
        public void setDTDHandler(DTDHandler handler)
            {
            }

        @Override
        public DTDHandler getDTDHandler()
            {
            return null;
            }

        @Override
        public void setContentHandler(ContentHandler handler)
            {
            }

        @Override
        public ContentHandler getContentHandler()
            {
            return null;
            }

        @Override
        public void setErrorHandler(ErrorHandler handler)
            {
            }

        @Override
        public ErrorHandler getErrorHandler()
            {
            return null;
            }

        @Override
        public void parse(InputSource input)
            {
            }

        @Override
        public void parse(String sSystemId)
            {
            }

        private final Map<String, Boolean> m_mapFeatures = new HashMap<>();
        }


    private static class UnsupportedSchemaFactory
            extends SchemaFactory
        {
        @Override
        public boolean isSchemaLanguageSupported(String sSchemaLanguage)
            {
            return true;
            }

        @Override
        public void setFeature(String sName, boolean fValue)
            {
            }

        @Override
        public boolean getFeature(String sName)
            {
            return false;
            }

        @Override
        public void setProperty(String sName, Object oValue)
                throws SAXNotRecognizedException, SAXNotSupportedException
            {
            throw new SAXNotRecognizedException("unsupported property: " + sName);
            }

        @Override
        public Schema newSchema(Source[] aSchemas)
            {
            return null;
            }

        @Override
        public Schema newSchema()
            {
            return null;
            }

        @Override
        public void setErrorHandler(ErrorHandler errorHandler)
            {
            }

        @Override
        public ErrorHandler getErrorHandler()
            {
            return null;
            }

        @Override
        public void setResourceResolver(LSResourceResolver resolver)
            {
            }

        @Override
        public LSResourceResolver getResourceResolver()
            {
            return null;
            }
        }


    private static class UnsupportedValidator
            extends Validator
        {
        @Override
        public void reset()
            {
            }

        @Override
        public void validate(Source source, Result result)
            {
            }

        @Override
        public void setProperty(String sName, Object oValue)
                throws SAXNotRecognizedException
            {
            throw new SAXNotRecognizedException("unsupported property: " + sName);
            }

        @Override
        public void setErrorHandler(ErrorHandler errorHandler)
            {
            }

        @Override
        public ErrorHandler getErrorHandler()
            {
            return null;
            }

        @Override
        public void setResourceResolver(LSResourceResolver resolver)
            {
            }

        @Override
        public LSResourceResolver getResourceResolver()
            {
            return null;
            }
        }


    private static class RecordingValidator
            extends UnsupportedValidator
        {
        @Override
        public void setProperty(String sName, Object oValue)
                throws SAXNotRecognizedException
            {
            m_mapProperties.put(sName, oValue);
            }

        private final Map<String, Object> m_mapProperties = new HashMap<>();
        }

    private static class LoopbackRequestCounter
            implements AutoCloseable
        {
        private LoopbackRequestCounter()
                throws IOException
            {
            f_server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            f_server.setSoTimeout(100);
            f_thread = new Thread(this::acceptRequests, "SaxParserTest-LoopbackRequestCounter");
            f_thread.setDaemon(true);
            f_thread.start();
            }

        private int getPort()
            {
            return f_server.getLocalPort();
            }

        private int getRequestCount()
            {
            return f_cRequests.get();
            }

        @Override
        public void close()
                throws IOException
            {
            f_fClosed.set(true);
            f_server.close();
            try
                {
                f_thread.join(1000);
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new IOException(e);
                }

            IOException e = f_error.get();
            if (e != null)
                {
                throw e;
                }
            }

        private void acceptRequests()
            {
            while (!f_fClosed.get())
                {
                try (Socket socket = f_server.accept())
                    {
                    f_cRequests.incrementAndGet();
                    }
                catch (SocketTimeoutException ignored)
                    {
                    }
                catch (IOException e)
                    {
                    if (!f_fClosed.get())
                        {
                        f_error.compareAndSet(null, e);
                        }
                    }
                }
            }

        private final ServerSocket                 f_server;
        private final Thread                       f_thread;
        private final AtomicBoolean                f_fClosed   = new AtomicBoolean();
        private final AtomicInteger                f_cRequests = new AtomicInteger();
        private final AtomicReference<IOException> f_error     = new AtomicReference<>();
        }

    /**
     * Cache configuration root element with HTTP schema location.
     */
    private static final String HTTP_LOCATION =
          "<cache-config xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
          + "xmlns=\"http://xmlns.oracle.com/coherence/coherence-cache-config\" "
          + "xsi:schemaLocation=\"http://xmlns.oracle.com/coherence/coherence-cache-config "
          + "http://xmlns.oracle.com/coherence/coherence-cache-config/1.0/coherence-cache-config.xsd\">";

    /**
     * Cache configuration root element with local schema location.
     */
    private static final String LOCAL_LOCATION =
          "<cache-config xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
          + "xmlns=\"http://xmlns.oracle.com/coherence/coherence-cache-config\" "
          + "xsi:schemaLocation=\"http://xmlns.oracle.com/coherence/coherence-cache-config "
          + "coherence-cache-config.xsd\">";

    /**
     * Cache configuration root element with NO schema location.
     */
    private static final String NO_LOCATION =
          "<cache-config xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
          + "xmlns=\"http://xmlns.oracle.com/coherence/coherence-cache-config\" "
          + "xsi:schemaLocation=\"http://xmlns.oracle.com/coherence/coherence-cache-config\">";

    private static final String FEATURE_DISALLOW_DOCTYPE =
            "http://apache.org/xml/features/disallow-doctype-decl";

    private static final String FEATURE_EXTERNAL_GENERAL_ENTITIES =
            "http://xml.org/sax/features/external-general-entities";

    private static final String FEATURE_EXTERNAL_PARAMETER_ENTITIES =
            "http://xml.org/sax/features/external-parameter-entities";

    private static final String FEATURE_LOAD_EXTERNAL_DTD =
            "http://apache.org/xml/features/nonvalidating/load-external-dtd";

    private static final String XML_ACCESS_EXTERNAL_DTD =
            "http://javax.xml.XMLConstants/property/accessExternalDTD";

    private static final String XML_ACCESS_EXTERNAL_SCHEMA =
            "http://javax.xml.XMLConstants/property/accessExternalSchema";

    private static final String TEST_SCHEMA =
            "<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" "
            + "targetNamespace=\"urn:test\" elementFormDefault=\"qualified\">"
            + "<xs:element name=\"root\" type=\"xs:string\"/>"
            + "</xs:schema>";

    private String m_sOldMode;
    }
