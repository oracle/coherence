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
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.ViewMap;
import com.tangosol.internal.net.NamedCacheDeactivationListener;
import com.tangosol.net.ServiceInfo;
import com.tangosol.net.internal.ScopedCacheReferenceStore;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;

import io.grpc.stub.StreamObserver;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests destroy intent at the actual PartitionedCache to ViewMap callback.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class CacheServiceDestroyIntentTest
    {
    @Test
    void shouldKeepOrdinaryReleaseDistinctFromDestroyInV0()
        {
        Result<MapListenerResponse> result = runV0(Operation.RELEASE, "v0-release");

        assertFalse(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertTrue(result.responses.isEmpty());
        assertFalse(result.isCompleted());
        }

    @Test
    void shouldReportExplicitServiceDestroyInV0() throws InterruptedException
        {
        Result<MapListenerResponse> result = runV0(Operation.SERVICE_DESTROY, "v0-service-destroy");

        assertTrue(result.destroyCallback.await(5, TimeUnit.SECONDS));
        assertTrue(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertEquals(1, result.responses.size());
        assertTrue(result.responses.get(0).hasDestroyed());
        assertTrue(result.completeCallback.await(5, TimeUnit.SECONDS));
        assertTrue(result.isCompleted());
        }

    @Test
    void shouldReportViewDestroyInV0() throws InterruptedException
        {
        Result<MapListenerResponse> result = runV0(Operation.VIEW_DESTROY, "v0-view-destroy");

        assertTrue(result.destroyCallback.await(5, TimeUnit.SECONDS));
        assertTrue(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertEquals(1, result.responses.size());
        assertTrue(result.responses.get(0).hasDestroyed());
        assertTrue(result.completeCallback.await(5, TimeUnit.SECONDS));
        assertTrue(result.isCompleted());
        }

    @Test
    void shouldKeepOrdinaryReleaseDistinctFromDestroyInV1()
        {
        Result<NamedCacheResponse> result = runV1(Operation.RELEASE, "v1-release");

        assertFalse(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertTrue(result.responses.isEmpty());
        assertFalse(result.isCompleted());
        }

    @Test
    void shouldReportExplicitServiceDestroyInV1()
        {
        Result<NamedCacheResponse> result = runV1(Operation.SERVICE_DESTROY, "v1-service-destroy");

        assertTrue(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertEquals(1, result.responses.size());
        assertEquals(ResponseType.Destroyed, result.responses.get(0).getType());
        assertFalse(result.isCompleted());
        }

    @Test
    void shouldReportViewDestroyInV1()
        {
        Result<NamedCacheResponse> result = runV1(Operation.VIEW_DESTROY, "v1-view-destroy");

        assertTrue(result.destroyedAtCallback.get());
        assertTrue(result.referenceRemoved);
        assertEquals(1, result.responses.size());
        assertEquals(ResponseType.Destroyed, result.responses.get(0).getType());
        assertFalse(result.isCompleted());
        }

    private static Result<MapListenerResponse> runV0(Operation operation, String name)
        {
        TestService service = new TestService();
        TestViewMap view = new TestViewMap(name, service);
        RecordingObserver<MapListenerResponse> observer = new RecordingObserver<>();
        MapListenerProxy proxy = new MapListenerProxy(serviceStub(), observer, 0);
        CapturingDeactivationListener listener = new CapturingDeactivationListener(proxy.getDeactivationListener());
        view.getDeactivationListeners().add(listener);
        service.store.putCache(view, view.getClassLoader());

        apply(operation, service, view);
        boolean fReferenceRemoved = service.store.getCache(name, view.getClassLoader()) == null;
        return new Result<>(listener.destroyedAtCallback, observer, fReferenceRemoved);
        }

    private static Result<NamedCacheResponse> runV1(Operation operation, String name)
        {
        TestService service = new TestService();
        TestViewMap view = new TestViewMap(name, service);
        RecordingObserver<NamedCacheResponse> observer = new RecordingObserver<>();
        ExposedProtocol protocol = new ExposedProtocol(observer);
        CapturingDeactivationListener listener = new CapturingDeactivationListener(protocol.listener(7));
        view.getDeactivationListeners().add(listener);
        service.store.putCache(view, view.getClassLoader());

        apply(operation, service, view);
        boolean fReferenceRemoved = service.store.getCache(name, view.getClassLoader()) == null;
        return new Result<>(listener.destroyedAtCallback, observer, fReferenceRemoved);
        }

    private static void apply(Operation operation, TestService service, TestViewMap view)
        {
        switch (operation)
            {
            case RELEASE:
                service.releaseCache(view);
                break;
            case SERVICE_DESTROY:
                service.destroyCache(view);
                break;
            case VIEW_DESTROY:
                view.destroy();
                break;
            }
        }

    private static NamedCacheService serviceStub()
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

    private static ServiceInfo serviceInfo()
        {
        InvocationHandler handler = new InvocationHandler()
            {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args)
                {
                if (method.getName().equals("getServiceType"))
                    {
                    return "DistributedCache";
                    }
                if (method.getReturnType() == java.util.Set.class)
                    {
                    return Collections.emptySet();
                    }
                return null;
                }
            };
        return (ServiceInfo) Proxy.newProxyInstance(ServiceInfo.class.getClassLoader(),
                new Class<?>[]{ServiceInfo.class}, handler);
        }

    private enum Operation
        {
        RELEASE,
        SERVICE_DESTROY,
        VIEW_DESTROY
        }

    private static class TestViewMap extends ViewMap
        {
        private final TestService service;

        TestViewMap(String name, TestService service)
            {
            super(null, null, true);
            this.service = service;
            setCacheName(name);
            }

        @Override
        public com.tangosol.net.CacheService getCacheService()
            {
            return service;
            }
        }

    private static class TestService extends PartitionedCache
        {
        private final ScopedCacheReferenceStore store = new ScopedCacheReferenceStore();
        private final ServiceInfo info = serviceInfo();

        @Override
        public java.util.Map getReferencesBinaryMap()
            {
            return Collections.emptyMap();
            }

        @Override
        public ScopedCacheReferenceStore getScopedCacheStore()
            {
            return store;
            }

        @Override
        public ServiceInfo getInfo()
            {
            return info;
            }
        }

    private static class ExposedProtocol extends NamedCacheProxyProtocol
        {
        ExposedProtocol(StreamObserver<NamedCacheResponse> observer)
            {
            m_eventObserver = observer;
            }

        MapListener listener(int cacheId)
            {
            return new CacheListener(cacheId);
            }
        }

    private static class CapturingDeactivationListener implements NamedCacheDeactivationListener
        {
        private final MapListener delegate;
        private final AtomicReference<Boolean> destroyedAtCallback = new AtomicReference<>();

        CapturingDeactivationListener(MapListener delegate)
            {
            this.delegate = delegate;
            }

        @Override
        public void entryDeleted(MapEvent event)
            {
            Object source = event.getSource();
            destroyedAtCallback.set(source instanceof com.tangosol.net.NamedCache
                    && ((com.tangosol.net.NamedCache) source).isDestroyed());
            delegate.entryDeleted(event);
            }

        @Override
        public void entryInserted(MapEvent event)
            {
            delegate.entryInserted(event);
            }

        @Override
        public void entryUpdated(MapEvent event)
            {
            delegate.entryUpdated(event);
            }
        }

    private static class RecordingObserver<T> implements StreamObserver<T>
        {
        private final List<T> values = new CopyOnWriteArrayList<>();
        private final CountDownLatch destroyCallback = new CountDownLatch(1);
        private final CountDownLatch completeCallback = new CountDownLatch(1);
        private volatile boolean completed;

        @Override
        public void onNext(T value)
            {
            values.add(value);
            destroyCallback.countDown();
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
            completeCallback.countDown();
            }
        }

    private static class Result<T>
        {
        private final AtomicReference<Boolean> destroyedAtCallback;
        private final List<T> responses;
        private final RecordingObserver<T> observer;
        private final boolean referenceRemoved;
        private final CountDownLatch destroyCallback;
        private final CountDownLatch completeCallback;

        Result(AtomicReference<Boolean> destroyedAtCallback, RecordingObserver<T> observer, boolean referenceRemoved)
            {
            this.destroyedAtCallback = destroyedAtCallback;
            this.responses = observer.values;
            this.observer = observer;
            this.referenceRemoved = referenceRemoved;
            this.destroyCallback = observer.destroyCallback;
            this.completeCallback = observer.completeCallback;
            }

        boolean isCompleted()
            {
            return observer.completed;
            }
        }
    }
