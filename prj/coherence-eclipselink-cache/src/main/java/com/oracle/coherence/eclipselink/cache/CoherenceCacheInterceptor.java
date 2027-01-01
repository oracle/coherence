/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink.cache;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;

import com.tangosol.net.cache.NearCache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.DescriptorEventListener;
import org.eclipse.persistence.descriptors.DescriptorEventManager;
import org.eclipse.persistence.descriptors.FetchGroupManager;

import org.eclipse.persistence.descriptors.invalidation.CacheInvalidationPolicy;

import org.eclipse.persistence.internal.descriptors.OptimisticLockingPolicy;

import org.eclipse.persistence.internal.helper.InvalidObject;

import org.eclipse.persistence.internal.identitymaps.CacheKey;
import org.eclipse.persistence.internal.identitymaps.IdentityMap;

import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.IdentityMapAccessor;

import org.eclipse.persistence.queries.FetchGroup;
import org.eclipse.persistence.queries.FetchGroupTracker;

import org.eclipse.persistence.sessions.interceptors.CacheInterceptor;
import org.eclipse.persistence.sessions.interceptors.CacheKeyInterceptor;

/**
 * Identity-map interceptor that keeps a small EclipseLink map and reads
 * primary-key misses from a Coherence cache the application has already
 * started.
 * <p>
 * The target identity map is the only local layer. A miss in both places
 * returns null so EclipseLink reads the database. {@code put} and {@code remove}
 * update both layers. A find or a commit merge writes the grid only after the
 * entity lock drops, and a partial instance is not written. Grid failures are
 * logged and do not fail the find. This type does not start a cluster member.
 * <p>
 * Select it with {@code @CacheInterceptor} on the entity root. Prefer a
 * bounded {@code CacheType.CACHE}. That bound limits heap on this JVM. It does
 * not make a grid hit current, and it does not invalidate other JVMs.
 *
 * @since 27.01
 */
