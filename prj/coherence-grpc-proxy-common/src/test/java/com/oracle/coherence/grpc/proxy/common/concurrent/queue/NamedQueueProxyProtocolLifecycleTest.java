/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy.common.concurrent.queue;

import com.oracle.coherence.grpc.messages.concurrent.queue.v1.NamedQueueResponse;
import com.oracle.coherence.grpc.messages.concurrent.queue.v1.NamedQueueResponseType;
import com.tangosol.net.NamedQueue;
import com.tangosol.util.Binary;
import com.tangosol.util.MapListener;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Queue identifier retirement and deactivation callback ordering.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
class NamedQueueProxyProtocolLifecycleTest
    {
    @Test
    void shouldRetireBeforePublishingDestroyed()
        {
        TestProtocol protocol = new TestProtocol();
        NamedQueue<Binary> sibling = queue("sibling", () -> {});
        protocol.register("queue", 11, queue("queue", () -> {}));
        protocol.register("sibling", 12, sibling);
        protocol.events.action = event ->
            {
            assertTrue(protocol.retired(11));
            assertFalse(protocol.hasName("queue"));
            assertThrows(IllegalStateException.class, () -> protocol.lookup(11));
            assertSame(sibling, protocol.lookup(12));
            };

        protocol.listener(11).entryDeleted(null);

        assertEquals(1, protocol.events.values.size());
        assertEquals(NamedQueueResponseType.Destroyed, protocol.events.values.get(0).getType());
        assertEquals(11, protocol.events.values.get(0).getQueueId());
        }

    @Test
    void shouldPreserveReplacementWhenOldCallbackArrives()
        {
        TestProtocol protocol = new TestProtocol();
        protocol.register("logical-name", 21, queue("physical-name", () -> {}));
        MapListener listener = protocol.listener(21);
        Observer completed = new Observer();
        protocol.destroy(21, completed);
        assertEquals(1, completed.completions);
        assertFalse(protocol.hasName("logical-name"));

        NamedQueue<Binary> replacement = queue("physical-name", () -> {});
        protocol.register("logical-name", 22, replacement);
        listener.entryDeleted(null);

        assertEquals(22, protocol.id("logical-name"));
        assertSame(replacement, protocol.lookup(22));
        assertTrue(protocol.retired(21));
        }

    @Test
    void shouldNotRetireOnTruncate()
        {
        TestProtocol protocol = new TestProtocol();
        NamedQueue<Binary> queue = queue("queue", () -> {});
        protocol.register("queue", 31, queue);

        protocol.listener(31).entryUpdated(null);

        assertSame(queue, protocol.lookup(31));
        assertEquals(31, protocol.id("queue"));
        assertFalse(protocol.retired(31));
        assertEquals(NamedQueueResponseType.Truncated, protocol.events.values.get(0).getType());
        }

    @Test
    void shouldAllowDestroyCallbackOnAnotherThread()
        {
        TestProtocol protocol = new TestProtocol();
        MapListener listener = protocol.listener(41);
        protocol.register("queue", 41, queue("queue", () ->
            {
            FutureTask<Void> callback = new FutureTask<>(() ->
                {
                listener.entryDeleted(null);
                return null;
                });
            Thread thread = new Thread(callback, "queue-destroy-callback");
            thread.setDaemon(true);
            thread.start();
            try
                {
                callback.get(5, TimeUnit.SECONDS);
                }
            catch (Exception e)
                {
                throw new AssertionError("destroy blocked its deactivation callback", e);
                }
            }));
        Observer completed = new Observer();

        protocol.destroy(41, completed);

        assertTrue(protocol.retired(41));
        assertFalse(protocol.hasName("queue"));
        assertEquals(1, protocol.events.values.size());
        assertEquals(1, completed.completions);
        }

    @Test
    void shouldRetainHandleWhenDestroyFails()
        {
        TestProtocol protocol = new TestProtocol();
        RuntimeException failure = new IllegalStateException("destroy failed");
        NamedQueue<Binary> queue = queue("queue", () -> {throw failure;});
        protocol.register("queue", 51, queue);
        Observer completed = new Observer();

        assertSame(failure, assertThrows(IllegalStateException.class, () -> protocol.destroy(51, completed)));

        assertSame(queue, protocol.lookup(51));
        assertEquals(51, protocol.id("queue"));
        assertFalse(protocol.retired(51));
        assertEquals(0, completed.completions);
        }

    @SuppressWarnings("unchecked")
    private static NamedQueue<Binary> queue(String name, Runnable destroy)
        {
        return (NamedQueue<Binary>) Proxy.newProxyInstance(NamedQueue.class.getClassLoader(),
                new Class<?>[]{NamedQueue.class}, (proxy, method, args) ->
                    {
                    switch (method.getName())
                        {
                        case "getName": return name;
                        case "isActive": return true;
                        case "destroy": destroy.run(); return null;
                        case "toString": return name;
                        default: throw new AssertionError("unexpected method " + method);
                        }
                    });
        }

    private static class TestProtocol extends NamedQueueProxyProtocol
        {
        final Observer events = new Observer();

        TestProtocol()
            {
            m_eventObserver = events;
            }

        void register(String name, int id, NamedQueue<Binary> queue)
            {
            m_mapQueue.put(name, id);
            m_aQueue.set(id, queue);
            }

        MapListener listener(int id) {return new QueueCacheListener(id);}
        NamedQueue<Binary> lookup(int id) {return assertQueue(id);}
        boolean retired(int id) {return m_destroyedIds.contains(id);}
        boolean hasName(String name) {return m_mapQueue.containsKey(name);}
        int id(String name) {return m_mapQueue.get(name);}
        void destroy(int id, Observer observer) {onDestroyQueue(id, observer);}
        }

    private static class Observer implements StreamObserver<NamedQueueResponse>
        {
        final List<NamedQueueResponse> values = new ArrayList<>();
        Consumer<NamedQueueResponse> action = event -> {};
        int completions;

        public void onNext(NamedQueueResponse value)
            {
            action.accept(value);
            values.add(value);
            }

        public void onError(Throwable error) {throw new AssertionError(error);}
        public void onCompleted() {completions++;}
        }
    }
