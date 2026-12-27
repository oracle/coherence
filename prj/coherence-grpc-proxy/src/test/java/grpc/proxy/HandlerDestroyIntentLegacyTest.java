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
import com.tangosol.coherence.component.util.LocalCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.ReplicatedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic;
import com.tangosol.internal.net.NamedCacheDeactivationListener;
import com.tangosol.internal.net.service.grid.DefaultReplicatedCacheDependencies;
import com.tangosol.net.NamedCache;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;

import io.grpc.stub.StreamObserver;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies destroy intent through legacy local and replicated cache handlers.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
class HandlerDestroyIntentLegacyTest
    {
    @Test
    void shouldDistinguishLocalReleaseDestroyAndStop() throws InterruptedException
        {
        Bundle release = local(0, "local-release");
        assertEquals(Collections.singletonList(false), release.states);
        assertTrue(release.observer.responses.isEmpty());
        assertFalse(release.observer.complete.await(100, TimeUnit.MILLISECONDS));
        Bundle destroy = local(1, "local-destroy");
        assertTrue(destroy.observer.event.await(5, TimeUnit.SECONDS));
        assertEquals(Collections.singletonList(true), destroy.states);
        assertEquals(1, destroy.observer.responses.size());
        assertTrue(destroy.observer.responses.get(0).hasDestroyed());
        assertTrue(destroy.observer.complete.await(5, TimeUnit.SECONDS));
        Bundle stop = local(2, "local-stop");
        assertEquals(Collections.singletonList(false), stop.states);
        assertTrue(stop.observer.responses.isEmpty());
        assertFalse(stop.observer.complete.await(100, TimeUnit.MILLISECONDS));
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
        assertEquals(Arrays.asList(true, true), bundle.states);
        }

    @Test
    void shouldDistinguishReplicatedReleaseDestroyAndStop() throws InterruptedException
        {
        replicated(new TestReplicatedCache(), "replicated");
        }

    @Test
    void shouldDistinguishOptimisticReleaseDestroyAndStop() throws InterruptedException
        {
        replicated(new TestOptimisticCache(), "optimistic");
        }

    private static Bundle local(int op, String name)
        {
        TestLocalCache service = new TestLocalCache();
        service.markRunning();
        NamedCache cache = service.ensureCache(name, HandlerDestroyIntentLegacyTest.class.getClassLoader());
        Bundle bundle = attach(cache);
        if (op == 0)
            {
            service.releaseCache(cache);
            }
        else if (op == 1)
            {
            service.destroyCache(cache);
            }
        else
            {
            service.stop();
            }
        return bundle;
        }

    private static void replicated(TestService service, String name) throws InterruptedException
        {
        TestService releaseService = service.fresh();
        com.tangosol.coherence.component.util.CacheHandler releaseCache = releaseService.cache(name + "-release");
        Bundle release = attach(releaseCache);
        releaseService.release(releaseCache);
        assertTrue(release.states.isEmpty());
        assertTrue(release.observer.responses.isEmpty());
        assertFalse(release.observer.complete.await(100, TimeUnit.MILLISECONDS));

        TestService destroyService = service.fresh();
        com.tangosol.coherence.component.util.CacheHandler destroyCache = destroyService.cache(name + "-destroy");
        Bundle destroy = attach(destroyCache);
        destroyService.destroy(destroyCache);
        assertTrue(destroy.observer.event.await(5, TimeUnit.SECONDS));
        assertEquals(Collections.singletonList(true), destroy.states);
        assertEquals(1, destroy.observer.responses.size());
        assertTrue(destroy.observer.responses.get(0).hasDestroyed());
        assertTrue(destroy.observer.complete.await(5, TimeUnit.SECONDS));

        TestService stopService = service.fresh();
        com.tangosol.coherence.component.util.CacheHandler stopCache = stopService.cache(name + "-stop");
        Bundle stop = attach(stopCache);
        stopService.stopForTest();
        assertEquals(Collections.singletonList(false), stop.states);
        assertTrue(stop.observer.responses.isEmpty());
        assertFalse(stop.observer.complete.await(100, TimeUnit.MILLISECONDS));
        }

    private static Bundle attach(NamedCache cache)
        {
        Observer observer = new Observer();
        MapListenerProxy proxy = new MapListenerProxy(serviceStub(), observer);
        CapturingListener listener = new CapturingListener(proxy.getDeactivationListener());
        cache.addMapListener(listener);
        return new Bundle(observer, listener.states);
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

    private static class TestLocalCache extends LocalCache
        {
        void markRunning()
            {
            setRunning(true);
            }
        }

    private interface TestService
        {
        TestService fresh();

        com.tangosol.coherence.component.util.CacheHandler cache(String name);

        void release(com.tangosol.coherence.component.util.CacheHandler cache);

        void destroy(com.tangosol.coherence.component.util.CacheHandler cache);

        void stopForTest();
        }

    private abstract static class TestReplicatedBase extends ReplicatedCache implements TestService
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
            // This focused service fixture has no joined cluster; skip unrelated cluster deregistration.
            if (getCluster() != null)
                {
                super.onServiceState(state);
                }
            }
        }

    private static class TestReplicatedCache extends TestReplicatedBase
        {
        @Override
        public TestService fresh()
            {
            return new TestReplicatedCache();
            }
        }

    private static class TestOptimisticCache extends Optimistic implements TestService
        {
        @Override
        public TestService fresh()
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
            // This focused service fixture has no joined cluster; skip unrelated cluster deregistration.
            if (getCluster() != null)
                {
                super.onServiceState(state);
                }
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

    private static class Observer implements StreamObserver<MapListenerResponse>
        {
        private final List<MapListenerResponse> responses = new CopyOnWriteArrayList<>();
        private final CountDownLatch event = new CountDownLatch(1);
        private final CountDownLatch complete = new CountDownLatch(1);
        @Override
        public void onNext(MapListenerResponse response)
            {
            responses.add(response);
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
        private final Observer observer;
        private final List<Boolean> states;
        Bundle(Observer observer, List<Boolean> states)
            {
            this.observer = observer;
            this.states = states;
            }
        }
    }
