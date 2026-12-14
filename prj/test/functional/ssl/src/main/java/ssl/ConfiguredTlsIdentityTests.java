/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package ssl;

import com.oracle.coherence.common.net.SSLSocketProvider;
import com.oracle.coherence.common.net.TcpSocketProvider;

import com.tangosol.run.xml.SimpleDocument;
import com.tangosol.run.xml.XmlElement;

import java.io.IOException;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

import java.nio.file.Files;
import java.nio.file.Path;

import java.security.UnrecoverableKeyException;
import java.security.cert.CertPathBuilderException;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;

/**
 * Exercises XML-configured server identities, including scheduled reloads on a live TLS listener.
 *
 * @author Aleks Seovic  2026.12.14
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class ConfiguredTlsIdentityTests
        extends BaseSocketProviderTests
    {
    @Parameterized.Parameters(name = "{0}")
    public static Format[] formats()
        {
        return Format.values();
        }

    public ConfiguredTlsIdentityTests(Format format)
        {
        f_format = format;
        }

    @ClassRule
    public static final TemporaryFolder FIXTURES = new TemporaryFolder();

    @BeforeClass
    public static void createIdentities() throws Exception
        {
        Path dir = FIXTURES.getRoot().toPath();
        s_first  = TestIdentity.create(dir, "first", "RSA");
        s_second = TestIdentity.create(dir, "second", "RSA");
        assertNotEquals(s_first.certificate, s_second.certificate);
        }

    @Test(timeout = 30_000)
    public void shouldPresentConfiguredRsaCertificate() throws Exception
        {
        try (ServerSocket server = listen(configureServer(identity(s_first), false)))
            {
            assertEquals(s_first.certificate, exchange(server, s_first.cert));
            }
        }

    @Test(timeout = 30_000)
    public void shouldRejectIncorrectIdentityPassword() throws Exception
        {
        SimpleDocument config = identity(s_first);
        XmlElement     manager = config.getElement("ssl").getElement("identity-manager");
        manager.getElement("password").setString("incorrect-password");

        RuntimeException failure = assertThrows(RuntimeException.class, () -> configureServer(config, false));
        if (f_format == Format.PEM)
            {
            findCause(findCause(failure, SecurityException.class), InvalidKeySpecException.class);
            }
        else
            {
            findCause(failure, UnrecoverableKeyException.class);

            manager.getElement("password").setString(TestIdentity.PASSWORD);
            manager.getElement("key-store").getElement("password").setString("incorrect-password");
            RuntimeException storeFailure = assertThrows(RuntimeException.class, () -> configureServer(config, false));
            findCause(storeFailure, UnrecoverableKeyException.class);
            }
        }

    @Test(timeout = 30_000)
    public void shouldRejectUntrustedConfiguredCertificate() throws Exception
        {
        try (ServerSocket server = listen(configureServer(identity(s_first), false)))
            {
            SSLHandshakeException failure = assertThrows(SSLHandshakeException.class,
                    () -> exchange(server, s_second.cert));
            findCause(failure, CertPathBuilderException.class);
            }
        }

    @Test(timeout = 30_000)
    public void shouldPresentReplacementCertificateOnSameListener() throws Exception
        {
        // Scheduled reloads can continue after the listener closes, so keep the files for the whole suite.
        Path dir       = FIXTURES.newFolder().toPath();
        Path location  = dir.resolve(f_format == Format.PEM ? "identity-key.pem" : "identity.p12");
        Path cert      = dir.resolve("identity-cert.pem");
        Path[] trusted = {s_first.cert, s_second.cert};
        replaceIdentity(s_first, location, cert);

        try (ServerSocket server = listen(configureServer(identity(location, cert), true)))
            {
            assertEquals(s_first.certificate, exchange(server, trusted));
            replaceIdentity(s_second, location, cert);

            // Each attempt has a fresh client context, so session resumption cannot mask the new certificate.
            long                  deadline             = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            X509Certificate       observed             = null;
            SSLHandshakeException lastHandshakeFailure = null;
            do
                {
                try
                    {
                    observed = exchange(server, trusted);
                    if (s_second.certificate.equals(observed))
                        {
                        return;
                        }
                    }
                catch (SSLHandshakeException e)
                    {
                    // The refresh may briefly observe the new PEM key with the old certificate.
                    lastHandshakeFailure = e;
                    }
                TimeUnit.MILLISECONDS.sleep(100);
                }
            while (System.nanoTime() < deadline);
            assertEquals("Certificate did not refresh on the original listener. Handshake error: " + lastHandshakeFailure,
                    s_second.certificate, observed);
            }
        }

    private SimpleDocument identity(TestIdentity identity)
        {
        return identity(f_format == Format.PEM ? identity.key : identity.store, identity.cert);
        }

    private SimpleDocument identity(Path location, Path cert)
        {
        SimpleDocument config  = new SimpleDocument("socket-provider");
        XmlElement     manager = config.addElement("ssl").addElement("identity-manager");
        if (f_format == Format.PEM)
            {
            TestIdentity.configurePem(manager, location, cert, TestIdentity.PASSWORD);
            }
        else
            {
            TestIdentity.configureStore(manager, location, TestIdentity.PASSWORD);
            }
        return config;
        }

    private SSLSocketProvider configureServer(SimpleDocument config, boolean refresh)
        {
        XmlElement ssl = config.getElement("ssl");
        ssl.ensureElement("client-auth").setString("none");
        if (refresh)
            {
            ssl.addElement("refresh-period").setString("1s");
            }
        var builder = getSocketProviderBuilder(config);
        var deps    = builder.getDependencies().getSSLDependencies(builder.getId());
        return new SSLSocketProvider(new SSLSocketProvider.DefaultDependencies(deps).setDelegate(TcpSocketProvider.INSTANCE));
        }

    private SSLContext trust(Path... certs)
        {
        SimpleDocument config = new SimpleDocument("socket-provider");
        XmlElement     trust  = config.addElement("ssl").addElement("trust-manager");
        trust.addElement("algorithm").setString("PKIX");
        for (Path cert : certs)
            {
            trust.addElement("cert").setString(cert.toUri().toString());
            }
        return getSocketProviderBuilder(config).getSSLSettings().getSSLContext();
        }

    private static ServerSocket listen(SSLSocketProvider provider) throws IOException
        {
        ServerSocket server = provider.openServerSocket();
        try
            {
            InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            server.bind(new InetSocketAddress(loopback, 0));
            server.setSoTimeout(5_000);
            return server;
            }
        catch (IOException e)
            {
            server.close();
            throw e;
            }
        }

    private X509Certificate exchange(ServerSocket server, Path... certs) throws Exception
        {
        SSLContext context = trust(certs);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Socket transport = new Socket())
            {
            var echo = executor.submit(() ->
                {
                try (Socket accepted = server.accept())
                    {
                    accepted.setSoTimeout(5_000);
                    int value = accepted.getInputStream().read();
                    accepted.getOutputStream().write(value);
                    return value;
                    }
                });
            transport.connect(server.getLocalSocketAddress(), 5_000);
            X509Certificate certificate;
            try (SSLSocket client = (SSLSocket) context.getSocketFactory()
                    .createSocket(transport, "127.0.0.1", server.getLocalPort(), true))
                {
                client.setSoTimeout(5_000);
                var params = client.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                client.setSSLParameters(params);
                client.startHandshake();
                client.getOutputStream().write(73);
                assertEquals(73, client.getInputStream().read());
                certificate = (X509Certificate) client.getSession().getPeerCertificates()[0];
                }
            assertEquals(73, echo.get(5, TimeUnit.SECONDS).intValue());
            return certificate;
            }
        finally
            {
            executor.shutdownNow();
            }
        }

    private void replaceIdentity(TestIdentity identity, Path location, Path cert) throws IOException
        {
        if (f_format == Format.PEM)
            {
            replaceFile(identity.key, location);
            replaceFile(identity.cert, cert);
            }
        else
            {
            replaceFile(identity.store, location);
            }
        }

    private static void replaceFile(Path source, Path target) throws IOException
        {
        Path staged = Files.createTempFile(target.getParent(), "staged-", ".tmp");
        Files.copy(source, staged, REPLACE_EXISTING);
        Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING);
        }

    private static <T extends Throwable> T findCause(Throwable failure, Class<T> type)
        {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            {
            if (type.isInstance(cause))
                {
                return type.cast(cause);
                }
            }
        throw new AssertionError("Expected " + type.getSimpleName() + " in the failure chain", failure);
        }

    public enum Format
        {
        PEM, PKCS12
        }

    private static TestIdentity s_first;
    private static TestIdentity s_second;

    private final Format f_format;
    }
