/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.ByteString;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageDefinition;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageResponse;
import com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue;

import com.oracle.coherence.grpc.ErrorsHelper;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests connection-local query admission, replay and lifecycle bounds.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
class QueryPageRegistryTest
    {
    @Test
    void shouldReplayOpenLatestAndFinalPageWithoutSelectingAgain()
        {
        AtomicLong clock = new AtomicLong(100);
        try (QueryPageRegistry registry = registry(clock))
            {
            Object identity = new Object();
            AtomicInteger selected = new AtomicInteger();
            QueryPageRequest open = open(1);
            QueryPageResponse first = fetch(registry, 7, identity, open, f ->
                {
                selected.incrementAndGet();
                return page(f, false);
                });
            assertEquals(first, fetch(registry, 7, identity, open, f -> fail("open reselected")));
            QueryPageRequest next = next(first);
            QueryPageResponse last = fetch(registry, 7, identity, next, f ->
                {
                selected.incrementAndGet();
                assertEquals(1, f.ordinal);
                return page(f, true);
                });
            assertTrue(last.getEnd());
            assertTrue(last.getContinuation().isEmpty());
            assertEquals(last, fetch(registry, 7, identity, next, f -> fail("EOF reselected")));
            assertEquals(2, selected.get());
            assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 7, identity, open, f -> page(f, false)));
            }
        }

    @Test
    void shouldReplayEmptyTerminalPage()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            QueryPageResponse response = fetch(registry, 1, identity, open(1), f -> empty(f));
            assertTrue(response.getEnd());
            assertEquals(0, response.getEntriesCount());
            assertEquals(response, fetch(registry, 1, identity, open(1), f -> fail("empty page reselected")));
            }
        }

    @Test
    void shouldRejectChangedControlsForeignCacheAndReplacedIncarnation()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            QueryPageRequest request = open(1);
            QueryPageResponse page = fetch(registry, 1, identity, request, f -> page(f, false));
            QueryPageRequest changed = request.toBuilder().setOpen(request.getOpen().toBuilder().setDescending(true)).build();
            assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 1, identity, changed, f -> fail()));
            assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 2, identity, next(page), f -> fail()));
            assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 1, new Object(), next(page), f -> fail()));
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, request, f -> fail()));
            }
        }

    @Test
    void shouldExpireAtFixedDeadlineWithoutRefreshingOnReplay()
        {
        AtomicLong clock = new AtomicLong();
        try (QueryPageRegistry registry = registry(clock))
            {
            Object identity = new Object();
            QueryPageResponse response = fetch(registry, 1, identity, open(1), f -> page(f, true));
            clock.set(QueryPageRegistry.LIFETIME_MILLIS - 1);
            assertEquals(response, fetch(registry, 1, identity, open(1), f -> fail()));
            clock.incrementAndGet();
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(1), f -> fail()));
            }
        }

    @Test
    void shouldRejectEarlierTokenAfterNextPageCommitted()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            QueryPageResponse first = fetch(registry, 1, identity, open(1), f -> page(f, false));
            QueryPageResponse second = fetch(registry, 1, identity, next(first), f -> page(f, false));
            fetch(registry, 1, identity, next(second), f -> page(f, true));
            assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 1, identity, next(first), f -> fail()));
            }
        }

    @Test
    void shouldNotAdvanceOnSelectionFailure()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            QueryPageResponse first = fetch(registry, 1, identity, open(1), f -> page(f, false));
            assertThrows(IllegalStateException.class, () -> fetch(registry, 1, identity, next(first), f ->
                {
                throw new IllegalStateException("storage failure");
                }));
            assertEquals(first, fetch(registry, 1, identity, open(1), f -> fail()));
            QueryPageResponse second = fetch(registry, 1, identity, next(first), f -> page(f, true));
            assertEquals(1, second.getOrdinal());
            }
        }

    @Test
    void shouldDiscardReleasedInflightFetchAndAllowSiblingQueries() throws Exception
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            CompletableFuture<QueryPageRegistry.Page> selection = new CompletableFuture<>();
            java.util.concurrent.atomic.AtomicReference<QueryPageRegistry.Fetch> admitted =
                    new java.util.concurrent.atomic.AtomicReference<>();
            CompletableFuture<QueryPageResponse> pending = registry.fetch(1, identity, open(1), f ->
                {
                admitted.set(f);
                return selection;
                });
            assertFalse(pending.isDone());
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(1), f -> fail()));
            assertTrue(fetch(registry, 2, new Object(), open(2), f -> page(f, true)).getEnd());
            registry.release(1, id(1));
            registry.release(1, id(1));
            selection.complete(page(admitted.get(), false));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(1), f -> fail()));
            }
        }

    @Test
    void shouldCountReleasedSelectionsUntilTheirWorkCompletes()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            java.util.List<Runnable> completions = new java.util.ArrayList<>();
            for (int i = 0; i < QueryPageRegistry.MAX_ACTIVE; i++)
                {
                CompletableFuture<QueryPageRegistry.Page> selection = new CompletableFuture<>();
                registry.fetch(1, identity, open(i), f ->
                    {
                    completions.add(() -> selection.complete(page(f, true)));
                    return selection;
                    });
                registry.release(1, id(i));
                }
            assertRefusal(Status.Code.RESOURCE_EXHAUSTED, () -> fetch(registry, 1, identity, open(1000), f -> fail()));
            completions.forEach(Runnable::run);
            assertTrue(fetch(registry, 1, identity, open(1000), f -> page(f, true)).getEnd());
            }
        }

    @Test
    void shouldDiscardAsyncCompletionAfterExpiry()
        {
        AtomicLong clock = new AtomicLong();
        try (QueryPageRegistry registry = registry(clock))
            {
            CompletableFuture<QueryPageRegistry.Page> selection = new CompletableFuture<>();
            java.util.concurrent.atomic.AtomicReference<QueryPageRegistry.Fetch> admitted =
                    new java.util.concurrent.atomic.AtomicReference<>();
            CompletableFuture<QueryPageResponse> pending = registry.fetch(1, new Object(), open(1), f ->
                {
                admitted.set(f);
                return selection;
                });
            clock.set(QueryPageRegistry.LIFETIME_MILLIS);
            selection.complete(page(admitted.get(), true));
            assertThrows(java.util.concurrent.CompletionException.class, pending::join);
            }
        }

    @Test
    void shouldInvalidateAllQueriesOnCacheLifecycleChange()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            fetch(registry, 1, identity, open(1), f -> page(f, true));
            fetch(registry, 1, identity, open(2), f -> page(f, false));
            registry.invalidate(1);
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(1), f -> fail()));
            assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(2), f -> fail()));
            }
        }

    @Test
    void shouldRememberReleaseThatOvertakesOpenAndRejectClosedConnection()
        {
        QueryPageRegistry registry = registry(new AtomicLong());
        Object identity = new Object();
        registry.release(1, id(1));
        assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(1), f -> fail()));
        registry.close();
        assertRefusal(Status.Code.FAILED_PRECONDITION, () -> fetch(registry, 1, identity, open(2), f -> fail()));
        }

    @Test
    void shouldBoundActiveQueriesAndConnectionLifetimeIds()
        {
        AtomicLong clock = new AtomicLong();
        try (QueryPageRegistry registry = registry(clock))
            {
            Object identity = new Object();
            for (int i = 0; i < QueryPageRegistry.MAX_ACTIVE; i++)
                {
                fetch(registry, 1, identity, open(i), f -> page(f, true));
                }
            assertRefusal(Status.Code.RESOURCE_EXHAUSTED, () -> fetch(registry, 1, identity, open(1000), f -> fail()));
            clock.addAndGet(QueryPageRegistry.LIFETIME_MILLIS);
            for (int i = QueryPageRegistry.MAX_ACTIVE; i < QueryPageRegistry.MAX_IDS; i++)
                {
                fetch(registry, 1, identity, open(i), f -> page(f, true));
                registry.release(1, id(i));
                }
            assertRefusal(Status.Code.RESOURCE_EXHAUSTED, () -> fetch(registry, 1, identity, open(1000), f -> fail()));
            }
        }

    @Test
    void shouldRejectInvalidLimitsBeforeSelection()
        {
        try (QueryPageRegistry registry = registry(new AtomicLong()))
            {
            Object identity = new Object();
            QueryPageDefinition base = open(1).getOpen();
            for (QueryPageDefinition definition : new QueryPageDefinition[] {
                    base.toBuilder().setRowLimit(0).build(), base.toBuilder().setRowLimit(-1).build(),
                    base.toBuilder().setByteLimit(255).build(), base.toBuilder().setByteLimit(-1).build(),
                    base.toBuilder().setTimeoutMillis(30_001).build(), base.toBuilder().setTargetValue(0).build(),
                    base.toBuilder().setTargetValue(3).build(), base.toBuilder().setQueryId(ByteString.EMPTY).build()})
                {
                assertRefusal(Status.Code.INVALID_ARGUMENT, () -> fetch(registry, 1, identity,
                        QueryPageRequest.newBuilder().setOpen(definition).build(), f -> fail()));
                }
            }
        }

    private static void assertRefusal(Status.Code code, Executable action)
        {
        StatusRuntimeException failure = assertThrows(StatusRuntimeException.class, action);
        assertEquals(code, failure.getStatus().getCode());
        assertNull(failure.getCause());
        var message = ErrorsHelper.createErrorMessage(failure, new DefaultSerializer(),
                GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        assertEquals(failure.getStatus().getDescription(), message.getMessage());
        assertTrue(message.getError().isEmpty());
        }

    private static QueryPageResponse fetch(QueryPageRegistry registry, int cacheId, Object identity,
            QueryPageRequest request, java.util.function.Function<QueryPageRegistry.Fetch, QueryPageRegistry.Page> select)
        {
        try
            {
            return registry.fetch(cacheId, identity, request,
                    f -> CompletableFuture.completedFuture(select.apply(f))).join();
            }
        catch (java.util.concurrent.CompletionException e)
            {
            if (e.getCause() instanceof RuntimeException)
                {
                throw (RuntimeException) e.getCause();
                }
            throw e;
            }
        }

    private static QueryPageRegistry registry(AtomicLong clock)
        {
        return new QueryPageRegistry(clock::get, () -> 1_000_000, false);
        }

    private static ByteString id(int n)
        {
        return ByteString.copyFrom(ByteBuffer.allocate(16).putInt(n).array());
        }

    private static QueryPageRequest open(int n)
        {
        return QueryPageRequest.newBuilder().setOpen(QueryPageDefinition.newBuilder().setQueryId(id(n))
                .setTarget(QueryPageDefinition.OrderingTarget.Value).setRowLimit(2).setByteLimit(1024)
                .setTimeoutMillis(1000)).build();
        }

    private static QueryPageRequest next(QueryPageResponse response)
        {
        return QueryPageRequest.newBuilder().setContinuation(response.getContinuation()).build();
        }

    private static QueryPageRegistry.Page empty(QueryPageRegistry.Fetch fetch)
        {
        return new QueryPageRegistry.Page(response(fetch).setEnd(true).build(), null);
        }

    private static QueryPageRegistry.Page page(QueryPageRegistry.Fetch fetch, boolean end)
        {
        QueryPageResponse.Builder response = response(fetch).setEnd(end).addEntries(BinaryKeyAndValue.newBuilder()
                .setKey(ByteString.copyFromUtf8("key" + fetch.ordinal)).setValue(ByteString.copyFromUtf8("null")));
        if (!end) response.setContinuation(fetch.nextToken);
        return new QueryPageRegistry.Page(response.build(), null);
        }

    private static QueryPageResponse.Builder response(QueryPageRegistry.Fetch fetch)
        {
        return QueryPageResponse.newBuilder().setQueryId(fetch.definition.getQueryId()).setOrdinal(fetch.ordinal)
                .setExpiresAtMillis(fetch.expiresAt).setRowLimit(fetch.definition.getRowLimit())
                .setByteLimit(fetch.definition.getByteLimit());
        }
    }
