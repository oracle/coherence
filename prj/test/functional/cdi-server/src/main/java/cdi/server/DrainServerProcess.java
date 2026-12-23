/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cdi.server;

import com.oracle.coherence.cdi.CoherenceExtension;

import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.DrainStatus;
import com.tangosol.net.ServiceMonitor;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.events.CoherenceLifecycleEvent;
import com.tangosol.net.events.partition.TransferEvent;
import com.tangosol.net.management.Registry;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.Shutdown;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.BeanManager;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bean archive used by run-cdi.py with the packaged launcher or a hosted close.
 * File commands and the monitor barrier are confined to these isolated JVMs.
 */
@ApplicationScoped
public class DrainServerProcess
    {
    void configure(@Observes CoherenceConfiguration.Builder builder)
        {
        mark("configured");
        builder.withDrainOnShutdown(Duration.ofSeconds(is("retry") ? 8 : 35));
        }

    void initialized(@Observes @Initialized(ApplicationScoped.class) Object event, BeanManager manager)
            throws Exception
        {
        var instance = manager.getExtension(CoherenceExtension.class).getCoherence();
        var config = instance.getConfiguration();
        if (config.isShutdownHookEnabled() || config.getDrainTimeout().isEmpty())
            throw new AssertionError("Wrong effective CDI shutdown policy");
        var orders = instance.getSession().<String, String>getMap("orders");
        for (int i = 0; i < 101; i++) orders.put("cdi-" + i, "payload-" + i);
        // A newly joined member may still own nothing. Exercise a real transfer.
        var service = (PartitionedService) orders.getService();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
        while (service.getOwnedPartitions().isEmpty())
            {
            if (System.nanoTime() > deadline) throw new AssertionError("No local Orders partitions");
            Thread.sleep(50);
            }
        if (is("cleanup")) instrumentCleanup();
        if (is("retry"))
            {
            Thread.ofPlatform().daemon().start(() ->
                {
                await("resume");
                var cluster = instance.getCluster();
                var drain = cluster.getLocalMember().getCurrentDrain().orElseThrow();
                var status = drain.getStatus();
                if (!instance.isActive() || destroyed || status.getState() != DrainStatus.State.TIMED_OUT
                        || status.getAttempt() != 1) throw new AssertionError(status);
                var management = cluster.getManagement();
                mark("resume " + drain.getId());
                management.getMBeanServerProxy().invoke(management.ensureGlobalName(Registry.NODE_TYPE),
                        "resumeDrain", new Object[] {drain.getId().toString(), 35000L},
                        new String[] {"java.lang.String", "long"});
                });
            }
        if (is("pre-drain"))
            {
            var drain = instance.getCluster().getLocalMember().drain(Duration.ofSeconds(35));
            drain.whenDrained().toCompletableFuture().join();
            mark("adopt " + drain.getId());
            }
        mark("ready");
        if (is("initializing")) await("finish-init");
        if (is("deployment-failure")) throw new IllegalStateException("deliberate later initializer failure");
        }

    void lifecycle(@Observes CoherenceLifecycleEvent event)
        {
        mark(event.getType().name());
        if (is("observer") && event.getType() == CoherenceLifecycleEvent.Type.STARTED)
            {
            await("return");
            mark("observer-return");
            }
        }

    void transfer(@Observes TransferEvent event)
        {
        if (transfers.incrementAndGet() == 1) mark("transfer");
        }

    void shutdown(@Observes Shutdown event)
        {
        mark("CDI-shutdown");
        }

    @PreDestroy
    void destroy()
        {
        mark("destroy");
        destroyed = true;
        }

    private static void instrumentCleanup() throws Exception
        {
        var field = Coherence.class.getDeclaredField("s_systemServiceMonitor");
        field.setAccessible(true);
        var original = (ServiceMonitor) field.get(null);
        field.set(null, Proxy.newProxyInstance(DrainServerProcess.class.getClassLoader(),
                new Class<?>[] {ServiceMonitor.class}, (proxy, method, args) ->
                    {
                    if (method.getName().equals("close"))
                        {
                        mark("monitor-close");
                        CompletableFuture.runAsync(() ->
                            {
                            mark("join-cleanup");
                            Coherence.closeAll();
                            mark("joined-cleanup");
                            });
                        await("release");
                        }
                    return method.invoke(original, args);
                    }));
        }

    private static boolean is(String name)
        {
        return name.equals(System.getProperty("drain.case"));
        }

    private static void mark(String message)
        {
        System.out.println("CDI-TEST " + (destroyed ? "LATE " : "") + message);
        System.out.flush();
        }

    private static void await(String file)
        {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        try
            {
            while (!Files.exists(Path.of(System.getProperty("drain.path"), file)))
                {
                if (System.nanoTime() > deadline) throw new AssertionError(file);
                Thread.sleep(25);
                }
            }
        catch (InterruptedException e) { throw new AssertionError(e); }
        }

    public static void main(String[] args)
        {
        if (is("reader"))
            {
            try (var instance = Coherence.clusterMember().start().join())
                {
                var orders = instance.getSession().<String, String>getMap("orders");
                for (int i = 0; i < 101; i++)
                    if (!("payload-" + i).equals(orders.get("cdi-" + i))) throw new AssertionError("Lost record " + i);
                }
            }
        else
            {
            var container = SeContainerInitializer.newInstance().addProperty("org.jboss.weld.se.shutdownHook", false)
                    .initialize();
            container.close();
            mark("closed");
            }
        }

    private static volatile boolean destroyed;
    private static final AtomicInteger transfers = new AtomicInteger();
    }
