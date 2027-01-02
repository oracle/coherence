/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Message;

import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesRequest;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapability;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapability.State;
import com.oracle.coherence.grpc.messages.cache.v1.ContinuousAggregationRequest;
import com.oracle.coherence.grpc.messages.cache.v1.GuardedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.PutAllRequest;
import com.oracle.coherence.grpc.messages.cache.v1.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.proxy.common.cache.CacheCapabilities.Identity;
import com.oracle.coherence.grpc.proxy.common.cache.CacheCapabilities.Observation;
import com.oracle.coherence.grpc.proxy.common.cache.CacheCapabilities.Owner;

import io.grpc.StatusRuntimeException;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.oracle.coherence.grpc.messages.cache.v1.CacheCapability.State.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheCapabilitiesTest
    {
    @Test
    void requiresAnExactIntegerAdvertisement()
        {
        for (Object value : List.of(1L, true, "1", 1.0, 2, -1))
            {
            assertEquals(UNKNOWN, CacheCapabilities.advertised(Map.of("v", value), "v"));
            }
        assertEquals(UNKNOWN, CacheCapabilities.advertised(null, "v"));
        assertEquals(UNKNOWN, CacheCapabilities.advertised(Map.of(), "v"));
        assertEquals(UNSUPPORTED, CacheCapabilities.advertised(Map.of("v", 0), "v"));
        assertEquals(SUPPORTED, CacheCapabilities.advertised(Map.of("v", 1), "v"));
        }

    @Test
    void returnsOneOrderedResultIncludingUnknownUnsignedIds()
        {
        var ids = List.of(-1, 5, 4, 3, 1, 2, Integer.MIN_VALUE);
        var results = registry.discover(probe(ids), () -> live).getResultsList();
        assertEquals(ids, results.stream().map(CacheCapability::getOperation).toList());
        assertEquals(List.of(UNKNOWN, UNSUPPORTED, SUPPORTED, SUPPORTED, SUPPORTED, SUPPORTED, UNKNOWN),
                results.stream().map(CacheCapability::getState).toList());
        results.forEach(r -> assertEquals(r.getState() == SUPPORTED ? 16 : 0, r.getGuard().size()));
        assertEquals(4, results.stream().map(CacheCapability::getGuard).filter(b -> !b.isEmpty()).distinct().count());
        }

    @Test
    void rejectsMalformedListsBeforeInspection()
        {
        for (var ids : List.of(List.<Integer>of(), List.of(0), List.of(1, 1), List.of(3, -1, -1),
                IntStream.rangeClosed(1, 33).boxed().toList()))
            {
            assertThrows(StatusRuntimeException.class,
                    () -> registry.discover(probe(ids), () -> fail("invalid discovery inspected service")));
            }
        assertEquals(32, registry.discover(probe(IntStream.rangeClosed(1, 32).boxed().toList()),
                () -> live).getResultsCount());
        }

    @Test
    void distinguishesIndependentOwnerEvidence()
        {
        var older = new Owner("second", 2, SUPPORTED, UNKNOWN, UNSUPPORTED, SUPPORTED);
        var mixed = observe(Map.of(1, owner, 2, older));
        assertEquals(SUPPORTED, mixed.state(1));
        assertEquals(UNKNOWN, mixed.state(2));
        assertEquals(UNSUPPORTED, mixed.state(3));
        assertEquals(SUPPORTED, mixed.state(4));
        assertEquals(UNSUPPORTED, mixed.state(5));
        assertEquals(UNKNOWN, mixed.state(234));
        assertEquals(UNAVAILABLE, observe(Map.of()).state(1));
        }

    @Test
    void accountsForRouteRestrictions()
        {
        Observation readOnly = new Observation(cache, service, 1, 1, live.owners(), true, true, null);
        Observation incompatible = new Observation(cache, service, 1, 1, live.owners(), false, false, null);
        assertEquals(SUPPORTED, readOnly.state(1));
        assertEquals(UNSUPPORTED, readOnly.state(2));
        assertEquals(UNSUPPORTED, readOnly.state(3));
        assertEquals(UNSUPPORTED, incompatible.state(2));
        assertEquals(SUPPORTED, incompatible.state(3));
        }

    @Test
    void rejectsMovementDuringDiscoveryOrDispatch()
        {
        var move = new AtomicInteger();
        var older = observe(Map.of(1, owner, 2, owner));
        var response = registry.discover(probe(List.of(1, 2, 3, 4, 5, 6)),
                () -> move.incrementAndGet() == 1 ? live : older);
        assertEquals(List.of(UNAVAILABLE, UNAVAILABLE, UNAVAILABLE, UNAVAILABLE, UNSUPPORTED, UNKNOWN),
                response.getResultsList().stream().map(CacheCapability::getState).toList());
        response.getResultsList().forEach(r -> assertTrue(r.getGuard().isEmpty()));
        var request = bulk();
        assertThrows(StatusRuntimeException.class,
                () -> registry.validate(request, () -> move.incrementAndGet() == 3 ? live : older));
        assertThrows(StatusRuntimeException.class, () -> registry.validate(request, () -> live));
        }

    @Test
    void invalidationDuringSamplingCannotPublishAnOldGuard()
        {
        var response = registry.discover(probe(List.of(1)), () ->
            {
            registry.invalidate();
            return live;
            });
        assertEquals(UNAVAILABLE, response.getResults(0).getState());
        assertTrue(response.getResults(0).getGuard().isEmpty());
        }

    @Test
    void sameIdsCannotReviveAReplacedServiceCacheOrMember()
        {
        var changed = new Owner("first", 2, SUPPORTED, SUPPORTED, SUPPORTED, SUPPORTED);
        for (var other : List.of(
                new Observation(new Identity(new String("cache")), service, 1, 1, live.owners(), false, true, null),
                new Observation(cache, new Identity(new String("service")), 1, 1, live.owners(), false, true, null),
                new Observation(cache, service, 2, 1, live.owners(), false, true, null),
                new Observation(cache, service, 1, 2, live.owners(), false, true, null),
                observe(Map.of(1, changed)), Observation.absent(UNAVAILABLE), Observation.absent(UNKNOWN)))
            {
            var request = bulk();
            assertThrows(StatusRuntimeException.class, () -> registry.validate(request, () -> other));
            assertThrows(StatusRuntimeException.class, () -> registry.validate(request, () -> live));
            assertNotEquals(request.getGuard(), bulk().getGuard());
            }
        }

    @Test
    void noGuardTransferToAnotherStreamOrCache()
        {
        var request = bulk();
        var peer = new CacheCapabilities();
        peer.discover(probe(List.of(2)), () -> live);
        assertThrows(StatusRuntimeException.class, () -> peer.validate(request, () -> live));
        registry.invalidate();
        assertThrows(StatusRuntimeException.class, () -> registry.validate(request, () -> live));
        }

    @Test
    void concurrentProbesDoNotRevokeUnchangedGuards()
        {
        var current = bulk();
        IntStream.range(0, 64).parallel().forEach(i ->
            {
            assertEquals(current, bulk());
            assertEquals(NamedCacheRequestType.PutAll, registry.validate(current, () -> live));
            });
        }

    @Test
    void rejectsWrongOperationBodyOrGuard()
        {
        var request = bulk();
        for (var invalid : List.of(request.toBuilder().clearMessage().build(),
                request.toBuilder().setOperation(5).build(), request.toBuilder().clearGuard().build(),
                request.toBuilder().setGuard(ByteString.copyFrom(new byte[17])).build(),
                request.toBuilder().setMessage(Any.pack(PutRequest.getDefaultInstance())).build(),
                request.toBuilder().setOperation(3).setMessage(Any.pack(PutRequest.newBuilder().setTtl(-1).build())).build()))
            {
            assertThrows(StatusRuntimeException.class, () -> registry.validate(invalid, () -> live));
            }
        assertEquals(NamedCacheRequestType.PutAll, registry.validate(request, () -> live));
        }

    @Test
    void limitsExpiryToPositiveAndNever()
        {
        for (long ttl : new long[] {Long.MIN_VALUE, -2, -1, 0, 1, 5000})
            {
            var all = guarded(2, PutAllRequest.newBuilder().setTtl(ttl).build());
            var absent = guarded(3, PutRequest.newBuilder().setTtl(ttl).build());
            if (ttl == -1 || ttl > 0)
                {
                assertEquals(NamedCacheRequestType.PutAll, registry.validate(all, () -> live));
                assertEquals(NamedCacheRequestType.PutIfAbsent, registry.validate(absent, () -> live));
                }
            else
                {
                assertThrows(StatusRuntimeException.class, () -> registry.validate(all, () -> live));
                assertThrows(StatusRuntimeException.class, () -> registry.validate(absent, () -> live));
                }
            }
        }

    @Test
    void releaseAndInvalidContinuousOperationsCannotUseTheGuard()
        {
        var bytes = ByteString.copyFrom(new byte[16]);
        var release = guarded(1, QueryPageRequest.newBuilder().setReleaseQueryId(bytes).build());
        var next = guarded(1, QueryPageRequest.newBuilder().setContinuation(bytes).build());
        assertThrows(StatusRuntimeException.class, () -> registry.validate(release, () -> live));
        assertEquals(NamedCacheRequestType.QueryPage, registry.validate(next, () -> live));
        var invalid = guarded(4, ContinuousAggregationRequest.newBuilder().setOperationValue(99).build());
        assertThrows(StatusRuntimeException.class, () -> registry.validate(invalid, () -> live));
        for (int op : List.of(1, 2, 3))
            {
            var valid = guarded(4, ContinuousAggregationRequest.newBuilder().setOperationValue(op).build());
            assertEquals(NamedCacheRequestType.ContinuousAggregation, registry.validate(valid, () -> live));
            }
        }

    private GuardedCacheRequest bulk()
        {
        return guarded(2, PutAllRequest.newBuilder().setTtl(1000).build());
        }

    private GuardedCacheRequest guarded(int id, Message payload)
        {
        var capability = registry.discover(probe(List.of(id)), () -> live).getResults(0);
        return GuardedCacheRequest.newBuilder().setOperation(id).setGuard(capability.getGuard())
                .setMessage(Any.pack(payload)).build();
        }

    private CacheCapabilitiesRequest probe(List<Integer> ids)
        {
        return CacheCapabilitiesRequest.newBuilder().addAllOperations(ids).build();
        }

    private Observation observe(Map<Integer, Owner> owners)
        {
        return new Observation(cache, service, 1, 1, owners, false, true, null);
        }

    private final CacheCapabilities registry = new CacheCapabilities();
    private final Identity cache = new Identity("cache");
    private final Identity service = new Identity("service");
    private final Owner owner = new Owner("first", 1, SUPPORTED, SUPPORTED, SUPPORTED, SUPPORTED);
    private final Observation live = observe(Map.of(1, owner));
    }
