/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package ssl;

import com.tangosol.run.xml.SimpleDocument;
import com.tangosol.run.xml.XmlElement;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509KeyManager;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

/**
 * Verifies the identity presented by a configured Coherence key manager,
 * independently of JSSE support for ML-DSA handshake signatures.
 *
 * @author Aleks Seovic  2026.12.14
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class MlDsaConfiguredIdentityTests
        extends BaseSocketProviderTests
    {
    @Parameterized.Parameters(name = "{0}")
    public static String[] algorithms()
        {
        return new String[]{"ML-DSA-44", "ML-DSA-65", "ML-DSA-87"};
        }

    @Before
    public void createIdentity() throws Exception
        {
        try
            {
            KeyPairGenerator.getInstance(algorithm);
            }
        catch (NoSuchAlgorithmException e)
            {
            assumeNoException(e);
            }
        identity = TestIdentity.create(folder.getRoot().toPath(), "member", algorithm);
        }

    @Test
    public void shouldConfigureEncryptedPemIdentity() throws Exception
        {
        var        xml     = new SimpleDocument("socket-provider");
        XmlElement manager = xml.addElement("ssl").addElement("identity-manager");
        TestIdentity.configurePem(manager, identity.key, identity.cert, TestIdentity.PASSWORD);
        assertConfiguredIdentity(xml);
        }

    @Test
    public void shouldConfigurePkcs12Identity() throws Exception
        {
        var        xml     = new SimpleDocument("socket-provider");
        XmlElement manager = xml.addElement("ssl").addElement("identity-manager");
        TestIdentity.configureStore(manager, identity.store, TestIdentity.PASSWORD);
        assertConfiguredIdentity(xml);
        }

    private void assertConfiguredIdentity(SimpleDocument xml) throws Exception
        {
        var provider = getSocketProviderBuilder(xml);
        var context  = provider.getDependencies().getSSLDependencies(provider.getId()).getSSLContextDependencies();
        context.init();

        X509KeyManager manager = (X509KeyManager) context.getKeyManagers()[0];
        String[]       aliases = manager.getServerAliases(identity.certificate.getPublicKey().getAlgorithm(), null);
        assertNotNull("expected an alias for " + algorithm, aliases);
        assertEquals(1, aliases.length);
        String          alias = aliases[0];
        X509Certificate leaf  = manager.getCertificateChain(alias)[0];
        assertEquals(identity.certificate, leaf);

        byte[]    challenge = {1, 2, 3};
        Signature signature = Signature.getInstance(algorithm);
        signature.initSign(manager.getPrivateKey(alias));
        signature.update(challenge);
        byte[] signed = signature.sign();
        signature.initVerify(leaf);
        signature.update(challenge);
        assertTrue(signature.verify(signed));
        }

    @Parameterized.Parameter
    public String algorithm;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private TestIdentity identity;
    }
