/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc.proxy.common.cache;

import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.cache.v1.ResponseType;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerResponse;
import com.oracle.coherence.grpc.proxy.common.v0.MapListenerProxy;
import com.oracle.coherence.grpc.proxy.common.v0.NamedCacheService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.ViewMap;
import com.tangosol.util.MapEvent;

import io.grpc.stub.StreamObserver;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests false and actual deactivation events delivered by ViewMap.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class CacheDeactivationSemanticsTest
    {
    @Test
    void shouldNotReportReleaseOrServiceShutdownAsDestroyedInV0()
        {
        TestViewMap view = view("release-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);
        view.getDeactivationListeners().add(proxy.getDeactivationListener());

        view.invalidate(false);

        assertFalse(view.isDestroyed());
        assertEquals(0, proxy.destroyCalls.get());
        assertTrue(observer.values.isEmpty());
        assertFalse(observer.completed);
        }

    @Test
    void shouldReportActualDestroyInV0() throws InterruptedException
        {
        TestViewMap view = view("destroy-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);
        view.getDeactivationListeners().add(proxy.getDeactivationListener());

        view.invalidate(true);

        assertTrue(observer.valueLatch.await(5, TimeUnit.SECONDS));
        assertTrue(observer.completeLatch.await(5, TimeUnit.SECONDS));
        assertTrue(view.isDestroyed());
        assertEquals(1, proxy.destroyCalls.get());
        assertEquals(1, observer.values.size());
        assertTrue(observer.values.get(0).hasDestroyed());
        assertEquals("destroy-v0", observer.values.get(0).getDestroyed().getCache());
        assertTrue(observer.completed);
        }

    @Test
    void shouldStillReportTruncateInV0()
        {
        TestViewMap view = view("truncate-v0");
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        RecordingV0Proxy proxy = new RecordingV0Proxy(observer);

        proxy.getDeactivationListener().entryUpdated(new MapEvent(view, MapEvent.ENTRY_UPDATED, null, null, null));

        assertEquals(1, observer.values.size());
        assertTrue(observer.values.get(0).hasTruncated());
        assertEquals("truncate-v0", observer.values.get(0).getTruncated().getCache());
        assertFalse(observer.completed);
        }

    @Test
    void shouldNotReportReleaseOrServiceShutdownAsDestroyedInV1()
        {
        TestViewMap view = view("release-v1");
        RecordingObserver<NamedCacheResponse> observer = new RecordingObserver<>();
        ExposedV1Protocol protocol = new ExposedV1Protocol(observer);
        view.getDeactivationListeners().add(protocol.listener(7));

        view.invalidate(false);

        assertFalse(view.isDestroyed());
        assertTrue(observer.values.isEmpty());
        assertFalse(observer.completed);
        }

    @Test
    void shouldReportActualDestroyInV1()
        {
        TestViewMap view = view("destroy-v1");
        RecordingObserver<NamedCacheResponse> observer = new RecordingObserver<>();
        ExposedV1Protocol protocol = new ExposedV1Protocol(observer);
        view.getDeactivationListeners().add(protocol.listener(8));

        view.invalidate(true);

        assertTrue(view.isDestroyed());
        assertEquals(1, observer.values.size());
        assertEquals(ResponseType.Destroyed, observer.values.get(0).getType());
        assertEquals(8, observer.values.get(0).getCacheId());
        assertFalse(observer.completed);
        }

    @Test
    void shouldStillReportTruncateInV1()
        {
        TestViewMap view = view("truncate-v1");
        RecordingObserver<NamedCacheResponse> observer = new RecordingObserver<>();
        ExposedV1Protocol protocol = new ExposedV1Protocol(observer);

        protocol.listener(9).entryUpdated(new MapEvent(view, MapEvent.ENTRY_UPDATED, null, null, null));

        assertEquals(1, observer.values.size());
        assertEquals(ResponseType.Truncated, observer.values.get(0).getType());
        assertEquals(9, observer.values.get(0).getCacheId());
        assertFalse(observer.completed);
        }

    private static TestViewMap view(String name)
        {
        return new TestViewMap(name);
        }

    private static class TestViewMap extends ViewMap
        {
        TestViewMap(String name)
            {
            super(null, null, true);
            setCacheName(name);
            }
        }

    private static class RecordingObserver<T> implements StreamObserver<T>
        {
        private final List<T> values = new CopyOnWriteArrayList<>();
        private final CountDownLatch valueLatch = new CountDownLatch(1);
        private final CountDownLatch completeLatch = new CountDownLatch(1);
        private volatile boolean completed;

        @Override
        public void onNext(T value)
            {
            values.add(value);
            valueLatch.countDown();
            }

        @Override
        public void onError(Throwable error)
            {
            throw new AssertionError(error);
            }

        @Override
        public void onCompleted()
            {
            completed = true;
            completeLatch.countDown();
            }
        }

    private static class RecordingV0Proxy extends MapListenerProxy
        {
        private final AtomicInteger destroyCalls = new AtomicInteger();

        RecordingV0Proxy(StreamObserver<MapListenerResponse> observer)
            {
            super(service(), observer, 0);
            }

        @Override
        protected void onCacheDestroyed(String cacheName)
            {
            destroyCalls.incrementAndGet();
            super.onCacheDestroyed(cacheName);
            }
        }

    private static NamedCacheService service()
        {
        InvocationHandler handler = new InvocationHandler()
            {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args)
                {
                Class<?> type = method.getReturnType();
                if (type == boolean.class)
                    {
                    return false;
                    }
                if (type == int.class)
                    {
                    return 0;
                    }
                if (type == long.class)
                    {
                    return 0L;
                    }
                return null;
                }
            };
        return (NamedCacheService) Proxy.newProxyInstance(NamedCacheService.class.getClassLoader(),
                new Class<?>[]{NamedCacheService.class}, handler);
        }

    private static class ExposedV1Protocol extends NamedCacheProxyProtocol
        {
        ExposedV1Protocol(StreamObserver<NamedCacheResponse> observer)
            {
            m_eventObserver = observer;
            }

        com.tangosol.util.MapListener listener(int cacheId)
            {
            return new CacheListener(cacheId);
            }
        }
    }
