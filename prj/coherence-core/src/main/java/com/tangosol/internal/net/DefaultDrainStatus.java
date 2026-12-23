/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net;

import com.tangosol.net.DrainStatus;
import com.tangosol.net.partition.SimpleStrategyMBean.HAStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Typed, immutable view of the coordinator's versioned observation.
 *
 * @since 27.01
 */
public final class DefaultDrainStatus implements DrainStatus
    {
    public DefaultDrainStatus(Map<String, ?> values)
        {
        f_values = freeze(values);
        }

    @Override
    public UUID getId()
        {
        return UUID.fromString((String) f_values.get("id"));
        }

    @Override
    public com.tangosol.util.UUID getTargetUuid()
        {
        return new com.tangosol.util.UUID((String) f_values.get("targetUid"));
        }

    @Override
    public State getState()
        {
        return State.valueOf((String) f_values.get("state"));
        }

    @Override
    public int getAttempt()
        {
        return ((Number) f_values.get("attempt")).intValue();
        }

    @Override
    public Duration getElapsedTime()
        {
        return Duration.ofMillis(((Number) f_values.getOrDefault("elapsedMillis", 0L)).longValue());
        }

    @Override
    public Duration getRemainingTime()
        {
        return Duration.ofMillis(((Number) f_values.getOrDefault("remainingMillis", 0L)).longValue());
        }

    @Override
    public List<DrainBlocker> getBlockers()
        {
        List<?> blockers = (List<?>) f_values.getOrDefault("blockers", List.of());
        return blockers.stream().map(reason ->
            {
            String text = reason.toString();
            int colon = text.indexOf(':');
            return colon < 0 ? new DrainBlocker(text, "")
                    : new DrainBlocker(text.substring(0, colon), text.substring(colon + 1).strip());
            }).toList();
        }

    @Override
    public Map<String, ServiceProgress> getServiceProgress()
        {
        Map<String, ServiceProgress> progress = new LinkedHashMap<>();
        for (Object entry : (List<?>) f_values.getOrDefault("services", List.of()))
            {
            Map<?, ?> service = (Map<?, ?>) entry;
            progress.put((String) service.get("service"), new ServiceProgress(
                    ((Number) service.get("remainingOwnership")).intValue(),
                    ((Number) service.get("transferParticipants")).intValue(),
                    ((Number) service.get("requiredBackups")).intValue(),
                    HAStatus.values()[((Number) service.get("requiredStrength")).intValue()]));
            }
        return Collections.unmodifiableMap(progress);
        }

    @Override
    public boolean isAttemptComplete()
        {
        return switch (getState())
            {
            case DRAINED, TIMED_OUT, FAILED, CANCELLED, TARGET_LEFT -> true;
            default -> false;
            };
        }

    @Override
    public boolean canResume()
        {
        if (Boolean.TRUE.equals(f_values.get("shutdownCommitted"))) return false;
        return getState() == State.TIMED_OUT
                || getState() == State.FAILED && !Boolean.TRUE.equals(f_values.get("rejected"));
        }

    @Override
    public boolean canCancel()
        {
        if (Boolean.TRUE.equals(f_values.get("shutdownCommitted"))) return false;
        return switch (getState())
            {
            case CANCELLING, CANCELLED, TARGET_LEFT -> false;
            default -> !Boolean.TRUE.equals(f_values.get("rejected"));
            };
        }

    @Override
    public boolean isReadyToStop()
        {
        return getState() == State.DRAINED && Boolean.TRUE.equals(f_values.get("readyToStop"));
        }

    /** Immutable internal fields for reconciliation. */
    public Map<String, Object> asMap()
        {
        return f_values;
        }

    /** Fields exposed to management clients. */
    public Map<String, Object> managementView()
        {
        Map<String, Object> result = new LinkedHashMap<>(f_values);
        result.put("canResume", canResume());
        result.put("canCancel", canCancel());
        result.put("attemptComplete", isAttemptComplete());
        return result;
        }

    @Override
    public String toString()
        {
        return "DrainStatus{id=" + getId() + ", attempt=" + getAttempt() + ", state=" + getState()
                + ", readyToStop=" + isReadyToStop() + ", blockers=" + getBlockers()
                + ", targetUid=" + f_values.get("targetUid") + ", services=" + getServiceProgress() + "}";
        }

    @SuppressWarnings("unchecked")
    private static <T> T freeze(Object value)
        {
        if (value instanceof Map)
            {
            Map<String, Object> copy = new LinkedHashMap<>();
            ((Map<String, ?>) value).forEach((key, entry) -> copy.put(key, freeze(entry)));
            return (T) Collections.unmodifiableMap(copy);
            }
        if (value instanceof List)
            {
            List<Object> copy = new ArrayList<>();
            ((List<?>) value).forEach(entry -> copy.add(freeze(entry)));
            return (T) Collections.unmodifiableList(copy);
            }
        return (T) value;
        }

    private final Map<String, Object> f_values;
    }
