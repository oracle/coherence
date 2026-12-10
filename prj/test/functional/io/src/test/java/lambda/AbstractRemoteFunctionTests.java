/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package lambda;

import com.oracle.bedrock.runtime.LocalPlatform;

import com.tangosol.internal.util.invoke.Lambdas;

import com.tangosol.internal.util.invoke.Lambdas.SerializationMode;
import com.tangosol.io.pof.PortableException;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;

import com.tangosol.util.WrapperException;

import common.AbstractFunctionalTest;
import common.SystemPropertyIsolation;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;

import java.io.File;

import java.net.URL;

import java.security.CodeSource;
import java.security.ProtectionDomain;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * AbstractRemoteFunctionTests to ensure lambda serialization functions both with POF
 * enabled and disabled and with dynamic or static lambdas.
 * <p>
 * When dynamic lambdas are disabled, for static lambdas to work, the client
 * test classes must be included in server classpath for static lambdas to
 * deserialize properly.
 *
 * @author hr  2015.06.09
 * @author jf  2020.06.16
 */
abstract public class AbstractRemoteFunctionTests
        extends AbstractFunctionalTest
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Construct {@link AbstractRemoteFunctionTests} configured with various parameters.
     *
     * @param fPOF                           use POF serialization if true
     * @param fServerDisableDynamicLambdas  disable dynamic lambda functionality in cache server
     * @param fClientDisableDynamicLambdas  disable dynamic lambda functionality in client
     */
    public AbstractRemoteFunctionTests(boolean fPOF, boolean fServerDisableDynamicLambdas, boolean fClientDisableDynamicLambdas)
        {
        this(fPOF, fServerDisableDynamicLambdas, fClientDisableDynamicLambdas, false);
        }

    /**
     * Construct {@link AbstractRemoteFunctionTests} configured with various parameters.
     *
     * @param fPOF                                use POF serialization if true
     * @param fServerDynamicLambdasDisabled       disable dynamic lambda functionality in cache server
     * @param fClientDynamicLambdasDisabled       disable dynamic lambda functionality in client
     * @param fIncludeTestClassInServerClasspath  when {@code true}, allow static lambdas to work by including this class in server classpath.
     */
    public AbstractRemoteFunctionTests(boolean fPOF, boolean fServerDynamicLambdasDisabled, boolean fClientDynamicLambdasDisabled, boolean fIncludeTestClassInServerClasspath)
        {
        m_fPOF                               = fPOF;
        m_fServerDynamicLambdasDisabled      = fServerDynamicLambdasDisabled;
        m_fClientDynamicLambdaDisabled       = fClientDynamicLambdasDisabled;
        m_fIncludeTestClassInServerClasspath = fIncludeTestClassInServerClasspath;
        m_propsForServer                     = new Properties();

        if (m_fPOF)
            {
            m_propsForServer.setProperty("coherence.pof.enabled", "true");
            System.setProperty("coherence.pof.enabled", "true");
            }

        m_propsForServer.setProperty(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY,
                m_fServerDynamicLambdasDisabled ? SerializationMode.STATIC.name() : SerializationMode.DYNAMIC.name());

        System.setProperty(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY,
            m_fClientDynamicLambdaDisabled ? SerializationMode.STATIC.name() : SerializationMode.DYNAMIC.name());


        System.out.println("RemoteFunctionTest serializer=" + (m_fPOF ? "pof" : "java") +
            " client " + Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY + "=" + System.getProperty(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY) +
            " server "  + Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY + "=" + m_propsForServer.get(Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY) +
            " allowStaticLambda=" + m_fIncludeTestClassInServerClasspath);
        }

    // ----- public constant helpers ----------------------------------------

    @BeforeClass
    public static void _startup()
        {
        // generate unique IP addresses and ports for this test
        Properties props = System.getProperties();

        props.setProperty("java.net.preferIPv4Stack", "true");
        props.setProperty("test.extend.port",         String.valueOf(getAvailablePorts().next()));
        props.setProperty("test.multicast.address",   generateUniqueAddress(true));

        // use INADDR_ANY available ports for multicast
        props.setProperty("test.multicast.port",
            String.valueOf(LocalPlatform.get().getAvailablePorts().next()));

        props.setProperty("tangosol.coherence.nameservice.address",
            LocalPlatform.get().getLoopbackAddress().getHostAddress());

        // assume that this process should be storage disabled
        props.setProperty("tangosol.coherence.distributed.localstorage",
                "false");
        }

    // ----- test methods ---------------------------------------------------

    @Test
    public void testSimple()
        {
        // strip out some characters since exceeded 66 character limit for role on some test
        String sServerName       = this.getClass().getName().replace("lambda.Remote", "Remote").replace("Tests", "") + "_Simple";
        String sClassPath        = m_fIncludeTestClassInServerClasspath ? null : createClassPathExcludingTestClasses();
        String sKindLambdaInvoke = Lambdas.isStaticLambdas() ? "static" : "dynamic";

        startCacheServer(sServerName, "io", getCacheConfigPath(), m_propsForServer, true, sClassPath);

        assertEquals("assert client side " + Lambdas.LAMBDAS_SERIALIZATION_MODE_PROPERTY,
             Lambdas.isStaticLambdas(), m_fClientDynamicLambdaDisabled);
        try
            {
            NamedCache cache = CacheFactory.getCache("foo");

            cache.put(1, 1);

            cache.invoke(1, entry -> entry.setValue((Integer) entry.getValue() + 1));
            assertFalse(sKindLambdaInvoke + "lambda invocation must not work", m_fServerDynamicLambdasDisabled && (m_fServerDynamicLambdasDisabled != m_fIncludeTestClassInServerClasspath));

            assertEquals(2, cache.get(1));
            }
        catch (WrapperException e)
            {
            assertTrue(sKindLambdaInvoke + " lamdba invocation failed unexpectedly", m_fServerDynamicLambdasDisabled && !m_fIncludeTestClassInServerClasspath);
            assertFalse(m_fIncludeTestClassInServerClasspath);
            }
        catch (PortableException e)
            {
            assertTrue(m_fPOF == true && m_fServerDynamicLambdasDisabled && !m_fIncludeTestClassInServerClasspath);
            assertFalse(m_fIncludeTestClassInServerClasspath);
            }
        finally
            {
            stopCacheServer(sServerName);
            }
        }

    @Test
    public void testWithArgs()
        {
        // strip out some characters since exceeded 66 character limit for role on some test
        String sServerName       = this.getClass().getName().replace("lambda.Remote", "Remote").replace("Tests", "") +  "_WithArgs";
        String sClassPath        = m_fIncludeTestClassInServerClasspath ? null : createClassPathExcludingTestClasses();
        String sKindLambdaInvoke = Lambdas.isStaticLambdas()  ? "static" : "dynamic";

        startCacheServer(sServerName, "io", getCacheConfigPath(), m_propsForServer, true, sClassPath);
        try
            {
            NamedCache cache = CacheFactory.getCache("foo");
            Integer    NInc  = 2;

            cache.put(1, 1);
            cache.invoke(1, entry -> entry.setValue((Integer) entry.getValue() + NInc));

            assertFalse(sKindLambdaInvoke + " lambda invocation must not work", m_fServerDynamicLambdasDisabled && (m_fServerDynamicLambdasDisabled != m_fIncludeTestClassInServerClasspath));
            assertEquals(3, cache.get(1));
            }
        catch (WrapperException e)
            {
            assertTrue("dynamic lamdba invocation failed unexpectedly", m_fServerDynamicLambdasDisabled && !m_fIncludeTestClassInServerClasspath);
            }
        catch (PortableException e)
            {
            assertTrue(m_fPOF == true && m_fServerDynamicLambdasDisabled && !m_fIncludeTestClassInServerClasspath);
            }
        finally
            {
            stopCacheServer(sServerName);
            }
        }

    // ----- helpers --------------------------------------------------------

    /**
     * Return a class path that does not include the code source of this class.
     *
     * @return a class path that does not include the code source of this class
     */
    protected static String createClassPathExcludingTestClasses()
        {
        ProtectionDomain domain  = AbstractRemoteFunctionTests.class.getProtectionDomain();
        CodeSource       codeSrc = domain  == null ? null : domain.getCodeSource();
        URL              url     = codeSrc == null ? null : codeSrc.getLocation();

        String sClassPath = System.getProperty("java.class.path");
        String sPath      = url.getFile();

        if (File.separatorChar == '\\' && sClassPath.contains("\\") && sPath.contains("/"))
            {
            // handle mismatch between java.class.path using windows separator and java URL containing Unix separator
            sPath = sPath.replace("/", "\\");

            // remove leading character from windows url
            if (sPath.charAt(0) == File.separatorChar && sPath.contains(":"))
                {
                // remove leading slash from windows url
                sPath = sPath.substring(1, sPath.length() - 1);
                }
            }

        sPath = File.pathSeparator + (sPath.charAt(sPath.length() - 1) == '/' || sPath.charAt(sPath.length() -1) == '\\'
               ? sPath.substring(0, sPath.length() - 1) : sPath);

        String sResult = sClassPath.replace(sPath, "");
        if (sResult.equals(sClassPath))
            {
            System.out.println("createClassPathExcludingTestClasses: Failed to remove test component:" + sPath + " from java.class.path: " + sClassPath);
            }
        File fileMetadata = new File(System.getProperty("test.lambda.security.dir"));
        assertTrue(new File(fileMetadata, "META-INF/coherence/security-config.xml").isFile());
        return sResult + File.pathSeparator + fileMetadata.getAbsolutePath();
        }

    // ----- data members ---------------------------------------------------

    /**
     * Whether POF is enabled.
     */
    protected boolean m_fPOF;

    /**
     * {@code true} when dynamic lambdas are disabled on server side.
     */
    protected boolean m_fServerDynamicLambdasDisabled;

    /**
     * {@code true} when dynamic lambdas disabled on client side.
     */
    protected boolean m_fClientDynamicLambdaDisabled;

    /**
     * Cache server properties
     */
    protected Properties m_propsForServer;

    /**
     * If {@code true}, enables RemoteFunctionTest classes to be on server classpath and validate static lambdas are working.
     * If {@code false}, validates exception thrown when not able to find capturing class for static lambda.
     */
    protected final boolean m_fIncludeTestClassInServerClasspath;

    /**
     * A {@link org.junit.ClassRule} to isolate system properties set between test class
     * execution (not individual test method executions).
     */
    @ClassRule
    public static SystemPropertyIsolation s_systemPropertyIsolation = new SystemPropertyIsolation();
    }
