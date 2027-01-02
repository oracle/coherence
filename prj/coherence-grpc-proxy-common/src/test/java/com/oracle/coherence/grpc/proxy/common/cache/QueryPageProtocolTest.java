/*
 * Copyright (c) 2026, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.GrpcSecurityContext;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.messages.cache.v1.MapEventMessage;
import com.oracle.coherence.grpc.messages.cache.v1.ResponseType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageDefinition;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageResponse;

import com.tangosol.application.ContainerContext;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory;
import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.util.Binary;
import com.tangosol.util.ObservableHashMap;
import com.tangosol.internal.net.QueryPageSupport;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.AsyncNamedCache;
import com.tangosol.net.CacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;
import com.tangosol.util.aggregator.PriorityAggregator;

import io.grpc.Context;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.security.auth.Subject;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks asynchronous page admission, cancellation and callback context.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class QueryPageProtocolTest
    {
    @Test
    void shouldKeepTruncateLifecycleMarkersOutOfEntryEvents() throws Exception
        {
        for (boolean compatible : new boolean[] {false, true})
            {
            for (boolean markerFirst : new boolean[] {false, true})
                {
                Observer observer = new Observer();
                EventProtocol protocol = new EventProtocol(observer);
                try
                    {
                    NamedCacheProxyProtocol.ChannelStub channel = protocol.new ChannelStub(7, compatible);
                    NamedCacheFactory.MapEvent marker = new NamedCacheFactory.MapEvent();
                    marker.setTruncate(true);
                    if (markerFirst) channel.send(marker);
                    protocol.truncated(7);
                    if (!markerFirst) channel.send(marker);

                    assertEquals(1, observer.values.size());
                    NamedCacheResponse lifecycle = observer.values.get(0);
                    assertEquals(7, lifecycle.getCacheId());
                    assertEquals(ResponseType.Truncated, lifecycle.getType());
                    assertFalse(lifecycle.hasMessage());
                    assertEquals(0, observer.errors);
                    assertEquals(0, observer.complete);

                    NamedCacheFactory.MapEvent entry = new NamedCacheFactory.MapEvent();
                    entry.setId(com.tangosol.util.MapEvent.ENTRY_UPDATED);
                    entry.setKey(new Binary(new byte[] {1}));
                    entry.setValueOld(new Binary(new byte[] {2}));
                    entry.setValueNew(new Binary(new byte[] {3}));
                    entry.setSynthetic(true);
                    entry.setFilterIds(new long[] {11});
                    channel.send(entry);
                    assertEquals(2, observer.values.size());
                    NamedCacheResponse response = observer.values.get(1);
                    assertEquals(7, response.getCacheId());
                    assertEquals(ResponseType.MapEvent, response.getType());
                    MapEventMessage event = response.getMessage().unpack(MapEventMessage.class);
                    assertEquals(com.tangosol.util.MapEvent.ENTRY_UPDATED, event.getId());
                    assertEquals(ByteString.copyFrom(new byte[] {1}), event.getKey());
                    assertEquals(ByteString.copyFrom(new byte[] {2}), event.getOldValue());
                    assertEquals(ByteString.copyFrom(new byte[] {3}), event.getNewValue());
                    assertTrue(event.getSynthetic());
                    assertEquals(List.of(11L), event.getFilterIdsList());
                    }
                finally
                    {
                    protocol.close();
                    }
                }
            }
        }

    @Test
    void shouldInvalidatePagesBeforeAcknowledgingTruncate() throws Exception
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            Binary[] row = {new Binary(new byte[] {1}), new Binary(new byte[] {2})};
            protocol.selections.add(CompletableFuture.completedFuture(
                    new Object[] {Collections.singletonList(row), true}));
            Observer first = new Observer();
            protocol.query(open(1), first);
            assertEquals(1, first.complete);
            QueryPageResponse page = first.values.get(0).getMessage().unpack(QueryPageResponse.class);
            assertEquals(1, page.getEntriesCount());
            assertEquals(16, page.getContinuation().size());

            CompletableFuture<Object[]> pending = new CompletableFuture<>();
            protocol.selections.add(pending);
            Observer active = new Observer();
            protocol.query(open(2), active);
            assertEquals(0, active.complete);

            // Simulate a successful truncate with its lifecycle callback still queued.
            Observer ack = new Observer();
            protocol.truncate(ack);
            assertEquals(1, ack.complete);
            assertEquals(0, ack.errors);
            assertTrue(ack.values.isEmpty());

            QueryPageRequest next = QueryPageRequest.newBuilder().setContinuation(page.getContinuation()).build();
            assertSafeMessage(assertThrows(RuntimeException.class, () -> protocol.query(open(1), new Observer())),
                    "Query expired, was released, or its cache was invalidated");
            assertSafeMessage(assertThrows(RuntimeException.class, () -> protocol.query(next, new Observer())),
                    "Unknown or expired continuation");
            assertEquals(2, protocol.aggregateCalls);

            pending.complete(empty());
            assertEquals(1, active.errors);
            assertEquals(0, active.complete);
            assertTrue(active.values.isEmpty());
            assertSafeMessage(active.failure, "Query expired, was released, or its cache was invalidated");
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldKeepPagesOnFailedOrUnrelatedTruncate()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            protocol.selections.add(CompletableFuture.completedFuture(empty()));
            Observer first = new Observer();
            protocol.query(open(1), first);
            assertEquals(1, first.complete);

            Observer failed = new Observer();
            protocol.truncateFailure = new IllegalStateException("truncate failed");
            assertSame(protocol.truncateFailure,
                    assertThrows(IllegalStateException.class, () -> protocol.truncate(failed)));
            assertEquals(0, failed.complete);
            protocol.truncateFailure = null;

            protocol.proxy.setCacheId(2);
            Observer ack = new Observer();
            protocol.truncate(ack);
            assertEquals(1, ack.complete);
            protocol.proxy.setCacheId(1);
            Observer replay = new Observer();
            protocol.query(open(1), replay);
            assertEquals(1, replay.complete);
            assertEquals(first.values, replay.values);
            assertEquals(1, protocol.aggregateCalls);
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldReturnBeforeSelectionAndAllowReleaseAndSiblingQuery() throws Exception
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            CompletableFuture<Object[]> selection = new CompletableFuture<>();
            protocol.selections.add(selection);
            Observer first = new Observer();
            protocol.query(open(1), first);
            assertEquals(1, protocol.aggregateCalls);
            assertEquals(0, first.complete);
            assertTrue(first.values.isEmpty());

            Observer released = new Observer();
            protocol.query(QueryPageRequest.newBuilder().setReleaseQueryId(id(1)).build(), released);
            assertEquals(1, released.complete);
            assertEquals(0, released.errors);

            protocol.selections.add(CompletableFuture.completedFuture(empty()));
            Observer sibling = new Observer();
            protocol.query(open(2), sibling);
            assertEquals(1, sibling.complete);
            assertTrue(sibling.values.get(0).getMessage().unpack(QueryPageResponse.class).getEnd());

            selection.complete(empty());
            assertEquals(1, first.errors);
            assertSafeMessage(first.failure, "Query expired, was released, or its cache was invalidated");
            assertEquals(0, first.complete);
            assertTrue(first.values.isEmpty());
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldRestoreSubjectGrpcAndContainerContextOnCompletion() throws Exception
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            CompletableFuture<Object[]> selection = new CompletableFuture<>();
            protocol.selections.add(selection);
            Observer observer = new Observer();
            Context.current().withValue(REQUEST_CONTEXT, "query-context").run(() -> protocol.query(open(1), observer));
            assertNull(REQUEST_CONTEXT.get());
            assertNull(CONTAINER.get());
            CompletableFuture.runAsync(() -> selection.complete(empty())).get(5, TimeUnit.SECONDS);
            assertEquals(1, observer.complete);
            assertEquals(0, observer.errors);
            assertEquals("query-context", observer.context);
            assertSame(protocol.subject, observer.subject);
            assertEquals(Boolean.TRUE, observer.container);
            assertNull(REQUEST_CONTEXT.get());
            assertNull(CONTAINER.get());
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldRejectCompletionAfterConnectionCancellation()
        {
        TestProtocol protocol = new TestProtocol();
        try (Context.CancellableContext context = Context.current().withCancellation())
            {
            CompletableFuture<Object[]> selection = new CompletableFuture<>();
            protocol.selections.add(selection);
            Observer observer = new Observer();
            context.run(() -> protocol.query(open(1), observer));
            context.cancel(null);
            selection.complete(empty());
            assertEquals(1, observer.errors);
            assertEquals(0, observer.complete);
            assertTrue(observer.values.isEmpty());
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldExposeProtocolRefusalUnderSafeDisclosure()
        {
        for (int version : new int[] {1, 2})
            {
            TestProtocol protocol = new TestProtocol();
            try
                {
                protocol.m_nProtocolVersion = version;
                RuntimeException failure = assertThrows(RuntimeException.class,
                        () -> protocol.query(open(1), new Observer()));
                assertSafeMessage(failure, "ordered query pages require CacheService protocol version 3");
                assertEquals(0, protocol.aggregateCalls);
                }
            finally
                {
                protocol.close();
                }
            }
        }

    @Test
    void shouldExposeInvalidControlsUnderSafeDisclosure()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            QueryPageRequest invalid = open(1).toBuilder()
                    .setOpen(open(1).getOpen().toBuilder().setRowLimit(0)).build();
            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> protocol.query(invalid, new Observer()));
            assertSafeMessage(failure, "Invalid ordered query controls or limits");
            assertEquals(0, protocol.aggregateCalls);
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldExposeStorageOwnerRefusalUnderSafeDisclosure()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            protocol.ownerRefusal = "ordered query pages require support from every storage owner";
            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> protocol.query(open(1), new Observer()));
            assertSafeMessage(failure, protocol.ownerRefusal);
            assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, io.grpc.Status.fromThrowable(failure).getCode());
            assertEquals(0, protocol.aggregateCalls);
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldRejectPageWhenOwnersDisappearDuringSelection()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            CompletableFuture<Object[]> selection = new CompletableFuture<>();
            protocol.selections.add(selection);
            Observer observer = new Observer();
            protocol.query(open(1), observer);
            assertEquals(1, protocol.aggregateCalls);

            protocol.ownerRefusal = "ordered query pages require available storage owners";
            selection.complete(empty());

            assertEquals(1, observer.errors);
            assertEquals(0, observer.complete);
            assertTrue(observer.values.isEmpty());
            assertSafeMessage(observer.failure, protocol.ownerRefusal);
            assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, io.grpc.Status.fromThrowable(observer.failure).getCode());
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldKeepUnrelatedIdentityFailurePrivate()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            protocol.ownerRefusal = "private provider diagnostic";
            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> protocol.query(open(1), new Observer()));
            assertSafeMessage(failure, ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE);
            assertEquals(0, protocol.aggregateCalls);
            }
        finally
            {
            protocol.close();
            }
        }

    @Test
    void shouldKeepSelectionFailurePrivateUnderSafeDisclosure()
        {
        TestProtocol protocol = new TestProtocol();
        try
            {
            protocol.selections.add(CompletableFuture.failedFuture(
                    new IllegalArgumentException("private storage diagnostic")));
            Observer observer = new Observer();
            protocol.query(open(1), observer);
            assertEquals(1, observer.errors);
            assertEquals(0, observer.complete);
            assertTrue(observer.values.isEmpty());
            assertSafeMessage(observer.failure, ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE);
            }
        finally
            {
            protocol.close();
            }
        }

    private static void assertSafeMessage(Throwable failure, String expected)
        {
        assertNotNull(failure);
        var message = ErrorsHelper.createErrorMessage(failure, new DefaultSerializer(),
                GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_SAFE);
        assertEquals(expected, message.getMessage());
        assertTrue(message.getError().isEmpty(), "safe errors must not serialize a Throwable");
        }

    private static Object[] empty()
        {
        return new Object[] {Collections.emptyList(), false};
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

    private static <T> T stub(Class<T> type, InvocationHandler handler, Class<?>... additional)
        {
        Class<?>[] types = new Class<?>[additional.length + 1];
        types[0] = type;
        System.arraycopy(additional, 0, types, 1, additional.length);
        return (T) Proxy.newProxyInstance(type.getClassLoader(), types, handler);
        }

    private static class EventProtocol extends NamedCacheProxyProtocol
        {
        EventProtocol(Observer observer)
            {
            m_eventObserver = observer;
            }

        void truncated(int cacheId)
            {
            new CacheListener(cacheId).entryUpdated(new com.tangosol.util.MapEvent(
                    new ObservableHashMap(), com.tangosol.util.MapEvent.ENTRY_UPDATED, null, null, null));
            }
        }

    private static class TestProtocol extends NamedCacheProxyProtocol
        {
        TestProtocol()
            {
            m_nProtocolVersion = 3;
            m_serializer = new DefaultSerializer();
            proxy.setCacheId(1);
            CacheService cacheService = stub(CacheService.class, (p, method, args) -> m_serializer);
            AsyncNamedCache async = stub(AsyncNamedCache.class, (p, method, args) ->
                {
                assertEquals("aggregate", method.getName());
                PriorityAggregator priority = (PriorityAggregator) args[1];
                assertEquals(1000, priority.getRequestTimeoutMillis());
                assertEquals(1000, priority.getExecutionTimeoutMillis());
                aggregateCalls++;
                return selections.remove();
                });
            cache = stub(NamedCache.class, (p, method, args) ->
                {
                switch (method.getName())
                    {
                    case "getQueryPageIdentity":
                        if (ownerRefusal != null)
                            {
                            throw new UnsupportedOperationException(ownerRefusal);
                            }
                        return identity;
                    case "getCacheService": return cacheService;
                    case "async": return async;
                    default: throw new AssertionError("Unexpected synchronous cache call: " + method.getName());
                    }
                }, QueryPageSupport.class);
            ContainerContext container = stub(ContainerContext.class, (p, method, args) ->
                {
                assertEquals("runInDomainPartitionContext", method.getName());
                Boolean previous = CONTAINER.get();
                CONTAINER.set(true);
                try
                    {
                    return ((Callable<?>) args[0]).call();
                    }
                finally
                    {
                    if (previous == null) CONTAINER.remove();
                    else CONTAINER.set(previous);
                    }
                });
            com.tangosol.application.Context application = stub(com.tangosol.application.Context.class,
                    (p, method, args) -> container);
            GrpcService.Dependencies dependencies = stub(GrpcService.Dependencies.class,
                    (p, method, args) -> Optional.of(application));
            m_service = stub(GrpcService.class, (p, method, args) -> dependencies);
            }

        void truncate(Observer observer)
            {
            onTruncate(proxy, observer);
            }

        void query(QueryPageRequest request, Observer observer)
            {
            onQueryPage(proxy, NamedCacheRequest.newBuilder().setCacheId(1)
                    .setType(NamedCacheRequestType.QueryPage).setMessage(Any.pack(request)).build(), observer);
            }

        @Override
        protected NamedCache<?, ?> getNonPassThruCache(NamedCacheProxy ignored)
            {
            return cache;
            }

        @Override
        protected Subject getSubject()
            {
            return subject;
            }

        final Queue<CompletableFuture<Object[]>> selections = new ArrayDeque<>();
        RuntimeException truncateFailure;
        final NamedCacheProxy proxy = new NamedCacheProxy()
            {
            @Override
            public void truncate()
                {
                if (truncateFailure != null)
                    {
                    throw truncateFailure;
                    }
                }
            };
        final Object identity = new Object();
        final Subject subject = new Subject();
        final NamedCache cache;
        int aggregateCalls;
        String ownerRefusal;
        }

    private static class Observer implements StreamObserver<NamedCacheResponse>
        {
        @Override
        public void onNext(NamedCacheResponse value)
            {
            values.add(value);
            subject = GrpcSecurityContext.getCurrentSubject();
            context = REQUEST_CONTEXT.get();
            container = CONTAINER.get();
            }

        @Override
        public void onError(Throwable error)
            {
            errors++;
            failure = error;
            }

        @Override
        public void onCompleted()
            {
            complete++;
            }

        final List<NamedCacheResponse> values = new ArrayList<>();
        int complete;
        int errors;
        Throwable failure;
        Subject subject;
        String context;
        Boolean container;
        }

    private static final Context.Key<String> REQUEST_CONTEXT = Context.key("query-page-test");
    private static final ThreadLocal<Boolean> CONTAINER = new ThreadLocal<>();
    }
