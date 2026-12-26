/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util;

import com.oracle.coherence.common.base.Logger;

import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.MemberSet;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ClusterService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;

import com.tangosol.internal.net.CoherenceLifecycle.ShutdownDrain;
import com.tangosol.internal.net.DefaultDrainStatus;
import com.tangosol.internal.net.DrainOptions;
import com.tangosol.net.DrainStatus;
import com.tangosol.net.DrainStatus.State;
import com.tangosol.net.MemberDrain;
import com.tangosol.net.partition.Ownership;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * ClusterService's replicated, incarnation-fenced member drain control plane.
 * All wire values are version-one maps of platform scalar/container types.
 * Senior commands run serially off the service thread; replica installation
 * and ownership observations run on their respective service threads.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class MemberDrainCoordinator
        implements AutoCloseable
    {
    public MemberDrainCoordinator(ClusterService service)
        {
        f_service = service;
        f_commands = Executors.newSingleThreadExecutor(task -> daemon(task, "MemberDrainCommands"));
        f_monitor = Executors.newSingleThreadScheduledExecutor(task -> daemon(task, "MemberDrainMonitor"));
        f_deadlines = new ScheduledThreadPoolExecutor(1, task -> daemon(task, "MemberDrainDeadline"));
        f_deadlines.setRemoveOnCancelPolicy(true);
        }

    public static final String CAPABILITY = "coherence.member-drain.version";
    public static final String VERSION_SUFFIX = " [member-drain=1]";
    public static final String REGISTRY = "coherence.member-drain.registry";

    /** Whether a control handle still identifies the running local incarnation. */
    public boolean isLocalMember(Member member)
        {
        return f_service.isRunning() && f_service.getThisMember() == member;
        }

    public MemberDrain drain(DrainOptions options)
        {
        Objects.requireNonNull(options, "options");
        checkPermission("destroy");
        UUID id = options.getRequestId();
        Handle handle = f_handles.compute(id, (key, existing) ->
            {
            if (existing != null && existing.f_timeout != options.getTimeout().toMillis())
                {
                throw new IllegalArgumentException("Conflicting drain options for " + id);
                }
            if (existing != null)
                {
                return existing;
                }
            Handle created = new Handle(options);
            f_operations.put(created.getId(), created);
            return created;
            });
        handle.start();
        return handle;
        }

    private void checkPermission(String action)
        {
        com.tangosol.net.security.SecurityHelper.checkPermission(
                () -> new com.tangosol.net.security.LocalPermission("Member.drain"));
        com.tangosol.coherence.component.net.Security.checkPermission(f_service.getCluster(), "*", null, action);
        }

    public MemberDrain getDrain(UUID id)
        {
        return f_operations.get(Objects.requireNonNull(id, "id"));
        }

    /** @return this local incarnation's retained handle, excluding rejected requests */
    public MemberDrain getCurrentDrain()
        {
        String localUid = uid(f_service.getThisMember());
        return f_operations.values().stream()
                .filter(handle -> localUid.equals(handle.m_status.asMap().get("targetUid")) && !handle.m_rejected
                        && handle.m_status.getState() != State.CANCELLED && handle.m_status.getState() != State.TARGET_LEFT)
                // A second start can be pending while admission rejects it as a conflict.
                .max(java.util.Comparator.comparing((Handle handle) -> handle.m_admitted)
                        .thenComparingLong(handle -> handle.f_created)).orElse(null);
        }

    /**
     * Return the most recent replicated records, including welcome state.
     * Never erase a newer local installation with an older config publication.
     */
    public Map<String, Map<String, Object>> records()
        {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>(m_records);
        if (f_service.getServiceMemberSet() != null)
            {
            for (Object object : f_service.getServiceMemberSet())
                {
                Member member = (Member) object;
                Map config = f_service.getServiceMemberSet().getMemberConfigMap(member.getId());
                Object published = config == null ? null : config.get(REGISTRY);
                if (published instanceof Map)
                    {
                    merge(result, (Map) published);
                    }
                }
            }
        return result;
        }

    public boolean hasRetainedIntent()
        {
        Set<String> live = liveUids();
        return records().values().stream().anyMatch(record -> retained(record) && live.contains(record.get("targetUid")));
        }

    public Set<String> excludedUids()
        {
        Set<String> excluded = new HashSet<>();
        records().values().stream().filter(MemberDrainCoordinator::retained)
                .forEach(record -> excluded.add((String) record.get("targetUid")));
        return excluded;
        }

    /** Called while holding this monitor, atomically with service registration. */
    public void checkServiceStart(Grid service)
        {
        boolean storage = service instanceof PartitionedService && ((PartitionedService) service).isOwnershipEnabled()
                || "ReplicatedCache".equals(service.getServiceType()) || "OptimisticCache".equals(service.getServiceType());
        if (storage && excludedUids().contains(uid(f_service.getThisMember())))
            {
            throw new IllegalStateException("Member is draining; cannot start storage service " + service.getServiceName());
            }
        }

    /** Whether a service may advance planned evacuation (recovery is separate). */
    public boolean isEvacuationAllowed(String serviceName)
        {
        for (Map<String, Object> record : records().values())
            {
            if (retained(record) && (!Boolean.TRUE.equals(record.get("admissionComplete"))
                    || policies(record).containsKey(serviceName)))
                {
                if (!Boolean.TRUE.equals(record.get("admissionComplete"))
                        || !membership().equals(record.get("membership")))
                    {
                    return false;
                    }
                State state = state(record);
                if (state != State.DRAINED && (state != State.DRAINING
                        || f_service.getTimestamp() >= ((Number) record.get("deadlineMillis")).longValue()))
                    {
                    return false;
                    }
                }
            }
        return true;
        }

    public int requiredStrength(String serviceName)
        {
        int strength = PartitionedService.BACKUP_STRENGTH_NODE;
        for (Map<String, Object> record : records().values())
            {
            Map policy = policies(record).get(serviceName);
            if (retained(record) && policy != null)
                {
                strength = Math.max(strength, number(policy, "strength"));
                }
            }
        return strength;
        }

    /** Receive on the ClusterService thread; never block that thread on a poll. */
    public void receive(ClusterService.DrainRequest request)
        {
        Map<String, Object> payload = request.getPayload();
        String phase = (String) payload.get("phase");
        if ("command".equals(phase))
            {
            if (!isSenior() || !uid(request.getFromMember()).equals(payload.get("targetUid")))
                {
                reply(request, error("STALE_AUTHORITY", "Retry against the current cluster senior"));
                return;
                }
            f_commands.execute(() ->
                {
                try
                    {
                    reply(request, command(payload));
                    }
                catch (Exception e)
                    {
                    reply(request, error("RECONCILING", e.toString()));
                    }
                });
            return;
            }

        if (!validAuthority(request, payload))
            {
            reply(request, error("STALE_AUTHORITY", "Authority or membership epoch changed"));
            return;
            }
        if ("read".equals(phase))
            {
            reply(request, Map.of("records", records(), "applied", m_records));
            }
        else if ("install".equals(phase))
            {
            String previousPlacement = placementVersion(m_records);
            Map<String, Map<String, Object>> installed = new LinkedHashMap<>(records());
            merge(installed, (Map) payload.get("records"));
            synchronized (this)
                {
                m_records = Collections.unmodifiableMap(installed);
                // each replica publishes its copy in the existing ClusterService welcome metadata
                f_service.getThisMemberConfigMap().put(REGISTRY, new LinkedHashMap<>(installed));
                }
            boolean placementChanged = !Objects.equals(previousPlacement, placementVersion(installed));
            // acknowledge on service threads; clear advice only when eligibility/attempt state changes
            List<CompletableFuture<?>> barriers = new ArrayList<>();
            for (Grid service : localServices())
                {
                barriers.add(onService(service, () ->
                {
                if (placementChanged && service instanceof PartitionedService
                        && ((PartitionedService) service).isOwnershipEnabled())
                    {
                    PartitionedService partitioned = (PartitionedService) service;
                    partitioned.getDistributionStrategy().clearAdvice(partitioned.instantiatePartitionSet(true));
                    partitioned.getDistributionStrategy().scheduleImmediate();
                    }
                return null;
                }));
                }
            CompletableFuture.allOf(barriers.toArray(new CompletableFuture[0]))
                .whenComplete((ignored, failure) -> reply(request, failure == null
                        ? Map.of("installed", true) : error("SERVICE_BARRIER", failure.toString())));
            }
        else if ("sample".equals(phase))
            {
            List<CompletableFuture<Map<String, Object>>> samples = new ArrayList<>();
            for (Grid service : localServices())
                {
                if (service instanceof PartitionedService && ((PartitionedService) service).isOwnershipEnabled())
                    {
                    // the initial inventory can reject unsupported services, but cannot
                    // authorize movement or completion. Install the fence before waiting
                    // on customer event handlers, then require the full admission barrier.
                    var observation = onService(service, () -> sample((PartitionedService) service));
                    samples.add(Boolean.TRUE.equals(payload.get("inventory")) ? observation
                            : observation.thenCompose(sample ->
                                {
                                CompletableFuture<Map<String, Object>> dispatched = new CompletableFuture<>();
                                service.ensureEventDispatcher().getQueue().add((Runnable) () -> dispatched.complete(sample));
                                return dispatched;
                                }));
                    }
                else if ("ReplicatedCache".equals(service.getServiceType()) || "OptimisticCache".equals(service.getServiceType()))
                    {
                    samples.add(CompletableFuture.completedFuture(Map.of("name", service.getServiceName(),
                            "unsupported", "Service type " + service.getServiceType())));
                    }
                }
            CompletableFuture.allOf(samples.toArray(new CompletableFuture[0])).whenComplete((ignored, failure) ->
                reply(request, failure == null
                        ? Map.of("services", samples.stream().map(CompletableFuture::join).toList())
                        : error("SERVICE_BARRIER", failure.toString())));
            }
        else
            {
            reply(request, error("PROTOCOL", "Unknown drain phase"));
            }
        }

    private Map<String, Object> command(Map<String, Object> request)
        {
        String epoch = membership();
        String authority = uid(f_service.getClusterOldestMember());
        if (!isSenior())
            {
            return error("STALE_AUTHORITY", "Senior changed");
            }
        Map<String, Map<String, Object>> registry = new LinkedHashMap<>(records());
        Map<String, Map> replicas;
        try
            {
            replicas = round("read", Map.of(), epoch, authority);
            }
        catch (UnsupportedOperationException e)
            {
            return error("UNSUPPORTED_MEMBER", e.getMessage());
            }
        for (Map response : replicas.values())
            {
            merge(registry, (Map) response.get("records"));
            }
        Set<String> live = liveUids();
        for (Map<String, Object> old : new ArrayList<>(registry.values()))
            {
            if (retained(old) && !live.contains(old.get("targetUid")))
                {
                Map<String, Object> departed = revised(old, State.TARGET_LEFT);
                registry.put((String) old.get("id"), departed);
                }
            }

        boolean reconcile = replicas.values().stream().anyMatch(replica -> !registry.equals(replica.get("applied")));
        if (reconcile)
            {
            install(registry, epoch, authority);
            }
        Map<String, Map<String, Object>> baseline = new LinkedHashMap<>(registry);

        String id = (String) request.get("id");
        String action = (String) request.get("action");
        Map<String, Object> record = registry.get(id);
        for (Map<String, Object> previous : registry.values())
            {
            if (Objects.equals(previous.get("requestId"), request.get("requestId"))
                    && !Objects.equals(previous.get("id"), id))
                {
                return error(Objects.equals(previous.get("targetUid"), request.get("targetUid")) ? "CONFLICT" : "TARGET_MISMATCH",
                        "Retry identity already belongs to operation " + previous.get("id") + " on member " + previous.get("targetUid"));
                }
            }
        if (record != null && !Objects.equals(record.get("targetUid"), request.get("targetUid")))
            {
            return error("TARGET_MISMATCH", "Operation belongs to a different member incarnation");
            }
        if (record == null)
            {
            if ("cancel".equals(action))
                {
                // a tombstone fences delayed admission requests with the same identity
                Map<String, Object> cancelled = new LinkedHashMap<>();
                cancelled.put("id", id);
                cancelled.put("requestId", request.get("requestId"));
                cancelled.put("targetUid", request.get("targetUid"));
                cancelled.put("state", State.CANCELLED.name());
                cancelled.put("attempt", request.get("expectedAttempt"));
                cancelled.put("revision", 1L);
                cancelled.put("timeoutMillis", request.get("timeoutMillis"));
                cancelled.put("readyToStop", false);
                cancelled.put("policies", Map.of());
                registry.put(id, cancelled);
                install(registry, epoch, authority);
                return cancelled;
                }
            if (!"start".equals(action))
                {
                return error("NOT_FOUND", "Unknown drain operation " + id);
                }
            for (Map<String, Object> existing : registry.values())
                {
                if (retained(existing) && (state(existing) != State.DRAINED
                        || Objects.equals(existing.get("targetUid"), request.get("targetUid"))))
                    {
                    return error("CONFLICT", "Retained operation " + existing.get("id") + " must complete or be cancelled first");
                    }
                }
            Map<String, Map> observations = round("sample", Map.of("inventory", true), epoch, authority);
            Map<String, Object> policy = new LinkedHashMap<>();
            for (Map<String, Object> service : services(observations.get(request.get("targetUid"))))
                {
                if (service.containsKey("unsupported"))
                    {
                    return error("UNSUPPORTED_SERVICE", service.get("name") + ": " + service.get("unsupported"));
                    }
                policy.put((String) service.get("name"), Map.of("backups", service.get("backups"),
                        "strength", Math.max(PartitionedService.BACKUP_STRENGTH_NODE, number(service, "strength")),
                        "incarnation", service.get("incarnation")));
                }
            record = new LinkedHashMap<>();
            record.put("id", id);
            record.put("requestId", request.get("requestId"));
            record.put("targetUid", request.get("targetUid"));
            record.put("clusterUid", registry.values().stream().map(value -> value.get("clusterUid"))
                    .filter(Objects::nonNull).findFirst().orElse(uid(f_service.getServiceMemberSet().getOldestMember())));
            record.put("attempt", 1);
            record.put("revision", 1L);
            record.put("timeoutMillis", request.get("timeoutMillis"));
            record.put("createdMillis", request.get("createdMillis"));
            record.put("attemptStartedMillis", request.get("createdMillis"));
            record.put("deadlineMillis", request.get("deadlineMillis"));
            record.put("state", State.PENDING.name());
            record.put("policies", policy);
            record.put("readyToStop", false);
            registry.put(id, record);
            install(registry, epoch, authority);
            }
        else if ("start".equals(action) && !Objects.equals(record.get("timeoutMillis"), request.get("timeoutMillis")))
            {
            return error("CONFLICT", "Retry options differ from the original request");
            }

        if ("cancel".equals(action) && state(record) != State.CANCELLED && state(record) != State.TARGET_LEFT)
            {
            record = revised(record, State.CANCELLING);
            registry.put(id, record);
            install(registry, epoch, authority);
            if (cancellationReady(round("sample", Map.of(), epoch, authority)))
                {
                record = revised(record, State.CANCELLED);
                registry.put(id, record);
                install(registry, epoch, authority);
                }
            return record;
            }
        if ("resume".equals(action) && number(record, "attempt") == number(request, "expectedAttempt"))
            {
            if (!isAttemptComplete(record)
                    && f_service.getTimestamp() >= ((Number) record.get("deadlineMillis")).longValue())
                {
                record = revised(record, State.TIMED_OUT);
                registry.put(id, record);
                install(registry, epoch, authority);
                }
            if (state(record) != State.TIMED_OUT && state(record) != State.FAILED)
                {
                return error("CONFLICT", "Only a timed-out or failed attempt may resume");
                }
            record = revised(record, State.PENDING);
            record.remove("blockers");
            record.put("attempt", number(record, "attempt") + 1);
            record.put("attemptStartedMillis", f_service.getTimestamp());
            record.put("deadlineMillis", request.get("deadlineMillis"));
            registry.put(id, record);
            install(registry, epoch, authority);
            }
        if (!isAttemptComplete(record) && state(record) != State.CANCELLING
                && !Boolean.TRUE.equals(record.get("admissionComplete")))
            {
            record = admitServices(record, round("sample", Map.of(), epoch, authority));
            registry.put(id, record);
            install(registry, epoch, authority);
            if (!Boolean.TRUE.equals(record.get("admissionComplete")))
                {
                return record;
                }
            }
        if (state(record) == State.CANCELLING)
            {
            if (cancellationReady(round("sample", Map.of(), epoch, authority)))
                {
                record = revised(record, State.CANCELLED);
                }
            }
        else if (state(record) == State.DRAINED || !isAttemptComplete(record))
            {
            Map<String, Map> observations = round("sample", Map.of(), epoch, authority);
            record = evaluate(record, observations, epoch, authority);
            }
        registry.put(id, record);
        if (!registry.equals(baseline))
            {
            install(registry, epoch, authority);
            }
        Map<String, Object> result = new LinkedHashMap<>(record);
        long now = f_service.getTimestamp();
        result.put("observedMillis", now);
        result.put("elapsedMillis", now - ((Number) record.getOrDefault("createdMillis", now)).longValue());
        result.put("remainingMillis", Math.max(0L, ((Number) record.getOrDefault("deadlineMillis", now)).longValue() - now));
        return result;
        }

    private Map<String, Object> admitServices(Map<String, Object> old, Map<String, Map> observations)
        {
        Map<String, Map<String, Object>> admitted = new LinkedHashMap<>(policies(old));
        List<String> blockers = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (Map<String, Object> service : services(observations.get(old.get("targetUid"))))
            {
            String name = (String) service.get("name");
            present.add(name);
            if (service.containsKey("unsupported"))
                {
                blockers.add("UNSUPPORTED_SERVICE: " + name + ": " + service.get("unsupported"));
                continue;
                }
            if (!Boolean.TRUE.equals(service.get("healthy"))
                    || number(service, "strength") < PartitionedService.BACKUP_STRENGTH_NODE)
                {
                blockers.add("RECOVERING: " + name);
                }
            Map<String, Object> previous = admitted.get(name);
            if (previous != null && (!Objects.equals(previous.get("backups"), service.get("backups"))
                    || !Objects.equals(previous.get("incarnation"), service.get("incarnation"))))
                {
                blockers.add("SERVICE_RESTARTED_OR_RECONFIGURED: " + name);
                continue;
                }
            int strength = Math.max(PartitionedService.BACKUP_STRENGTH_NODE, number(service, "strength"));
            if (previous != null)
                {
                strength = Math.max(strength, number(previous, "strength"));
                }
            admitted.put(name, Map.of("backups", service.get("backups"), "strength", strength,
                    "incarnation", service.get("incarnation")));
            }
        if (!present.containsAll(policies(old).keySet()))
            {
            blockers.add("SERVICE_STOPPED: an observed storage service disappeared during admission");
            }
        for (Map response : observations.values())
            {
            for (Map<String, Object> service : services(response))
                {
                if (admitted.containsKey(service.get("name")) && service.containsKey("unsupported"))
                    {
                    blockers.add("UNSUPPORTED_SERVICE: " + service.get("name") + ": " + service.get("unsupported"));
                    }
                }
            }
        State next = blockers.isEmpty() ? State.PENDING : State.BLOCKED;
        if (f_service.getTimestamp() >= ((Number) old.get("deadlineMillis")).longValue())
            {
            next = State.TIMED_OUT;
            }
        Map<String, Object> record = revised(old, next);
        record.put("policies", admitted);
        record.put("admissionComplete", blockers.isEmpty() && next != State.TIMED_OUT);
        record.put("blockers", blockers);
        return record;
        }

    private static boolean cancellationReady(Map<String, Map> observations)
        {
        return observations.values().stream().flatMap(response -> services(response).stream())
                .noneMatch(service -> Boolean.TRUE.equals(service.get("transferring")));
        }

    private Map<String, Object> evaluate(Map<String, Object> old, Map<String, Map> observations,
                                         String epoch, String authority)
        {
        String certificate = null;
        List<String> blockers = new ArrayList<>();
        List<String> pendingCloses = new ArrayList<>();
        List<Map<String, Object>> progress = new ArrayList<>();
        Map<String, Map<String, Object>> policy = policies(old);
        String target = (String) old.get("targetUid");
        Map<String, Map<String, Object>> targetServices = new LinkedHashMap<>();
        services(observations.get(target)).forEach(service -> targetServices.put((String) service.get("name"), service));
        if (!targetServices.keySet().equals(policy.keySet()))
            {
            blockers.add("SERVICE_SET_CHANGED: a storage service started or stopped during admission");
            }
        boolean empty = true;
        for (Map.Entry<String, Map<String, Object>> entry : policy.entrySet())
            {
            String name = entry.getKey();
            Map<String, Object> required = entry.getValue();
            Map<String, Object> local = targetServices.get(name);
            if (local == null || !Objects.equals(local.get("incarnation"), required.get("incarnation")))
                {
                blockers.add("SERVICE_RESTARTED: " + name);
                empty = false;
                continue;
                }
            Set<String> versions = new HashSet<>();
            int owners = 0;
            int transfers = 0;
            for (Map response : observations.values())
                {
                for (Map<String, Object> service : services(response))
                    {
                    if (!name.equals(service.get("name")))
                        {
                        continue;
                        }
                    if (service.containsKey("unsupported") || number(service, "backups") != number(required, "backups"))
                        {
                        blockers.add("CONFIGURATION_CHANGED: " + name);
                        continue;
                        }
                    versions.add(service.get("membership") + ":" + service.get("ownership"));
                    if (!Boolean.TRUE.equals(service.get("healthy")) || number(service, "strength") < number(required, "strength"))
                        {
                        blockers.add("RECOVERING: " + name);
                        }
                    if (!Boolean.TRUE.equals(service.get("allowed")))
                        {
                        blockers.add("DISTRIBUTION_DISALLOWED: " + name);
                        }
                    if (number(service, "eligibleCount") < number(required, "backups") + 1
                            || number(service, "eligibleStrength") < number(required, "strength"))
                        {
                        blockers.add("INSUFFICIENT_TOPOLOGY: " + name);
                        }
                    owners += number(service, "targetOwners");
                    transfers += Boolean.TRUE.equals(service.get("transferring")) ? 1 : 0;
                    }
                }
            if (versions.size() != 1)
                {
                blockers.add("OWNERSHIP_RECONCILING: " + name);
                }
            if (Boolean.TRUE.equals(local.get("journalClosesPending")))
                {
                pendingCloses.add("JOURNAL_CLOSE_PENDING: " + name);
                }
            empty &= owners == 0 && number(local, "localOwners") == 0 && transfers == 0;
            progress.add(Map.of("service", name, "remainingOwnership", number(local, "localOwners"),
                    "transferParticipants", transfers, "requiredBackups", required.get("backups"),
                    "requiredStrength", required.get("strength"), "capacityEstimate", "unavailable"));
            }
        State next;
        boolean ready = blockers.isEmpty() && empty && pendingCloses.isEmpty();
        if (state(old) == State.DRAINED)
            {
            next = State.DRAINED;
            certificate = (String) old.get("certificate");
            }
        else if (f_service.getTimestamp() >= ((Number) old.get("deadlineMillis")).longValue())
            {
            next = State.TIMED_OUT;
            ready = false;
            }
        else if (!blockers.isEmpty())
            {
            next = State.BLOCKED;
            }
        else if (!empty || !pendingCloses.isEmpty())
            {
            next = State.DRAINING;
            }
        else
            {
            // two distinct, acknowledged observations must agree before completion
            certificate = digest(epoch + ":" + authority + ":" + targetServices);
            next = state(old) == State.DRAINING && certificate.equals(old.get("certificate"))
                    ? State.DRAINED : State.DRAINING;
            ready = next == State.DRAINED;
            }
        // cleanup delays completion, but must not suspend partition evacuation
        blockers.addAll(pendingCloses);
        List<String> reasons = new ArrayList<>(new TreeSet<>(blockers));
        if (state(old) == next && Objects.equals(old.get("readyToStop"), ready)
                && Objects.equals(old.get("blockers"), reasons) && Objects.equals(old.get("services"), progress)
                && Objects.equals(old.get("membership"), epoch) && Objects.equals(old.get("authorityUid"), authority)
                && Objects.equals(old.get("certificate"), certificate))
            {
            return old;
            }
        Map<String, Object> record = revised(old, next);
        if (certificate == null)
            {
            record.remove("certificate");
            }
        else
            {
            record.put("certificate", certificate);
            }
        record.put("readyToStop", ready);
        record.put("blockers", reasons);
        record.put("services", progress);
        record.put("membership", epoch);
        record.put("authorityUid", authority);
        record.put("observedMillis", f_service.getTimestamp());
        return record;
        }

    private void install(Map<String, Map<String, Object>> registry, String epoch, String authority)
        {
        round("install", Map.of("records", registry), epoch, authority);
        if (!isSenior() || !epoch.equals(membership()))
            {
            throw new IllegalStateException("Authority changed during registry installation");
            }
        }

    private Map<String, Map> round(String phase, Map<String, Object> body, String epoch, String authority)
        {
        if (!isSenior() || !epoch.equals(membership()) || !authority.equals(uid(f_service.getThisMember())))
            {
            throw new IllegalStateException("Cluster membership/authority changed");
            }
        Map<String, Object> payload = new LinkedHashMap<>(body);
        payload.put("phase", phase);
        payload.put("authorityUid", authority);
        payload.put("membership", epoch);
        Map<String, Map> responses = exchange(f_service.getServiceMemberSet(), payload, 10000L);
        for (Map response : responses.values())
            {
            if ("UNSUPPORTED_MEMBER".equals(response.get("error")))
                {
                throw new UnsupportedOperationException((String) response.get("message"));
                }
            }
        if (!responses.keySet().equals(liveUids()) || !epoch.equals(membership()) || !isSenior())
            {
            throw new IllegalStateException("Membership changed during drain acknowledgement barrier");
            }
        for (Map response : responses.values())
            {
            if (response.containsKey("error"))
                {
                throw new IllegalStateException(response.toString());
                }
            }
        return responses;
        }

    private Map<String, Map> exchange(MemberSet members, Map<String, Object> payload, long timeout)
        {
        // validate the exact recipients before sending even the first command to a new senior
        MemberSet targets = new MemberSet();
        var current = f_service.getServiceMemberSet();
        for (Object object : members)
            {
            Member member = (Member) object;
            int id = member.getId();
            if (current.getMember(id) != member || !current.isServiceJoined(id))
                {
                return Map.of(uid(member), error("RECONCILING", "Awaiting welcome from " + uid(member)));
                }
            Map config = current.getMemberConfigMap(id);
            if (config == null || !Integer.valueOf(1).equals(config.get(CAPABILITY)))
                {
                return Map.of(uid(member), error("UNSUPPORTED_MEMBER",
                        "Member " + uid(member) + " has not advertised member-drain protocol 1"));
                }
            targets.add(member);
            }
        if (targets.isEmpty())
            {
            return Map.of();
            }
        ClusterService.DrainRequest request = (ClusterService.DrainRequest) f_service.instantiateMessage("DrainRequest");
        request.setPayload(payload);
        request.setToMemberSet(targets);
        Map<String, Map> result = (Map) f_service.poll(request, timeout);
        return result == null ? Map.of() : result;
        }

    private boolean validAuthority(ClusterService.DrainRequest request, Map payload)
        {
        return uid(request.getFromMember()).equals(payload.get("authorityUid"))
                && uid(f_service.getClusterOldestMember()).equals(payload.get("authorityUid"))
                && membership().equals(payload.get("membership"));
        }

    private boolean isSenior()
        {
        return f_service.getThisMember() == f_service.getClusterOldestMember();
        }

    private Set<String> liveUids()
        {
        Set<String> members = new TreeSet<>();
        for (Object member : f_service.getServiceMemberSet())
            {
            members.add(uid((Member) member));
            }
        return members;
        }

    private String membership()
        {
        return liveUids().toString();
        }

    private List<Grid> localServices()
        {
        synchronized (this)
            {
            List<Grid> result = new ArrayList<>();
            for (Grid service : f_service.getService())
                {
                if (service != null && service != f_service)
                    {
                    result.add(service);
                    }
                }
            return result;
            }
        }

    private Map<String, Object> sample(PartitionedService service)
        {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", service.getServiceName());
        if (service.getBackupCount() < 1 || service.isAsyncBackup() || service.getAsyncBackupInterval() > 0L
                || !service.getPartitionAssignmentStrategy().isMemberDrainSupported())
            {
            result.put("unsupported", "Requires synchronous backups and a drain-qualified partition assignment strategy");
            return result;
            }
        if (!service.isAcceptingClients() || service.getServiceMemberSet() == null)
            {
            result.put("unsupported", "Storage service has not completed startup");
            return result;
            }
        Set<String> excluded = excludedUids();
        int localOwners = 0;
        int targetOwners = 0;
        int strength = PartitionedService.BACKUP_STRENGTH_SITE;
        boolean healthy = true;
        StringBuilder ownership = new StringBuilder();
        for (int partition = 0; partition < service.getPartitionCount(); partition++)
            {
            Ownership committed = service.getPartitionConfig(partition);
            Ownership local = service.getPartitionOwnership(partition);
            Set<Integer> distinct = new HashSet<>();
            int[] owners = new int[service.getBackupCount() + 1];
            for (int index = 0; index < owners.length; index++)
                {
                int owner = committed.getOwner(index);
                owners[index] = owner;
                ownership.append(owner).append(',');
                Member member = service.getServiceMemberSet().getMember(owner);
                healthy &= member != null && distinct.add(owner) && !service.getServiceMemberSet().isServiceLeaving(owner);
                if (member != null && excluded.contains(uid(member)))
                    {
                    targetOwners++;
                    }
                if (local.getOwner(index) == service.getThisMember().getId())
                    {
                    localOwners++;
                    }
                }
            ownership.append(committed.toString()).append(';');
            strength = Math.min(strength, service.getBackupStrength(owners));
            }
        Set<Integer> machines = new HashSet<>();
        Set<String> racks = new HashSet<>();
        Set<String> sites = new HashSet<>();
        int eligible = 0;
        Set<String> membership = new TreeSet<>();
        for (Object object : service.getServiceMemberSet())
            {
            Member member = (Member) object;
            membership.add(uid(member) + ":" + service.getServiceMemberSet().getServiceJoinTime(member.getId()));
            if (service.isOwnershipEnabled(member) && !excluded.contains(uid(member))
                    && !service.getServiceMemberSet().isServiceLeaving(member.getId()))
                {
                eligible++;
                machines.add(member.getMachineId());
                racks.add(member.getRackName());
                sites.add(member.getSiteName());
                }
            }
        int copies = service.getBackupCount() + 1;
        int eligibleStrength = sites.size() >= copies ? PartitionedService.BACKUP_STRENGTH_SITE
                : racks.size() >= copies ? PartitionedService.BACKUP_STRENGTH_RACK
                : machines.size() >= copies ? PartitionedService.BACKUP_STRENGTH_MACHINE
                : eligible >= copies ? PartitionedService.BACKUP_STRENGTH_NODE : PartitionedService.BACKUP_STRENGTH_ENDANGERED;
        result.put("backups", service.getBackupCount());
        result.put("incarnation", service.getServiceMemberSet().getServiceJoinTime(service.getThisMember().getId()));
        result.put("strength", strength);
        result.put("healthy", healthy);
        result.put("allowed", service.isDistributionAllowed() && service.isRestorePartitionAllowed());
        result.put("ownership", digest(ownership.toString()));
        result.put("membership", membership.toString());
        result.put("localOwners", localOwners);
        result.put("targetOwners", targetOwners);
        result.put("eligibleCount", eligible);
        result.put("eligibleStrength", eligibleStrength);
        result.put("journalClosesPending", service.hasPendingJournalCloses());
        result.put("transferring", service.isOwnershipChangeInProgress() || service.isDistributionInProgress()
                || service.getPartitionConfigMap().getPendingConfigRequestCount() > 0
                || service.isRecoveryInProgress() || service.isRestoreInProgress());
        return result;
        }

    /** Queue an internal continuation; this message is never serialized. */
    private static <T> CompletableFuture<T> onService(Grid service, Supplier<T> action)
        {
        CompletableFuture<T> future = new CompletableFuture<>();
        ClusterService.NotifyResponse task = new ClusterService.NotifyResponse();
        task.setService(service);
        task.setContinuation(ignored ->
            {
            try
                {
                future.complete(action.get());
                }
            catch (Throwable e)
                {
                future.completeExceptionally(e);
                }
            });
        service.getQueue().add(task);
        return future;
        }

    private void reply(ClusterService.DrainRequest request, Map result)
        {
        Grid.Response response = (Grid.Response) f_service.instantiateMessage("Response");
        response.respondTo(request);
        response.setValue(result);
        f_service.post(response);
        f_service.flush();
        }

    private static List<Map<String, Object>> services(Map observation)
        {
        return observation == null ? List.of() : (List) observation.getOrDefault("services", List.of());
        }

    private static Map<String, Map<String, Object>> policies(Map record)
        {
        return (Map) record.getOrDefault("policies", Map.of());
        }

    private static int number(Map map, String key)
        {
        Object value = map.get(key);
        return value instanceof Number ? ((Number) value).intValue() : 0;
        }

    private static State state(Map record)
        {
        return State.valueOf((String) record.get("state"));
        }

    private static boolean isAttemptComplete(Map record)
        {
        return switch (state(record))
            {
            case DRAINED, TIMED_OUT, FAILED, CANCELLED, TARGET_LEFT -> true;
            default -> false;
            };
        }

    private static boolean retained(Map record)
        {
        return state(record) != State.CANCELLED && state(record) != State.TARGET_LEFT;
        }

    private static Map<String, Object> revised(Map<String, Object> old, State next)
        {
        Map<String, Object> copy = new LinkedHashMap<>(old);
        copy.put("revision", ((Number) old.get("revision")).longValue() + 1L);
        copy.put("state", next.name());
        copy.put("readyToStop", false);
        copy.remove("certificate");
        if (state(old) != next)
            {
            Logger.info("Member drain " + old.get("id") + " target " + old.get("targetUid") + ": " + state(old) + " -> " + next);
            }
        return copy;
        }

    private static String digest(String value)
        {
        try
            {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes);
            }
        catch (java.security.NoSuchAlgorithmException e)
            {
            throw new IllegalStateException(e);
            }
        }

    /**
     * Fence delayed distribution messages across admission, timeout, resume and
     * cancellation. Progress samples do not invalidate a plan. A null version
     * selects the original wire format when there is no live drain.
     */
    public String getPlacementVersion()
        {
        return placementVersion(records());
        }

    private String placementVersion(Map<String, Map<String, Object>> records)
        {
        if (records.isEmpty())
            {
            return null;
            }
        Set<String> live = liveUids();
        Set<String> placement = new TreeSet<>();
        records.forEach((id, record) ->
            {
            if (retained(record) && live.contains(record.get("targetUid")))
                {
                // invalidate already queued evacuation even if the senior is blocked sampling progress
                boolean expired = (state(record) == State.DRAINING)
                        && f_service.getTimestamp() >= ((Number) record.get("deadlineMillis")).longValue();
                placement.add(id + ":" + record.get("state") + ":" + record.get("attempt")
                        + ":" + record.get("admissionComplete") + ":" + record.get("membership") + ":" + expired);
                }
            });
        return placement.isEmpty() ? null : digest(live + ":" + placement);
        }

    private static void merge(Map<String, Map<String, Object>> into, Map<String, Map<String, Object>> from)
        {
        from.forEach((id, record) -> into.merge(id, record, (left, right) ->
            {
            long lRevision = ((Number) left.get("revision")).longValue();
            long rRevision = ((Number) right.get("revision")).longValue();
            if (lRevision == rRevision && !left.equals(right))
                {
                throw new IllegalStateException("Conflicting drain registry revision for " + id);
                }
            return lRevision >= rRevision ? left : right;
            }));
        }

    private static Map<String, Object> error(String code, String message)
        {
        return Map.of("error", code, "message", message);
        }

    private static String uid(Member member)
        {
        return member == null ? "" : member.getUid32().toString();
        }

    private static Thread daemon(Runnable task, String name)
        {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
        }

    @Override
    public void close()
        {
        f_deadlines.shutdownNow();
        f_monitor.shutdownNow();
        f_commands.shutdownNow();
        f_handles.values().forEach(handle -> handle.departed());
        }

    private class Handle implements ShutdownDrain
        {
        Handle(DrainOptions options)
            {
            f_id = UUID.randomUUID();
            f_requestId = options.getRequestId();
            f_timeout = options.getTimeout().toMillis();
            m_deadline = f_created + f_timeout;
            m_status = new DefaultDrainStatus(Map.of("id", f_id.toString(), "targetUid", uid(f_service.getThisMember()),
                    "state", State.PENDING.name(), "attempt", 1, "readyToStop", false, "remainingMillis", f_timeout));
            }

        synchronized void start()
            {
            if (!m_started)
                {
                m_started = true;
                scheduleDeadline();
                ensureMonitor();
                }
            }

        private void ensureMonitor()
            {
            if (m_monitor == null || m_monitor.isCancelled() || m_monitor.isDone())
                {
                m_monitor = f_monitor.scheduleWithFixedDelay(this::tick, 0L, 500L, TimeUnit.MILLISECONDS);
                }
            }

        public UUID getId() { return f_id; }
        public DefaultDrainStatus getStatus()
            {
            DefaultDrainStatus status = m_status;
            if (m_committed)
                {
                Map<String, Object> committed = new LinkedHashMap<>(status.asMap());
                committed.put("shutdownCommitted", true);
                status = new DefaultDrainStatus(committed);
                }
            if (!status.isReadyToStop())
                {
                return status;
                }
            boolean current = false;
            try
                {
                current = f_service.isRunning() && f_service.getThisMember() != null
                        && uid(f_service.getThisMember()).equals(status.asMap().get("targetUid"))
                        && membership().equals(status.asMap().get("membership"));
                if (current)
                    {
                    for (Map.Entry<String, Map<String, Object>> entry : policies(status.asMap()).entrySet())
                        {
                        Grid service = f_service.getService(entry.getKey());
                        current &= service instanceof PartitionedService && service.isRunning()
                                && service.getServiceMemberSet() != null
                                && Objects.equals(entry.getValue().get("incarnation"),
                                    service.getServiceMemberSet().getServiceJoinTime(f_service.getThisMember().getId()));
                        if (current)
                            {
                            PartitionedService partitioned = (PartitionedService) service;
                            current &= partitioned.calculateThisOwnership(true) == 0 && partitioned.calculateThisOwnership(false) == 0
                                    && !partitioned.hasPendingJournalCloses();
                            }
                        }
                    }
                }
            catch (RuntimeException e)
                {
                // concurrent service or cluster shutdown invalidates this observation
                current = false;
                }
            if (!current)
                {
                Map<String, Object> invalid = new LinkedHashMap<>(status.asMap());
                invalid.put("readyToStop", false);
                return new DefaultDrainStatus(invalid);
                }
            return status;
            }
        public CompletionStage<DrainStatus> whenDrained() { return m_completion.minimalCompletionStage(); }

        public synchronized DrainStatus commitShutdown()
            {
            checkPermission("destroy");
            DrainStatus current = getStatus();
            if (!current.isReadyToStop() || !"status".equals(m_action)
                    || m_cancel != null && !m_cancel.isCompletedExceptionally())
                {
                throw new com.tangosol.net.DrainException(current);
                }
            m_committed = true;
            return current;
            }

        public CompletionStage<DrainStatus> whenReady()
            {
            return f_ready.minimalCompletionStage();
            }

        public synchronized CompletionStage<DrainStatus> cancel()
            {
            checkPermission("create");
            if (m_committed) throw new IllegalStateException("Member shutdown has committed");
            if (m_status.getState() == State.CANCELLED || m_status.getState() == State.TARGET_LEFT)
                {
                return CompletableFuture.completedStage(m_status);
                }
            if (m_cancel == null || m_cancel.isCompletedExceptionally())
                {
                m_cancel = new CompletableFuture<>();
                m_action = "cancel";
                Map<String, Object> pending = new LinkedHashMap<>(m_status.asMap());
                pending.put("state", State.CANCELLING.name());
                pending.put("readyToStop", false);
                m_status = new DefaultDrainStatus(pending);
                ensureMonitor();
                }
            return m_cancel.minimalCompletionStage();
            }

        public synchronized CompletionStage<DrainStatus> resume(Duration timeout)
            {
            checkPermission("destroy");
            if (m_committed) throw new IllegalStateException("Member shutdown has committed");
            if (m_cancel != null && !m_cancel.isDone())
                {
                throw new IllegalStateException("Cannot resume while cancellation is pending");
                }
            if (m_rejected)
                {
                throw new IllegalStateException("Admission was rejected; start with a new request identity");
                }
            long millis = DrainOptions.validateTimeout(timeout).toMillis();
            if ("resume".equals(m_action))
                {
                if (millis != m_resumeTimeout)
                    {
                    throw new IllegalStateException("A resume with different options is already pending");
                    }
                return m_completion.minimalCompletionStage();
                }
            if (m_status.getState() != State.TIMED_OUT && m_status.getState() != State.FAILED)
                {
                throw new IllegalStateException("Only a timed-out or failed drain can resume");
                }
            m_previousCompletion = m_completion;
            m_completion = new CompletableFuture<>();
            m_resumeTimeout = millis;
            m_expectedAttempt = m_status.getAttempt();
            m_deadline = f_service.getTimestamp() + millis;
            m_action = "resume";
            Map<String, Object> pending = new LinkedHashMap<>(m_status.asMap());
            pending.put("attempt", m_expectedAttempt + 1);
            pending.put("state", State.PENDING.name());
            pending.put("remainingMillis", millis);
            pending.put("readyToStop", false);
            pending.remove("blockers");
            pending.remove("certificate");
            m_previousStatus = m_status;
            m_status = new DefaultDrainStatus(pending);
            scheduleDeadline();
            return m_completion.minimalCompletionStage();
            }

        // a blocked poll or event-dispatch barrier must never hold up the attempt deadline
        private void scheduleDeadline()
            {
            CompletableFuture<DrainStatus> attempt = m_completion;
            long delay = Math.max(0L, m_deadline - f_service.getTimestamp());
            var task = f_deadlines.schedule(() -> expire(attempt), delay, TimeUnit.MILLISECONDS);
            attempt.whenComplete((status, failure) -> task.cancel(false));
            }

        private synchronized void expire(CompletableFuture<DrainStatus> attempt)
            {
            if (attempt != m_completion || attempt.isDone())
                {
                return;
                }
            Map<String, Object> expired = new LinkedHashMap<>(m_status.asMap());
            expired.put("state", State.TIMED_OUT.name());
            expired.put("readyToStop", false);
            expired.put("remainingMillis", 0L);
            expired.put("observedMillis", f_service.getTimestamp());
            expired.put("elapsedMillis", f_service.getTimestamp() - f_created);
            expired.put("blockers", List.of("DEADLINE_EXPIRED: reconciliation continues"));
            if ("resume".equals(m_action))
                {
                expired.put("attempt", m_expectedAttempt + 1);
                }
            DefaultDrainStatus status = new DefaultDrainStatus(expired);
            if (m_status.getState() != State.CANCELLING)
                {
                m_status = status;
                }
            attempt.completeExceptionally(new com.tangosol.net.DrainException(status));
            }

        private void tick()
            {
            try
                {
                if (!f_service.isRunning())
                    {
                    departed();
                    return;
                    }
                String action;
                boolean replayStart;
                long timeout;
                Map<String, Object> request = new LinkedHashMap<>();
                synchronized (this)
                    {
                    if (m_status.getState() == State.CANCELLED || m_status.getState() == State.TARGET_LEFT)
                        {
                        m_monitor.cancel(false);
                        return;
                        }
                    action = m_action;
                    // a local deadline can elapse before the original admission was acknowledged
                    replayStart = "resume".equals(action) && !m_admitted;
                    request.put("phase", "command");
                    request.put("action", replayStart ? "start" : action);
                    request.put("id", f_id.toString());
                    request.put("requestId", f_requestId.toString());
                    request.put("targetUid", m_status.asMap().get("targetUid"));
                    request.put("timeoutMillis", "resume".equals(action) && !replayStart ? m_resumeTimeout : f_timeout);
                    request.put("createdMillis", f_created);
                    request.put("deadlineMillis", replayStart ? f_created + f_timeout : m_deadline);
                    request.put("expectedAttempt", m_expectedAttempt);
                    timeout = m_completion.isDone() || "cancel".equals(action) ? 10000L
                            : Math.max(1L, Math.min(10000L, m_deadline - f_service.getTimestamp()));
                    }
                Map<String, Map> responses = exchange(MemberSet.instantiate(f_service.getClusterOldestMember()), request, timeout);
                if (responses.size() != 1)
                    {
                    return;
                    }
                Map<String, Object> result = responses.values().iterator().next();
                if (result.containsKey("error"))
                    {
                    String code = (String) result.get("error");
                    if ("STALE_AUTHORITY".equals(code) || "RECONCILING".equals(code))
                        {
                        return;
                        }
                    synchronized (this)
                        {
                        if (!action.equals(m_action)) return;
                        String message = code + ": " + result.get("message");
                        if (m_admitted)
                            {
                            // administrative rejection is not an authoritative operation transition
                            if ("resume".equals(action) && m_previousCompletion != null)
                                {
                                m_completion.completeExceptionally(new IllegalStateException(message));
                                m_completion = m_previousCompletion;
                                m_status = m_previousStatus;
                                m_previousStatus = null;
                                m_previousCompletion = null;
                                }
                            Map<String, Object> observed = new LinkedHashMap<>(m_status.asMap());
                            observed.put("readyToStop", false);
                            observed.put("lastRequestError", message);
                            m_status = new DefaultDrainStatus(observed);
                            }
                        else
                            {
                            m_rejected = true;
                            Map<String, Object> failure = new LinkedHashMap<>(m_status.asMap());
                            failure.put("state", State.FAILED.name());
                            failure.put("rejected", true);
                            failure.put("readyToStop", false);
                            failure.put("blockers", List.of(message));
                            update(new DefaultDrainStatus(failure));
                            }
                        if (action.equals(m_action))
                            {
                            m_action = "status";
                            if (m_rejected) m_monitor.cancel(false);
                            }
                        if ("cancel".equals(action)) m_cancel.completeExceptionally(new IllegalStateException(message));
                        }
                    return;
                    }
                synchronized (this)
                    {
                    if (!action.equals(m_action)) return;
                    m_admitted = true;
                    if (replayStart)
                        {
                        // the following poll can now resume against a known operation
                        return;
                        }
                    if (number(result, "attempt") > m_expectedAttempt)
                        {
                        m_previousCompletion = null;
                        m_previousStatus = null;
                        }
                    if (number(result, "attempt") >= m_expectedAttempt)
                        {
                        DefaultDrainStatus status = new DefaultDrainStatus(result);
                        if (!m_completion.isDone() && f_service.getTimestamp() >= m_deadline)
                            {
                            expire(m_completion);
                            // a completion callback can synchronously resume or cancel
                            if (!action.equals(m_action)) return;
                            }
                        m_action = "status";
                        if (m_status.getState() != State.TIMED_OUT || !m_completion.isDone()
                                || status.isAttemptComplete() || status.getState() == State.CANCELLING)
                            {
                            update(status);
                            }
                        }
                    }
                }
            catch (Exception e)
                {
                // a lost response does not withdraw intent; the next round reconciles
                Logger.fine("Member drain " + f_id + " reconciling: " + e);
                }
            }

        private synchronized void update(DefaultDrainStatus status)
            {
            m_status = status;
            if (status.isAttemptComplete())
                {
                if (status.getState() == State.DRAINED && status.isReadyToStop())
                    {
                    DrainStatus current = getStatus();
                    if (current.isReadyToStop())
                        {
                        if (m_completion.complete(current)) f_ready.complete(current);
                        }
                    else m_completion.completeExceptionally(new com.tangosol.net.DrainException(current));
                    }
                else
                    {
                    m_completion.completeExceptionally(new com.tangosol.net.DrainException(status));
                    }
                }
            if (m_cancel != null && (status.getState() == State.CANCELLED || status.getState() == State.TARGET_LEFT))
                {
                m_cancel.complete(status);
                }
            }

        private void departed()
            {
            Map<String, Object> result = new LinkedHashMap<>(m_status.asMap());
            result.put("state", State.TARGET_LEFT.name());
            result.put("readyToStop", false);
            update(new DefaultDrainStatus(result));
            }

        private final UUID f_id;
        private final UUID f_requestId;
        private final long f_timeout;
        private final long f_created = f_service.getTimestamp();
        private volatile long m_deadline;
        private volatile int m_expectedAttempt = 1;
        // Successful completion of an authorized attempt, including a later explicit resume.
        private final CompletableFuture<DrainStatus> f_ready = new CompletableFuture<>();
        private volatile boolean m_committed;
        private volatile DefaultDrainStatus m_status;
        private volatile CompletableFuture<DrainStatus> m_completion = new CompletableFuture<>();
        private volatile CompletableFuture<DrainStatus> m_cancel;
        private CompletableFuture<DrainStatus> m_previousCompletion;
        private DefaultDrainStatus m_previousStatus;
        private volatile boolean m_admitted;
        private volatile boolean m_rejected;
        private volatile String m_action = "start";
        private volatile long m_resumeTimeout;
        private boolean m_started;
        private java.util.concurrent.ScheduledFuture<?> m_monitor;
        }

    private final ClusterService f_service;
    private final ExecutorService f_commands;
    private final ScheduledExecutorService f_monitor;
    private final ScheduledThreadPoolExecutor f_deadlines;
    private final Map<UUID, Handle> f_handles = new ConcurrentHashMap<>();
    private final Map<UUID, Handle> f_operations = new ConcurrentHashMap<>();
    private volatile Map<String, Map<String, Object>> m_records = Map.of();
    }
