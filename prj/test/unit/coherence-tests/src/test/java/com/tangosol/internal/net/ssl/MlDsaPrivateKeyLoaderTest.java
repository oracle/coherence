/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.ssl;

import com.tangosol.net.PasswordProvider;
import com.tangosol.net.ssl.URLPrivateKeyLoader;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.ietf.jgss.Oid;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

/**
 * Exercises ML-DSA identities through the SSL private-key file loader.
 *
 * @author Aleks Seovic  2026.12.11
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class MlDsaPrivateKeyLoaderTest
    {
    @Parameterized.Parameters(name = "{0}")
    public static String[] algorithms()
        {
        return new String[]{"ML-DSA-44", "ML-DSA-65", "ML-DSA-87"};
        }

    @Parameterized.Parameter
    public String algorithm;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Before
    public void generateKeyPair() throws Exception
        {
        KeyPairGenerator generator;
        try
            {
            generator = KeyPairGenerator.getInstance(algorithm);
            }
        catch (NoSuchAlgorithmException e)
            {
            assumeNoException(e);
            return;
            }
        keyPair = generator.generateKeyPair();
        }

    @Test
    public void shouldLoadPlainKey() throws Exception
        {
        URLPrivateKeyLoader loader = writePem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        assertCanSign(loader.load(null));
        }

    @Test
    public void shouldLoadEncryptedKey() throws Exception
        {
        // use the same PKCS#8 wrapping algorithm as the existing OpenSSL test fixtures
        assertLoadsEncryptedKey("PBEWithSHA1AndDESede", "1.2.840.113549.1.12.1.3");
        }

    @Test
    public void shouldLoadPbes2EncryptedKey() throws Exception
        {
        assertLoadsEncryptedKey("PBEWithHmacSHA256AndAES_256", "1.2.840.113549.1.5.13");
        }

    private void assertLoadsEncryptedKey(String pbe, String algorithmOid) throws Exception
        {
        PasswordProvider password = () -> "test-password".toCharArray();
        Cipher           cipher   = Cipher.getInstance(pbe);
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeyFactory.getInstance(pbe)
                .generateSecret(new PBEKeySpec(password.get())));

        // preserve the cipher's encoded parameters; re-encoding generic PBES2 can change its PRF on JDK 25
        byte[] algorithmId = der(0x30, new Oid(algorithmOid).getDER(), cipher.getParameters().getEncoded());
        byte[] ciphertext  = der(0x04, cipher.doFinal(keyPair.getPrivate().getEncoded()));
        URLPrivateKeyLoader loader = writePem("ENCRYPTED PRIVATE KEY", der(0x30, algorithmId, ciphertext));
        assertCanSign(loader.load(password));
        assertThrows(SecurityException.class, () -> loader.load(() -> "incorrect".toCharArray()));
        }

    private static byte[] der(int tag, byte[]... fields)
        {
        ByteArrayOutputStream contents = new ByteArrayOutputStream();
        for (byte[] field : fields)
            {
            contents.writeBytes(field);
            }

        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        encoded.write(tag);
        int length = contents.size();
        if (length >= 128)
            {
            int octets = (Integer.SIZE - Integer.numberOfLeadingZeros(length) + 7) / 8;
            encoded.write(0x80 | octets);
            for (int i = octets - 1; i > 0; i--)
                {
                encoded.write(length >>> (8 * i));
                }
            }
        encoded.write(length);
        encoded.writeBytes(contents.toByteArray());
        return encoded.toByteArray();
        }

    private URLPrivateKeyLoader writePem(String label, byte[] der) throws Exception
        {
        Path path = folder.newFile().toPath();
        Files.writeString(path, "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + label + "-----\n");
        return new URLPrivateKeyLoader(path.toUri().toString());
        }

    private void assertCanSign(PrivateKey key) throws Exception
        {
        byte[]    message   = {1, 2, 3};
        Signature signature = Signature.getInstance(algorithm);
        signature.initSign(key);
        signature.update(message);
        byte[] signed = signature.sign();
        signature.initVerify(keyPair.getPublic());
        signature.update(message);
        assertTrue(signature.verify(signed));
        }

    private KeyPair keyPair;
    }
