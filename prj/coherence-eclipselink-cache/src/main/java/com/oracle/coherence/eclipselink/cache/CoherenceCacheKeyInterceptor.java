/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink.cache;

import java.util.IdentityHashMap;
import java.util.Iterator;

import org.eclipse.persistence.internal.helper.ConcurrencyManager;
import org.eclipse.persistence.internal.helper.DeferredLockManager;

import org.eclipse.persistence.internal.identitymaps.CacheKey;

import org.eclipse.persistence.sessions.interceptors.CacheKeyInterceptor;

/**
 * Local {@link CacheKey} wrapper. {@code setObject} does not write the grid.
 * A grid write waits until this thread holds no remaining write locks.
 */
final class CoherenceCacheKeyInterceptor
        extends CacheKeyInterceptor
    {
    // ----- constructors ---------------------------------------------------

    CoherenceCacheKeyInterceptor(CacheKey cacheKey)
        {
        super(cacheKey);
        }

    // ----- CacheKeyInterceptor methods ------------------------------------

    @Override
    public void transitionToDeferredLock()
        {
        // The deferred-lock manager stores the receiver and later calls
        // release() on that same instance. Keep the raw key in the manager
        // so that loop does not publish through this wrapper.
        CacheKey wrapped = getWrappedCacheKey();
        if (wrapped != null)
            {
            wrapped.transitionToDeferredLock();
            HeldWriteLocks.acquired(wrapped);
            }
        }

    @Override
    public void release()
        {
        CacheKey wrapped = getWrappedCacheKey();
        try
            {
            super.release();
            }
        catch (RuntimeException failure)
            {
            CoherenceCacheEventListener.clearPending();
            HeldWriteLocks.clear();
            throw failure;
            }
        HeldWriteLocks.released(wrapped);
        // A commit releases keys one at a time. Wait until every write lock
        // this thread took has reached depth 0 before any grid put.
        CoherenceCacheEventListener.publishIfQuiet();
        }

    @Override
    public void releaseDeferredLock()
        {
        int before = deferredThreadDepth();
        try
            {
            super.releaseDeferredLock();
            }
        catch (RuntimeException failure)
            {
            CoherenceCacheEventListener.clearPending();
            HeldWriteLocks.clear();
            throw failure;
            }
        int after = deferredThreadDepth();
        // Nested calls only decrement the manager thread depth. The outermost
        // call has already run releaseActiveLocksOnThread on the raw keys.
        if (before > 0 && after == 0)
            {
            CoherenceCacheEventListener.publishReady();
            }
        }

    private static int deferredThreadDepth()
        {
        DeferredLockManager manager = ConcurrencyManager.getDeferredLockManager(Thread.currentThread());
        if (manager == null)
            {
            return 0;
            }
        return manager.getThreadDepth();
        }
    }

/**
 * Write locks this thread acquired through the interceptor. Read locks are
 * not recorded. A grid read while one of these is held can deadlock on the
 * parent key, so lookups skip the grid until the set is empty.
 */
final class HeldWriteLocks
    {
    private HeldWriteLocks()
        {
        }

    static void acquired(CacheKey raw)
        {
        if (raw == null || raw.getDepth() <= 0)
            {
            return;
            }
        if (raw.getActiveThread() != Thread.currentThread())
            {
            return;
            }
        IdentityHashMap<CacheKey, Boolean> held = s_held.get();
        if (held == null)
            {
            held = new IdentityHashMap<CacheKey, Boolean>();
            s_held.set(held);
            }
        held.put(raw, Boolean.TRUE);
        }

    static void released(CacheKey raw)
        {
        IdentityHashMap<CacheKey, Boolean> held = s_held.get();
        if (held == null || raw == null)
            {
            return;
            }
        if (raw.getDepth() > 0 && raw.getActiveThread() == Thread.currentThread())
            {
            return;
            }
        held.remove(raw);
        if (held.isEmpty())
            {
            s_held.remove();
            }
        }

    static boolean holdsWriteLock()
        {
        IdentityHashMap<CacheKey, Boolean> held = s_held.get();
        if (held == null)
            {
            return false;
            }
        Iterator<CacheKey> keys = held.keySet().iterator();
        while (keys.hasNext())
            {
            CacheKey key = keys.next();
            if (key.getDepth() <= 0 || key.getActiveThread() != Thread.currentThread())
                {
                keys.remove();
                }
            }
        if (held.isEmpty())
            {
            s_held.remove();
            return false;
            }
        return true;
        }

    static void clear()
        {
        s_held.remove();
        }

    private static final ThreadLocal<IdentityHashMap<CacheKey, Boolean>> s_held =
            new ThreadLocal<IdentityHashMap<CacheKey, Boolean>>();
    }
