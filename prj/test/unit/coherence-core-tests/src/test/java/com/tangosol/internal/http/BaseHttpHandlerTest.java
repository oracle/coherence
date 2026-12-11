/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.InputStreamReader;

import java.net.InetSocketAddress;
import java.net.Socket;

import java.nio.charset.StandardCharsets;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests persistent connections after responses without an entity.
 */
class BaseHttpHandlerTest
    {
    @ParameterizedTest
    @ValueSource(ints = {200, 503})
    void shouldKeepConnectionAliveAfterEmptyResponse(int nStatus) throws Exception
        {
        RequestRouter router = new RequestRouter();
        router.addGet("/ready", request -> Response.status(nStatus).build());

        BaseHttpHandler handler = new BaseHttpHandler(router, new BaseHttpHandler.BytesBodyWriter())
            {
            @Override
            protected void beforeRouting(HttpRequest request)
                {
                if (request.getMethod() == HttpMethod.PUT)
                    {
                    throw new HttpException(Response.Status.UNAUTHORIZED.getStatusCode());
                    }
                }
            };

        ExecutorService executor = Executors.newSingleThreadExecutor();
        HttpServer      server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", handler);
        server.start();
        try
            {
            try (Socket socket = new Socket("127.0.0.1", server.getAddress().getPort()))
                {
                socket.setSoTimeout(5000);

                String sRequests = "GET /ready HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n"
                        + "PUT /suspend HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n";
                socket.getOutputStream().write(sRequests.getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();

                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));

                readResponse(reader, nStatus);
                readResponse(reader, 401);
                assertEquals("0", reader.readLine());
                assertEquals("", reader.readLine());
                }
            }
        finally
            {
            server.stop(0);
            executor.shutdownNow();
            }
        }

    @ParameterizedTest
    @CsvSource({"200, false", "503, false", "200, true", "503, true"})
    void shouldRespondWithoutWaitingForRequestBody(int nStatus, boolean fChunked) throws Exception
        {
        RequestRouter router = new RequestRouter();
        router.addGet("/ready", request -> Response.status(nStatus).build());

        BaseHttpHandler handler = new BaseHttpHandler(router, new BaseHttpHandler.BytesBodyWriter())
            {
            @Override
            protected void beforeRouting(HttpRequest request)
                {
                }
            };

        ExecutorService executor = Executors.newSingleThreadExecutor();
        HttpServer      server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", handler);
        server.start();
        try
            {
            try (Socket socket = new Socket("127.0.0.1", server.getAddress().getPort()))
                {
                socket.setSoTimeout(5000);

                String sFraming = fChunked ? "Transfer-Encoding: chunked" : "Content-Length: 4";
                String sRequest = "GET /ready HTTP/1.1\r\nHost: localhost\r\n" + sFraming + "\r\n\r\n";
                socket.getOutputStream().write(sRequest.getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();

                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));

                Headers headers = readResponse(reader, nStatus);
                assertEquals("close", headers.getFirst("Connection"));
                }
            }
        finally
            {
            server.stop(0);
            executor.shutdownNow();
            }
        }

    private static Headers readResponse(BufferedReader reader, int nStatus) throws Exception
        {
        String sStatus = reader.readLine();
        assertNotNull(sStatus, "Connection closed before the next HTTP response");
        assertEquals(nStatus, Integer.parseInt(sStatus.split(" ", 3)[1]));

        Headers headers = new Headers();
        String sHeader;
        while (!(sHeader = reader.readLine()).isEmpty())
            {
            int ofSeparator = sHeader.indexOf(':');
            headers.add(sHeader.substring(0, ofSeparator), sHeader.substring(ofSeparator + 1).trim());
            }

        return headers;
        }
    }
