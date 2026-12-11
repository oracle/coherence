/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy;

import com.tangosol.internal.net.service.peer.acceptor.DefaultGrpcAcceptorDependencies;
import com.tangosol.internal.net.service.peer.acceptor.GrpcAcceptorDependencies;

import com.tangosol.internal.util.DaemonPool;
import com.tangosol.internal.util.Daemons;
import com.tangosol.internal.util.DefaultDaemonPoolDependencies;

import io.grpc.Server;
import io.grpc.inprocess.InProcessServerBuilder;

import java.io.IOException;

import java.net.InetSocketAddress;
import java.net.ServerSocket;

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
 * @since 22.06.21
 */
public class DefaultGrpcAcceptorControllerTest
    {
    @Test
    public void shouldReleaseTcpServerWhenInProcessStartFails()
            throws Exception
        {
        int    nPort  = freePort();
        String sTaken = "coherence-grpc-start-probe-" + UUID.randomUUID();
        DefaultDaemonPoolDependencies poolDeps = new DefaultDaemonPoolDependencies();
        poolDeps.setName(sTaken);
        poolDeps.setThreadCount(1);
        DaemonPool pool = Daemons.newDaemonPool(poolDeps);
        ProbeController controller = new ProbeController(sTaken);
        DefaultGrpcAcceptorDependencies deps = new DefaultGrpcAcceptorDependencies();
        deps.setLocalPort(nPort);
        controller.setDependencies(deps);
        controller.setDaemonPool(pool);

        Server serverHold = InProcessServerBuilder.forName(sTaken).directExecutor().build().start();
        try
            {
            pool.start();
            RuntimeException exception = assertThrows(RuntimeException.class, controller::start);
            assertTrue(exception.getCause() instanceof IOException, exception.toString());
            assertTrue(exception.getCause().getMessage().contains("name already registered"),
                    exception.getCause().getMessage());
            assertDoesNotThrow(() -> bindLoopback(nPort),
                    "the TCP port stayed bound after the in-process start failed");
            }
        finally
            {
            try
                {
                serverHold.shutdownNow();
                serverHold.awaitTermination(5, TimeUnit.SECONDS);
                controller.stop();
                }
            finally
                {
                pool.stop();
                }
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
            extends DefaultGrpcAcceptorController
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
