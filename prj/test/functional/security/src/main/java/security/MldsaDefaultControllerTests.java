/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package security;

import com.oracle.bedrock.OptionsByType;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.options.CacheConfig;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.coherence.options.LocalHost;
import com.oracle.bedrock.runtime.coherence.options.LocalStorage;
import com.oracle.bedrock.runtime.coherence.options.Logging;
import com.oracle.bedrock.runtime.coherence.options.MemberName;
import com.oracle.bedrock.runtime.coherence.options.OperationalOverride;
import com.oracle.bedrock.runtime.coherence.options.WellKnownAddress;
import com.oracle.bedrock.runtime.concurrent.RemoteCallable;
import com.oracle.bedrock.runtime.java.options.ClassName;
import com.oracle.bedrock.runtime.java.options.HeapSize;
import com.oracle.bedrock.runtime.java.options.SystemProperty;
import com.oracle.bedrock.runtime.options.DisplayName;
import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.bedrock.testsupport.junit.TestLogs;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.security.DefaultController;
import com.tangosol.net.security.Security;
import com.tangosol.util.Resources;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.security.PrivilegedAction;
import java.security.Signature;
import java.util.UUID;
import java.util.stream.Stream;

import javax.security.auth.Subject;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;

import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

/**
 * Tests the DefaultController permission exchange between two JVMs using ML-DSA.
 *
 * @since 27.01
 */