public class CoherenceCacheInterceptor
        extends CacheInterceptor
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Construct an interceptor over the EclipseLink identity map.
     * <p>
     * The constructor does not contact Coherence. A cluster that is down
     * fails the individual lookup, not deployment.
     *
     * @param targetIdentityMap   the EclipseLink map to delegate to
     * @param interceptedSession  the session that owns the map; may be null
     */
    public CoherenceCacheInterceptor(IdentityMap targetIdentityMap, AbstractSession interceptedSession)
        {
        this(targetIdentityMap, interceptedSession, true);
        }

    private CoherenceCacheInterceptor(IdentityMap targetIdentityMap, AbstractSession interceptedSession,
            boolean registerListener)
        {
        super(targetIdentityMap, interceptedSession);
        if (registerListener)
            {
            registerListener();
            }
        }

    // ----- IdentityMap methods --------------------------------------------

    @Override
    public CacheKey acquireDeferredLock(Object primaryKey, boolean isCacheCheckComplete)
        {
        if (primaryKey == null)
            {
            return null;
            }
        prepareLock(primaryKey);
        return track(this.targetIdentityMap.acquireDeferredLock(primaryKey, isCacheCheckComplete));
        }

    @Override
    public CacheKey acquireLock(Object primaryKey, boolean forMerge, boolean isCacheCheckComplete)
        {
        if (primaryKey == null)
            {
            return null;
            }
        prepareLock(primaryKey);
        return track(this.targetIdentityMap.acquireLock(primaryKey, forMerge, isCacheCheckComplete));
        }

    @Override
    public CacheKey acquireLockNoWait(Object primaryKey, boolean forMerge)
        {
        if (primaryKey == null)
            {
            return null;
            }
        return lockNoWait(primaryKey, true, forMerge);
        }

    @Override
    public CacheKey acquireLockWithWait(Object primaryKey, boolean forMerge, int wait)
        {
        if (primaryKey == null)
            {
            return null;
            }
        prepareLock(primaryKey);
        return track(this.targetIdentityMap.acquireLockWithWait(primaryKey, forMerge, wait));
        }

    @Override
    public CacheKey acquireReadLockOnCacheKey(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return null;
            }
        prepareLock(primaryKey);
        return track(this.targetIdentityMap.acquireReadLockOnCacheKey(primaryKey));
        }

    @Override
    public CacheKey acquireReadLockOnCacheKeyNoWait(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return null;
            }
        return lockNoWait(primaryKey, false, false);
        }

    @Override
    public Object clone()
        {
        IdentityMap clonedTarget = (IdentityMap) this.targetIdentityMap.clone();
        CoherenceCacheInterceptor copy =
                new CoherenceCacheInterceptor(clonedTarget, this.interceptedSession, false);
        copy.m_gridCache = this.m_gridCache;
        return copy;
        }

    @Override
    public boolean containsKey(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return false;
            }
        if (this.targetIdentityMap.containsKey(primaryKey))
            {
            return true;
            }
        if (HeldWriteLocks.holdsWriteLock())
            {
            return false;
            }
        if (!useGrid(primaryKey))
            {
            return false;
            }
        NamedCache<Object, Object> cache = resolve();
        if (cache == null)
            {
            return false;
            }
        try
            {
            // Presence only. Do not pull the entity into the local map.
            return cache.containsKey(primaryKey);
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logReadFailure(e);
            return false;
            }
        }

    @Override
    protected CacheKeyInterceptor createCacheKeyInterceptor(CacheKey cacheKey)
        {
        if (cacheKey == null)
            {
            return null;
            }
        if (cacheKey instanceof CoherenceCacheKeyInterceptor)
            {
            return (CoherenceCacheKeyInterceptor) cacheKey;
            }
        CacheKey raw = cacheKey;
        if (cacheKey instanceof CacheKeyInterceptor)
            {
            raw = ((CacheKeyInterceptor) cacheKey).getWrappedCacheKey();
            }
        return new CoherenceCacheKeyInterceptor(raw);
        }

    @Override
    public Object get(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return null;
            }
        CacheKey key = getCacheKey(primaryKey, false);
        return key == null ? null : key.getObject();
        }

    @Override
    public Map<Object, Object> getAllFromIdentityMapWithEntityPK(Object[] primaryKeys,
            ClassDescriptor descriptor, AbstractSession session)
        {
        Map<Object, Object> loaded = new LinkedHashMap<Object, Object>();
        if (primaryKeys == null || primaryKeys.length == 0)
            {
            return loaded;
            }

        boolean allowGrid = !HeldWriteLocks.holdsWriteLock();
        List<Object> misses = new ArrayList<Object>();
        for (Object primaryKey : primaryKeys)
            {
            if (primaryKey == null)
                {
                continue;
                }
            CacheKey local = this.targetIdentityMap.getCacheKey(primaryKey, false);
            if (local != null)
                {
                // An invalidated key stays out of the result and out of getAll.
                // The caller reloads that id from the database.
                if (local.getObject() != null && !isInvalidated(local))
                    {
                    loaded.put(primaryKey, local.getObject());
                    }
                continue;
                }
            // A batch load must not call the grid while a parent build holds
            // its write lock. Return the local hits and leave the misses.
            if (allowGrid && useGrid(primaryKey))
                {
                misses.add(primaryKey);
                }
            }
        if (misses.isEmpty())
            {
            return loaded;
            }

        Map<Object, Object> found = readAll(misses);
        if (found == null)
            {
            return loaded;
            }
        for (int i = 0; i < misses.size(); i++)
            {
            Object primaryKey = misses.get(i);
            Object value = found.get(primaryKey);
            if (value == null || value == InvalidObject.instance)
                {
                continue;
                }
            CacheKey filled = fillIfAbsent(primaryKey, value);
            if (filled != null && filled.getObject() != null)
                {
                loaded.put(primaryKey, filled.getObject());
                }
            }
        return loaded;
        }

    @Override
    public Map<Object, CacheKey> getAllCacheKeysFromIdentityMapWithEntityPK(Object[] primaryKeys,
            ClassDescriptor descriptor, AbstractSession session)
        {
        // Callers already hold database rows. A grid fill would hide those rows.
        Map<Object, CacheKey> local = this.targetIdentityMap.getAllCacheKeysFromIdentityMapWithEntityPK(
                primaryKeys, descriptor, session);
        if (local == null)
            {
            return null;
            }
        Map<Object, CacheKey> wrapped = new HashMap<Object, CacheKey>(local.size());
        for (Map.Entry<Object, CacheKey> entry : local.entrySet())
            {
            wrapped.put(entry.getKey(), wrap(entry.getValue()));
            }
        return wrapped;
        }

    @Override
    public CacheKey getCacheKey(Object primaryKey, boolean forLock)
        {
        if (primaryKey == null)
            {
            return null;
            }
        CacheKey local = this.targetIdentityMap.getCacheKey(primaryKey, forLock);
        if (local != null)
            {
            // A present key, including one whose object is still null, is a
            // local hit. Filling it would race the thread that is building it.
            return wrap(local);
            }
        // A relationship find must not call the grid while a parent write lock
        // is still held. That get can re-enter the session and deadlock.
        if (HeldWriteLocks.holdsWriteLock() || !useGrid(primaryKey))
            {
            return null;
            }

        Object loaded;
        try
            {
            loaded = readGrid(primaryKey);
            }
        catch (Exception e)
            {
            logReadFailure(e);
            return null;
            }
        if (loaded == null || loaded == InvalidObject.instance)
            {
            return null;
            }

        local = this.targetIdentityMap.getCacheKey(primaryKey, forLock);
        if (local != null)
            {
            return wrap(local);
            }
        return wrap(fillIfAbsent(primaryKey, loaded));
        }

    @Override
    public CacheKey getCacheKeyForLock(Object primaryKey)
        {
        return getCacheKey(primaryKey, true);
        }

    @Override
    public CacheKey put(Object primaryKey, Object object, Object writeLockValue, long readTime)
        {
        if (primaryKey == null)
            {
            return null;
            }
        CacheKey local = this.targetIdentityMap.put(primaryKey, object, writeLockValue, readTime);
        if (publishable(object, null))
            {
            writeGrid(primaryKey, object);
            }
        return wrap(local);
        }

    @Override
    public void release()
        {
        this.targetIdentityMap.release();
        this.m_gridCache = null;
        removeListenerIfCurrent();
        }

    @Override
    public Object remove(Object primaryKey, Object object)
        {
        if (primaryKey == null)
            {
            return null;
            }
        Object removed = this.targetIdentityMap.remove(primaryKey, object);
        removeGrid(primaryKey);
        return removed;
        }

    @Override
    public Object remove(CacheKey cacheKey)
        {
        if (cacheKey == null)
            {
            return null;
            }
        CacheKey raw = cacheKey;
        if (cacheKey instanceof CacheKeyInterceptor)
            {
            raw = ((CacheKeyInterceptor) cacheKey).getWrappedCacheKey();
            }
        Object removed = this.targetIdentityMap.remove(raw);
        if (raw != null)
            {
            removeGrid(raw.getKey());
            }
        return removed;
        }

    // ----- test seams -----------------------------------------------------

    /**
     * Return whether a Coherence member is already running.
     * <p>
     * This does not start a member. Tests override it so no cluster is required.
     *
     * @return {@code true} when {@code CacheFactory.getCluster().isRunning()}
     */
    protected boolean clusterIsRunning()
        {
        return CacheFactory.getCluster().isRunning();
        }

    /**
     * Return the named cache. Called only after {@link #clusterIsRunning()}
     * is true, so {@code CacheFactory.getCache} does not start a member.
     *
     * @param name    cache name
     * @param loader  class loader, or null
     *
     * @return the cache from the running member
     */
    protected NamedCache<Object, Object> obtainCache(String name, ClassLoader loader)
        {
        return CacheFactory.getCache(name, loader);
        }

    // ----- helpers --------------------------------------------------------

    /**
     * Grid lookup used by the lock methods. The base class locks the target
     * directly and would skip {@link #getCacheKey}.
     */
    private void prepareLock(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return;
            }
        try
            {
            getCacheKey(primaryKey, false);
            }
        catch (Exception e)
            {
            logReadFailure(e);
            }
        }

    /**
     * No-wait acquires must not call {@code IdentityMap.put}. That put resets
     * an existing key and can wait. On a miss, read the grid before locking,
     * then {@code setObject} only when the locked object is still null.
     *
     * @param writeLock {@code true} for {@code acquireLockNoWait}, false for the read-lock form
     */
    private CacheKey lockNoWait(Object primaryKey, boolean writeLock, boolean forMerge)
        {
        Object loaded = null;
        boolean miss = false;
        try
            {
            CacheKey existing = this.targetIdentityMap.getCacheKey(primaryKey, false);
            miss = existing == null;
            // Read before the lock. A get while this key is locked can re-enter
            // the session. useGrid keeps a disabled session off the named cache.
            if (miss && !HeldWriteLocks.holdsWriteLock() && useGrid(primaryKey))
                {
                loaded = readGrid(primaryKey);
                }
            }
        catch (Exception e)
            {
            logReadFailure(e);
            }
        if (!writeLock)
            {
            // A read no-wait miss builds a CacheKey and returns it without
            // inserting it. setObject on that key is invisible to getCacheKey.
            if (miss && isCacheableInstance(loaded))
                {
                fillIfAbsent(primaryKey, loaded);
                }
            return track(this.targetIdentityMap.acquireReadLockOnCacheKeyNoWait(primaryKey));
            }
        CacheKey locked = this.targetIdentityMap.acquireLockNoWait(primaryKey, forMerge);
        if (locked == null)
            {
            return null;
            }
        if (miss)
            {
            installLoaded(locked, primaryKey, loaded);
            }
        return track(locked);
        }

    private CacheKey track(CacheKey locked)
        {
        if (locked == null)
            {
            return null;
            }
        CacheKey raw = locked;
        if (locked instanceof CacheKeyInterceptor)
            {
            raw = ((CacheKeyInterceptor) locked).getWrappedCacheKey();
            }
        HeldWriteLocks.acquired(raw);
        return wrap(locked);
        }

    private CacheKey wrap(CacheKey cacheKey)
        {
        if (cacheKey == null)
            {
            return null;
            }
        return createCacheKeyInterceptor(cacheKey);
        }

    /**
     * The local map key for a primary key. Does not call the grid.
     */
    CacheKey localCacheKey(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return null;
            }
        return this.targetIdentityMap.getCacheKey(primaryKey, false);
        }

    /**
     * Fill the local map only when no key is present. Does not call
     * {@code IdentityMap.put}: that put resets a key that appeared after the
     * null check and can overwrite a builder. A no-wait miss sets the object
     * only while it is still null, then releases. If the no-wait lock returns
     * null, the key now in the map is returned unchanged.
     */
    private CacheKey fillIfAbsent(Object primaryKey, Object entity)
        {
        CacheKey local = this.targetIdentityMap.getCacheKey(primaryKey, false);
        if (local != null)
            {
            return local;
            }
        if (!isCacheableInstance(entity))
            {
            return null;
            }
        CacheKey locked = this.targetIdentityMap.acquireLockNoWait(primaryKey, false);
        if (locked == null)
            {
            return this.targetIdentityMap.getCacheKey(primaryKey, false);
            }
        try
            {
            if (locked.getObject() == null)
                {
                // readTime of zero would make a TTL policy treat the fill as expired.
                locked.setWriteLockValue(writeLockValue(entity, primaryKey));
                locked.setReadTime(System.currentTimeMillis());
                locked.setObject(entity);
                // Hard and soft cache maps pin the instance from updateAccess.
                // Skip it when this call did not set the object.
                locked.updateAccess();
                }
            return locked;
            }
        finally
            {
            locked.release();
            }
        }

    /**
     * Copy a grid value read before this lock onto a key acquired without
     * waiting. Does not call the grid or {@code IdentityMap.put}.
     */
    private void installLoaded(CacheKey locked, Object primaryKey, Object loaded)
        {
        if (locked.getObject() != null || !isCacheableInstance(loaded))
            {
            return;
            }
        locked.setWriteLockValue(writeLockValue(loaded, primaryKey));
        locked.setReadTime(System.currentTimeMillis());
        locked.setObject(loaded);
        locked.updateAccess();
        }

    private boolean isCacheableInstance(Object entity)
        {
        if (entity == null || entity == InvalidObject.instance)
            {
            return false;
            }
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null || descriptor.getJavaClass() == null)
            {
            return false;
            }
        return descriptor.getJavaClass().isInstance(entity);
        }

    private boolean isInvalidated(CacheKey key)
        {
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null || key == null)
            {
            return false;
            }
        CacheInvalidationPolicy policy = descriptor.getCacheInvalidationPolicy();
        if (policy == null)
            {
            return false;
            }
        return policy.isInvalidated(key);
        }

    private Object writeLockValue(Object entity, Object primaryKey)
        {
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null || this.interceptedSession == null)
            {
            return null;
            }
        OptimisticLockingPolicy policy = descriptor.getOptimisticLockingPolicy();
        if (policy == null)
            {
            return null;
            }
        return policy.getWriteLockValue(entity, primaryKey, this.interceptedSession);
        }

    private boolean useGrid(Object primaryKey)
        {
        if (primaryKey == null)
            {
            return false;
            }
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null)
            {
            logNullDescriptor();
            return false;
            }
        if (!isEnabled())
            {
            logDisabled("session property");
            return false;
            }
        if (!descriptor.getCachePolicy().isSharedIsolation())
            {
            logDisabled("non-shared isolation");
            return false;
            }
        return true;
        }

    private boolean isEnabled()
        {
        if (this.interceptedSession == null)
            {
            return true;
            }
        Object value = this.interceptedSession.getProperty(PROP_ENABLED);
        if (value == null)
            {
            return true;
            }
        return !"false".equalsIgnoreCase(value.toString());
        }

    private Object readGrid(Object primaryKey)
        {
        NamedCache<Object, Object> cache = resolve();
        if (cache == null)
            {
            return null;
            }
        try
            {
            return cache.get(primaryKey);
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logReadFailure(e);
            return null;
            }
        }

    private Map<Object, Object> readAll(Collection<Object> keys)
        {
        NamedCache<Object, Object> cache = resolve();
        if (cache == null)
            {
            return null;
            }
        try
            {
            Map<Object, Object> found = cache.getAll(keys);
            return found == null ? new HashMap<Object, Object>() : found;
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logReadFailure(e);
            return null;
            }
        }

    private void writeGrid(Object primaryKey, Object entity)
        {
        if (!useGrid(primaryKey))
            {
            return;
            }
        NamedCache<Object, Object> cache = resolve();
        if (cache == null)
            {
            return;
            }
        try
            {
            cache.put(primaryKey, entity);
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logWriteFailure(e);
            }
        }

    private void removeGrid(Object primaryKey)
        {
        if (!useGrid(primaryKey))
            {
            return;
            }
        NamedCache<Object, Object> cache = resolve();
        if (cache == null)
            {
            return;
            }
        try
            {
            cache.remove(primaryKey);
            }
        catch (Exception e)
            {
            // The local entry is already gone. A later miss can resurrect this value.
            this.m_gridCache = null;
            logWriteFailure(e);
            }
        }

    /**
     * Publish one armed instance. Exceptions stay here so {@code release}
     * cannot fail a find that already read the row.
     */
    void publishPending(Object primaryKey, CoherenceCacheEventListener.Pending pending)
        {
        try
            {
            if (pending == null || !publishable(pending.entity, pending.queryFetchGroup))
                {
                return;
                }
            writeGrid(primaryKey, pending.entity);
            }
        catch (Exception e)
            {
            logWriteFailure(e);
            }
        }

    private boolean publishable(Object object, FetchGroup queryFetchGroup)
        {
        if (object == null || object == InvalidObject.instance)
            {
            return false;
            }
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor != null && descriptor.hasFetchGroupManager())
            {
            FetchGroupManager manager = descriptor.getFetchGroupManager();
            if (manager != null && manager.isPartialObject(object))
                {
                return false;
                }
            }
        if (queryFetchGroup != null && object instanceof FetchGroupTracker)
            {
            FetchGroupTracker tracker = (FetchGroupTracker) object;
            // setOnEntity did not run. The nulls would look like real values.
            if (tracker._persistence_getFetchGroup() == null)
                {
                return false;
                }
            }
        return true;
        }

    /**
     * Resolve the grid cache. A cluster that is not running is not memoized,
     * so a member that starts later is still visible. A {@link NearCache} is
     * unwrapped once; its front map is never read or written.
     */
    private NamedCache<Object, Object> resolve()
        {
        if (!clusterReady())
            {
            return null;
            }
        NamedCache<Object, Object> current = this.m_gridCache;
        if (current != null)
            {
            return current;
            }
        try
            {
            NamedCache<Object, Object> resolved = obtainCache(cacheName(), cacheLoader());
            if (resolved == null)
                {
                return null;
                }
            if (resolved instanceof NearCache)
                {
                logNearOnce();
                resolved = backCache(resolved);
                }
            if (resolved == null)
                {
                return null;
                }
            this.m_gridCache = resolved;
            return resolved;
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logReadFailure(e);
            return null;
            }
        }

    @SuppressWarnings("unchecked")
    private static NamedCache<Object, Object> backCache(NamedCache<Object, Object> resolved)
        {
        return (NamedCache<Object, Object>) ((NearCache<?, ?>) resolved).getBackCache();
        }

    private boolean clusterReady()
        {
        try
            {
            if (clusterIsRunning())
                {
                return true;
                }
            this.m_gridCache = null;
            logClusterDown();
            return false;
            }
        catch (Exception e)
            {
            this.m_gridCache = null;
            logClusterDown();
            return false;
            }
        }

    private String cacheName()
        {
        String className = entityClassName();
        if (this.interceptedSession != null)
            {
            Object override = this.interceptedSession.getProperty(PROP_CACHE_PREFIX + className);
            if (override != null)
                {
                return override.toString();
                }
            }
        return CACHE_NAME_PREFIX + className;
        }

    private ClassLoader cacheLoader()
        {
        if (this.interceptedSession != null)
            {
            ClassLoader loader = this.interceptedSession.getLoader();
            if (loader != null)
                {
                return loader;
                }
            }
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor != null && descriptor.getJavaClass() != null)
            {
            // A null loader is still that class's loader. Substituting this
            // module's loader would address a different named cache.
            return descriptor.getJavaClass().getClassLoader();
            }
        return null;
        }

    private String entityClassName()
        {
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null || descriptor.getJavaClass() == null)
            {
            return "unknown";
            }
        return descriptor.getJavaClass().getName();
        }

    /**
     * EclipseLink fires PostBuild only when the descriptor already has an
     * event manager. Touching {@code getEventManager} creates that manager.
     * One listener serves every later interceptor on the same descriptor.
     */
    private void registerListener()
        {
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null)
            {
            return;
            }
        synchronized (descriptor)
            {
            DescriptorEventManager manager = descriptor.getEventManager();
            List<DescriptorEventListener> listeners = manager.getEventListeners();
            if (listeners != null)
                {
                for (int i = 0; i < listeners.size(); i++)
                    {
                    if (listeners.get(i) instanceof CoherenceCacheEventListener)
                        {
                        return;
                        }
                    }
                }
            manager.addListener(new CoherenceCacheEventListener());
            }
        }

    private void removeListenerIfCurrent()
        {
        ClassDescriptor descriptor = getDescriptor();
        if (descriptor == null || this.interceptedSession == null || !descriptor.hasEventManager())
            {
            return;
            }
        try
            {
            IdentityMapAccessor accessor = this.interceptedSession.getIdentityMapAccessorInstance();
            if (accessor == null)
                {
                return;
                }
            IdentityMap current = accessor.getIdentityMap(descriptor, true);
            if (current != this)
                {
                return;
                }
            DescriptorEventManager manager = descriptor.getEventManager();
            List<DescriptorEventListener> listeners = manager.getEventListeners();
            if (listeners == null)
                {
                return;
                }
            List<DescriptorEventListener> snapshot = new ArrayList<DescriptorEventListener>(listeners);
            for (int i = 0; i < snapshot.size(); i++)
                {
                DescriptorEventListener listener = snapshot.get(i);
                if (listener instanceof CoherenceCacheEventListener)
                    {
                    manager.removeListener(listener);
                    }
                }
            }
        catch (RuntimeException e)
            {
            // Logout still completes when the session map cannot be read.
            }
        }

    private void logClusterDown()
        {
        if (m_clusterLogged.compareAndSet(false, true))
            {
            s_logger.warning("Cluster not running; primary-key lookups for " + entityClassName()
                    + " cache " + cacheName() + " will use the local map and the database");
            }
        }

    private void logNearOnce()
        {
        if (m_nearLogged.compareAndSet(false, true))
            {
            s_logger.warning("Resolved cache " + cacheName() + " for " + entityClassName()
                    + " was a NearCache; using the back cache");
            }
        }

    private void logNullDescriptor()
        {
        if (m_nullDescriptorLogged.compareAndSet(false, true))
            {
            s_logger.warning("No descriptor; skipping the Coherence cache for this identity map");
            }
        }

    private void logDisabled(String reason)
        {
        if (m_disabledLogged.compareAndSet(false, true))
            {
            s_logger.fine("Grid disabled for " + entityClassName() + " (" + reason + ")");
            }
        }

    private void logReadFailure(Exception exception)
        {
        logFailure("Grid read failed; treating as a miss", exception);
        }

    private void logWriteFailure(Exception exception)
        {
        logFailure("Grid write or remove failed; local map already updated", exception);
        }

    private void logFailure(String message, Exception exception)
        {
        String kind = exception == null ? "Exception" : exception.getClass().getName();
        Level level = m_loggedFailures.add(message + '|' + kind) ? Level.WARNING : Level.FINE;
        s_logger.log(level, message + " for " + entityClassName() + " cache " + cacheName()
                + " (" + kind + ")");
        }

    // ----- constants ------------------------------------------------------

    /** Session property. {@code false} keeps every call on the local map. */
    static final String PROP_ENABLED = "coherence.eclipselink.cache.enabled";

    /** Prefix for a per-class cache name override. */
    static final String PROP_CACHE_PREFIX = "coherence.eclipselink.cache.";

    /** Default cache name prefix. The rest is the root class name. */
    static final String CACHE_NAME_PREFIX = "eclipselink.";

    private static final Logger s_logger = Logger.getLogger("com.oracle.coherence.eclipselink.cache");

    // ----- data members ---------------------------------------------------

    /** Memoized back cache. Never a near front map, and never a negative result. */
    private volatile NamedCache<Object, Object> m_gridCache;

    private final AtomicBoolean m_clusterLogged = new AtomicBoolean();

    private final AtomicBoolean m_nearLogged = new AtomicBoolean();

    private final AtomicBoolean m_nullDescriptorLogged = new AtomicBoolean();

    private final AtomicBoolean m_disabledLogged = new AtomicBoolean();

    private final Set<String> m_loggedFailures = ConcurrentHashMap.newKeySet();
    }
