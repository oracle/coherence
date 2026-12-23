/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package partition;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.DefaultCacheServer;
import com.tangosol.net.DrainException;
import com.tangosol.net.DrainStatus;
import com.tangosol.net.SessionConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Isolated lifecycle process fixture; file commands are test-only control.
 *
 * @author Aleks Seovic  2026.11.10
 * @since 27.01
 */
public class CoherenceLifecycleProcess
    {
    public static void main(String[] args) throws Exception
        {
        Path output = Path.of(args[0]);
        String mode = args[1];
        if ("hook-registration".equals(mode))
            {
            var instance = Coherence.clusterMember();
            Runtime.getRuntime().addShutdownHook(new Thread(() ->
                {
                try
                    {
                    var started = instance.start();
                    if (!started.isCompletedExceptionally() || !instance.whenClosed().isDone()
                            || Coherence.getInstances().contains(instance))
                        throw new AssertionError("Late hook registration left an unfinished owner");
                    instance.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
                    Files.writeString(output.resolve("result"), mode + " PASS");
                    }
                catch (Exception failure) { throw new AssertionError(failure); }
                }));
            return;
            }
        if ("blocked-dispatch".equals(mode))
            {
            checkBlockedDispatcher();
            Files.writeString(output.resolve("result"), "blocked-dispatch PASS");
            return;
            }
        if ("cancel-start".equals(mode))
            {
            var gate = new CountDownLatch(1);
            Coherence.LifecycleListener listener = event ->
                {
                if (event.getType() == com.tangosol.net.events.CoherenceLifecycleEvent.Type.STARTING)
                    {
                    try
                        {
                        if (!gate.await(15, TimeUnit.SECONDS)) throw new AssertionError("Startup blocked");
                        }
                    catch (InterruptedException e)
                        {
                        throw new RuntimeException(e);
                        }
                    }
                };
            var instance = Coherence.clusterMember(CoherenceConfiguration.builder().withEventInterceptor(listener).build());
            var started = instance.whenStarted();
            var closed  = instance.whenClosed();
            try
                {
                if (!instance.start().cancel(false) || !instance.whenStarted().cancel(false)
                        || !instance.whenClosed().complete(null) || closed.isDone())
                    {
                    throw new AssertionError("Exposed an authoritative lifecycle future");
                    }
                }
            finally
                {
                gate.countDown();
                }
            if (started.join() != instance || !instance.isStarted()) throw new AssertionError("Startup failed");
            instance.shutdown().toCompletableFuture().join();
            if (!instance.isClosed() || !closed.isDone()) throw new AssertionError("Shutdown failed");
            Files.writeString(output.resolve("result"), "cancel-start PASS");
            return;
            }
        if ("legacy-cluster".equals(mode) || "legacy-server".equals(mode))
            {
            var cluster = CacheFactory.ensureCluster();
            var server = "legacy-server".equals(mode) ? DefaultCacheServer.startServerDaemon() : null;
            if (server != null)
                {
                server.waitForServiceStart();
                if (!server.isMonitoringServices()) throw new AssertionError("Cache server monitor did not start");
                }
            var instance = Coherence.clusterMember().start().join();
            Runtime.getRuntime().addShutdownHook(new Thread(() ->
                {
                try
                    {
                    long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
                    while ((cluster.isRunning() || !instance.isClosed() || server != null && !server.isMonitorStopped())
                            && System.nanoTime() < deadline)
                        {
                        Thread.sleep(25);
                        }
                    if (!cluster.isRunning() && instance.isClosed() && (server == null || server.isMonitorStopped()))
                        {
                        Files.writeString(output.resolve("result"), mode + " PASS");
                        }
                    }
                catch (Exception e)
                    {
                    throw new RuntimeException(e);
                    }
                }));
            Files.writeString(output.resolve("ready"), "ready");
            instance.whenClosed().join();
            return;
            }
        var builder = CoherenceConfiguration.builder().withShutdownHook("standard-run".equals(mode));
        if (!"startup-shutdown".equals(mode) && !"standard-run".equals(mode)
                && !"startup-failure".equals(mode) && !"close-all-conflict".equals(mode))
            {
            builder.withDrainOnShutdown(Duration.ofSeconds("retry".equals(mode) ? 15 : 30));
            }
        if ("startup-failure".equals(mode)) builder.withSession(SessionConfiguration.builder()
                .named("missing").withConfigUri("missing-lifecycle-test-config.xml").build());
        var stopping = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        if ("already-drained".equals(mode))
            {
            builder.withEventInterceptor((Coherence.LifecycleListener) event ->
                {
                if (event.getType() == com.tangosol.net.events.CoherenceLifecycleEvent.Type.STOPPING)
                    {
                    stopping.countDown();
                    try
                        {
                        if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Missing commit check");
                        }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    }
                });
            }
        var coherence = Coherence.clusterMember(builder.build());
        if ("startup-failure".equals(mode))
            {
            try { coherence.start().join(); throw new AssertionError("Startup should fail"); }
            catch (CompletionException expected)
                {
                if (!coherence.isClosed() || !coherence.whenClosed().isDone()) throw new AssertionError("Partial startup not closed");
                Files.writeString(output.resolve("result"), "startup-failure PASS");
                Coherence.closeAll();
                return;
                }
            }
        if ("standard-run".equals(mode))
            {
            coherence.whenStarted().thenRun(() ->
                {
                try { Files.writeString(output.resolve("ready"), "ready"); }
                catch (Exception error) { throw new RuntimeException(error); }
                });
            coherence.run();
            return;
            }
        var startup = coherence.start();
        var concurrent = coherence.start();
        if ("startup-shutdown".equals(mode))
            {
            coherence.shutdown().toCompletableFuture().join();
            if (!coherence.isClosed() || startup.join() != coherence) throw new AssertionError("Shutdown raced startup");
            Files.writeString(output.resolve("result"), "startup-shutdown PASS");
            Coherence.closeAll();
            return;
            }
        if (startup.join() != coherence || concurrent.join() != coherence)
            {
            throw new AssertionError("Concurrent starts did not return the same instance");
            }
        var orders = coherence.getSession().<String, String>getMap("orders");
        for (int i = 0; i < 101; i++) orders.put("lifecycle-" + i, "payload-" + i);
        Coherence other = null;
        if ("shared".equals(mode) || "conflict".equals(mode) || "close-all-conflict".equals(mode))
            {
            var sibling = CoherenceConfiguration.builder().named("other").withShutdownHook(false);
            if (!"conflict".equals(mode))
                {
                sibling.withDrainOnShutdown(Duration.ofSeconds(30));
                }
            other = Coherence.clusterMember(sibling.build());
            other.start().join();
            }
        Files.writeString(output.resolve("ready"), "ready");
        waitFor(output.resolve("shutdown"));
        if ("retry".equals(mode))
            {
            try { coherence.shutdown().toCompletableFuture().join(); throw new AssertionError("Drain should time out"); }
            catch (CompletionException expected)
                {
                if (coherence.isClosed() || coherence.whenClosed().isDone()) throw new AssertionError("Failure stopped storage");
                Files.writeString(output.resolve("failed"), expected.toString());
                }
            waitFor(output.resolve("retry"));
            }
        if ("conflict".equals(mode))
            {
            try { coherence.shutdown().toCompletableFuture().join(); throw new AssertionError("Conflicting policy accepted"); }
            catch (CompletionException expected)
                {
                if (coherence.isClosed() || other.isClosed() || coherence.getCluster().getLocalMember().isDraining())
                    throw new AssertionError("Conflict changed storage");
                other.close();
                }
            }
        if ("close-all-conflict".equals(mode))
            {
            try { Coherence.closeAll(); throw new AssertionError("closeAll bypassed conflicting drain policy"); }
            catch (CompletionException expected)
                {
                if (coherence.isClosed() || other.isClosed() || coherence.getCluster().getLocalMember().isDraining())
                    throw new AssertionError("closeAll closed storage before validating drain");
                }
            coherence.close();
            other.shutdown().toCompletableFuture().join();
            Files.writeString(output.resolve("result"), mode + " PASS");
            return;
            }
        if ("already-drained".equals(mode))
            {
            var member = coherence.getCluster().getLocalMember();
            var drain  = member.drain(Duration.ofSeconds(30));
            drain.whenDrained().toCompletableFuture().join();
            if (member.getCurrentDrain().orElseThrow() != drain || !drain.getStatus().isReadyToStop())
                throw new AssertionError("Completed drain was not retained");
            if (!drain.getStatus().canCancel()) throw new AssertionError("Manual drain cannot be withdrawn");
            var shutdown = coherence.shutdown().toCompletableFuture();
            try
                {
                if (!stopping.await(20, TimeUnit.SECONDS)) throw new AssertionError("Missing STOPPING");
                if (drain.getStatus().canCancel() || drain.getStatus().canResume())
                    throw new AssertionError("Committed handle permits withdrawal");
                try { drain.cancel(); throw new AssertionError("Cancel withdrew the committed fence"); }
                catch (IllegalStateException expected) {}
                try { drain.resume(Duration.ofSeconds(5)); throw new AssertionError("Resume after commit"); }
                catch (IllegalStateException expected) {}
                if (!member.isDraining()) throw new AssertionError("Lost placement exclusion");
                }
            finally { release.countDown(); }
            shutdown.get(30, TimeUnit.SECONDS);
            }
        coherence.shutdown().toCompletableFuture().join();
        if (!coherence.isClosed() || !coherence.whenClosed().isDone()) throw new AssertionError("Missing certified close");
        if ("shared".equals(mode) && !other.isClosed()) throw new AssertionError("Shared member not coordinated");
        Files.writeString(output.resolve("result"), mode + " PASS");
        }

    private static void waitFor(Path file) throws Exception
        {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (!Files.exists(file))
            {
            if (System.nanoTime() > deadline) throw new AssertionError("Missing command " + file);
            Thread.sleep(25);
            }
        }

    private static void checkBlockedDispatcher() throws Exception
        {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try
            {
            var member = CacheFactory.ensureCluster().getLocalMember();
            var cache = CacheFactory.getCache("orders");
            var service = (PartitionedService) ((SafeService) cache.getCacheService()).getRunningService();
            service.ensureEventDispatcher().getQueue().add((Runnable) () ->
                {
                entered.countDown();
                try
                    {
                    release.await(20, TimeUnit.SECONDS);
                    }
                catch (InterruptedException e)
                    {
                    Thread.currentThread().interrupt();
                    }
                });
            if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("Dispatcher did not start");
            var drain = member.drain(Duration.ofSeconds(2));
            try
                {
                drain.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS);
                throw new AssertionError("Drain passed a blocked event barrier");
                }
            catch (ExecutionException e)
                {
                var status = ((DrainException) e.getCause()).getStatus();
                if (status.getState() != DrainStatus.State.TIMED_OUT || status.isReadyToStop() || !member.isDraining())
                    {
                    throw new AssertionError("Deadline failed to retain the placement fence " + status);
                    }
                }
            release.countDown();
            if (drain.cancel().toCompletableFuture().get(10, TimeUnit.SECONDS).getState() != DrainStatus.State.CANCELLED)
                {
                throw new AssertionError("Could not cancel timed-out drain");
                }
            }
        finally
            {
            release.countDown();
            CacheFactory.shutdown();
            }
        }
    }