public class MldsaDefaultControllerTests
    {
    @Rule
    public final TemporaryFolder m_folder = new TemporaryFolder();

    @Rule
    public final TestLogs m_testLogs = new TestLogs(MldsaDefaultControllerTests.class);

    @Rule
    public final TestName m_testName = new TestName();

    @Test
    public void shouldAuthorizeWithMlDsa44() throws Exception
        {
        assertPermissionExchange("ML-DSA-44");
        }

    @Test
    public void shouldAuthorizeWithMlDsa87() throws Exception
        {
        assertPermissionExchange("ML-DSA-87");
        }

    private void assertPermissionExchange(String sAlgorithm) throws Exception
        {
        try
            {
            Signature.getInstance(sAlgorithm);
            }
        catch (NoSuchAlgorithmException e)
            {
            assumeNoException("JCA must support " + sAlgorithm, e);
            }

        Path dir          = m_folder.newFolder().toPath();
        Path fileSenior   = createIdentity(dir, "member-1", sAlgorithm);
        Path fileJoining  = createIdentity(dir, "member-2", sAlgorithm);
        Path fileTrust    = dir.resolve("trust.p12");
        Path fileConfig   = dir.resolve("controller.xml");

        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        for (Path file : new Path[] {fileSenior, fileJoining})
            {
            KeyStore identity = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(file))
                {
                identity.load(in, PASSWORD.toCharArray());
                }
            String sAlias = identity.aliases().nextElement();
            trust.setCertificateEntry(sAlias, identity.getCertificate(sAlias));
            }
        try (OutputStream out = Files.newOutputStream(fileTrust))
            {
            trust.store(out, PASSWORD.toCharArray());
            }

        Files.writeString(fileConfig, """
                <config>
                  <keystore-type>PKCS12</keystore-type>
                  <signature-algorithm>%s</signature-algorithm>
                </config>
                """.formatted(sAlgorithm));

        String sService       = "MlDsaAuthorizedCache";
        String sCluster       = "DefaultController-" + UUID.randomUUID();
        String sSeniorLogName = sCluster + "-senior";
        OptionsByType options = OptionsByType.of(ClassName.of(SecureCoherence.class),
                ClusterName.of(sCluster), LocalHost.only(), WellKnownAddress.loopback(),
                HeapSize.of(64, HeapSize.Units.MB, 128, HeapSize.Units.MB), Logging.atMax(), m_testLogs,
                OperationalOverride.of("cert-default-override.xml"),
                CacheConfig.of("cert-cache.config.xml"),
                SystemProperty.of("coherence.security.mode", "compatibility"),
                SystemProperty.of("coherence.proxy.enabled", false),
                SystemProperty.of("coherence.topic.enabled", false),
                SystemProperty.of("coherence.service.name", sService),
                SystemProperty.of("coherence.security.config", fileConfig.toUri().toString()),
                SystemProperty.of("java.security.auth.login.config",
                        Resources.findFileOrResource("cert-login.config", null).getFile()),
                SystemProperty.of("coherence.security.login.password", PASSWORD),
                SystemProperty.of("coherence.security.truststore", fileTrust.toString()),
                SystemProperty.of("coherence.security.truststore.password", PASSWORD),
                SystemProperty.of("coherence.security.permissions",
                        Resources.findFileOrResource("cert-permissions.xml", null).getFile()));

        try (CoherenceClusterMember senior = launch(options, "member-1", sSeniorLogName, fileSenior, true))
            {
            Eventually.assertDeferred(senior::isCoherenceRunning, is(true));
            assertEquals(sAlgorithm, senior.invoke(new GetControllerAlgorithm()));
            assertNull(senior.invoke(new WriteCache()));
            try (CoherenceClusterMember joining = launch(options, "member-2", sCluster + "-joining", fileJoining, false))
                {
                Eventually.assertDeferred(joining::isCoherenceRunning, is(true));
                Eventually.assertDeferred(joining::getClusterSize, is(2));
                assertEquals(sAlgorithm, joining.invoke(new GetControllerAlgorithm()));
                assertEquals("value", joining.invoke(new ReadCache()));
                }
            }

        Path log = m_testLogs.getOutputFolder().toPath()
                .resolve(MldsaDefaultControllerTests.class.getSimpleName())
                .resolve(m_testName.getMethodName())
                .resolve(sSeniorLogName + ".log");
        try (Stream<String> lines = Files.lines(log))
            {
            assertTrue("Expected the senior to verify the joining member's signed permission",
                    lines.anyMatch(sLine -> sLine.contains("Remote permission request:") && sLine.contains(sService)));
            }
        }

    private static CoherenceClusterMember launch(OptionsByType options, String sMember, String sDisplayName,
            Path store, boolean fStorage)
        {
        return LocalPlatform.get().launch(CoherenceClusterMember.class, OptionsByType.of(options).addAll(
                MemberName.of(sMember), DisplayName.of(sDisplayName),
                SystemProperty.of("coherence.security.keystore", store.toString()),
                fStorage ? LocalStorage.enabled() : LocalStorage.disabled()).asArray());
        }

    private static Path createIdentity(Path dir, String sAlias, String sAlgorithm) throws Exception
        {
        Path store = dir.resolve(sAlias + ".p12");
        String sKeytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process process = new ProcessBuilder(sKeytool, "-genkeypair", "-alias", sAlias,
                "-keyalg", sAlgorithm, "-sigalg", sAlgorithm, "-dname", "CN=" + sAlias, "-validity", "2",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", PASSWORD, "-noprompt")
                .redirectErrorStream(true).start();
        String sOutput = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(sOutput, 0, process.waitFor());
        return store;
        }

    public static class GetControllerAlgorithm implements RemoteCallable<String>
        {
        @Override
        public String call()
            {
            return DefaultController.SIGNATURE_ALGORITHM;
            }
        }

    public static class WriteCache implements RemoteCallable<String>
        {
        @Override
        public String call()
            {
            Subject subject = Security.login(new CertAliasCallBackHandler());
            return (String) Security.runAs(subject, (PrivilegedAction<String>) () ->
                {
                NamedCache<String, String> cache = CacheFactory.getCache("ml-dsa");
                return cache.put("permission-exchange", "value");
                });
            }
        }

    public static class ReadCache implements RemoteCallable<String>
        {
        @Override
        public String call()
            {
            Subject subject = Security.login(new CertAliasCallBackHandler());
            return (String) Security.runAs(subject, (PrivilegedAction<String>) () ->
                {
                NamedCache<String, String> cache = CacheFactory.getCache("ml-dsa");
                return cache.get("permission-exchange");
                });
            }
        }

    private static final String PASSWORD = "pa55w0rd";
    }
