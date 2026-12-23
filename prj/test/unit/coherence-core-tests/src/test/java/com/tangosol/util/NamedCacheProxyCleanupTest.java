/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.util;

import com.tangosol.coherence.component.net.extend.Channel;
import com.tangosol.coherence.component.net.extend.proxy.MapListenerProxy;
import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.coherence.component.util.DaemonPool;

import com.tangosol.net.cache.WrapperNamedCache;

import com.tangosol.util.listener.SimpleMapListener;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests inline and deferred cleanup of an Extend cache channel.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
class NamedCacheProxyCleanupTest
    {
    @BeforeEach
    void registerChannel()
        {
        f_proxy.setNamedCache(f_cache);
        f_proxy.registerChannel(f_channel);
        }

    @ParameterizedTest(name = "remove key listener, delayed={0}")
    @ValueSource(booleans = {false, true})
    void shouldRemoveOnlyTheChannelListener(boolean fDelayed)
        {
        MapListenerProxy listener = (MapListenerProxy) f_channel.getAttribute(NamedCacheProxy.ATTR_LISTENER);
        var              other    = new SimpleMapListener<String, String>();

        f_cache.addMapListener(other, KEY, false);
        listener.addListener(f_proxy, KEY, false, false);
        assertTrue(f_map.getMapListenerSupport().getListeners(KEY).contains(listener));

        unregisterChannel(fDelayed);

        Listeners listeners = f_map.getMapListenerSupport().getListeners(KEY);
        assertFalse(listeners.contains(listener));
        assertTrue(listeners.contains(other));
        }

    @ParameterizedTest(name = "release local lock, delayed={0}")
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("unchecked")
    void shouldReleaseTheChannelLock(boolean fDelayed)
        {
        Map<String, String> mapLock = (Map<String, String>) f_channel.getAttribute(NamedCacheProxy.ATTR_LOCK_MAP);
        assertTrue(f_cache.lock(KEY, 0L));
        mapLock.put(KEY, KEY);
        assertFalse(canLockFromAnotherThread());

        unregisterChannel(fDelayed);

        assertTrue(canLockFromAnotherThread());
        }

    private void unregisterChannel(boolean fDelayed)
        {
        DaemonPool pool = null;
        if (fDelayed)
            {
            pool = mock(DaemonPool.class);
            when(pool.isStarted()).thenReturn(true);
            f_proxy.setDaemonPool(pool);
            }

        f_proxy.unregisterChannel(f_channel);
        assertNull(f_proxy.getChannel());
        assertNull(f_channel.getAttribute(NamedCacheProxy.ATTR_LISTENER));
        assertNull(f_channel.getAttribute(NamedCacheProxy.ATTR_LOCK_MAP));

        if (fDelayed)
            {
            // run after detachment on the owning thread, as local locks are thread-bound
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(pool).add(task.capture());
            task.getValue().run();
            }
        }

    private boolean canLockFromAnotherThread()
        {
        return CompletableFuture.supplyAsync(() ->
            {
            if (!f_cache.lock(KEY, 0L))
                {
                return false;
                }
            return f_cache.unlock(KEY);
            }).join();
        }

    private static final String KEY = "key";

    private final ObservableHashMap<String, String> f_map     = new ObservableHashMap<>();
    private final WrapperNamedCache<String, String> f_cache   = new WrapperNamedCache<>(f_map, "test");
    private final NamedCacheProxy                  f_proxy   = new NamedCacheProxy();
    private final Channel                          f_channel = new Channel();
    }
