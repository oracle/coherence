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
import com.tangosol.coherence.component.util.CacheHandler;
import com.tangosol.coherence.component.util.LocalCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic;
import com.tangosol.internal.net.service.grid.DefaultReplicatedCacheDependencies;
import com.tangosol.internal.net.NamedCacheDeactivationListener;
import com.tangosol.net.NamedCache;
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

/** Tests destroy intent through local, replicated, and optimistic service paths.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class HandlerDestroyIntentTest
    {
    @Test
    void shouldDistinguishLocalReleaseDestroyAndStop() throws InterruptedException
        {
        Bundle release = local(Operation.RELEASE, "local-release");
        assertEquals(Collections.singletonList(false), release.v0States);
        assertEquals(Collections.singletonList(false), release.v1States);
        assertTrue(release.v0.responses.isEmpty());
        assertTrue(release.v1.responses.isEmpty());

        Bundle destroy = local(Operation.DESTROY, "local-destroy");
        assertTrue(destroy.v0.event.await(5, TimeUnit.SECONDS));
        assertTrue(destroy.v0.complete.await(5, TimeUnit.SECONDS));
        assertEquals(Collections.singletonList(true), destroy.v0States);
        assertEquals(Collections.singletonList(true), destroy.v1States);
        assertEquals(1, destroy.v0.responses.size());
        assertTrue(destroy.v0.responses.get(0).hasDestroyed());
        assertEquals(1, destroy.v1.responses.size());
        assertEquals(ResponseType.Destroyed, destroy.v1.responses.get(0).getType());

        Bundle stop = local(Operation.STOP, "local-stop");
        assertEquals(Collections.singletonList(false), stop.v0States);
        assertEquals(Collections.singletonList(false), stop.v1States);
        assertTrue(stop.v0.responses.isEmpty());
        assertTrue(stop.v1.responses.isEmpty());
        }

    @Test
    void shouldRetainLocalDestroyIntentDuringLaterRelease()
        {
        TestLocalCache service = new TestLocalCache();
        service.markRunning();
        NamedCache cache = service.ensureCache("local-destroy-release", getClass().getClassLoader());
        Bundle bundle = attach(cache);

        service.destroyCache(cache);
        service.releaseCache(cache);

        assertEquals(List.of(true, true), bundle.v0States);
        assertEquals(List.of(true, true), bundle.v1States);
        }

    @Test
    void shouldDistinguishReplicatedReleaseDestroyAndStop() throws InterruptedException
        {
        assertReplicatedLifecycle(new TestReplicatedCache(), "replicated");
        }

    @Test
    void shouldDistinguishOptimisticReleaseDestroyAndStop() throws InterruptedException
        {
        assertReplicatedLifecycle(new TestOptimisticCache(), "optimistic");
        }

    private static void assertReplicatedLifecycle(TestServiceHarness service, String prefix) throws InterruptedException
        {
        TestServiceHarness releaseService = service.fresh();
        CacheHandler releaseCache = releaseService.cache(prefix + "-release");
        Bundle release = attach(releaseCache);
        releaseService.release(releaseCache);
        assertTrue(release.v0States.isEmpty());
        assertTrue(release.v1States.isEmpty());
        assertTrue(release.v0.responses.isEmpty());
        assertTrue(release.v1.responses.isEmpty());

        TestServiceHarness destroyService = service.fresh();
        CacheHandler destroyCache = destroyService.cache(prefix + "-destroy");
        Bundle destroy = attach(destroyCache);
        destroyService.destroy(destroyCache);
        assertTrue(destroy.v0.event.await(5, TimeUnit.SECONDS));
        assertTrue(destroy.v0.complete.await(5, TimeUnit.SECONDS));
        assertEquals(Collections.singletonList(true), destroy.v0States);
        assertEquals(Collections.singletonList(true), destroy.v1States);
        assertEquals(1, destroy.v0.responses.size());
        assertTrue(destroy.v0.responses.get(0).hasDestroyed());
        assertEquals(1, destroy.v1.responses.size());
        assertEquals(ResponseType.Destroyed, destroy.v1.responses.get(0).getType());

        TestServiceHarness stopService = service.fresh();
        CacheHandler stopCache = stopService.cache(prefix + "-stop");
        Bundle stop = attach(stopCache);
        stopService.stopForTest();
        assertEquals(Collections.singletonList(false), stop.v0States);
        assertEquals(Collections.singletonList(false), stop.v1States);
        assertTrue(stop.v0.responses.isEmpty());
        assertTrue(stop.v1.responses.isEmpty());
        }

    private static Bundle local(Operation operation, String name)
        {
        TestLocalCache service = new TestLocalCache();
        service.markRunning();
        NamedCache cache = service.ensureCache(name, HandlerDestroyIntentTest.class.getClassLoader());
        Bundle bundle = attach(cache);

        switch (operation)
            {
            case RELEASE:
                service.releaseCache(cache);
                break;
            case DESTROY:
                service.destroyCache(cache);
                break;
            case STOP:
                service.stop();
                break;
            }
        return bundle;
        }

    private static Bundle attach(NamedCache cache)
        {
        RecordingObserver<MapListenerResponse> observerV0 = new RecordingObserver<>();
        RecordingObserver<NamedCacheResponse> observerV1 = new RecordingObserver<>();
        MapListenerProxy proxy = new MapListenerProxy(serviceStub(), observerV0, 0);
        ExposedProtocol protocol = new ExposedProtocol(observerV1);

        CapturingListener listenerV0 = new CapturingListener(proxy.getDeactivationListener());
        CapturingListener listenerV1 = new CapturingListener(protocol.listener(1));
        cache.addMapListener(listenerV0);
        cache.addMapListener(listenerV1);
        return new Bundle(observerV0, observerV1, listenerV0.states, listenerV1.states);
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

    private enum Operation
        {
        RELEASE,
        DESTROY,
        STOP
        }

    private static class TestLocalCache extends LocalCache
        {
        void markRunning()
            {
            setRunning(true);
            }
        }

    private interface TestServiceHarness
        {
        TestServiceHarness fresh();

        CacheHandler cache(String name);

        void release(CacheHandler cache);

        void destroy(CacheHandler cache);

        void stopForTest();
        }

    private abstract static class TestReplicatedBase extends ReplicatedCache implements TestServiceHarness
        {
        @Override
        public void release(com.tangosol.coherence.component.util.CacheHandler cache)
            {
            releaseCache(cache);
            }

        @Override
        public void destroy(com.tangosol.coherence.component.util.CacheHandler cache)
            {
            destroyCache(cache);
            }

        @Override
        public com.tangosol.coherence.component.util.CacheHandler cache(String name)
            {
            if (getReplicatedCacheDependencies() == null)
                {
                setDependencies(new DefaultReplicatedCacheDependencies());
                }
            ClassLoader loader = getClass().getClassLoader();
            com.tangosol.coherence.component.util.CacheHandler catalog = instantiateCacheHandler(0, "__CacheCatalog", loader);
            com.tangosol.coherence.component.util.CacheHandler handler = instantiateCacheHandler(1, name, loader);
            setCacheHandler(new com.tangosol.coherence.component.util.CacheHandler[]{catalog, handler});
            setThread(Thread.currentThread());
            return handler;
            }

        @Override
        public void stopForTest()
            {
            onExit();
            }

        @Override
        protected void onServiceState(int state)
            {
            // This focused service fixture has no joined cluster; keep unrelated cluster deregistration out of the test.
            if (getCluster() != null)
                {
                super.onServiceState(state);
                }
            }

        @Override
        public abstract TestReplicatedBase fresh();
        }

    private static class TestReplicatedCache extends TestReplicatedBase
        {
        @Override
        public TestReplicatedBase fresh()
            {
            return new TestReplicatedCache();
            }
        }

    private static class TestOptimisticCache extends Optimistic implements TestServiceHarness
        {
        @Override
        public TestServiceHarness fresh()
            {
            return new TestOptimisticCache();
            }

        @Override
        public com.tangosol.coherence.component.util.CacheHandler cache(String name)
            {
            if (getReplicatedCacheDependencies() == null)
                {
                setDependencies(new DefaultReplicatedCacheDependencies());
                }
            ClassLoader loader = getClass().getClassLoader();
            com.tangosol.coherence.component.util.CacheHandler catalog = instantiateCacheHandler(0, "__CacheCatalog", loader);
            com.tangosol.coherence.component.util.CacheHandler handler = instantiateCacheHandler(1, name, loader);
            setCacheHandler(new com.tangosol.coherence.component.util.CacheHandler[]{catalog, handler});
            setThread(Thread.currentThread());
            return handler;
            }

        @Override
        public void release(com.tangosol.coherence.component.util.CacheHandler cache)
            {
            releaseCache(cache);
            }

        @Override
        public void destroy(com.tangosol.coherence.component.util.CacheHandler cache)
            {
            destroyCache(cache);
            }

        @Override
        public void stopForTest()
            {
            onExit();
            }

        @Override
        protected void onServiceState(int state)
            {
            // This focused service fixture has no joined cluster; keep unrelated cluster deregistration out of the test.
            if (getCluster() != null)
                {
                super.onServiceState(state);
                }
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

    private static class CapturingListener implements NamedCacheDeactivationListener
        {
        private final MapListener delegate;
        private final List<Boolean> states = new CopyOnWriteArrayList<>();

        CapturingListener(MapListener delegate)
            {
            this.delegate = delegate;
            }

        @Override
        public void entryDeleted(MapEvent event)
            {
            Object source = event.getSource();
            states.add(source instanceof NamedCache && ((NamedCache) source).isDestroyed());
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
        private final List<T> responses = new CopyOnWriteArrayList<>();
        private final CountDownLatch event = new CountDownLatch(1);
        private final CountDownLatch complete = new CountDownLatch(1);

        @Override
        public void onNext(T value)
            {
            responses.add(value);
            event.countDown();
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

    private static class Bundle
        {
        private final RecordingObserver<MapListenerResponse> v0;
        private final RecordingObserver<NamedCacheResponse> v1;
        private final List<Boolean> v0States;
        private final List<Boolean> v1States;

        Bundle(RecordingObserver<MapListenerResponse> v0, RecordingObserver<NamedCacheResponse> v1,
               List<Boolean> v0States, List<Boolean> v1States)
            {
            this.v0 = v0;
            this.v1 = v1;
            this.v0States = v0States;
            this.v1States = v1States;
            }
        }
    }
