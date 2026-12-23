/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.internal.net.DrainOptions;
import com.tangosol.net.DrainException;
import com.tangosol.net.DrainStatus;

import org.junit.Test;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Admission, attempt deadlines and overlapping asynchronous controls.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainRejectedAdmissionTest
    {
    @Test
    public void shouldStopAdmissionRetriesAfterDefinitiveRejection() throws Exception
        {
        ClusterService service = service();
        Member member = service.getThisMember();
        when(service.poll(any(ClusterService.DrainRequest.class), eq(10000L))).thenAnswer(invocation ->
            {
            var request = ((ClusterService.DrainRequest) invocation.getArgument(0)).getPayload();
            return Map.of(member.getUid32().toString(), "cancel".equals(request.get("action"))
                    ? Map.of("id", request.get("id"), "targetUid", request.get("targetUid"), "state", "CANCELLED", "attempt", 1, "readyToStop", false)
                    : Map.of("error", "CONFLICT", "message", "another member is draining"));
            });
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var options = DrainOptions.of(Duration.ofMinutes(1));
            var drain = coordinator.drain(options);
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> drain.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(DrainStatus.State.FAILED, ((com.tangosol.net.DrainException) failure.getCause()).getStatus().getState());
            assertSame(drain, coordinator.drain(options));
            assertNull(coordinator.getCurrentDrain());
            assertTrue(drain.getStatus().isAttemptComplete());
            assertFalse(drain.getStatus().canResume());
            assertFalse(drain.getStatus().canCancel());
            assertEquals("CONFLICT", drain.getStatus().getBlockers().get(0).code());
            Thread.sleep(1100);
            verify(service, times(1)).poll(any(ClusterService.DrainRequest.class), eq(10000L));
            assertThrows(IllegalStateException.class, () -> drain.resume(Duration.ofSeconds(1)));
            assertEquals(DrainStatus.State.CANCELLED, drain.cancel().toCompletableFuture().get(5, TimeUnit.SECONDS).getState());
            }
        }

    @Test
    public void shouldKeepAdmittedOperationVisibleDuringACompetingStart() throws Exception
        {
        ClusterService service = service();
        var pending = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(service.getTimestamp()).thenAnswer(ignored -> System.currentTimeMillis());
        var firstId = new java.util.concurrent.atomic.AtomicReference<Object>();
        when(service.poll(any(ClusterService.DrainRequest.class), anyLong())).thenAnswer(invocation ->
            {
            var request = ((ClusterService.DrainRequest) invocation.getArgument(0)).getPayload();
            firstId.compareAndSet(null, request.get("id"));
            if (firstId.get().equals(request.get("id")))
                {
                return reply(request, "TIMED_OUT");
                }
            pending.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return Map.of(request.get("targetUid"), Map.of("error", "CONFLICT", "message", "already draining"));
            });
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var retained = coordinator.drain(DrainOptions.of(Duration.ofMinutes(1)));
            assertThrows(ExecutionException.class, () -> retained.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS));
            var other = coordinator.drain(DrainOptions.of(Duration.ofSeconds(30)));
            assertTrue(pending.await(5, TimeUnit.SECONDS));
            assertSame(retained, coordinator.getCurrentDrain());
            release.countDown();
            assertThrows(ExecutionException.class, () -> other.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertSame(retained, coordinator.getCurrentDrain());
            }
        finally
            {
            release.countDown();
            }
        }

    @Test
    public void shouldNotSendAnUnknownMessageToLegacySenior() throws Exception
        {
        ClusterService service = service();
        service.getServiceMemberSet().ensureMemberConfigMap(1).remove(MemberDrainCoordinator.CAPABILITY);
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var drain = coordinator.drain(DrainOptions.of(Duration.ofMinutes(1)));
            var failure = assertThrows(ExecutionException.class,
                    () -> drain.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS));
            DrainStatus status = ((DrainException) failure.getCause()).getStatus();
            assertEquals(DrainStatus.State.FAILED, status.getState());
            assertTrue(status.toString().contains("UNSUPPORTED_MEMBER"));
            verify(service, never()).instantiateMessage("DrainRequest");
            }
        }

    @Test
    public void shouldNotLetResumeReplacePendingCancellation() throws Exception
        {
        ClusterService service = service();
        CountDownLatch cancelling = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(service.poll(any(ClusterService.DrainRequest.class), anyLong())).thenAnswer(invocation ->
            {
            var request = ((ClusterService.DrainRequest) invocation.getArgument(0)).getPayload();
            if ("cancel".equals(request.get("action")))
                {
                cancelling.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return reply(request, "CANCELLED");
                }
            return reply(request, "TIMED_OUT");
            });
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var drain = coordinator.drain(DrainOptions.of(Duration.ofMinutes(1)));
            assertThrows(ExecutionException.class, () -> drain.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS));
            var cancelled = drain.cancel().toCompletableFuture();
            assertTrue(cancelling.await(5, TimeUnit.SECONDS));
            assertFalse(drain.getStatus().canResume());
            assertFalse(drain.getStatus().canCancel());
            assertThrows(IllegalStateException.class, () -> drain.resume(Duration.ofMinutes(1)));
            release.countDown();
            assertEquals(DrainStatus.State.CANCELLED, cancelled.get(5, TimeUnit.SECONDS).getState());
            }
        finally
            {
            release.countDown();
            }
        }

    @Test
    public void shouldInvalidateReadinessBeforeAnOlderStatusPollReturns() throws Exception
        {
        ClusterService service = service();
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch cancelling = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(service.poll(any(ClusterService.DrainRequest.class), anyLong())).thenAnswer(invocation ->
            {
            var request = ((ClusterService.DrainRequest) invocation.getArgument(0)).getPayload();
            if ("status".equals(request.get("action")))
                {
                reading.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                }
            if ("cancel".equals(request.get("action")))
                {
                cancelling.countDown();
                assertTrue(finish.await(5, TimeUnit.SECONDS));
                return reply(request, "CANCELLED");
                }
            return reply(request, "DRAINED");
            });
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var drain = coordinator.drain(DrainOptions.of(Duration.ofMinutes(1)));
            assertTrue(drain.whenDrained().toCompletableFuture().get(5, TimeUnit.SECONDS).isReadyToStop());
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            var cancelled = drain.cancel().toCompletableFuture();
            assertFalse(drain.getStatus().isReadyToStop());
            release.countDown();
            assertTrue(cancelling.await(5, TimeUnit.SECONDS));
            assertFalse(drain.getStatus().canResume());
            assertFalse(drain.getStatus().canCancel());
            assertEquals(DrainStatus.State.CANCELLING, drain.getStatus().getState());
            assertFalse(drain.getStatus().isReadyToStop());
            finish.countDown();
            assertEquals(DrainStatus.State.CANCELLED, cancelled.get(5, TimeUnit.SECONDS).getState());
            }
        finally
            {
            release.countDown();
            finish.countDown();
            }
        }

    @Test
    public void shouldExpireAttemptEvenWhenPollIsBlocked() throws Exception
        {
        ClusterService service = service();
        CountDownLatch polling = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(service.poll(any(ClusterService.DrainRequest.class), anyLong())).thenAnswer(invocation ->
            {
            var request = ((ClusterService.DrainRequest) invocation.getArgument(0)).getPayload();
            if (polling.getCount() > 0)
                {
                polling.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return reply(request, "BLOCKED");
                }
            if ("start".equals(request.get("action")))
                {
                assertEquals(250L, request.get("timeoutMillis"));
                assertEquals(250L, request.get("deadlineMillis"));
                return reply(request, "TIMED_OUT");
                }
            assertEquals("resume", request.get("action"));
            return reply(request, "DRAINED", 2);
            });
        try (var coordinator = new MemberDrainCoordinator(service))
            {
            var drain = coordinator.drain(DrainOptions.of(Duration.ofMillis(250)));
            assertTrue(polling.await(2, TimeUnit.SECONDS));
            var timeout = assertThrows(ExecutionException.class,
                    () -> drain.whenDrained().toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertEquals(DrainStatus.State.TIMED_OUT, ((DrainException) timeout.getCause()).getStatus().getState());
            assertEquals(DrainStatus.State.TIMED_OUT, drain.getStatus().getState());
            assertTrue(drain.getStatus().isAttemptComplete());
            assertTrue(drain.getStatus().canResume());
            var resumed = drain.resume(Duration.ofSeconds(10)).toCompletableFuture();
            var pending = drain.getStatus();
            assertEquals(DrainStatus.State.PENDING, pending.getState());
            assertEquals(2, pending.getAttempt());
            assertEquals(Duration.ofSeconds(10), pending.getRemainingTime());
            assertTrue(pending.getBlockers().isEmpty());
            assertFalse(pending.isAttemptComplete());
            assertFalse(pending.canResume());
            assertTrue(pending.canCancel());
            release.countDown();
            assertEquals(2, resumed.get(5, TimeUnit.SECONDS).getAttempt());
            assertTrue(drain.getStatus().isReadyToStop());
            }
        finally
            {
            release.countDown();
            }
        }

    private static Map<?, ?> reply(Map<?, ?> request, String state)
        {
        return reply(request, state, 1);
        }

    private static Map<?, ?> reply(Map<?, ?> request, String state, int attempt)
        {
        Object uid = request.get("targetUid");
        return Map.of(uid, Map.of("id", request.get("id"), "targetUid", uid, "state", state, "attempt", attempt,
                "readyToStop", "DRAINED".equals(state), "membership", "[" + uid + "]"));
        }

    private static ClusterService service()
        {
        ClusterService service = mock(ClusterService.class);
        Member member = new TestMember();
        ServiceMemberSet members = new ServiceMemberSet();
        members.add(member);
        members.setServiceJoined(1);
        members.ensureMemberConfigMap(1).put(MemberDrainCoordinator.CAPABILITY, 1);
        when(service.getThisMember()).thenReturn(member);
        when(service.getServiceMemberSet()).thenReturn(members);
        when(service.getClusterOldestMember()).thenReturn(member);
        when(service.isRunning()).thenReturn(true);
        when(service.instantiateMessage("DrainRequest")).thenAnswer(ignored -> new ClusterService.DrainRequest());
        return service;
        }

    private static class TestMember extends Member
        {
        TestMember()
            {
            setId(1);
            setUid32(new com.tangosol.util.UUID());
            }
        }
    }
