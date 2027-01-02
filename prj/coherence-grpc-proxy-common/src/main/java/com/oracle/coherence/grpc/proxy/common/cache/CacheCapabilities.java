/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;

import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesRequest;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesResponse;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapability;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapability.State;
import com.oracle.coherence.grpc.messages.cache.v1.ContinuousAggregationRequest;
import com.oracle.coherence.grpc.messages.cache.v1.GuardedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.PutAllRequest;
import com.oracle.coherence.grpc.messages.cache.v1.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;

import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.coherence.component.util.SafeNamedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.ViewMap;

import com.tangosol.internal.net.ContinuousAggregationSupport;
import com.tangosol.internal.net.QueryPageSupport;
import com.tangosol.internal.util.DistributedAsyncNamedCache;
import com.tangosol.internal.util.collection.ConvertingNamedCache;
import com.tangosol.net.NamedCache;

import io.grpc.Status;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * CacheService 4 evidence for a single ensured cache channel. A guard is an
 * opaque reference to an observation, never an authorization or a lease.
 * Only supported operations acquire state, at most one guard per operation.
 */
final class CacheCapabilities
    {
    static final int QUERY_PAGE       = 1;
    static final int BULK_EXPIRY      = 2;
    static final int IF_ABSENT_EXPIRY = 3;
    static final int CONTINUOUS       = 4;
    static final int MANAGED_TRIGGER  = 5;

    CacheCapabilitiesResponse discover(CacheCapabilitiesRequest request, Supplier<Observation> source)
        {
        var ids = request.getOperationsList();
        if (ids.isEmpty() || ids.size() > 32 || ids.contains(0)
                || new HashSet<>(ids).size() != ids.size() || !request.getUnknownFields().asMap().isEmpty())
            {
            throw Status.INVALID_ARGUMENT.withDescription("Expected 1 to 32 distinct nonzero operations")
                    .asRuntimeException();
            }

        long generation = m_generation;
        Observation observation = sample(source);
        var response = CacheCapabilitiesResponse.newBuilder();
        synchronized (this)
            {
            if (generation != m_generation)
                {
                observation = Observation.absent(State.UNAVAILABLE);
                }
            refresh(observation);
            for (int id : ids)
                {
                State state = observation.state(id);
                var result = response.addResultsBuilder().setOperation(id).setState(state);
                if (state == State.SUPPORTED)
                    {
                    result.setGuard(f_guards.computeIfAbsent(id, ignored -> newGuard()));
                    }
                }
            }
        return response.build();
        }

    /**
     * Validate the payload before sampling so the last step before dispatch
     * checks the actual service and the channel's current generation.
     */
    NamedCacheRequestType validate(GuardedCacheRequest request, Supplier<Observation> source)
        {
        int id = request.getOperation();
        if (request.getGuard().size() != 16 || !request.hasMessage()
                || !request.getUnknownFields().asMap().isEmpty())
            {
            throw invalid();
            }
        NamedCacheRequestType type = type(id, request.getMessage());
        synchronized (this)
            {
            requireCurrent(id, request.getGuard());
            }
        long generation = m_generation;
        Observation observation = sample(source);
        synchronized (this)
            {
            if (generation != m_generation)
                {
                observation = Observation.absent(State.UNAVAILABLE);
                }
            refresh(observation);
            requireCurrent(id, request.getGuard());
            }
        return type;
        }

    synchronized void invalidate()
        {
        ++m_generation;
        m_observation = null;
        f_guards.clear();
        }

    private void requireCurrent(int id, ByteString guard)
        {
        if (!guard.equals(f_guards.get(id)))
            {
            throw Status.FAILED_PRECONDITION.withDescription("Cache capability guard is not current")
                    .asRuntimeException();
            }
        }

    private void refresh(Observation observation)
        {
        if (!observation.equals(m_observation))
            {
            f_guards.clear();
            m_observation = observation;
            }
        }

    private Observation sample(Supplier<Observation> source)
        {
        Observation first = source.get();
        Observation second = source.get();
        return first.equals(second)
                ? first : Observation.absent(State.UNAVAILABLE);
        }

    private static ByteString newGuard()
        {
        UUID id = UUID.randomUUID();
        return ByteString.copyFrom(ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
        }

    private static NamedCacheRequestType type(int id, Any message)
        {
        try
            {
            switch (id)
                {
                case QUERY_PAGE:
                    QueryPageRequest page = message.unpack(QueryPageRequest.class);
                    if (page.hasOpen() || page.hasContinuation())
                        {
                        return NamedCacheRequestType.QueryPage;
                        }
                    break;
                case BULK_EXPIRY:
                    if (nonzeroExpiry(message.unpack(PutAllRequest.class).getTtl()))
                        {
                        return NamedCacheRequestType.PutAll;
                        }
                    break;
                case IF_ABSENT_EXPIRY:
                    if (nonzeroExpiry(message.unpack(PutRequest.class).getTtl()))
                        {
                        return NamedCacheRequestType.PutIfAbsent;
                        }
                    break;
                case CONTINUOUS:
                    switch (message.unpack(ContinuousAggregationRequest.class).getOperation())
                        {
                        case Register, Query, Remove:
                            return NamedCacheRequestType.ContinuousAggregation;
                        }
                    break;
                }
            }
        catch (InvalidProtocolBufferException ignored)
            {
            // report only the fixed validation error
            }
        throw invalid();
        }

    private static boolean nonzeroExpiry(long ttl)
        {
        return ttl == -1 || ttl > 0;
        }

    private static RuntimeException invalid()
        {
        return Status.INVALID_ARGUMENT.withDescription("Invalid guarded cache request").asRuntimeException();
        }

    /**
     * Inspect the existing cache only. Do not ensure a cache, start a service,
     * run a processor, or disclose member details to the requesting client.
     */
    static Observation inspect(NamedCacheProxy proxy)
        {
        try
            {
            NamedCache<?, ?> cache = proxy.getNamedCache();
            if (cache instanceof ConvertingNamedCache converting)
                {
                cache = converting.getNamedCache();
                }
            if (cache instanceof SafeNamedCache safe)
                {
                if (!safe.isActive())
                    {
                    return Observation.absent(State.UNAVAILABLE);
                    }
                cache = safe.getNamedCache();
                }
            if (!(cache instanceof ViewMap view))
                {
                return Observation.absent(State.UNKNOWN);
                }
            var map = view.getBinaryMap();
            if (!view.isActive() || map == null || !map.isActive())
                {
                return Observation.absent(State.UNAVAILABLE);
                }
            return observe(map.getService(), map, proxy.isReadOnly());
            }
        catch (SecurityException | NoSuchMethodError e)
            {
            // a restricted or older local provider cannot supply this evidence
            return Observation.absent(State.UNKNOWN);
            }
        catch (RuntimeException e)
            {
            // cache, membership and partition arrays can change during inspection
            return Observation.absent(State.UNAVAILABLE);
            }
        }

    static Observation observe(PartitionedCache service, Object cache, boolean readOnly)
        {
        long epoch = service.getCapabilityEpoch();
        var members = service.getServiceMemberSet();
        if (members == null || !service.isRunning() || !service.isAcceptingClients() || service.isSuspended())
            {
            return Observation.absent(State.UNAVAILABLE);
            }

        long joined = members.getLastJoinTime();
        var owners = service.getOwnershipMemberSet();
        if (owners.isEmpty() || owners.size() != service.getOwnershipMemberSet(true).size())
            {
            return Observation.absent(State.UNAVAILABLE);
            }
        Map<Integer, Owner> evidence = new HashMap<>();
        for (int id : owners.toIdArray())
            {
            var member = members.getMember(id);
            long time = members.getServiceJoinTime(id);
            if (member == null || time <= 0 || !members.isServiceJoined(id))
                {
                return Observation.absent(State.UNAVAILABLE);
                }
            Map<?, ?> config = members.getMemberConfigMap(id);
            evidence.put(id, new Owner(member.getUid(), time,
                    advertised(config, QueryPageSupport.MEMBER_CONFIG_KEY),
                    advertised(config, PartitionedService.BULK_EXPIRY_VERSION),
                    advertised(config, PartitionedService.CONDITIONAL_EXPIRY_VERSION),
                    advertised(config, ContinuousAggregationSupport.MEMBER_CONFIG_KEY)));
            }

        int partitions = service.getPartitionCount();
        for (int part = 0; part < partitions; ++part)
            {
            var primary = service.getPartitionOwner(part);
            var config = service.getPartitionConfig(part);
            if (primary == null || config == null || config.getPrimaryOwner() != primary.getId()
                    || !evidence.containsKey(primary.getId()))
                {
                return Observation.absent(State.UNAVAILABLE);
                }
            }
        boolean binary = service.isVersionCompatible(DistributedAsyncNamedCache.IS_BINARY_PROCESSOR_COMPATIBLE);
        if (partitions == 0 || epoch != service.getCapabilityEpoch() || members != service.getServiceMemberSet()
                || joined != members.getLastJoinTime())
            {
            return Observation.absent(State.UNAVAILABLE);
            }
        return new Observation(new Identity(cache), new Identity(service), epoch, joined, Map.copyOf(evidence), readOnly, binary, null);
        }

    static State advertised(Map<?, ?> config, String key)
        {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Integer version)
            {
            if (version == 1)
                {
                return State.SUPPORTED;
                }
            if (version == 0)
                {
                return State.UNSUPPORTED;
                }
            }
        return State.UNKNOWN;
        }

    record Owner(Object uid, long joined, State page, State bulk, State conditional, State aggregation)
        {
        State state(int id)
            {
            return switch (id)
                {
                case QUERY_PAGE       -> page;
                case BULK_EXPIRY      -> bulk;
                case IF_ABSENT_EXPIRY -> conditional;
                case CONTINUOUS       -> aggregation;
                default               -> State.UNKNOWN;
                };
            }
        }

    // comparing cache objects by value can invoke a distributed Map.equals
    record Identity(Object target)
        {
        @Override
        public boolean equals(Object other)
            {
            return other instanceof Identity that && target == that.target;
            }

        @Override
        public int hashCode()
            {
            return System.identityHashCode(target);
            }
        }

    record Observation(Identity cache, Identity service, long epoch, long joined, Map<Integer, Owner> owners,
                       boolean readOnly, boolean binaryCompatible, State unavailable)
        {
        static Observation absent(State state)
            {
            return new Observation(null, null, 0, 0, Map.of(), false, false, state);
            }

        State state(int id)
            {
            if (id == MANAGED_TRIGGER)
                {
                return State.UNSUPPORTED;
                }
            if (id < QUERY_PAGE || id > CONTINUOUS)
                {
                return State.UNKNOWN;
                }
            if (unavailable != null)
                {
                return unavailable;
                }
            if (owners.isEmpty())
                {
                return State.UNAVAILABLE;
                }
            if (readOnly && (id == BULK_EXPIRY || id == IF_ABSENT_EXPIRY)
                    || id == BULK_EXPIRY && !binaryCompatible)
                {
                return State.UNSUPPORTED;
                }

            State result = State.SUPPORTED;
            for (Owner owner : owners.values())
                {
                State state = owner.state(id);
                if (state == State.UNSUPPORTED)
                    {
                    return state;
                    }
                if (state != State.SUPPORTED)
                    {
                    result = State.UNKNOWN;
                    }
                }
            return result;
            }
        }

    private volatile long m_generation;
    private Observation m_observation;
    private final Map<Integer, ByteString> f_guards = new HashMap<>();
    }
