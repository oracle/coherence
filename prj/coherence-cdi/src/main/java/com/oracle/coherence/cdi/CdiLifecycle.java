/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.cdi;

import com.oracle.coherence.cdi.events.EventObserverSupport.EventHandler;
import com.oracle.coherence.common.base.Logger;

import com.tangosol.internal.net.CoherenceLifecycle;
import com.tangosol.net.Coherence;
import com.tangosol.net.CoherenceConfiguration;
import com.tangosol.net.SessionProvider;
import com.tangosol.net.events.NamedEventInterceptor;
import com.tangosol.net.security.DoAsAction;
import com.tangosol.net.security.SecurityHelper;

import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;

import java.security.PrivilegedAction;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Phaser;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.security.auth.Subject;

/**
 * Per-container ownership shared by the CDI extensions and the standalone launcher.
 * Only the launcher registers this bridge as a programmatic extension.
 *
 * @since 27.01
 */
public final class CdiLifecycle implements Extension
    {
    CdiLifecycle()
        {
        this(false);
        }

    /**
     * Create a launcher bridge.
     *
     * @param exclusive  whether the launcher controls provider shutdown
     */
    public CdiLifecycle(boolean exclusive)
        {
        f_exclusive = exclusive;
        }

    void attach(@Observes @Priority(1) AfterDeploymentValidation event, BeanManager manager)
        {
        m_standalone = true;
        manager.getExtension(CoherenceExtension.class).attach(this);
        }

    Coherence start(CoherenceConfiguration config)
        {
        Coherence member;
        synchronized (this)
            {
            if (f_stop.isDone() || m_instance != null)
                {
                throw new IllegalStateException("CDI member startup is no longer available");
                }
            m_managed = config.getDrainTimeout().isPresent();
            if (m_managed)
                {
                if (m_standalone && !f_exclusive)
                    {
                    throw new IllegalStateException("Standalone CDI drain requires a dedicated Weld SE launcher");
                    }
                if (config.isShutdownHookEnabled())
                    {
                    throw new IllegalStateException("A draining CDI member requires external shutdown ownership");
                    }
                m_subject = SecurityHelper.getCurrentSubject();
                m_loader = Thread.currentThread().getContextClassLoader();
                for (var interceptor : config.getInterceptors())
                    {
                    if (interceptor instanceof NamedEventInterceptor<?> named
                            && named.getInterceptor() instanceof EventHandler<?, ?> handler)
                        {
                        handler.setSynchronousDispatcher(this::dispatch);
                        }
                    }
                }
            m_instance = member = Coherence.clusterMember(config);
            }
        try
            {
            member.start().join();
            return member;
            }
        finally
            {
            // Core publishes a failed start only after retiring partial state.
            f_startFinished.complete(null);
            }
        }

    synchronized void resolved(Coherence instance)
        {
        if (m_instance == null)
            {
            // Client or custom producer. Do not take over a running member.
            m_instance = instance;
            f_startFinished.complete(null);
            }
        }

    Coherence instance()
        {
        return m_instance;
        }

    /** Signal the launcher without starting any work on the JVM hook thread. */
    public synchronized void requestStop()
        {
        f_stop.complete(null);
        }

    /** Wait for a signal or closure of this particular instance. */
    public void awaitStop()
        {
        Coherence instance = m_instance;
        if (instance == null) throw new IllegalStateException("CDI did not publish a Coherence instance");
        CompletableFuture.anyOf(f_stop, instance.whenClosed()).join();
        }

    /**
     * Finish a standalone stop, including deployment failure after the producer ran.
     *
     * @param container  the initialized container, or null if initialization failed
     */
    public void close(SeContainer container)
        {
        requestStop();
        if (m_managed && m_instance != null)
            {
            stopMember();
            }
        if (container == null)
            {
            if (!m_managed && m_instance != null) stopOrdinary();
            }
        else if (f_closing.compareAndSet(false, true))
            {
            container.close();
            }
        else
            {
            f_destroyed.join();
            }
        }

    void containerClosing()
        {
        f_closing.set(true);
        requestStop();
        if (m_managed && m_instance != null) stopMember();
        }

    void destroyed()
        {
        try
            {
            if (m_managed)
                {
                if (!f_stopped.isDone())
                    {
                    Logger.err("CDI destroyed its contexts before Coherence shutdown completed");
                    }
                }
            else if (m_instance != null)
                {
                stopOrdinary();
                }
            }
        finally
            {
            f_destroyed.complete(null);
            }
        }

    private void stopOrdinary()
        {
        if (f_stopping.compareAndSet(false, true))
            {
            m_instance.close();
            CoherenceLifecycle.releaseIfIdle(() ->
                {
                SessionProvider.get().close();
                Coherence.closeAll();
                });
            }
        }

    private void stopMember()
        {
        if (f_stopping.compareAndSet(false, true))
            {
            try
                {
                f_startFinished.join();
                if (m_standalone) shutdownLauncher();
                else CoherenceLifecycle.shutdownManaged(m_instance);
                // STARTED may still be running and may itself wait for STOPPED.
                // Seal admission after core shutdown and wait outside all lifecycle locks.
                int phase;
                synchronized (f_observers)
                    {
                    m_sealed = true;
                    phase = f_observers.arriveAndDeregister();
                    }
                f_observers.awaitAdvance(phase);
                if (m_standalone) CoherenceLifecycle.releaseIfIdle(() -> SessionProvider.get().close());
                f_stopped.complete(null);
                }
            catch (Throwable failure)
                {
                f_stopped.completeExceptionally(failure);
                }
            }
        f_stopped.join();
        }

    // Only the dedicated launcher acts on behalf of its startup identity.
    // Hosted stops and administrative commands keep their callers' credentials.
    private void shutdownLauncher()
        {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try
            {
            thread.setContextClassLoader(m_loader);
            new DoAsAction<>(m_subject, (PrivilegedAction<Void>) () ->
                {
                CoherenceLifecycle.shutdownManaged(m_instance);
                return null;
                }).run();
            }
        finally
            {
            thread.setContextClassLoader(previous);
            }
        }

    void dispatch(Runnable callback)
        {
        if (!m_managed)
            {
            callback.run();
            return;
            }
        synchronized (f_observers)
            {
            if (m_sealed) return;
            f_observers.register();
            }
        try { callback.run(); }
        finally { f_observers.arriveAndDeregister(); }
        }

    private final boolean f_exclusive;
    private Subject m_subject;
    private ClassLoader m_loader;
    private volatile Coherence m_instance;
    private volatile boolean m_managed;
    private volatile boolean m_standalone;
    private boolean m_sealed;
    private final Phaser f_observers = new Phaser(1);
    private final AtomicBoolean f_stopping = new AtomicBoolean();
    private final AtomicBoolean f_closing = new AtomicBoolean();
    private final CompletableFuture<Void> f_startFinished = new CompletableFuture<>();
    private final CompletableFuture<Void> f_stop = new CompletableFuture<>();
    private final CompletableFuture<Void> f_stopped = new CompletableFuture<>();
    private final CompletableFuture<Void> f_destroyed = new CompletableFuture<>();
    }
