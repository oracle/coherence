/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy;

import com.tangosol.internal.net.service.peer.acceptor.DefaultGrpcAcceptorDependencies;
import com.tangosol.internal.net.service.peer.acceptor.GrpcAcceptorDependencies;

import io.grpc.Server;
import io.grpc.inprocess.InProcessServerBuilder;

import java.io.IOException;

import java.net.InetSocketAddress;
import java.net.ServerSocket;

import java.util.List;
import java.util.UUID;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A failed gRPC proxy start must not leave the TCP server listening.
 *
 * @author Sebastien Tardif  2026.12.10
 * @since 14.1.2-0-11
 */
public class NettyGrpcAcceptorControllerTest
    {
    @Test
    public void shouldReleaseTcpServerWhenInProcessStartFails()
            throws Exception
        {
        int    nPort  = freePort();
        String sTaken = "coherence-grpc-start-probe-" + UUID.randomUUID();
        Server serverHold = InProcessServerBuilder.forName(sTaken).directExecutor().build().start();
        ProbeController controller = new ProbeController(sTaken);
        DefaultGrpcAcceptorDependencies deps = new DefaultGrpcAcceptorDependencies();
        deps.setLocalPort(nPort);
        controller.setDependencies(deps);

        try
            {
            IOException exception = assertThrows(IOException.class, () ->
                    controller.startInternal(List.of(), List.of()));
            assertTrue(exception.getMessage().contains("name already registered"),
                    exception.getMessage());
            assertDoesNotThrow(() -> bindLoopback(nPort),
                    "the TCP port stayed bound after the in-process start failed");
            }
        finally
            {
            serverHold.shutdownNow();
            serverHold.awaitTermination(5, TimeUnit.SECONDS);
            controller.stopInternal();
            }
        }

    private static int freePort()
            throws IOException
        {
        try (ServerSocket socket = new ServerSocket())
            {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            return socket.getLocalPort();
            }
        }

    private static void bindLoopback(int nPort)
            throws IOException
        {
        try (ServerSocket socket = new ServerSocket())
            {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress("127.0.0.1", nPort));
            }
        }

    private static class ProbeController
            extends NettyGrpcAcceptorController
        {
        private ProbeController(String sTakenName)
            {
            f_sTakenName = sTakenName;
            }

        @Override
        protected InProcessServerBuilder createInProcessServerBuilder(GrpcAcceptorDependencies deps)
            {
            return InProcessServerBuilder.forName(f_sTakenName);
            }

        private final String f_sTakenName;
        }
    }
