/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.cdi.server;

import com.oracle.coherence.cdi.CdiLifecycle;

import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;

import java.util.concurrent.CompletableFuture;

/**
 * This class bootstraps the CDI container, which will in turn start Coherence
 * server via CDI extension.
 * <p>
 * This class should only be used when Coherence CDI is used in a standalone
 * mode. When used with Helidon 2.0, Helidon's {@code io.helidon.microprofile.cdi.Main}
 * should be used instead and will ensure that both Helidon and Coherence
 * services are started correctly.
 *
 * @author Aleks Seovic  2020.03.24
 * @since 20.06
 */
public class Server
    {
    /**
     * Main method that starts the standalone CDI server.
     *
     * @param args program arguments
     */
    public static void main(String[] args)
        {
        new Server().start();
        }

    /**
     * Start the dedicated CDI container and await complete member shutdown.
     */
    public void start()
        {
        // configure logging
        LogConfig.configureLogging();

        SeContainerInitializer initializer = SeContainerInitializer.newInstance();
        boolean weld = "org.jboss.weld.environment.se.Weld".equals(initializer.getClass().getName());
        CdiLifecycle lifecycle = new CdiLifecycle(weld);
        CompletableFuture<Void> finished = new CompletableFuture<>();
        Thread hook = new Thread(() ->
            {
            lifecycle.requestStop();
            finished.join();
            }, "CoherenceCdiShutdown");
        Runtime runtime = Runtime.getRuntime();
        runtime.addShutdownHook(hook);
        SeContainer container = null;
        try
            {
            // JVM hooks run concurrently. This dedicated launcher owns Weld disposal.
            if (weld) initializer.addProperty("org.jboss.weld.se.shutdownHook", false);
            container = initializer.addExtensions(lifecycle).initialize();
            lifecycle.awaitStop();
            }
        finally
            {
            try
                {
                lifecycle.close(container);
                }
            finally
                {
                finished.complete(null);
                try { runtime.removeShutdownHook(hook); }
                catch (IllegalStateException ignored) { /* JVM shutdown in progress */ }
                }
            }
        }
    }
