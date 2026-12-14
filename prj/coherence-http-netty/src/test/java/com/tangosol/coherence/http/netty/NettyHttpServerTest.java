/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.http.netty;

import com.tangosol.coherence.config.ParameterMacroExpressionParser;
import com.tangosol.coherence.config.xml.CacheConfigNamespaceHandler;
import com.tangosol.coherence.config.xml.processor.HttpAcceptorDependenciesProcessor;

import com.tangosol.coherence.http.AbstractHttpServer;
import com.tangosol.coherence.http.HttpServer;

import com.tangosol.config.xml.DefaultProcessingContext;
import com.tangosol.config.xml.DocumentProcessor;

import com.tangosol.net.Service;

import com.tangosol.net.security.IdentityAsserter;
import com.tangosol.net.security.UsernameAndPassword;

import com.tangosol.run.xml.XmlHelper;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;

import io.netty.util.concurrent.Future;

import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;

import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;

import java.nio.charset.StandardCharsets;

import java.security.Principal;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.security.auth.Subject;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;

import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.spi.AbstractContainerLifecycleListener;
import org.glassfish.jersey.server.spi.Container;

import org.junit.Test;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * @author jk  2019.05.13
 */
public class NettyHttpServerTest
    {
    @Test
    public void shouldDiscoverServer()
        {
        HttpServer server = HttpServer.create();

        assertThat(server, is(instanceOf(NettyHttpServer.class)));
        }

    @Test
    public void shouldReleaseEventLoopsWhenBindIsInterrupted()
        {
        EventLoopProbeServer server = new EventLoopProbeServer();
        Thread.currentThread().interrupt();
        try
            {
            ProcessingException exception = assertThrows(ProcessingException.class, () ->
                    server.createAndStartNettyServer(URI.create("http://127.0.0.1:9"),
                            server.initApplicationContainer()));

            assertTrue(exception.getCause() instanceof InterruptedException);
            assertTrue("boss group was not shut down", server.boss.fShutdown.get());
            assertTrue("worker group was not shut down", server.worker.fShutdown.get());
            assertTrue(Thread.currentThread().isInterrupted());
            }
        finally
            {
            Thread.interrupted();
            release(server.boss);
            release(server.worker);
            }
        }

    @Test
    public void shouldReleaseEventLoopsWhenBindFails()
        {
        EventLoopProbeServer server = new EventLoopProbeServer();
        try
            {
            server.createAndStartNettyServer(URI.create("http://192.0.2.1:9"),
                    server.initApplicationContainer());
            fail("bind to a non-local address should fail");
            }
        catch (Exception e)
            {
            assertTrue("boss group was not shut down", server.boss.fShutdown.get());
            assertTrue("worker group was not shut down", server.worker.fShutdown.get());
            }
        finally
            {
            release(server.boss);
            release(server.worker);
            }
        }

    @Test
    public void shouldPreserveBindFailureAndReleaseEventLoopsWhenJerseyShutdownFails()
            throws IOException
        {
        EventLoopProbeServer server         = new EventLoopProbeServer();
        IllegalStateException shutdownError = new IllegalStateException("test Jersey shutdown failure");

        server.setResourceConfig(new ResourceConfig(TestResource.class)
                .register(new AbstractContainerLifecycleListener()
                    {
                    @Override
                    public void onShutdown(Container container)
                        {
                        throw shutdownError;
                        }
                    }));

        try (ServerSocket listener = new ServerSocket())
            {
            listener.bind(new InetSocketAddress("127.0.0.1", 0));
            URI uri = URI.create("http://127.0.0.1:" + listener.getLocalPort());

            BindException bindError = assertThrows(BindException.class,
                    () -> server.createAndStartNettyServer(uri, server.initApplicationContainer()));
            assertTrue("Jersey shutdown error was not preserved",
                    Arrays.asList(bindError.getSuppressed()).contains(shutdownError));
            assertTrue("boss group was not terminated", server.boss.isTerminated());
            assertTrue("worker group was not terminated", server.worker.isTerminated());
            }
        finally
            {
            release(server.boss);
            release(server.worker);
            }
        }

    @Test
    public void shouldPreserveIndependentPipelinedRequestBodies()
            throws Exception
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();
        server.blockReads();

        try (Fixture fixture = new Fixture(server))
            {
            fixture.writeRequest("/one", "alpha");
            assertTrue(server.awaitStarted(1));

            fixture.writeRequest("/two", "beta");
            server.releaseReads();

            assertEquals("alpha", server.body("/one"));
            assertEquals("beta", server.body("/two"));
            }
        }

    @Test
    public void shouldReadFixedChunkedAndEmptyBodies()
            throws Exception
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();

        try (Fixture fixture = new Fixture(server))
            {
            fixture.writeRequest("/fixed", "fixed-body");
            fixture.writeChunkedRequest("/chunked", "chunk-", "body");
            fixture.writeEmptyRequest("/empty");

            assertEquals("fixed-body", server.body("/fixed"));
            assertEquals("chunk-body", server.body("/chunked"));
            assertEquals("", server.body("/empty"));
            }
        }

    @Test
    public void shouldWakeIncompleteBodyOnChannelClose()
            throws Exception
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();

        try (Fixture fixture = new Fixture(server))
            {
            HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/close");
            request.headers().set(HttpHeaderNames.CONTENT_LENGTH, 10);
            fixture.channel.writeInbound(request);

            assertTrue(server.awaitStarted(1));
            fixture.channel.close().sync();

            try
                {
                server.body("/close");
                fail("Expected the incomplete request body to fail");
                }
            catch (ExecutionException e)
                {
                assertTrue(e.getCause() instanceof IOException);
                }
            }
        }

    @Test
    public void shouldRejectOverlappingRequestBodies()
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();

        try (Fixture fixture = new Fixture(server))
            {
            HttpRequest requestOne = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/one");
            requestOne.headers().set(HttpHeaderNames.CONTENT_LENGTH, 10);
            fixture.channel.writeInbound(requestOne);

            HttpRequest requestTwo = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/two");
            requestTwo.headers().set(HttpHeaderNames.CONTENT_LENGTH, 3);
            fixture.channel.writeInbound(requestTwo);

            HttpResponse response = fixture.channel.readOutbound();
            assertEquals(HttpResponseStatus.BAD_REQUEST, response.status());
            assertFalse(fixture.channel.isOpen());
            }
        }

    @Test
    public void shouldRejectBasicAuthenticationWithoutDispatch()
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();
        server.setAuthMethod("basic");
        server.setIdentityAsserter(rejectingIdentityAsserter());

        try (Fixture fixture = new Fixture(server))
            {
            HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/auth");
            request.headers().set(HttpHeaderNames.CONTENT_LENGTH, 4);
            request.headers().set(HttpHeaderNames.AUTHORIZATION,
                                  "Basic " + AbstractHttpServer.toBase64("test:bad"));
            fixture.channel.writeInbound(request);

            HttpResponse response = fixture.channel.readOutbound();
            assertEquals(HttpResponseStatus.UNAUTHORIZED, response.status());
            assertFalse(fixture.channel.isOpen());
            assertEquals(0, server.getInvocationCount());
            }
        }

    @Test
    public void shouldAcceptBasicAuthenticationWithColonPassword()
            throws Exception
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();
        server.setAuthMethod("basic");
        server.setIdentityAsserter(testIdentityAsserter());

        try (Fixture fixture = new Fixture(server))
            {
            HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/auth");
            request.headers().set(HttpHeaderNames.AUTHORIZATION,
                                  "Basic " + AbstractHttpServer.toBase64("test:pass:word"));
            fixture.channel.writeInbound(request);

            assertEquals("", server.body("/auth"));
            assertEquals("test", server.getSubject().getPrincipals().iterator().next().getName());
            }
        }

    @Test
    public void shouldBindToConfiguredLoopbackAddress()
            throws Exception
        {
        NettyHttpServer server = new NettyHttpServer();
        server.setLocalAddress("127.0.0.1");
        server.setLocalPort(0);
        server.setAuthMethod("none");
        server.setResourceConfig(Collections.emptyMap());

        server.start();
        try
            {
            assertEquals("127.0.0.1", server.getListenAddress());
            }
        finally
            {
            server.stop();
            }
        }

    @Test
    public void shouldPreserveConfiguredWildcardBindAddress()
            throws Exception
        {
        NettyHttpServer server = new NettyHttpServer();
        server.setLocalAddress("0.0.0.0");
        server.setLocalPort(0);
        server.setAuthMethod("none");
        server.setResourceConfig(Collections.emptyMap());

        server.start();
        try
            {
            assertEquals("0.0.0.0", server.getListenAddress());
            }
        finally
            {
            server.stop();
            }
        }

    @Test
    public void shouldEnforceDefaultAggregateRequestHeaderSize()
            throws IOException
        {
        assertRequestHeaderLimit(new NettyHttpServer(), 8192);
        }

    @Test
    public void shouldAccept64KiBOfRequestHeadersWithConfiguredAcceptor()
            throws IOException
        {
        String sAcceptor = """
                <http-acceptor>
                  <class-name>com.tangosol.coherence.http.netty.NettyHttpServer</class-name>
                  <init-params>
                    <init-param>
                      <param-type>int</param-type>
                      <param-value>65536</param-value>
                    </init-param>
                  </init-params>
                </http-acceptor>
                """;

        DocumentProcessor.DefaultDependencies deps = new DocumentProcessor.DefaultDependencies();
        deps.setExpressionParser(ParameterMacroExpressionParser.INSTANCE);
        DefaultProcessingContext context = new DefaultProcessingContext(deps, null);
        context.ensureNamespaceHandler("", new CacheConfigNamespaceHandler());

        NettyHttpServer server = (NettyHttpServer) new HttpAcceptorDependenciesProcessor()
                .process(context, XmlHelper.loadXml(sAcceptor))
                .getHttpServer();
        assertRequestHeaderLimit(server, 65536);
        }

    @Test
    public void shouldRejectInvalidRequestHeaderSize()
        {
        assertThrows(IllegalArgumentException.class, () -> new NettyHttpServer(0));
        assertThrows(IllegalArgumentException.class, () -> new NettyHttpServer(128 * 1024 + 1));
        }

    private void assertRequestHeaderLimit(NettyHttpServer server, int cbLimit)
            throws IOException
        {
        HeaderResource resource = new HeaderResource();
        server.setLocalAddress("127.0.0.1");
        server.setLocalPort(0);
        server.setAuthMethod("none");
        server.setResourceConfig(Map.of("/", new ResourceConfig().register(resource)));
        server.start();

        try
            {
            assertEquals(204, sendRequestWithHeaders(server.getListenPort(), cbLimit));
            assertEquals(cbLimit, resource.f_cbHeaders.get());
            assertEquals(431, sendRequestWithHeaders(server.getListenPort(), cbLimit + 1));
            assertEquals(1, resource.f_cRequests.get());
            }
        finally
            {
            server.stop();
            }
        }

    private int sendRequestWithHeaders(int port, int cbHeaderLines)
            throws IOException
        {
        String sHost      = "Host: localhost";
        String sClose     = "Connection: close";
        String sSignature = "X-Test-Signature: " + "s".repeat(4096);
        String sPadding   = "X-Test-Padding: ";
        int    cbPadding  = cbHeaderLines - sHost.length() - sClose.length() - sSignature.length() - sPadding.length();

        String sRequest = "GET / HTTP/1.1\r\n" + sHost + "\r\n" + sClose + "\r\n"
                        + sSignature + "\r\n" + sPadding + "x".repeat(cbPadding) + "\r\n\r\n";

        try (Socket socket = new Socket())
            {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(sRequest.getBytes(StandardCharsets.US_ASCII));

            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                                                                             StandardCharsets.US_ASCII));
            String sStatus = reader.readLine();
            assertNotNull("Expected an HTTP response", sStatus);

            int nStatus = Integer.parseInt(sStatus.split(" ", 3)[1]);
            if (nStatus == 431)
                {
                assertEquals("The server must close the connection after rejecting the request",
                             1L, reader.lines().filter(line -> line.equalsIgnoreCase("connection: close")).count());
                }
            return nStatus;
            }
        }

    @Path("/")
    public static class HeaderResource
        {
        @GET
        public Response get(@HeaderParam("Host") String sHost,
                            @HeaderParam("Connection") String sConnection,
                            @HeaderParam("X-Test-Signature") String sSignature,
                            @HeaderParam("X-Test-Padding") String sPadding)
            {
            f_cRequests.incrementAndGet();
            f_cbHeaders.set("Host: ".length() + sHost.length()
                          + "Connection: ".length() + sConnection.length()
                          + "X-Test-Signature: ".length() + sSignature.length()
                          + "X-Test-Padding: ".length() + sPadding.length());
            return Response.noContent().build();
            }

        private final AtomicInteger f_cbHeaders = new AtomicInteger();
        private final AtomicInteger f_cRequests = new AtomicInteger();
        }

    @Test
    public void shouldValidateOutputWriteBounds()
            throws Exception
        {
        CapturingNettyHttpServer server = new CapturingNettyHttpServer();

        try (Fixture fixture = new Fixture(server))
            {
            NettyHttpServer.NettyResponseWriter writer = server.new NettyResponseWriter(
                    fixture.channel.pipeline().firstContext(),
                    new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/"),
                    null);
            NettyHttpServer.NettyResponseWriter.JerseyNettyIOPipe pipe = writer.new JerseyNettyIOPipe();
            OutputStream source = pipe.getSource();

            source.write(new byte[] {'0', 'a', 'b', 'c', '4'}, 1, 3);
            source.write(new byte[] {'x'}, 0, 0);

            ByteBuf chunk = pipe.getSink().readChunk(UnpooledByteBufAllocator.DEFAULT);
            try
                {
                assertEquals("abc", chunk.toString(StandardCharsets.UTF_8));
                }
            finally
                {
                chunk.release();
                }

            assertThrows(NullPointerException.class, () -> source.write(null, 0, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> source.write(new byte[1], -1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> source.write(new byte[1], 0, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> source.write(new byte[1], 2, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> source.write(new byte[2], 1, 2));
            }
        }

    @Test
    public void shouldDenyUnsupportedRoleChecks()
        {
        NettyHttpServer.NettySecurityContext context =
                new NettyHttpServer.NettySecurityContext("BASIC", () -> "test", false);

        assertFalse(context.isUserInRole("admin"));
        }

    private static IdentityAsserter rejectingIdentityAsserter()
        {
        return (token, service) ->
            {
            throw new SecurityException("rejected");
            };
        }

    private static IdentityAsserter testIdentityAsserter()
        {
        return new IdentityAsserter()
            {
            @Override
            public Subject assertIdentity(Object token, Service service)
                {
                UsernameAndPassword credentials = (UsernameAndPassword) token;
                if ("test".equals(credentials.getUsername())
                    && "pass:word".equals(new String(credentials.getPassword())))
                    {
                    Subject subject = new Subject();
                    subject.getPrincipals().add(new Principal()
                        {
                        @Override
                        public String getName()
                            {
                            return "test";
                            }
                        });
                    return subject;
                    }

                throw new SecurityException("rejected");
                }
            };
        }

    @Path("/")
    public static class TestResource
        {
        @GET
        public String get()
            {
            return "ok";
            }
        }

    private static void release(EventLoopGroup group)
        {
        if (group != null)
            {
            group.shutdownGracefully().syncUninterruptibly();
            }
        }

    public static class EventLoopProbeServer
            extends NettyHttpServer
        {
        @Override
        protected EventLoopGroup createBossGroup()
            {
            boss = new ShutdownTrackingGroup(1);
            return boss;
            }

        @Override
        protected EventLoopGroup createWorkerGroup()
            {
            worker = new ShutdownTrackingGroup(1);
            return worker;
            }

        ShutdownTrackingGroup boss;
        ShutdownTrackingGroup worker;
        }

    static final class ShutdownTrackingGroup
            extends NioEventLoopGroup
        {
        ShutdownTrackingGroup(int cThreads)
            {
            super(cThreads);
            }

        @Override
        public Future<?> shutdownGracefully(long lQuietPeriod, long lTimeout, TimeUnit unit)
            {
            fShutdown.set(true);
            return super.shutdownGracefully(lQuietPeriod, lTimeout, unit);
            }

        final AtomicBoolean fShutdown = new AtomicBoolean();
        }

    private static class CapturingNettyHttpServer
            extends NettyHttpServer
        {
        private CapturingNettyHttpServer()
            {
            setLocalAddress("127.0.0.1");
            setLocalPort(0);
            setAuthMethod("none");
            setResourceConfig(Collections.singletonMap("/", new ResourceConfig(TestResource.class)));
            }

        @Override
        protected void handleRequest(ApplicationHandler app, ContainerRequest request, Subject subject)
            {
            m_subject.set(subject);
            m_cInvocations.incrementAndGet();

            String                    sPath  = request.getRequestUri().getPath();
            CompletableFuture<String> future = new CompletableFuture<>();
            m_mapBodies.put(sPath, future);
            m_latchStarted.countDown();

            try
                {
                CountDownLatch latch = m_latchRead;
                if (latch != null)
                    {
                    assertTrue(latch.await(5, TimeUnit.SECONDS));
                    }

                future.complete(read(request.getEntityStream()));
                }
            catch (Throwable t)
                {
                future.completeExceptionally(t);
                }
            }

        protected void blockReads()
            {
            m_latchRead = new CountDownLatch(1);
            }

        protected void releaseReads()
            {
            m_latchRead.countDown();
            }

        protected boolean awaitStarted(int cStarted)
                throws InterruptedException
            {
            long ldtEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (m_cInvocations.get() < cStarted && System.nanoTime() < ldtEnd)
                {
                Thread.sleep(10);
                }
            return m_cInvocations.get() >= cStarted;
            }

        protected String body(String sPath)
                throws Exception
            {
            CompletableFuture<String> future = awaitFuture(sPath);
            return future.get(5, TimeUnit.SECONDS);
            }

        protected Subject getSubject()
            {
            return m_subject.get();
            }

        protected int getInvocationCount()
            {
            return m_cInvocations.get();
            }

        private CompletableFuture<String> awaitFuture(String sPath)
                throws InterruptedException
            {
            long ldtEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            CompletableFuture<String> future;
            while ((future = m_mapBodies.get(sPath)) == null && System.nanoTime() < ldtEnd)
                {
                Thread.sleep(10);
                }

            if (future == null)
                {
                throw new AssertionError("Request was not dispatched: " + sPath);
                }
            return future;
            }

        private String read(InputStream in) throws IOException
            {
            byte[] ab = in.readAllBytes();
            return new String(ab, StandardCharsets.UTF_8);
            }

        private final Map<String, CompletableFuture<String>> m_mapBodies = new ConcurrentHashMap<>();
        private final CountDownLatch                         m_latchStarted = new CountDownLatch(1);
        private final AtomicInteger                          m_cInvocations = new AtomicInteger();
        private final AtomicReference<Subject>               m_subject      = new AtomicReference<>();

        private volatile CountDownLatch m_latchRead;
        }

    private static class Fixture
            implements AutoCloseable
        {
        private Fixture(CapturingNettyHttpServer server)
            {
            this.server = server;
            app         = server.initApplicationContainer();

            URI uri = server.initUri("127.0.0.1", 0);
            channel = new EmbeddedChannel(server.new NettyServerHandler(uri, app));
            }

        private void writeRequest(String sPath, String sBody)
            {
            byte[]      abBody  = sBody.getBytes(StandardCharsets.UTF_8);
            HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, sPath);
            request.headers().set(HttpHeaderNames.CONTENT_LENGTH, abBody.length);

            channel.writeInbound(request);
            channel.writeInbound(new DefaultLastHttpContent(Unpooled.wrappedBuffer(abBody)));
            }

        private void writeChunkedRequest(String sPath, String... asBody)
            {
            HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, sPath);
            request.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);

            channel.writeInbound(request);
            for (int i = 0; i < asBody.length; i++)
                {
                ByteBuf buf = Unpooled.wrappedBuffer(asBody[i].getBytes(StandardCharsets.UTF_8));
                channel.writeInbound(i == asBody.length - 1
                                     ? new DefaultLastHttpContent(buf)
                                     : new DefaultHttpContent(buf));
                }
            }

        private void writeEmptyRequest(String sPath)
            {
            channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, sPath));
            channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);
            }

        @Override
        public void close()
            {
            channel.finishAndReleaseAll();
            app.shutdown();
            }

        private final CapturingNettyHttpServer             server;
        private final NettyHttpServer.ApplicationContainer app;
        private final EmbeddedChannel                      channel;
        }
    }
