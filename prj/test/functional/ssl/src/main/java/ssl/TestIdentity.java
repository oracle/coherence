/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package ssl;

import com.oracle.bedrock.runtime.options.Arguments;
import com.oracle.coherence.testing.util.KeyTool;

import com.tangosol.run.xml.XmlElement;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * A disposable loopback identity in PKCS#12 and encrypted PKCS#8 PEM formats.
 *
 * @author Aleks Seovic  2026.12.14
 * @since 27.01
 */
final class TestIdentity
    {
    private TestIdentity(Path store, Path key, Path cert, X509Certificate certificate)
        {
        this.store       = store;
        this.key         = key;
        this.cert        = cert;
        this.certificate = certificate;
        }

    static TestIdentity create(Path directory, String name, String algorithm) throws Exception
        {
        Path   store  = directory.resolve(name + ".p12");
        Path   key    = directory.resolve(name + "-key.pem");
        Path   cert   = directory.resolve(name + "-cert.pem");
        String sigAlg = algorithm.equals("RSA") ? "SHA256withRSA" : algorithm;

        KeyTool.runKeytool(Arguments.of("-genkeypair", "-alias", name, "-keystore", store.toString(),
                "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD, "-keyalg", algorithm,
                "-sigalg", sigAlg, "-dname", "CN=" + name, "-ext", "SAN=IP:127.0.0.1", "-validity", "30"));

        KeyStore        identity    = KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray());
        X509Certificate certificate = (X509Certificate) identity.getCertificate(name);
        PrivateKey      privateKey  = (PrivateKey) identity.getKey(name, PASSWORD.toCharArray());

        // use the PKCS#8 wrapping algorithm of the existing Coherence PEM fixtures
        String pbe    = "PBEWithSHA1AndDESede";
        Cipher cipher = Cipher.getInstance(pbe);
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeyFactory.getInstance(pbe)
                .generateSecret(new PBEKeySpec(PASSWORD.toCharArray())));
        var encrypted = new EncryptedPrivateKeyInfo(cipher.getParameters(), cipher.doFinal(privateKey.getEncoded()));

        writePem(key, "ENCRYPTED PRIVATE KEY", encrypted.getEncoded());
        writePem(cert, "CERTIFICATE", certificate.getEncoded());
        return new TestIdentity(store, key, cert, certificate);
        }

    static void configurePem(XmlElement manager, Path key, Path cert, String password)
        {
        manager.addElement("key").setString(key.toUri().toString());
        manager.addElement("cert").setString(cert.toUri().toString());
        manager.addElement("password").setString(password);
        }

    static void configureStore(XmlElement manager, Path store, String password)
        {
        XmlElement keyStore = manager.addElement("key-store");
        keyStore.addElement("url").setString(store.toUri().toString());
        keyStore.addElement("password").setString(password);
        keyStore.addElement("type").setString("PKCS12");
        manager.addElement("password").setString(password);
        }

    private static void writePem(Path path, String label, byte[] bytes) throws Exception
        {
        Files.writeString(path, "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder().encodeToString(bytes)
                + "\n-----END " + label + "-----\n");
        }

    static final String PASSWORD = "test-password";

    final Path            store;
    final Path            key;
    final Path            cert;
    final X509Certificate certificate;
    }
