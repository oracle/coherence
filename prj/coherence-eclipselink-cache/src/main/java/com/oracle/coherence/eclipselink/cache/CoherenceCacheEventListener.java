/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.eclipselink.cache;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.DescriptorEvent;
import org.eclipse.persistence.descriptors.DescriptorEventAdapter;

import org.eclipse.persistence.internal.descriptors.ObjectBuilder;

import org.eclipse.persistence.internal.helper.ConcurrencyManager;
import org.eclipse.persistence.internal.helper.DeferredLockManager;

import org.eclipse.persistence.internal.identitymaps.CacheKey;
import org.eclipse.persistence.internal.identitymaps.IdentityMap;

import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.IdentityMapAccessor;

import org.eclipse.persistence.queries.DatabaseQuery;
import org.eclipse.persistence.queries.FetchGroup;
import org.eclipse.persistence.queries.ObjectLevelReadQuery;
import org.eclipse.persistence.queries.ReadObjectQuery;

/**
 * Arms a grid publish from descriptor events and writes it only after the
 * entity lock has been dropped. One listener is shared by every interceptor
 * on a descriptor; the shared map is resolved from the event session.
 */
final class CoherenceCacheEventListener
        extends DescriptorEventAdapter
    {
    // ----- DescriptorEventAdapter methods ---------------------------------

    @Override
    public void postBuild(DescriptorEvent event)
        {
        arm(event, true);
        }

    @Override
    public void postRefresh(DescriptorEvent event)
        {
        arm(event, true);
        }

    @Override
    public void postMerge(DescriptorEvent event)
        {
        // PostMerge has no row fetch group. The event session is often the
        // unit of work, so the shared instance is resolved from the parent.
        arm(event, false);
        }

    // ----- publish hooks --------------------------------------------------

    /**
     * Publish armed instances only when this thread holds no write lock and
     * no deferred-lock depth. Otherwise leave the records for the last release.
     */
    static void publishIfQuiet()
        {
        if (HeldWriteLocks.holdsWriteLock() || deferredDepth() > 0)
            {
            return;
            }
        publishReady();
        }

    /**
     * Publish armed instances whose raw key depth is already 0.
     * If this thread still holds a write lock, every record is put back.
     * A record this thread still owns is put back. A record another thread
     * owns is dropped. Called when deferred thread depth has just fallen to 0.
     */
    static void publishReady()
        {
        List<Pending> records = drain();
        if (records.isEmpty())
            {
            return;
            }
        if (HeldWriteLocks.holdsWriteLock())
            {
            restore(records);
            return;
            }
        List<Pending> stillOwned = new ArrayList<Pending>();
        for (int i = 0; i < records.size(); i++)
            {
            Pending pending = records.get(i);
            CacheKey key = pending.owner.localCacheKey(pending.primaryKey);
            if (key != null && key.getDepth() > 0
                    && key.getActiveThread() == Thread.currentThread())
                {
                stillOwned.add(pending);
                continue;
                }
            if (key != null && key.getDepth() > 0)
                {
                // Another thread is activeThread. A put would write the grid
                // under that cache-key lock, and this thread will not release it.
                continue;
                }
            pending.owner.publishPending(pending.primaryKey, pending);
            }
        restore(stillOwned);
        }

    private static void restore(List<Pending> records)
        {
        for (int i = 0; i < records.size(); i++)
            {
            remember(records.get(i));
            }
        }

    private static int deferredDepth()
        {
        DeferredLockManager manager = ConcurrencyManager.getDeferredLockManager(Thread.currentThread());
        if (manager == null)
            {
            return 0;
            }
        return manager.getThreadDepth();
        }

    static boolean isPending(Object entity)
        {
        List<Pending> pending = s_pending.get();
        if (pending == null || entity == null)
            {
            return false;
            }
        for (int i = 0; i < pending.size(); i++)
            {
            if (pending.get(i).entity == entity)
                {
                return true;
                }
            }
        return false;
        }

    static void clearPending()
        {
        s_pending.remove();
        }

    // ----- helpers --------------------------------------------------------

    private void arm(DescriptorEvent event, boolean honorQueryFetchGroup)
        {
        Object entity = event.getObject();
        ClassDescriptor descriptor = event.getDescriptor();
        AbstractSession eventSession = event.getSession();
        if (entity == null || descriptor == null || eventSession == null)
            {
            return;
            }

        AbstractSession shared;
        try
            {
            shared = eventSession.getParentIdentityMapSession(descriptor, false, false);
            }
        catch (RuntimeException e)
            {
            return;
            }
        IdentityMap map = sharedMap(shared, descriptor);
        if (!(map instanceof CoherenceCacheInterceptor))
            {
            return;
            }
        CoherenceCacheInterceptor interceptor = (CoherenceCacheInterceptor) map;
        Object primaryKey = primaryKey(event, descriptor);
        if (primaryKey == null)
            {
            return;
            }
        // getCacheKey(pk, false) does not enumerate keys() or take read locks.
        CacheKey key = interceptor.localCacheKey(primaryKey);
        if (key == null || key.getObject() != entity)
            {
            return;
            }

        FetchGroup queryGroup = null;
        if (honorQueryFetchGroup)
            {
            queryGroup = queryFetchGroup(event.getQuery());
            }
        remember(new Pending(entity, interceptor, queryGroup, key.getKey()));
        }

    private static IdentityMap sharedMap(AbstractSession session, ClassDescriptor descriptor)
        {
        if (session == null)
            {
            return null;
            }
        IdentityMapAccessor accessor = session.getIdentityMapAccessorInstance();
        if (accessor == null)
            {
            return null;
            }
        try
            {
            // true avoids building a map when this descriptor has none yet.
            return accessor.getIdentityMap(descriptor, true);
            }
        catch (RuntimeException e)
            {
            return null;
            }
        }

    /**
     * Primary key from the read query, or from the descriptor builder.
     * Never walk {@code keys()}: that enumeration takes a read lock per key.
     */
    private static Object primaryKey(DescriptorEvent event, ClassDescriptor descriptor)
        {
        DatabaseQuery query = event.getQuery();
        if (query instanceof ReadObjectQuery)
            {
            Object selectionId = ((ReadObjectQuery) query).getSelectionId();
            if (selectionId != null)
                {
                return selectionId;
                }
            }
        ObjectBuilder builder = descriptor.getObjectBuilder();
        if (builder == null || event.getSession() == null)
            {
            return null;
            }
        try
            {
            return builder.extractPrimaryKeyFromObject(event.getObject(), event.getSession());
            }
        catch (RuntimeException e)
            {
            return null;
            }
        }

    private static FetchGroup queryFetchGroup(DatabaseQuery query)
        {
        if (!(query instanceof ObjectLevelReadQuery))
            {
            return null;
            }
        ObjectLevelReadQuery readQuery = (ObjectLevelReadQuery) query;
        if (readQuery.getFetchGroup() != null)
            {
            return readQuery.getFetchGroup();
            }
        return readQuery.getExecutionFetchGroup();
        }

    private static void remember(Pending record)
        {
        List<Pending> pending = s_pending.get();
        if (pending == null)
            {
            pending = new ArrayList<Pending>();
            s_pending.set(pending);
            }
        for (int i = 0; i < pending.size(); i++)
            {
            if (pending.get(i).entity == record.entity)
                {
                pending.set(i, record);
                return;
                }
            }
        pending.add(record);
        }

    private static Pending take(Object entity)
        {
        if (entity == null)
            {
            return null;
            }
        List<Pending> pending = s_pending.get();
        if (pending == null)
            {
            return null;
            }
        for (int i = 0; i < pending.size(); i++)
            {
            if (pending.get(i).entity == entity)
                {
                Pending found = pending.remove(i);
                if (pending.isEmpty())
                    {
                    s_pending.remove();
                    }
                return found;
                }
            }
        return null;
        }

    private static List<Pending> drain()
        {
        List<Pending> pending = s_pending.get();
        s_pending.remove();
        if (pending == null)
            {
            return new ArrayList<Pending>();
            }
        return new ArrayList<Pending>(pending);
        }

    // ----- inner class ----------------------------------------------------

    static final class Pending
        {
        Pending(Object entity, CoherenceCacheInterceptor owner, FetchGroup queryFetchGroup,
                Object primaryKey)
            {
            this.entity = entity;
            this.owner = owner;
            this.queryFetchGroup = queryFetchGroup;
            this.primaryKey = primaryKey;
            }

        final Object entity;

        final CoherenceCacheInterceptor owner;

        final FetchGroup queryFetchGroup;

        final Object primaryKey;
        }

    // ----- data members ---------------------------------------------------

    /**
     * Armed instances for the current thread. One slot would drop a child
     * built on the same thread as its parent.
     */
    private static final ThreadLocal<List<Pending>> s_pending =
            new ThreadLocal<List<Pending>>();
    }
