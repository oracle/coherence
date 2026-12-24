/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.net;

import com.tangosol.internal.net.CoherenceLifecycle;
import com.tangosol.internal.net.DefaultDrainStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Shutdown ordering, retained failures, shared-member ownership and startup races.
 *
 * @author Aleks Seovic  2026.11.10
 * @since 27.01
 */
public class CoherenceLifecycleTest
    {
    @After
    public void cleanup()
        {
        entries.forEach(CoherenceLifecycle::closed);
        }

    @Test
    public void shouldApplyExternalTimeoutOnlyToMembersAndBeforeRegistration()
        {
        String previous = System.getProperty(Coherence.PROP_DRAIN_TIMEOUT);
        try
            {
            var builder = CoherenceConfiguration.builder().named("external-policy");
            var ordinary = builder.buildForManagedServer();
            System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "bad");
            assertThrows(IllegalArgumentException.class, () -> Coherence.clusterMember(builder.build()));
            try (var client = Coherence.client(builder.build()))
                {
                assertTrue(client.getConfiguration().getDrainTimeout().isEmpty());
                }
            try (var unchanged = Coherence.clusterMember(ordinary))
                {
                assertTrue(unchanged.getConfiguration().getDrainTimeout().isEmpty());
                }
            System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "30s");
            try (var server = Coherence.clusterMember(builder.build()))
                {
                System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, "1s");
                assertEquals(Duration.ofSeconds(30), server.getConfiguration().getDrainTimeout().orElseThrow());
                assertTrue(server.getConfiguration().isShutdownHookEnabled());
                server.shutdownManaged();
                server.shutdownManaged();
                assertTrue(server.isClosed());
                }
            try (var explicit = Coherence.clusterMember(builder.withDrainOnShutdown(policy).build()))
                {
                assertEquals(policy, explicit.getConfiguration().getDrainTimeout().orElseThrow());
                }
            }
        finally
            {
            if (previous == null)
                {
                System.clearProperty(Coherence.PROP_DRAIN_TIMEOUT);
                }
            else
                {
                System.setProperty(Coherence.PROP_DRAIN_TIMEOUT, previous);
                }
            }
        }

    @Test
    public void shouldCloseWithoutStartingAnUnstartedInstance() throws Exception
        {
        var owner = owner("ordinary", null);
        var lifecycle = lifecycle(owner, null);
        lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(owner.isClosed());
        assertTrue(owner.whenClosed().isDone());
        verifyNoInteractions(member);
        }

    @Test
    public void shouldRejectStartupOnceShutdownHasClaimedAnUnstartedInstance() throws Exception
        {
        var owner = owner("late-start", null);
        var stopping = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var lifecycle = lifecycle(owner, () ->
            {
            stopping.countDown();
            release.join();
            });
        var shutdown = lifecycle.shutdown().toCompletableFuture();
        try
            {
            assertTrue(stopping.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, lifecycle::starting);
            }
        finally
            {
            release.complete(null);
            shutdown.get(5, TimeUnit.SECONDS);
            }
        verifyNoInteractions(member);
        }

    @Test
    public void shouldRetainStorageOnFailureAndResumeTheNextRequest() throws Exception
        {
        var owner = owner("retry", policy);
        var lifecycle = lifecycle(owner, null);
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var success = status(DrainStatus.State.DRAINED);
        var current = new AtomicReference<>(timeout);
        var stage = new AtomicReference<CompletableFuture<DrainStatus>>(CompletableFuture.failedFuture(new DrainException(timeout)));
        MemberDrain drain = mock(MemberDrain.class);
        when(drain.getStatus()).thenAnswer(ignored -> current.get());
        when(drain.whenDrained()).thenAnswer(ignored -> stage.get());
        when(member.drain(any())).thenReturn(drain);
        when(member.getCurrentDrain()).thenReturn(Optional.empty(), Optional.of(drain));
        when(drain.resume(any())).thenAnswer(ignored ->
            {
            current.set(success);
            stage.set(CompletableFuture.completedFuture(success));
            return stage.get();
            });
        var failed = lifecycle.shutdown().toCompletableFuture();
        var exception = assertThrows(CompletionException.class, failed::join);
        assertSame(timeout, ((DrainException) exception.getCause()).getStatus());
        assertFalse(owner.whenClosed().isDone());
        assertFalse(owner.isClosed());
        lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(owner.isClosed());
        assertTrue(owner.whenClosed().isDone());
        verify(member, times(1)).drain(any());
        verify(drain).resume(Duration.ofSeconds(10));
        }

    @Test
    public void shouldDrainOnceForCompatibleInstancesAndConcurrentRequests() throws Exception
        {
        var first = owner("first", policy);
        var second = owner("second", policy);
        var one = lifecycle(first, null);
        var two = lifecycle(second, null);
        one.starting();
        two.starting();
        var entered = new CountDownLatch(1);
        var gate = new CompletableFuture<DrainStatus>();
        var success = status(DrainStatus.State.DRAINED);
        MemberDrain drain = mock(MemberDrain.class);
        when(drain.whenDrained()).thenAnswer(ignored -> { entered.countDown(); return gate; });
        when(drain.getStatus()).thenReturn(success);
        when(member.drain(any())).thenReturn(drain);
        try
            {
            var shutdown = one.shutdown();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var concurrent = two.shutdown();
            assertFalse(first.whenClosed().isDone());
            assertFalse(second.whenClosed().isDone());
            gate.complete(success);
            shutdown.toCompletableFuture().get(5, TimeUnit.SECONDS);
            concurrent.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(first.isClosed());
            assertTrue(second.isClosed());
            verify(member, times(1)).drain(any());
            }
        finally { gate.complete(success); }
        }

    @Test
    public void shouldRejectConflictingPoliciesBeforeChangingStorage()
        {
        var first = owner("drain", policy);
        var second = owner("unrelated", null);
        var one = lifecycle(first, null);
        var two = lifecycle(second, null);
        one.starting();
        two.starting();
        var failure = assertThrows(CompletionException.class, () -> one.shutdown().toCompletableFuture().join());
        assertTrue(failure.getCause() instanceof IllegalStateException);
        assertFalse(first.isClosed());
        assertFalse(second.isClosed());
        verifyNoInteractions(member);
        }

    @Test
    public void shouldWaitForStartupBeforeClosing() throws Exception
        {
        var owner = owner("starting", null);
        var startup = new CompletableFuture<Coherence>();
        when(owner.whenStarted()).thenReturn(startup);
        var lifecycle = lifecycle(owner, null);
        lifecycle.starting();
        try
            {
            var shutdown = lifecycle.shutdown().toCompletableFuture();
            assertFalse(shutdown.isDone());
            assertFalse(owner.whenClosed().isDone());
            startup.complete(owner);
            shutdown.get(5, TimeUnit.SECONDS);
            assertTrue(owner.isClosed());
            }
        finally { startup.complete(owner); }
        }

    @Test
    public void shouldNotAllowClientFutureCancellationToWithdrawShutdown() throws Exception
        {
        var owner = owner("cancel-copy", policy);
        var lifecycle = lifecycle(owner, null);
        var gate = new CompletableFuture<DrainStatus>();
        var entered = new CountDownLatch(1);
        var success = status(DrainStatus.State.DRAINED);
        MemberDrain drain = mock(MemberDrain.class);
        when(drain.whenDrained()).thenAnswer(ignored -> { entered.countDown(); return gate; });
        when(drain.getStatus()).thenReturn(success);
        when(member.drain(any())).thenReturn(drain);
        try
            {
            var copy = lifecycle.shutdown().toCompletableFuture();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            copy.cancel(true);
            gate.complete(success);
            lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
            verify(drain, never()).cancel();
            }
        finally { gate.complete(success); }
        }

    @Test
    public void shouldNotCloseActivePeersWhenClosingAnUnstartedInstance() throws Exception
        {
        var active = owner("active", policy);
        var activeLifecycle = lifecycle(active, null);
        activeLifecycle.starting();
        var unused = owner("unused", policy);
        when(unused.isStarted()).thenReturn(false);
        var unusedLifecycle = lifecycle(unused, null);
        unusedLifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(unused.isClosed());
        assertFalse(active.isClosed());
        verifyNoInteractions(member);
        }

    @Test
    public void shouldPreserveTheCallersContextClassLoader() throws Exception
        {
        var owner = owner("context", null);
        var observed = new AtomicReference<ClassLoader>();
        var lifecycle = lifecycle(owner, () -> observed.set(Thread.currentThread().getContextClassLoader()));
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        var custom = new ClassLoader(original) { };
        try
            {
            thread.setContextClassLoader(custom);
            lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertSame(custom, observed.get());
            }
        finally { thread.setContextClassLoader(original); }
        }

    @Test
    public void shouldResumeTheSharedOperationFromAnotherParticipatingInstance() throws Exception
        {
        var first = owner("first-retry", policy);
        var second = owner("second-retry", policy);
        var one = lifecycle(first, null);
        var two = lifecycle(second, null);
        one.starting();
        two.starting();
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var success = status(DrainStatus.State.DRAINED);
        var current = new AtomicReference<>(timeout);
        var completion = new AtomicReference<CompletableFuture<DrainStatus>>(
                CompletableFuture.failedFuture(new DrainException(timeout)));
        MemberDrain drain = mock(MemberDrain.class);
        when(member.drain(any())).thenReturn(drain);
        when(drain.getStatus()).thenAnswer(ignored -> current.get());
        when(drain.whenDrained()).thenAnswer(ignored -> completion.get());
        when(member.getCurrentDrain()).thenReturn(Optional.empty(), Optional.of(drain));
        when(drain.resume(any())).thenAnswer(ignored ->
            {
            current.set(success);
            completion.set(CompletableFuture.completedFuture(success));
            return completion.get();
            });
        assertThrows(CompletionException.class, () -> one.shutdown().toCompletableFuture().join());
        two.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
        verify(member, times(1)).drain(any());
        verify(drain).resume(Duration.ofSeconds(10));
        assertTrue(first.isClosed());
        assertTrue(second.isClosed());
        }

    @Test
    public void shouldRejectBlockingCloseFromLifecycleCallbacksInsteadOfDeadlocking()
        {
        var target = Coherence.clusterMember(CoherenceConfiguration.builder().named("callback-target").build());
        var observed = new AtomicReference<IllegalStateException>();
        var listener = new Coherence.LifecycleListener()
            {
            @Override
            public void onEvent(com.tangosol.net.events.CoherenceLifecycleEvent event)
                {
                if (event.getType() == com.tangosol.net.events.CoherenceLifecycleEvent.Type.STOPPING)
                    {
                    assertThrows(IllegalStateException.class, target::close);
                    observed.set(assertThrows(IllegalStateException.class, target::shutdownManaged));
                    }
                }
            };
        var source = Coherence.clusterMember(CoherenceConfiguration.builder().named("callback-source")
                .withEventInterceptor(listener).build());
        try
            {
            source.close();
            assertNotNull(observed.get());
            assertFalse(target.isClosed());
            }
        finally
            {
            source.close();
            target.close();
            }
        }

    @Test
    public void shouldRediscoverRetainedIntentAfterAConflictingAdministrativeResume() throws Exception
        {
        var owner = owner("administrative-resume", policy);
        var lifecycle = lifecycle(owner, null);
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var success = status(DrainStatus.State.DRAINED);
        var current = new AtomicReference<>(timeout);
        MemberDrain retained = mock(MemberDrain.class);
        when(member.getCurrentDrain()).thenReturn(Optional.of(retained));
        when(retained.getStatus()).thenAnswer(ignored -> current.get());
        when(retained.whenDrained()).thenReturn(CompletableFuture.completedFuture(success));
        when(retained.resume(any())).thenThrow(new IllegalStateException("Administrative resume already pending"));
        assertThrows(CompletionException.class, () -> lifecycle.shutdown().toCompletableFuture().join());
        assertFalse(owner.isClosed());
        current.set(success);
        lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(owner.isClosed());
        verify(member, never()).drain(any());
        }

    @Test
    public void shouldKeepTheRunBoundaryAliveUntilOwnedCleanupFinishes() throws Exception
        {
        var owner = owner("run-boundary", null);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var lifecycle = lifecycle(owner, () ->
            {
            owner.whenClosed().complete(null);
            entered.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Missing cleanup release"); }
            catch (InterruptedException error) { throw new RuntimeException(error); }
            });
        var shutdown = lifecycle.shutdown();
        var waiter = new java.util.concurrent.FutureTask<Void>(() -> { lifecycle.awaitShutdown(); return null; });
        try
            {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(owner.whenClosed().isDone());
            var thread = new Thread(waiter, "LifecycleWaitTest");
            thread.setDaemon(true);
            thread.start();
            assertThrows(java.util.concurrent.TimeoutException.class, () -> waiter.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            waiter.get(5, TimeUnit.SECONDS);
            shutdown.toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        finally { release.countDown(); }
        }

    @Test
    public void shouldPreserveTheCallersSubjectEvenWithoutClusterSecurity() throws Exception
        {
        var owner = owner("subject", null);
        var observed = new AtomicReference<javax.security.auth.Subject>();
        var lifecycle = lifecycle(owner, () -> observed.set(javax.security.auth.Subject.current()));
        var subject = new javax.security.auth.Subject();
        javax.security.auth.Subject.callAs(subject, lifecycle::shutdown).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertSame(subject, observed.get());
        }

    @Test
    public void shouldRemoveOnlyTheRegistrationOfTheClosingInstance()
        {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader first = new ClassLoader(original) {};
        ClassLoader second = new ClassLoader(original) {};
        var config = CoherenceConfiguration.builder().named("sibling-loader").build();
        var a = Coherence.clusterMemberBuilder(config).build(first);
        var b = Coherence.clusterMemberBuilder(config).build(second);
        try
            {
            thread.setContextClassLoader(second);
            a.close();
            assertFalse(Coherence.getInstances(first).contains(a));
            assertTrue(Coherence.getInstances(second).contains(b));
            assertFalse(b.isClosed());
            }
        finally
            {
            thread.setContextClassLoader(original);
            a.close();
            b.close();
            }
        }

    @Test
    public void shouldKeepStorageWhenCancellationWinsCommit()
        {
        var owner = owner("withdrawn", policy);
        var lifecycle = lifecycle(owner, null);
        var drain = mock(CoherenceLifecycle.ShutdownDrain.class);
        var ready = status(DrainStatus.State.DRAINED);
        var withdrawn = status(DrainStatus.State.CANCELLING);
        when(member.drain(any())).thenReturn(drain);
        when(drain.whenDrained()).thenReturn(CompletableFuture.completedFuture(ready));
        when(drain.getStatus()).thenReturn(ready);
        when(drain.commitShutdown()).thenThrow(new DrainException(withdrawn));
        var failure = assertThrows(CompletionException.class, () -> lifecycle.shutdown().toCompletableFuture().join());
        assertSame(withdrawn, ((DrainException) failure.getCause()).getStatus());
        assertFalse(owner.whenClosed().isDone());
        assertFalse(owner.isClosed());
        }

    @Test
    public void shouldJoinSharedCleanupAfterDeregistrationAndAllowTheNextGeneration() throws Exception
        {
        var owner = owner("cleanup", policy);
        var closed = new AtomicBoolean();
        when(owner.isClosed()).thenAnswer(ignored -> closed.get());
        var drain = mock(MemberDrain.class);
        var ready = status(DrainStatus.State.DRAINED);
        when(member.drain(any())).thenReturn(drain);
        when(drain.whenDrained()).thenReturn(CompletableFuture.completedFuture(ready));
        when(drain.getStatus()).thenReturn(ready);
        var entered = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var holder = new AtomicReference<CoherenceLifecycle>();
        var lifecycle = new CoherenceLifecycle(owner, () ->
            {
            closed.set(true);
            holder.get().closed();
            owner.whenClosed().complete(null);
            }, () ->
            {
            calls.incrementAndGet();
            CoherenceLifecycle.cleanup(calls::incrementAndGet);
            entered.countDown();
            release.join();
            });
        entries.add(lifecycle);
        holder.set(lifecycle);
        lifecycle.starting();
        try
            {
            var shutdown = lifecycle.shutdown().toCompletableFuture();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(owner.whenClosed().isDone());
            var concurrent = CompletableFuture.runAsync(() -> CoherenceLifecycle.cleanup(calls::incrementAndGet));
            var managed = CompletableFuture.runAsync(lifecycle::shutdownManaged);
            assertThrows(java.util.concurrent.TimeoutException.class, () -> concurrent.get(100, TimeUnit.MILLISECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> managed.get(100, TimeUnit.MILLISECONDS));
            var next = lifecycle(owner("next", null), null);
            assertThrows(IllegalStateException.class, next::starting);
            release.complete(null);
            CompletableFuture.allOf(concurrent, managed, shutdown).get(5, TimeUnit.SECONDS);
            CoherenceLifecycle.cleanup(calls::incrementAndGet);
            assertEquals(1, calls.get());
            next.starting();
            CoherenceLifecycle.releaseIfIdle(calls::incrementAndGet);
            assertEquals(1, calls.get());
            next.closed();
            CoherenceLifecycle.cleanup(calls::incrementAndGet);
            assertEquals(2, calls.get());
            }
        finally { release.complete(null); }
        }

    @Test
    public void shouldJoinAFailedAttemptUntilExplicitResume() throws Exception
        {
        var owner = owner("managed-recovery", policy);
        var lifecycle = lifecycle(owner, null);
        lifecycle.starting();
        var drain = mock(CoherenceLifecycle.ShutdownDrain.class);
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var ready = new DefaultDrainStatus(Map.of("id", timeout.getId().toString(), "attempt", 2,
                "state", "DRAINED", "readyToStop", true));
        var resumed = new CompletableFuture<DrainStatus>();
        var waiting = new CountDownLatch(2);
        when(member.drain(any())).thenReturn(drain);
        when(drain.getId()).thenReturn(timeout.getId());
        when(drain.whenDrained()).thenReturn(CompletableFuture.failedFuture(new DrainException(timeout)))
                .thenReturn(resumed);
        when(drain.whenReady()).thenAnswer(ignored -> { waiting.countDown(); return resumed; });
        when(drain.commitShutdown()).thenReturn(ready);

        var failed = lifecycle.shutdown().toCompletableFuture();
        assertThrows(CompletionException.class, failed::join);
        when(member.getCurrentDrain()).thenReturn(Optional.of(drain));
        var first = CompletableFuture.runAsync(lifecycle::shutdownManaged);
        var second = CompletableFuture.runAsync(lifecycle::shutdownManaged);
        try
            {
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            assertFalse(first.isDone());
            assertFalse(second.isDone());
            assertFalse(owner.isClosed());
            resumed.complete(ready);
            CompletableFuture.allOf(first, second).get(5, TimeUnit.SECONDS);
            assertTrue(owner.isClosed());
            assertTrue(failed.isCompletedExceptionally());
            verify(member, times(1)).drain(any());
            verify(drain, never()).resume(any());
            verify(drain, times(1)).commitShutdown();
            }
        finally
            {
            owner.whenClosed().complete(null);
            }
        }

    @Test
    public void shouldJoinRecoveryThatClosesBeforeTheManagedWaiterHandlesFailure() throws Exception
        {
        var owner = owner("fast-recovery", policy);
        var lifecycle = lifecycle(owner, null);
        lifecycle.starting();
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var ready = status(DrainStatus.State.DRAINED);
        var drain = mock(MemberDrain.class);
        var failed = new AtomicBoolean();
        var handling = new CountDownLatch(1);
        var recovered = new CountDownLatch(1);
        when(member.drain(any())).thenReturn(drain);
        when(drain.whenDrained()).thenAnswer(ignored ->
            {
            failed.set(true);
            return CompletableFuture.failedFuture(new DrainException(timeout));
            });
        when(drain.getStatus()).thenReturn(timeout, ready);
        when(drain.resume(policy)).thenReturn(CompletableFuture.completedFuture(ready));
        // let the explicit retry overtake the waiter as it checks for closure
        when(owner.isClosed()).thenAnswer(ignored ->
            {
            if (failed.compareAndSet(true, false))
                {
                handling.countDown();
                assertTrue(recovered.await(5, TimeUnit.SECONDS));
                }
            return owner.whenClosed().isDone();
            });
        var waiter = CompletableFuture.runAsync(lifecycle::shutdownManaged);
        try
            {
            assertTrue(handling.await(5, TimeUnit.SECONDS));
            when(member.getCurrentDrain()).thenReturn(Optional.of(drain));
            lifecycle.shutdown().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        finally
            {
            recovered.countDown();
            }
        waiter.get(5, TimeUnit.SECONDS);
        assertTrue(owner.isClosed());
        verify(drain).resume(policy);
        }

    @Test
    public void shouldNeverApplyAResumedCertificateToAnotherIncarnation() throws Exception
        {
        var owner = owner("replacement", policy);
        var lifecycle = lifecycle(owner, null);
        lifecycle.starting();
        var drain = mock(CoherenceLifecycle.ShutdownDrain.class);
        var timeout = status(DrainStatus.State.TIMED_OUT);
        var resumed = new CompletableFuture<DrainStatus>();
        var listening = new CountDownLatch(1);
        when(drain.getId()).thenReturn(timeout.getId());
        when(drain.whenDrained()).thenReturn(CompletableFuture.failedFuture(new DrainException(timeout)));
        when(drain.whenReady()).thenAnswer(ignored -> { listening.countDown(); return resumed; });
        when(member.drain(any())).thenReturn(drain);
        var waiter = CompletableFuture.runAsync(lifecycle::shutdownManaged);
        try
            {
            assertTrue(listening.await(5, TimeUnit.SECONDS));
            var replacement = mock(MemberDrain.class);
            var inspected = new CountDownLatch(1);
            when(member.getCurrentDrain()).thenAnswer(ignored -> { inspected.countDown(); return Optional.of(replacement); });
            resumed.complete(new DefaultDrainStatus(Map.of("id", timeout.getId().toString(), "attempt", 2,
                    "state", "DRAINED", "readyToStop", true)));
            assertTrue(inspected.await(5, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> waiter.get(100, TimeUnit.MILLISECONDS));
            verifyNoInteractions(replacement);
            verify(drain, never()).resume(any());
            assertFalse(owner.isClosed());
            }
        finally
            {
            owner.whenClosed().complete(null);
            waiter.handle((value, error) -> null).get(5, TimeUnit.SECONDS);
            }
        }

    @Test
    public void shouldRetainInvalidatedStorageUntilAnAuthorizedExplicitRetry()
        {
        var owner = owner("hosted", policy);
        var lifecycle = lifecycle(owner, null);
        var startup = new javax.security.auth.Subject();
        var caller = new javax.security.auth.Subject();
        javax.security.auth.Subject.callAs(startup, () -> { lifecycle.starting(); return null; });
        var observed = new AtomicReference<javax.security.auth.Subject>();
        var drain = mock(MemberDrain.class);
        var ready = status(DrainStatus.State.DRAINED);
        var invalid = new DefaultDrainStatus(Map.of("id", ready.getId().toString(), "state", "DRAINED",
                "attempt", 1, "readyToStop", false));
        when(member.drain(any())).thenAnswer(ignored ->
            {
            observed.set(javax.security.auth.Subject.current());
            return drain;
            });
        when(drain.whenDrained()).thenReturn(CompletableFuture.completedFuture(ready));
        when(drain.getStatus()).thenReturn(invalid);
        var failure = assertThrows(CompletionException.class, () ->
                lifecycle.shutdown().toCompletableFuture().join());
        assertSame(invalid, ((DrainException) failure.getCause()).getStatus());
        assertFalse(owner.isClosed());
        when(drain.getStatus()).thenReturn(ready);
        // A fresh explicit request authorizes the retry under its own identity.
        javax.security.auth.Subject.callAs(caller, () ->
            {
            lifecycle.shutdown().toCompletableFuture().join();
            return null;
            });
        assertSame(caller, observed.get());
        assertTrue(owner.isClosed());
        }

    @Test
    public void shouldRunHostedShutdownAsTheCallingSubject()
        {
        var owner = owner("hosted-subject", policy);
        var lifecycle = lifecycle(owner, null);
        var startup = new javax.security.auth.Subject();
        var caller = new javax.security.auth.Subject();
        javax.security.auth.Subject.callAs(startup, () -> { lifecycle.starting(); return null; });
        var observed = new AtomicReference<javax.security.auth.Subject>();
        var ready = status(DrainStatus.State.DRAINED);
        var drain = mock(MemberDrain.class);
        when(member.drain(any())).thenAnswer(ignored ->
            {
            observed.set(javax.security.auth.Subject.current());
            return drain;
            });
        when(drain.whenDrained()).thenReturn(CompletableFuture.completedFuture(ready));
        when(drain.getStatus()).thenReturn(ready);
        javax.security.auth.Subject.callAs(caller, () ->
            {
            lifecycle.shutdownManaged();
            return null;
            });
        assertSame(caller, observed.get());
        assertTrue(owner.isClosed());
        }

    private Coherence owner(String name, Duration shutdown)
        {
        Coherence owner = mock(Coherence.class);
        var builder = CoherenceConfiguration.builder().withShutdownHook(false);
        if (shutdown != null)
            {
            builder.withDrainOnShutdown(shutdown);
            }
        when(owner.getConfiguration()).thenReturn(builder.build());
        when(owner.getName()).thenReturn(name);
        when(owner.getMode()).thenReturn(Coherence.Mode.ClusterMember);
        when(owner.getCluster()).thenReturn(cluster);
        when(cluster.getLocalMember()).thenReturn(member);
        when(owner.isStarted()).thenReturn(shutdown != null);
        when(owner.whenStarted()).thenReturn(CompletableFuture.completedFuture(owner));
        when(owner.whenClosed()).thenReturn(new CompletableFuture<>());
        return owner;
        }

    private CoherenceLifecycle lifecycle(Coherence owner, Runnable beforeClose)
        {
        var closed = new AtomicBoolean();
        when(owner.isClosed()).thenAnswer(ignored -> closed.get());
        var holder = new AtomicReference<CoherenceLifecycle>();
        var lifecycle = new CoherenceLifecycle(owner, () ->
            {
            if (beforeClose != null) beforeClose.run();
            closed.set(true);
            holder.get().closed();
            owner.whenClosed().complete(null);
            });
        holder.set(lifecycle);
        entries.add(lifecycle);
        return lifecycle;
        }

    private DrainStatus status(DrainStatus.State state)
        {
        return new DefaultDrainStatus(Map.of("id", UUID.randomUUID().toString(), "targetUid", "local",
                "state", state.name(), "attempt", 1, "readyToStop", state == DrainStatus.State.DRAINED));
        }

    private final Cluster cluster = mock(Cluster.class);
    private final LocalMember member = mock(LocalMember.class);
    private final Duration policy = Duration.ofSeconds(10);
    private final List<CoherenceLifecycle> entries = new ArrayList<>();
    }
