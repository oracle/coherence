/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.proxy;

import com.oracle.coherence.grpc.MapListenerResponse;
import com.oracle.coherence.grpc.proxy.MapListenerProxy;
import com.oracle.coherence.grpc.proxy.NamedCacheService;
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

/**
 * Verifies real legacy PartitionedCache release and destroy callbacks.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class CacheServiceDestroyIntentLegacyTest
    {
    @Test
    void shouldKeepReleaseDistinctFromDestroy() throws InterruptedException
        {
        Result r = run(0, "legacy-release");
        assertFalse(r.destroyed.get());
        assertTrue(r.removed);
        assertTrue(r.responses.isEmpty());
        assertFalse(r.complete.await(100, TimeUnit.MILLISECONDS));
        }

    @Test
    void shouldReportServiceDestroy() throws InterruptedException
        {
        assertDestroy(run(1, "legacy-service-destroy"));
        }

    @Test
    void shouldReportViewDestroy() throws InterruptedException
        {
        assertDestroy(run(2, "legacy-view-destroy"));
        }

    private static void assertDestroy(Result r) throws InterruptedException
        {
        assertTrue(r.callback.await(5, TimeUnit.SECONDS));
        assertTrue(r.destroyed.get());
        assertTrue(r.removed);
        assertTrue(r.complete.await(5, TimeUnit.SECONDS));
        assertEquals(1, r.responses.size());
        assertTrue(r.responses.get(0).hasDestroyed());
        }

    private static Result run(int op, String name)
        {
        TestService service = new TestService();
        TestView view = new TestView(name, service);
        Observer observer = new Observer();
        MapListenerProxy proxy = new MapListenerProxy(serviceStub(), observer);
        Listener listener = new Listener(proxy.getDeactivationListener());
        view.getDeactivationListeners().add(listener);
        service.store.putCache(view, view.getClassLoader());
        if (op == 0)
            {
            service.releaseCache(view);
            }
        else if (op == 1)
            {
            service.destroyCache(view);
            }
        else
            {
            view.destroy();
            }
        return new Result(listener.destroyed, listener.callback, observer.responses, observer.complete,
                service.store.getCache(name, view.getClassLoader()) == null);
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

    private static class TestView extends ViewMap
        {
        private final TestService service;
        TestView(String name, TestService service)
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

    private static class Listener implements NamedCacheDeactivationListener
        {
        private final MapListener delegate;
        private final AtomicReference<Boolean> destroyed = new AtomicReference<>();
        private final CountDownLatch callback = new CountDownLatch(1);
        Listener(MapListener delegate)
            {
            this.delegate = delegate;
            }

        @Override
        public void entryDeleted(MapEvent event)
            {
            Object source = event.getSource();
            destroyed.set(source instanceof com.tangosol.net.NamedCache
                    && ((com.tangosol.net.NamedCache) source).isDestroyed());
            delegate.entryDeleted(event);
            callback.countDown();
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

    private static class Observer implements StreamObserver<MapListenerResponse>
        {
        private final List<MapListenerResponse> responses = new CopyOnWriteArrayList<>();
        private final CountDownLatch complete = new CountDownLatch(1);
        @Override
        public void onNext(MapListenerResponse response)
            {
            responses.add(response);
            }

        @Override
        public void onError(Throwable error)
            {
            throw new AssertionError(error);
            }

        @Override
        public void onCompleted()
            {
            complete.countDown();
            }
        }

    private static class Result
        {
        private final AtomicReference<Boolean> destroyed;
        private final CountDownLatch callback;
        private final List<MapListenerResponse> responses;
        private final CountDownLatch complete;
        private final boolean removed;
        Result(AtomicReference<Boolean> destroyed, CountDownLatch callback, List<MapListenerResponse> responses,
               CountDownLatch complete, boolean removed)
            {
            this.destroyed = destroyed;
            this.callback = callback;
            this.responses = responses;
            this.complete = complete;
            this.removed = removed;
            }
        }
    }
