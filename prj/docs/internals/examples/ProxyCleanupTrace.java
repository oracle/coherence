/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.tangosol.coherence.component.net.extend.Channel;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory.ListenerKeyRequest;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory.LockRequest;
import com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol;
import com.tangosol.coherence.component.net.extend.proxy.MapListenerProxy;
import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.coherence.component.util.DaemonPool;
import com.tangosol.internal.util.DefaultDaemonPoolDependencies;
import com.tangosol.net.cache.WrapperNamedCache;
import com.tangosol.util.ObservableHashMap;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Check listener and lock release on either side of channel removal. */
public class ProxyCleanupTrace
    {
    private static final String KEY = "sky";

    public static void main(String[] args) throws Exception
        {
        var deps = new DefaultDaemonPoolDependencies();
        deps.setName("ProxyCleanupTrace");
        deps.setThreadCountMin(1);
        deps.setThreadCountMax(1);
        deps.setThreadCount(1);
        var pool = new CleanupPool();
        pool.setDependencies(deps);
        pool.start();
        try
            {
            check(pool, false);
            check(pool, true);
            }
        finally
            {
            pool.stop();
            }
        }

    private static void check(CleanupPool pool, boolean delayed) throws Exception
        {
        var map = new ObservableHashMap<String, String>()
            {
            boolean hasKeyListener()
                {
                var support = getMapListenerSupport();
                return support != null && !support.isEmpty(KEY);
                }
            };
        var cache    = new WrapperNamedCache<>(map, "colors");
        var proxy    = new NamedCacheProxy();
        var channel  = new Channel();
        var protocol = new NamedCacheProtocol();
        var factory  = protocol.getMessageFactory(protocol.getCurrentVersion());
        channel.setMessageFactory(factory);
        proxy.setNamedCache(cache);
        proxy.setLockEnabled(true);
        proxy.registerChannel(channel);
        var listener = (MapListenerProxy) channel.getAttribute(NamedCacheProxy.ATTR_LISTENER);

        // Keep the local lock owner on the same worker as cleanup in both cases.
        pool.onWorker(() ->
            {
            var listen = (ListenerKeyRequest) factory.createMessage(ListenerKeyRequest.TYPE_ID);
            listen.setChannel(channel);
            listen.setKey(KEY);
            listen.setAdd(true);
            proxy.onMessage(listen);

            var lock = (LockRequest) factory.createMessage(LockRequest.TYPE_ID);
            lock.setChannel(channel);
            lock.setKey(KEY);
            lock.setTimeoutMillis(0);
            proxy.onMessage(lock);
            if (listen.ensureResponse().isFailure() || !Boolean.TRUE.equals(lock.ensureResponse().getResult()))
                {
                throw new AssertionError("Requests failed");
                }
            });
        if (!map.hasKeyListener() || cache.lock(KEY, 0))
            {
            throw new AssertionError("Expected a key listener and a lock held by the worker");
            }

        Throwable failure = null;
        if (delayed)
            {
            proxy.setDaemonPool(pool);
            proxy.unregisterChannel(channel);
            if (proxy.getChannel() != null || channel.getAttribute(NamedCacheProxy.ATTR_LISTENER) != null
                    || channel.getAttribute(NamedCacheProxy.ATTR_LOCK_MAP) != null || pool.cleanup == null)
                {
                throw new AssertionError("Expected pending cleanup and a detached channel");
                }
            pool.release.countDown();
            try
                {
                pool.cleanup.get(10, TimeUnit.SECONDS);
                }
            catch (ExecutionException e)
                {
                failure = e.getCause();
                }
            }
        else
            {
            pool.onWorker(() -> proxy.unregisterChannel(channel));
            }

        boolean listening = map.hasKeyListener();
        boolean acquired  = cache.lock(KEY, 0);
        System.out.printf("%s listener present=%s, lock acquired by caller=%s%n",
                delayed ? "Delayed" : "Inline", listening, acquired);
        if (acquired)
            {
            cache.unlock(KEY);
            }
        if (failure != null || listening || !acquired)
            {
            // Release any retained resources only after recording both observations.
            pool.onWorker(() ->
                {
                listener.removeListener(proxy);
                if (!acquired)
                    {
                    cache.unlock(KEY);
                    }
                });
            throw new AssertionError("Incomplete proxy cleanup", failure);
            }
        }

    private static class CleanupPool extends DaemonPool
        {
        final CountDownLatch release = new CountDownLatch(1);
        FutureTask<Void> cleanup;

        @Override
        public void add(Runnable task)
            {
            if (task instanceof NamedCacheProxy.CleanupTask)
                {
                Runnable action = task;
                cleanup = new FutureTask<>(() ->
                    {
                    if (!release.await(10, TimeUnit.SECONDS))
                        {
                        throw new AssertionError("Timed out waiting for channel removal");
                        }
                    action.run();
                    return null;
                    });
                task = cleanup;
                }
            super.add(task);
            }

        void onWorker(Runnable action) throws Exception
            {
            var future = new FutureTask<>(action, null);
            add(future);
            future.get(10, TimeUnit.SECONDS);
            }
        }
    }
