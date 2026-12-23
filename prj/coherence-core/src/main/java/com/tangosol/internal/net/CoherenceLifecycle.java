/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net;

import com.oracle.coherence.common.base.Logger;
import com.tangosol.net.Coherence;
import com.tangosol.net.DrainException;
import com.tangosol.net.DrainStatus;
import com.tangosol.net.MemberDrain;
import com.tangosol.net.security.LocalPermission;
import com.tangosol.net.security.DoAsAction;
import com.tangosol.net.security.Security;
import com.tangosol.net.security.SecurityHelper;

import java.security.PrivilegedAction;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.security.auth.Subject;

/**
 * Internal lifecycle owner shared by bootstrap instances and legacy JVM hooks.
 * No registry lock is held while starting, draining, or closing services.
 *
 * @author Aleks Seovic  2026.11.10
 * @since 27.01
 */
public final class CoherenceLifecycle
    {
    /**
     * Construct an instance lifecycle owner.
     *
     * @param owner  the bootstrap instance
     * @param close  the instance's ordinary cleanup implementation
     */
    public CoherenceLifecycle(Coherence owner, Runnable close)
        {
        this(owner, close, () -> {});
        }

    /**
     * Construct an owner with its process-wide cleanup action.
     *
     * @param owner    the bootstrap instance
     * @param close    cleanup of the instance
     * @param cleanup  cleanup of resources shared between instances
     */
    public CoherenceLifecycle(Coherence owner, Runnable close, Runnable cleanup)
        {
        f_cleanup = cleanup;
        f_owner = owner;
        f_close = close;
        f_timeout = owner.getConfiguration().getDrainTimeout();
        }

    /** Register before asynchronous startup can create storage services. */
    public void starting()
        {
        synchronized (LOCK)
            {
            if (s_jvmShutdown != null || s_draining != null || s_releasing || s_cleanup != null && !s_cleanup.isDone())
                {
                throw new IllegalStateException("Coherence member shutdown is already in progress");
                }
            f_subject = SecurityHelper.getCurrentSubject();
            f_loader = Thread.currentThread().getContextClassLoader();
            if (f_owner.getConfiguration().isShutdownHookEnabled() && s_hook == null)
                {
                Thread hook = new Thread(CoherenceLifecycle::onJvmShutdown, "CoherenceShutdownHook");
                Runtime.getRuntime().addShutdownHook(hook);
                s_hook = hook;
                }
            // Publish only after every fallible step, including hook registration.
            s_cleanup = null;
            f_startRequested = true;
            INSTANCES.put(f_owner, this);
            }
        }

    /** Release this instance's hook registration after all cleanup has finished. */
    public void closed()
        {
        synchronized (LOCK)
            {
            INSTANCES.remove(f_owner);
            if (INSTANCES.isEmpty() && s_hook != null && s_jvmShutdown == null)
                {
                try { Runtime.getRuntime().removeShutdownHook(s_hook); }
                catch (IllegalStateException ignored) { }
                s_hook = null;
                }
            }
        }

    /**
     * Request shutdown using the caller's security context. Concurrent requests
     * share an attempt; a failed attempt does not complete the close notification.
     *
     * @return a stage for this shutdown attempt
     */
    public CompletionStage<Void> shutdown()
        {
        return shutdown(true, null);
        }

    private CompletionStage<Void> shutdown(boolean explicit, ShutdownDrain resumed)
        {
        if (f_timeout.isPresent() && !f_owner.isClosed() && (f_startRequested || f_owner.isStarted()))
            {
            SecurityHelper.checkPermission(() -> new LocalPermission("Member.drain"));
            Security.checkPermission(f_owner.getCluster(), "*", null, "destroy");
            }
        Subject subject = SecurityHelper.getCurrentSubject();
        synchronized (LOCK)
            {
            if (f_pending != null && (!f_pending.isCompletedExceptionally() || f_owner.isClosed()
                    || !explicit && resumed == null))
                {
                return f_pending.minimalCompletionStage();
                }
            List<CoherenceLifecycle> group = new ArrayList<>();
            group.add(this);
            boolean draining = f_timeout.isPresent() && !f_owner.isClosed()
                    && (f_startRequested || f_owner.isStarted());
            if (draining)
                {
                if (!f_owner.getMode().isClusterMember())
                    {
                    return CompletableFuture.failedStage(new IllegalStateException("Member drain requires a cluster member"));
                    }
                for (CoherenceLifecycle peer : INSTANCES.values())
                    {
                    if (peer != this && !peer.f_owner.isClosed() && peer.f_owner.getMode().isClusterMember()
                            && peer.f_owner.getCluster() == f_owner.getCluster())
                        {
                        if (!f_timeout.equals(peer.f_timeout)
                                || f_owner.getConfiguration().isShutdownHookEnabled()
                                    != peer.f_owner.getConfiguration().isShutdownHookEnabled()
                                || peer.f_pending != null && !peer.f_pending.isDone())
                            {
                            return CompletableFuture.failedStage(new IllegalStateException(
                                    "All instances sharing a draining member must select the same policy and lifecycle ownership"));
                            }
                        group.add(peer);
                        }
                    }
                if (s_draining != null)
                    {
                    return CompletableFuture.failedStage(new IllegalStateException("Member shutdown is already in progress"));
                    }
                }
            CompletableFuture<Void> result = new CompletableFuture<>();
            if (draining) s_draining = result;
            group.forEach(peer -> peer.f_pending = result);
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            EXECUTOR.execute(() ->
                {
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                thread.setContextClassLoader(loader);
                Throwable failure = null;
                try
                    {
                    new DoAsAction<>(subject, (PrivilegedAction<Void>) () ->
                        {
                        finish(group, explicit, resumed);
                        return null;
                        }).run();
                    }
                catch (Throwable error)
                    {
                    Throwable cause = error;
                    while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null)
                        cause = cause.getCause();
                    failure = cause;
                    }
                finally
                    {
                    thread.setContextClassLoader(previous);
                    synchronized (LOCK)
                        {
                        if (draining) s_draining = null;
                        }
                    }
                if (failure == null) result.complete(null);
                else result.completeExceptionally(failure);
                });
            return result.minimalCompletionStage();
            }
        }

    private void finish(List<CoherenceLifecycle> group, boolean explicit, ShutdownDrain resumed)
        {
        for (CoherenceLifecycle peer : group)
            {
            if (peer.f_startRequested)
                {
                try { peer.f_owner.whenStarted().join(); }
                catch (java.util.concurrent.CompletionException ignored) { }
                }
            }
        CoherenceLifecycle active = group.stream()
                .filter(peer -> !peer.f_owner.isClosed() && peer.f_owner.isStarted()).findFirst().orElse(null);
        if (f_timeout.isPresent() && active != null)
            {
            var timeout = f_timeout.orElseThrow();
            var member = active.f_owner.getCluster().getLocalMember();
            // A retry may come from a different owner or after the member has restarted.
            // Only the current incarnation can supply a retained operation.
            var current = member.getCurrentDrain();
            if (resumed != null && current.orElse(null) != resumed)
                {
                throw new IllegalStateException("The resumed drain no longer belongs to this member");
                }
            MemberDrain drain = current.orElseGet(() -> member.drain(timeout));
            group.forEach(peer -> peer.f_drain = drain);
            Logger.info("Drain operation: " + drain.getId());
            var attempt = explicit && current.isPresent() && drain.getStatus().canResume()
                    ? drain.resume(timeout) : drain.whenDrained();
            attempt.toCompletableFuture().join();
            // Serialize final validation with cancel and resume on the target handle.
            DrainStatus status = drain instanceof ShutdownDrain local ? local.commitShutdown() : drain.getStatus();
            if (!status.isReadyToStop()) throw new DrainException(status);
            Logger.info("Member drained: " + status);
            }
        for (CoherenceLifecycle peer : group)
            {
            peer.f_close.run();
            peer.f_owner.whenClosed().join();
            }
        if (f_timeout.isPresent()) cleanup(f_cleanup);
        }

    /**
     * Control shared only by the local drain implementation and the shutdown owner.
     */
    public interface ShutdownDrain extends MemberDrain
        {
        /** @return the validated certificate after preventing withdrawal */
        DrainStatus commitShutdown();

        /** @return the first successful attempt including an explicit administrative resume */
        CompletionStage<DrainStatus> whenReady();
        }

    /**
     * Finish a committed container stop under the calling framework identity.
     * Only the caller of an explicit shutdown or resume may retry evacuation.
     *
     * @param instance  the exact instance published to the container
     */
    public static void shutdownManaged(Coherence instance)
        {
        CoherenceLifecycle owner;
        synchronized (LOCK) { owner = INSTANCES.get(instance); }
        if (owner == null)
            {
            // Deregistration precedes shared cleanup. Join the original attempt.
            instance.shutdown().toCompletableFuture().join();
            return;
            }
        owner.awaitManagedShutdown();
        }

    private void awaitManagedShutdown()
        {
        ShutdownDrain resumed = null;
        while (true)
            {
            try
                {
                shutdown(false, resumed).toCompletableFuture().join();
                return;
                }
            catch (RuntimeException failure)
                {
                if (f_owner.isClosed()) throw failure;
                Logger.err("Member shutdown failed. Waiting for explicit recovery", failure);
                Throwable cause = failure instanceof java.util.concurrent.CompletionException
                        ? failure.getCause() : failure;
                CompletableFuture<Void> closed = f_owner.whenClosed();
                if (resumed == null && cause instanceof DrainException error && error.getStatus().canResume()
                        && f_drain instanceof ShutdownDrain drain && drain.getId().equals(error.getStatus().getId()))
                    {
                    var ready = drain.whenReady().toCompletableFuture();
                    CompletableFuture.anyOf(closed, ready).join();
                    if (!closed.isDone() && ready.join().getAttempt() > error.getStatus().getAttempt())
                        {
                        // This is a new shutdown attempt. The failed stage stays failed.
                        // The worker must still match this handle and commit current readiness.
                        resumed = drain;
                        continue;
                        }
                    }
                closed.join();
                awaitShutdown();
                return;
                }
            }
        }

    /**
     * Dispose shared resources once per generation, across all application loaders.
     * Concurrent closeAll calls and hooks join outside the registry lock.
     *
     * @param action  the final shared cleanup
     */
    public static void cleanup(Runnable action)
        {
        CompletableFuture<Void> completion;
        boolean release = false;
        synchronized (LOCK)
            {
            if (!INSTANCES.isEmpty()) return;
            if (s_draining != null && !isShutdownThread())
                {
                completion = s_draining;
                }
            else
                {
                if (s_cleanup == null)
                    {
                    s_cleanup = new CompletableFuture<>();
                    s_cleaner = Thread.currentThread();
                    release = true;
                    }
                else if (s_cleaner == Thread.currentThread()) return;
                completion = s_cleanup;
                }
            }
        if (release)
            {
            Throwable failure = null;
            try { action.run(); }
            catch (Throwable error) { failure = error; }
            finally
                {
                synchronized (LOCK) { s_cleaner = null; }
                }
            if (failure == null) completion.complete(null);
            else completion.completeExceptionally(failure);
            }
        completion.join();
        }

    /**
     * Release process-wide providers only when no loader still has a live owner.
     *
     * @param release  the provider owner's cleanup action
     */
    public static void releaseIfIdle(Runnable release)
        {
        synchronized (LOCK)
            {
            if (!INSTANCES.isEmpty() || s_releasing || s_draining != null
                    || s_cleanup != null && !s_cleanup.isDone()) return;
            s_releasing = true;
            }
        try { release.run(); }
        finally
            {
            synchronized (LOCK) { s_releasing = false; }
            }
        }

    /** Wait for the owned shutdown sequence after the instance has closed. */
    public void awaitShutdown()
        {
        CompletableFuture<Void> pending;
        synchronized (LOCK) { pending = f_pending; }
        if (pending != null) pending.join();
        }

    /**
     * Join the one coordinated JVM shutdown. Legacy cluster and cache-server
     * hooks delegate here before tearing down storage. Externally managed owners
     * are awaited; their framework must request shutdown itself.
     *
     * @return true if bootstrap lifecycle owners handled shutdown
     */
    public static boolean onJvmShutdown()
        {
        CompletableFuture<Void> completion;
        synchronized (LOCK)
            {
            if (s_jvmShutdown == null)
                {
                if (INSTANCES.isEmpty() && s_draining == null && (s_cleanup == null || s_cleanup.isDone()))
                    {
                    return false;
                    }
                List<CoherenceLifecycle> owners = new ArrayList<>(INSTANCES.values());
                owners.sort(java.util.Comparator.comparing(owner -> owner.f_timeout.isEmpty()));
                s_jvmShutdown = new CompletableFuture<>();
                Thread worker = new Thread(() ->
                    {
                    for (CoherenceLifecycle owner : owners)
                        {
                        Thread.currentThread().setContextClassLoader(owner.f_loader);
                        if (!owner.f_owner.getConfiguration().isShutdownHookEnabled())
                            {
                            owner.f_owner.whenClosed().handle((value, failure) -> null).join();
                            continue;
                            }
                        try
                            {
                            new DoAsAction<>(owner.f_subject, (PrivilegedAction<Void>) () ->
                                {
                                owner.shutdown().toCompletableFuture().join();
                                return null;
                                }).run();
                            }
                        catch (Throwable error)
                            {
                            Logger.err("Coherence shutdown retained storage after failure", error);
                            // do not release a JVM hook after unsuccessful drain
                            owner.f_owner.whenClosed().handle((value, failure) -> null).join();
                            }
                        }
                    for (CoherenceLifecycle owner : owners)
                        owner.f_owner.whenClosed().handle((value, failure) -> null).join();
                    try { Coherence.closeAll(); }
                    catch (Throwable error) { Logger.err("Coherence shutdown cleanup failed", error); }
                    s_jvmShutdown.complete(null);
                    }, "CoherenceJvmShutdown");
                worker.setDaemon(true);
                worker.start();
                }
            completion = s_jvmShutdown;
            }
        completion.join();
        return true;
        }

    private final Coherence f_owner;
    private final Runnable f_close;
    private final Runnable f_cleanup;
    private volatile MemberDrain f_drain;
    private final Optional<Duration> f_timeout;
    private volatile boolean f_startRequested;
    private Subject f_subject;
    private ClassLoader f_loader;
    private CompletableFuture<Void> f_pending;

    /** @return whether the caller is executing lifecycle cleanup or its synchronous callbacks */
    public static boolean isShutdownThread()
        {
        return Thread.currentThread() == s_lifecycleThread;
        }

    private static volatile Thread s_lifecycleThread;
    private static final Object LOCK = new Object();
    private static final Map<Coherence, CoherenceLifecycle> INSTANCES = new LinkedHashMap<>();
    private static Thread s_hook;
    private static CompletableFuture<Void> s_jvmShutdown;
    private static CompletableFuture<Void> s_draining;
    private static CompletableFuture<Void> s_cleanup;
    private static Thread s_cleaner;
    private static boolean s_releasing;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task ->
        {
        Thread thread = new Thread(task, "CoherenceLifecycle");
        s_lifecycleThread = thread;
        thread.setDaemon(true);
        thread.setContextClassLoader(CoherenceLifecycle.class.getClassLoader());
        return thread;
        });
    }
