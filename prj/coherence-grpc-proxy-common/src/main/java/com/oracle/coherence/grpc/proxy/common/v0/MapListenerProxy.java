/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common.v0;

import com.google.protobuf.ByteString;

import com.oracle.coherence.common.base.Logger;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.GrpcSecurityContext;
import com.oracle.coherence.grpc.proxy.common.BaseGrpcServiceImpl;
import com.oracle.coherence.grpc.v0.CacheRequestHolder;

import com.oracle.coherence.grpc.messages.cache.v0.CacheDestroyedResponse;
import com.oracle.coherence.grpc.messages.cache.v0.CacheTruncatedResponse;
import com.oracle.coherence.grpc.messages.cache.v0.HeartbeatMessage;
import com.oracle.coherence.grpc.messages.cache.v0.MapEventResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerErrorResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerRequest;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerSubscribedResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerUnsubscribedResponse;

import com.oracle.coherence.grpc.SafeStreamObserver;
import com.tangosol.coherence.component.net.message.MapEventMessage;

import com.tangosol.internal.net.NamedCacheDeactivationListener;

import com.tangosol.internal.util.Daemons;
import com.tangosol.internal.util.security.RemoteInstallGate;
import com.tangosol.io.Serializer;
import com.tangosol.io.SerializationRole;

import com.tangosol.net.BackingMapManager;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.grpc.GrpcDiagnosticsPolicy;

import com.tangosol.util.AbstractMapListener;
import com.tangosol.util.Binary;
import com.tangosol.util.ConcurrentMap;
import com.tangosol.util.Converter;
import com.tangosol.util.ConverterCollections;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filter;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.MapListenerSupport;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.MapTriggerListener;
import com.tangosol.util.NullImplementation;
import com.tangosol.util.SegmentedConcurrentMap;
import com.tangosol.util.filter.InKeySetFilter;

import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A class to encapsulate bidirectional streaming of map events for a single cache.
 *
 * @author Jonathan Knight  2019.12.03
 * @since 20.06
 */
@SuppressWarnings({"EnhancedSwitchMigration", "PatternVariableCanBeUsed"})
public class MapListenerProxy
        implements StreamObserver<MapListenerRequest>, MapListener<Object, Object>, Closeable
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Create a {@link MapListenerProxy} to handle a{@link com.tangosol.util.MapListener}
     * subscription to a cache.
     *
     * @param service           the {@link NamedCacheService} to proxy
     * @param observer          the {@link StreamObserver} to stream {@link com.tangosol.util.MapEvent}
     *                          instances to
     * @param nHeartbeatMillis  the heart beat frequency
     */
    @SuppressWarnings("unchecked")
    public MapListenerProxy(NamedCacheService service, StreamObserver<MapListenerResponse> observer, long nHeartbeatMillis)
        {
        this(service, observer, nHeartbeatMillis, GrpcDiagnosticsPolicy.ERROR_DISCLOSURE_DIAGNOSTIC);
        }

    /**
     * Create a {@link MapListenerProxy} to handle a{@link com.tangosol.util.MapListener}
     * subscription to a cache.
     *
     * @param service            the {@link NamedCacheService} to proxy
     * @param observer           the {@link StreamObserver} to stream {@link com.tangosol.util.MapEvent}
     *                           instances to
     * @param nHeartbeatMillis   the heart beat frequency
     * @param sErrorDisclosure   the gRPC error-disclosure policy
     */
    @SuppressWarnings("unchecked")
    public MapListenerProxy(NamedCacheService service, StreamObserver<MapListenerResponse> observer, long nHeartbeatMillis,
            String sErrorDisclosure)
        {
        f_service              = service;
        f_sErrorDisclosure     = GrpcDiagnosticsPolicy.normalizeErrorDisclosure(sErrorDisclosure);
        f_observer             = (SafeStreamObserver<MapListenerResponse>) SafeStreamObserver.ensureSafeObserver(
                observer, f_sErrorDisclosure);
        f_mapFilter            = new SegmentedConcurrentMap();
        f_mapKeys              = new SegmentedConcurrentMap();
        f_setKeys              = new HashSet<>();
        f_listenerDeactivation = new DeactivationListener(this);
        m_nHeartbeatMillis     = nHeartbeatMillis;
        }

    @Override
    public void close() throws IOException
        {
        onError(Status.CANCELLED.asRuntimeException());
        }

    // ----- StreamObserver methods -----------------------------------------

    /**
     * Send a heart beat to the client and reschedule another heartbeat request.
     */
    public void heartbeat()
        {
        if (m_nHeartbeatMillis > NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT && !f_observer.isDone())
            {
            f_observer.onNext(MapListenerResponse.newBuilder().setHeartbeat(HeartbeatMessage.newBuilder().build()).build());
            Daemons.commonPool().schedule(this::heartbeat, m_nHeartbeatMillis);
            }
        }

    @Override
    public void onNext(MapListenerRequest request)
        {
        if (m_fCompleted)
            {
            throw Status.FAILED_PRECONDITION
                    .withDescription("Received message after completion")
                    .asRuntimeException();
            }
        f_lock.lock();
        try
            {
            if (m_fCompleted)
                {
                throw Status.FAILED_PRECONDITION
                        .withDescription("Received message after completion")
                        .asRuntimeException();
                }
            if (m_holder == null)
                {
                Logger.finest("Received MapListener request " + request.getType() + " for cache " + request.getCache());
                m_holder = f_service.createRequestHolder(request,
                                                         request.getScope(),
                                                         request.getCache(),
                                                         request.getFormat());
                m_holder.getCache().addMapListener(f_listenerDeactivation);
                }
            else if (!m_holder.getCacheName().equals(request.getCache()))
                {
                throw new IllegalArgumentException("request for different cache name, original cache name is "
                                                   + m_holder.getCacheName()
                                                   + " requested cache name is "
                                                   + request.getCache());
                }

            boolean                    subscribe    = request.getSubscribe();
            ByteString                 triggerBytes = request.getTrigger();
            MapTrigger<Binary, Binary> trigger      = null;
            if (!triggerBytes.isEmpty())
                {
                trigger = BinaryHelper.fromByteString(triggerBytes, m_holder.getSerializer());
                }

            switch (request.getType())
                {
                case KEY:
                    onKeyRequest(request, trigger);
                    break;
                case FILTER:
                    onFilterRequest(request, trigger);
                    break;
                case INIT:
                    m_nHeartbeatMillis = Math.max(m_nHeartbeatMillis, request.getHeartbeatMillis());
                    heartbeat();
                    subscribe = true;
                    break;
                case UNRECOGNIZED:
                default:
                    throw new IllegalArgumentException("unrecognised request type");
                }

            if (subscribe)
                {
                // notify the observer that the listener is subscribed.
                MapListenerSubscribedResponse subscribed = MapListenerSubscribedResponse.newBuilder()
                        .setUid(request.getUid())
                        .build();

                f_observer.onNext(MapListenerResponse.newBuilder().setSubscribed(subscribed).build());
                }
            else
                {
                // notify the observer that the listener is unsubscribed.
                MapListenerUnsubscribedResponse unsubscribed = MapListenerUnsubscribedResponse.newBuilder()
                        .setUid(request.getUid())
                        .build();

                f_observer.onNext(MapListenerResponse.newBuilder().setUnsubscribed(unsubscribed).build());
                }
            }
        catch (Throwable t)
            {
            Logger.err(t);
            f_observer.onNext(MapListenerResponse.newBuilder().setError(error(request.getUid(), t)).build());
            }
        finally
            {
            f_lock.unlock();
            }
        }

    @Override
    public void onError(Throwable throwable)
        {
        f_lock.lock();
        try
            {
            boolean fClientCancel = throwable instanceof StatusRuntimeException
                    && ((StatusRuntimeException) throwable).getStatus().getCode() == Status.Code.CANCELLED;

            if (!fClientCancel)
                {
                // only log the error if it was not due to the client cancelling the stream
                Logger.err("Error received in MapListenerProxy onError", throwable);
                }
            try
                {
                removeAllListeners();
                }
            catch (Throwable t)
                {
                // ignored - we already have errors.
                }
            m_fCompleted = true;
            m_holder     = null;
            f_service.removeCloseable(this);
            }
        finally
            {
            f_lock.unlock();
            }
        }

    @Override
    public void onCompleted()
        {
        if (!m_fCompleted)
            {
            f_lock.lock();
            try
                {
                if (!m_fCompleted)
                    {
                    m_fCompleted = true;
                    removeAllListeners();
                    f_observer.onCompleted();
                    m_holder = null;
                    f_service.removeCloseable(this);
                    }
                }
            finally
                {
                f_lock.unlock();
                }
            }
        }

    /**
     * Dispatch a cache-destroy notification and completion away from the cache
     * service thread. Removing listeners can wait for that thread, so performing
     * the cleanup from a deactivation callback can deadlock.
     *
     * @param sCacheName  the name of the destroyed cache
     */
    protected void onCacheDestroyed(String sCacheName)
        {
        try
            {
            ForkJoinPool.commonPool().execute(() ->
                {
                Runnable task = () ->
                    {
                    f_lock.lock();
                    try
                        {
                        if (!m_fCompleted)
                            {
                            CacheDestroyedResponse response = CacheDestroyedResponse
                                    .newBuilder()
                                    .setCache(sCacheName)
                                    .build();

                            f_observer.onNext(MapListenerResponse.newBuilder().setDestroyed(response).build());
                            onCompleted();
                            }
                        }
                    catch (Throwable t)
                        {
                        Logger.err("Failed to send cache destroy response for cache " + sCacheName);
                        Logger.err(t);
                        }
                    finally
                        {
                        f_lock.unlock();
                        }
                    };

                GrpcSecurityContext.runInContext(f_context, () ->
                    {
                    if (f_service instanceof BaseGrpcServiceImpl)
                        {
                        try
                            {
                            ((BaseGrpcServiceImpl) f_service).getExecutor().execute(task);
                            return;
                            }
                        catch (RuntimeException ignored)
                            {
                            // The service is shutting down or its executor failed.
                            // Run on this already asynchronous worker while retaining
                            // the stream context.
                            }
                        }

                    task.run();
                    });
                });
            }
        catch (Throwable t)
            {
            // Never run this work on the cache service thread: listener removal
            // can wait for that same thread to finish the deactivation callback.
            Logger.err("Failed to schedule cache destroy response for cache " + sCacheName);
            Logger.err(t);
            }
        }

    // ----- MapListener methods --------------------------------------------

    @Override
    public void entryInserted(MapEvent<Object, Object> mapEvent)
        {
        onMapEvent(mapEvent);
        }

    @Override
    public void entryUpdated(MapEvent<Object, Object> mapEvent)
        {
        onMapEvent(mapEvent);
        }

    @Override
    public void entryDeleted(MapEvent<Object, Object> mapEvent)
        {
        onMapEvent(mapEvent);
        }

    // ----- helper methods -------------------------------------------------

    /**
     * Return the {@link DeactivationListener} for this proxy.
     *
     * @return the {@link DeactivationListener} for this proxy
     */
    public MapListener<Object, Object> getDeactivationListener()
        {
        return f_listenerDeactivation;
        }

    /**
     * Invoked when {@link MapListenerRequest.RequestType} is {@link MapListenerRequest.RequestType#KEY KEY}.
     *
     * @param request  the {@link MapListenerRequest}
     * @param trigger  the {@link MapTrigger}
     */
    @SuppressWarnings("unchecked")
    protected void onKeyRequest(MapListenerRequest request, MapTrigger<?, ?> trigger)
        {
        Object key = m_holder.deserializeRequest(request.getKey());
        if (trigger != null)
            {
            RemoteInstallGate.enforceMapTriggerInstall(trigger, SerializationRole.GRPC, null);
            }
        if (trigger == null)
            {
            if (request.getSubscribe())
                {
                addListener(key, request.getLite(), request.getPriming());
                }
            else
                {
                removeListener(key, request.getPriming(), /*fUnregister*/ true);
                }
            }
        else
            {
            NamedCache<Object, Object> cache     = m_holder.getNonPassThruCache();
            MapListener<Object, Object> listener = new MapTriggerListener(trigger);
            if (request.getSubscribe())
                {
                cache.addMapListener(listener, key, request.getLite());
                }
            else
                {
                cache.removeMapListener(listener, key);
                }
            }
        }

    /**
     * Invoked when {@link MapListenerRequest.RequestType} is {@link MapListenerRequest.RequestType#FILTER KEY}.
     *
     * @param request  the {@link MapListenerRequest}
     * @param trigger  the {@link MapTrigger}
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    protected void onFilterRequest(MapListenerRequest request, MapTrigger<Binary, Binary> trigger)
        {
        if (trigger == null)
            {
            Filter<Binary> filter = f_service.ensureFilter(request.getFilter(), m_holder.getSerializer());
            RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
            if (request.getSubscribe())
                {
                addListener(filter, request.getFilterId(), request.getLite(), request.getPriming());
                }
            else
                {
                removeListener(filter, request.getPriming());
                }
            }
        else
            {
            NamedCache  cache    = m_holder.getNonPassThruCache();
            Filter      filter   = f_service.getFilter(request.getFilter(), m_holder.getSerializer());
            RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
            RemoteInstallGate.enforceMapTriggerInstall(trigger, SerializationRole.GRPC, null);
            MapListener listener = new MapTriggerListener(trigger);
            if (request.getSubscribe())
                {
                cache.addMapListener(listener, filter, request.getLite());
                }
            else
                {
                cache.removeMapListener(listener, filter);
                }
            }
        }

    /**
     * Add this MapListenerProxy as a filter-based listener of the given NamedCache.
     *
     * @param filter    the Filter to listen to
     * @param filterId  the unique positive identifier of the Filter
     * @param lite      true to add a "lite" listener
     * @param priming   true if the listener is a priming listener
     */
    protected void addListener(Filter<?> filter, long filterId, boolean lite, boolean priming)
        {
        if (filterId <= 0)
            {
            throw new IllegalArgumentException("filter id must be a non-zero positive long value");
            }

        NamedCache<Object, Object> cache = m_holder.getNonPassThruCache();

        if (filter instanceof InKeySetFilter)
            {
            InKeySetFilter<?> filterKeys = (InKeySetFilter<?>) filter;
            if (filterKeys.isConverted())
                {
                for (Object binaryKey : filterKeys.getKeys())
                    {
                    Object key = m_holder.deserialize((Binary) binaryKey);
                    addListener(key, lite, priming, false /*fRegister*/);
                    }
                }
            else
                {
                for (Object key : filterKeys.getKeys())
                    {
                    addListener(key, lite, priming, false /*fRegister*/);
                    }
                }

            // make sure we don't "double dip" at the $ViewMap
            filterKeys.markConverted();

            MapListener<Object, Object> listener = priming ? ensurePrimingListener() : this;
            cache.addMapListener(listener, filterKeys, lite);
            }
        else if (priming)
            {
            throw new IllegalArgumentException("Priming listeners are only supported with InKeySetFilter");
            }
        else
            {
            f_mapFilter.lock(filter, -1L);
            try
                {
                f_mapFilter.put(filter, new FilterInfo(filterId, lite));
                MapListener<Object, Object> listener = this;
                cache.addMapListener(listener, filter, lite);
                }
            finally
                {
                f_mapFilter.unlock(filter);
                }
            }
        }

    /**
     * Add this MapListenerProxy as a key-based listener of the given NamedCache.
     *
     * @param key      the key to listen to deserialized in Object form
     * @param lite     {@code true} to add a "lite" listener
     * @param priming  {@code true} if the listener is a priming listener
     */
    protected void addListener(Object key, boolean lite, boolean priming)
        {
        addListener(key, lite, priming, /*fRegister*/ true);
        }

    /**
     * Add this MapListenerProxy as a key-based listener of the given NamedCache.
     *
     * @param key       the key to listen to deserialized in Object form
     * @param lite      {@code true} to add a "lite" listener
     * @param priming   {@code true} if the listener is a priming listener
     * @param register  {@code true} if the listener should be added to the underlying cache
     */
    protected void addListener(Object key, boolean lite, boolean priming, boolean register)
        {
        NamedCache<Object, Object> cache = m_holder.getNonPassThruCache();

        f_mapKeys.lock(key, -1L);
        try
            {
            int nFlags = lite ? LITE : 0;
            nFlags |= priming ? PRIMING : nFlags;

            if (f_mapKeys.containsKey(key))
                {
                // either a priming or non-priming listener was already registered

                nFlags = f_mapKeys.get(key);
                if ((nFlags & PRIMING) == PRIMING)
                    {
                    register = false;
                    }

                if (priming)
                    {
                    // was priming therefore nothing to do
                    register = false;

                    // as we have already registered a map listener, and now
                    // we have a NearCache.get it is unnecessary to register
                    // the listener with PartitionedCache, but we must dispatch
                    // the MapEvent

                    MapEventResponse eventResponse = MapEventResponse.newBuilder()
                            .setId(MapEventMessage.ENTRY_UPDATED
                                   | MapEventMessage.EVT_SYNTHETIC
                                   | MapEventMessage.EVT_PRIMING)
                            .setKey(BinaryHelper.toByteString(key, m_holder.getSerializer()))
                            .setSynthetic(true)
                            .setTransformationStateValue(MapEventResponse.TransformationState.TRANSFORMABLE.ordinal())
                            .setPriming(true)
                            .setNewValue(BinaryHelper.toByteString(cache.get(key), m_holder.getSerializer()))
                            .build();

                    f_observer.onNext(MapListenerResponse.newBuilder().setEvent(eventResponse).build());

                    nFlags |= PRIMING;
                    }
                // else re-registration of map listener on the same key

                if (!lite)
                    {
                    // switching from lite to heavy requires re-registration with storage
                    nFlags &= ~LITE;
                    register = true;
                    }
                }

            f_mapKeys.put(key, nFlags);
            f_setKeys.add(key);

            if (register)
                {
                MapListener<Object, Object> listener = priming ? ensurePrimingListener() : this;
                cache.addMapListener(listener, key, lite);
                }
            }
        finally
            {
            f_mapKeys.unlock(key);
            }
        }

    /**
     * Remove this MapListenerProxy as a filter-based listener of the given NamedCache.
     *
     * @param filter   the {@link Filter} to stop listening to
     * @param priming  {@code true} if the listener is a priming listener
     */
    void removeListener(Filter<Binary> filter, boolean priming)
        {
        NamedCache<Object, Object> cache = m_holder.getNonPassThruCache();

        if (filter instanceof InKeySetFilter)
            {
            InKeySetFilter<Binary> filterKeys = (InKeySetFilter<Binary>) filter;
            if (filterKeys.isConverted())
                {
                for (Object binaryKey : filterKeys.getKeys())
                    {
                    Object key = m_holder.deserialize((Binary) binaryKey);
                    removeListener(key, priming, false /*fRegister*/);
                    }
                }
            else
                {
                for (Object key : filterKeys.getKeys())
                    {
                    removeListener(key, priming, false /*fRegister*/);
                    }
                }

            filterKeys.ensureConverted(new KeyConverter(m_holder));
            // make sure we don't "double dip" at the $ViewMap
            filterKeys.markConverted();

            cache.removeMapListener(priming ? ensurePrimingListener() : this, filterKeys);
            }
        else if (priming)
            {
            throw new IllegalArgumentException("Priming listeners are only supported with InKeySetFilter");
            }
        else
            {
            f_mapFilter.lock(filter, -1L);
            try
                {
                if (f_mapFilter.remove(filter) != null)
                    {
                    cache.removeMapListener(this, filter);
                    }
                }
            finally
                {
                f_mapFilter.unlock(filter);
                }
            }
        }

    /**
     * Remove this MapListenerProxy as a key-based listener of the given NamedCache.
     *
     * @param key         the key to stop listening to deserialized in Object form
     * @param priming     {@code true} if the listener is a priming listener
     * @param unregister  {@code true} if the listener should be removed from the underlying cache
     */
    void removeListener(Object key, boolean priming, boolean unregister)
        {
        NamedCache<Object, Object> cache = m_holder.getNonPassThruCache();

        // normalize the key, if necessary
        f_mapKeys.lock(key, -1L);
        try
            {
            Integer nFlags = f_mapKeys.remove(key);
            if (nFlags != null)
                {
                // only remove the priming listener if it was actually registered
                // @see addListener
                priming &= (nFlags & PRIMING) == PRIMING;

                if (f_setKeys.remove(key))
                    {
                    if (unregister)
                        {
                        cache.removeMapListener(priming ? ensurePrimingListener() : this, key);
                        }
                    }
                else
                    {
                    throw new IllegalStateException("attempt to remove key listener for unregistered key");
                    }
                }
            }
        finally
            {
            f_mapKeys.unlock(key);
            }
        }

    /**
     * Remove this MapListenerProxy as a listener of the given NamedCache.
     */
    void removeAllListeners()
        {
        if (m_holder == null)
            {
            // no listeners were registered
            return;
            }

        if (!m_holder.getCache().isActive())
            {
            // cache is no-longer active so nothing to remove
            return;
            }

        NamedCache<Object, Object> cache = m_holder.getNonPassThruCache();

        // remove the deactivation listener
        cache.removeMapListener(f_listenerDeactivation);

        // unregister all filter-based listeners
        f_mapFilter.lock(ConcurrentMap.LOCK_ALL, -1L);
        try
            {
            for (Filter<?> filter : f_mapFilter.keySet())
                {
                cache.removeMapListener(this, filter);
                }
            f_mapFilter.clear();
            }
        finally
            {
            f_mapFilter.unlock(ConcurrentMap.LOCK_ALL);
            }

        // unregister all key-based listeners
        f_mapKeys.lock(ConcurrentMap.LOCK_ALL, -1L);
        try
            {
            for (Object key : f_setKeys)
                {
                Integer nFlags = f_mapKeys.remove(key);
                boolean fPriming = nFlags != null && (nFlags & PRIMING) != 0;
                cache.removeMapListener(fPriming ? ensurePrimingListener() : this, key);
                }
            f_setKeys.clear();
            }
        finally
            {
            f_mapKeys.unlock(ConcurrentMap.LOCK_ALL);
            }
        }

    /**
     * Return the priming listener, or it not already cached, create it.
     *
     * @return the priming listener
     */
    protected MapListenerSupport.PrimingListener<Object, Object> ensurePrimingListener()
        {
        if (m_primingListener == null)
            {
            f_lock.lock();
            try
                {
                if (m_primingListener == null)
                    {
                    m_primingListener = new WrapperPrimingListener(this);
                    }
                }
            finally
                {
                f_lock.unlock();
                }
            }
        return m_primingListener;
        }

    /**
     * Convert a {@link MapEvent} into a {@link MapEventResponse} and send
     * it to the {@link StreamObserver}, converting the{@link Binary} key
     * and values if required.
     *
     * @param event  the event to send to the observer
     */
    protected void onMapEvent(MapEvent<?, ?> event)
        {
        try
            {
            MapEventResponse eventResponse = createMapEventResponse(event);
            f_observer.onNext(MapListenerResponse.newBuilder().setEvent(eventResponse).build());
            }
        catch (Throwable thrown)
            {
            Logger.err("Error processing MapEvent");
            Logger.err(thrown);
            }
        }

    /**
     * Factory method to create new {@link MapEventResponse} instances using the information
     * in the supplied {@link MapEvent}.
     *
     * @param mapEvent  the {@link MapEvent} used to configure the newly created {@link MapEventResponse}
     *
     * @return a {@link MapEventResponse} created from the {@link MapEvent}
     */
    protected MapEventResponse createMapEventResponse(MapEvent<?, ?> mapEvent)
        {
        CacheRequestHolder<MapListenerRequest, Void> holder = m_holder;
        int              nEventId     = mapEvent.getId();
        Object           oKey         = mapEvent.getKey();
        Integer          nFlags       = f_mapKeys.get(oKey);
        boolean          fKeyLite     = nFlags == null || (nFlags & LITE) != 0;
        boolean          fPriming     = nFlags != null && (nFlags & PRIMING) != 0;
        boolean          fFilterLite  = true;
        Collection<Long> colFilterIds = Collections.emptyList();
        MapEvent<?, ?>   unwrapped    = MapListenerSupport.unwrapEvent(mapEvent);
        CacheEvent<?, ?> evtCache     = unwrapped instanceof CacheEvent ? (CacheEvent<?, ?>) unwrapped : null;
        boolean          fSynthetic   = evtCache != null && evtCache.isSynthetic();

        // determine the identifier(s) of Filter(s) associated with the MapEvent
        if (unwrapped instanceof MapListenerSupport.FilterEvent)
            {
            Filter<?>[] filters = ((MapListenerSupport.FilterEvent) unwrapped).getFilter();
            colFilterIds = new ArrayList<>();

            for (Filter<?> filter : filters)
                {
                FilterInfo filterInfo = f_mapFilter.get(filter);
                if (filterInfo != null)
                    {
                    // see #addListener
                    boolean fLite = filterInfo.isLite();
                    colFilterIds.add(filterInfo.getId());
                    if (!fLite)
                        {
                        fFilterLite = false;
                        }
                    }
                }
            }
        else
            {
            FilterInfo filterInfo = f_mapFilter.get(null); // there was no filter
            if (filterInfo != null)
                {
                boolean fLite = filterInfo.isLite();
                colFilterIds = Collections.singleton(filterInfo.getId());
                fFilterLite = fLite;
                }
            }

        int transformationState = evtCache == null
                                 ? CacheEvent.TransformationState.TRANSFORMABLE.ordinal()
                                 : evtCache.getTransformationState().ordinal();

        Serializer serializer = holder.getSerializer();
        boolean fBinaryEvent = !fKeyLite && fFilterLite && !fPriming
                && !(unwrapped instanceof MapListenerSupport.FilterEvent)
                && evtCache != null && !evtCache.isPriming()
                && evtCache.getTransformationState() != CacheEvent.TransformationState.TRANSFORMED
                && serializer == holder.getCacheSerializer()
                && isPassThruBinaryEvent(holder, mapEvent);

        MapEventResponse.Builder builder = MapEventResponse.newBuilder()
                .setId(nEventId)
                .addAllFilterIds(colFilterIds)
                .setKey(BinaryHelper.toByteString(oKey, serializer))
                .setSynthetic(fSynthetic)
                .setTransformationStateValue(transformationState)
                .setPriming(evtCache != null && evtCache.isPriming());

        if (fBinaryEvent)
            {
            Object oNew = unwrapped.getNewValue();
            Object oOld = unwrapped.getOldValue();
            if ((oNew == null || oNew instanceof Binary) && (oOld == null || oOld instanceof Binary))
                {
                Binary binNull = getSerializedNull(serializer);
                if (binNull != null)
                    {
                    // v0 represents explicit null with an empty event field
                    builder.setNewValue(toEventValue((Binary) oNew, binNull));
                    builder.setOldValue(toEventValue((Binary) oOld, binNull));
                    return builder.build();
                    }
                }
            }

        if (!fKeyLite || !fFilterLite || fPriming)
            {
            Object     newValue = mapEvent.getNewValue();
            ByteString newBytes = newValue == null
                                  ? ByteString.EMPTY
                                  : BinaryHelper.toByteString(newValue, serializer);
            builder.setNewValue(newBytes);
            if (!fPriming)
                {
                // priming events don't need the old value
                Object     oldValue = mapEvent.getOldValue();
                ByteString oldBytes = oldValue == null
                                      ? ByteString.EMPTY
                                      : BinaryHelper.toByteString(oldValue, serializer);
                builder.setOldValue(oldBytes);
                }
            }

        return builder.build();
        }

    /**
     * Return whether the event wrappers use only the cache's internal value converter.
     *
     * @param holder  the request holder for this event
     * @param event   the event received by this listener
     *
     * @return {@code true} if the event values are in the cache's internal format
     */
    private boolean isPassThruBinaryEvent(CacheRequestHolder<MapListenerRequest, Void> holder,
                                          MapEvent<?, ?> event)
        {
        if (!(event instanceof ConverterCollections.ConverterMapEvent<?, ?>))
            {
            return false;
            }

        NamedCache<?, ?> cache = holder.getNonPassThruCache();
        CacheService service = cache.getCacheService();
        if (!(service instanceof PartitionedService))
            {
            return false;
            }

        BackingMapManager manager = service.getBackingMapManager();
        if (manager == null)
            {
            return false;
            }

        BackingMapManagerContext context = manager.getContext();
        if (context == null)
            {
            return false;
            }

        Converter<?, ?> converterInternal = context.getValueFromInternalConverter();
        if (converterInternal == null)
            {
            return false;
            }

        // converter instances can be recreated for different class loaders
        Class<?> classInternal = converterInternal.getClass();
        boolean fInternalConverter = false;
        while (event instanceof ConverterCollections.ConverterMapEvent<?, ?>)
            {
            ConverterCollections.ConverterMapEvent<?, ?> eventConverter =
                    (ConverterCollections.ConverterMapEvent<?, ?>) event;
            Converter<?, ?> converter = eventConverter.getConverterValueUp();
            if (converter == NullImplementation.getConverter())
                {
                event = eventConverter.getMapEvent();
                }
            else if (!fInternalConverter && converter.getClass() == classInternal)
                {
                fInternalConverter = true;
                event = eventConverter.getMapEvent();
                }
            else
                {
                return false;
                }
            }

        return fInternalConverter && event instanceof CacheEvent;
        }

    /**
     * Return the serialized null value, computing it once for this listener.
     *
     * @param serializer  the serializer used for event values
     *
     * @return the serialized null value, or {@code null} if the serializer cannot produce it
     */
    private Binary getSerializedNull(Serializer serializer)
        {
        if (!m_fNullSerialized)
            {
            synchronized (this)
                {
                if (!m_fNullSerialized)
                    {
                    try
                        {
                        m_binNull = ExternalizableHelper.toBinary(null, serializer);
                        }
                    catch (RuntimeException e)
                        {
                        m_binNull = null;
                        }
                    m_fNullSerialized = true;
                    }
                }
            }
        return m_binNull;
        }

    /**
     * Return event bytes with the v0 null representation.
     *
     * @param value     the binary event value
     * @param binNull   the serialized null value
     *
     * @return the event value bytes
     */
    private ByteString toEventValue(Binary value, Binary binNull)
        {
        if (value == null)
            {
            return ByteString.EMPTY;
            }

        Binary binary = undecorate(value);
        return binNull.equals(binary) ? ByteString.EMPTY : BinaryHelper.toByteString(binary);
        }

    /**
     * Remove any decorations from a binary value.
     *
     * @param binary  the binary value
     *
     * @return the undecorated binary value, or {@code null} if the input is {@code null}
     */
    private Binary undecorate(Binary binary)
        {
        return binary != null && ExternalizableHelper.isDecorated(binary)
                ? ExternalizableHelper.getUndecorated(binary)
                : binary;
        }

    /**
     * Create a {@link MapListenerErrorResponse}.
     *
     * @param uid  the UID of the request
     * @param t    the error that occurred
     *
     * @return a {@link MapListenerErrorResponse}.
     */
    protected MapListenerErrorResponse error(String uid, Throwable t)
        {
        boolean fSafe = GrpcDiagnosticsPolicy.isErrorDisclosureSafe(f_sErrorDisclosure);
        MapListenerErrorResponse.Builder builder = MapListenerErrorResponse.newBuilder()
                .setUid(uid)
                .setMessage(fSafe ? safeMessage(t) : String.valueOf(t.getMessage()));

        if (t instanceof StatusException)
            {
            builder.setCode(((StatusException) t).getStatus().getCode().value());
            }
        else if (t instanceof StatusRuntimeException)
            {
            builder.setCode(((StatusRuntimeException) t).getStatus().getCode().value());
            }
        else if (t instanceof IllegalArgumentException)
            {
            builder.setCode(Status.Code.INVALID_ARGUMENT.value());
            }
        else if (t instanceof IllegalStateException)
            {
            builder.setCode(Status.Code.FAILED_PRECONDITION.value());
            }
        else
            {
            builder.setCode(ErrorsHelper.ensureStatusRuntimeExceptionWithPolicy(t, f_sErrorDisclosure)
                    .getStatus().getCode().value());
            }

        if (!fSafe)
            {
            for (StackTraceElement element : t.getStackTrace())
                {
                builder.addStack(element.toString());
                }
            }

        return builder.build();
        }

    private String safeMessage(Throwable t)
        {
        StatusRuntimeException exception = ErrorsHelper.ensureStatusRuntimeExceptionWithPolicy(t, f_sErrorDisclosure);
        String                 sMessage  = exception.getStatus().getDescription();
        return sMessage == null || sMessage.isBlank()
                ? ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE
                : sMessage;
        }

    // ----- inner class: DeactivationListener ------------------------------

    /**
     * {@link NamedCacheDeactivationListener} that will communicate cache truncation
     * and destruction events over the proxy.
     */
    @SuppressWarnings("rawtypes")
    protected static class DeactivationListener
            extends AbstractMapListener
            implements NamedCacheDeactivationListener
        {
        // ----- constructors -----------------------------------------------

        /**
         * Construct the DeactivationListener for the provided {@link MapListenerProxy}.
         *
         * @param proxy  the {@link MapListenerProxy}
         */
        protected DeactivationListener(MapListenerProxy proxy)
            {
            f_proxy = proxy;
            }

        // ----- AbstractMapListener methods --------------------------------

        @Override
        public void entryDeleted(MapEvent evt)
            {
            Object source = evt.getSource();
            // Deactivation also dispatches entryDeleted when a cache is released
            // or its local cache service stops; only report true destruction.
            if (source instanceof NamedCache && ((NamedCache) source).isDestroyed())
                {
                String sCacheName = ((NamedCache) source).getCacheName();
                try
                    {
                    f_proxy.onCacheDestroyed(sCacheName);
                    }
                catch (Throwable t)
                    {
                    Logger.err("Failed to send cache destroy response for cache " + sCacheName);
                    Logger.err(t);
                    }
                }
            }

        @Override
        public void entryUpdated(MapEvent evt)
            {
            Object source = evt.getSource();
            if (source instanceof NamedCache)
                {
                CacheTruncatedResponse response = CacheTruncatedResponse
                        .newBuilder()
                        .setCache(((NamedCache) source).getCacheName())
                        .build();
                f_proxy.f_observer.onNext(MapListenerResponse.newBuilder().setTruncated(response).build());
                }
            }

        // ----- data members -----------------------------------------------

        /**
         * The {@link MapListenerProxy}.
         */
        protected final MapListenerProxy f_proxy;
        }

    // ----- inner class: KeyConverter --------------------------------------

    /**
     * Converter for cache key instances.
     */
    protected static class KeyConverter
            implements Converter<Object, Binary>
        {
        // ----- constructors -----------------------------------------------

        /**
         * Constructs a new {@code KeyConverter}.
         *
         * @param holder  the {@link CacheRequestHolder} which may have converters that
         *                can be used to convert the key
         */
        @SuppressWarnings("unchecked")
        protected KeyConverter(CacheRequestHolder<MapListenerRequest, Void> holder)
            {
            f_holder    = holder;
            f_converter = holder.getNonPassThruCache().getCacheService().getBackingMapManager().getContext()
                    .getKeyToInternalConverter();
            }

        @Override
        public Binary convert(Object oKey)
            {
            Binary binKey;
            if (oKey instanceof Binary)
                {
                binKey = f_holder.convertKeyDown((Binary) oKey);
                }
            else if (oKey instanceof ByteString)
                {
                binKey = f_holder.convertKeyDown((ByteString) oKey);
                }
            else
                {
                binKey = f_converter.convert(oKey);
                }
            return binKey;
            }

        // ----- data members -----------------------------------------------

        /**
         * Cache request holder to handle conversion of {@link Binary} and {@link ByteString} objects.
         */
        protected final CacheRequestHolder<MapListenerRequest, Void> f_holder;

        /**
         * Converter to handle the conversion cases {@link #f_holder} doesn't cover.
         */
        protected final Converter<Object, Binary> f_converter;
        }

    // ----- inner class: FilterInfo ----------------------------------------

    /**
     * A holder for filter information.
     */
    protected static class FilterInfo
        {
        // ----- constructors -----------------------------------------------

        /**
         * Constructs a new FilterInfo instance.
         *
         * @param lId    the filter identifier
         * @param fLite  flag indicating whether the filter was registered for lite events
         */
        protected FilterInfo(long lId, boolean fLite)
            {
            f_lId   = lId;
            f_fLite = fLite;
            }

        // ----- public methods ---------------------------------------------

        /**
         * Return the filter identifier.
         *
         * @return the filter identifier
         */
        public long getId()
            {
            return f_lId;
            }

        /**
         * Return {@code true} if the filter was registered for lite events.
         *
         * @return {@code true} if the filter was registered for lite events
         */
        public boolean isLite()
            {
            return f_fLite;
            }

        // ----- data members -----------------------------------------------

        /**
         * The filter identifier.
         */
        protected final long f_lId;

        /**
         * A flag indicating whether the filter was registered for lite events.
         */
        protected final boolean f_fLite;
        }

    // ----- inner class: WrapperPrimingListener ----------------------------

    /**
     * {@link MapListenerSupport.PrimingListener} that delegates calls to the wrapped {@link MapListener}.
     */
    public static class WrapperPrimingListener
            implements MapListenerSupport.PrimingListener<Object, Object>
        {
        // ----- constructors -----------------------------------------------

        /**
         * Constructs a new {@code WrapperPrimingListener} that will delegate map events
         * to the provided {@link MapListener}.
         *
         * @param wrapped  the {@link MapListener} delegate
         */
        public WrapperPrimingListener(MapListener<Object, Object> wrapped)
            {
            f_listenerWrapped = wrapped;
            }

        // ----- MapListener interface --------------------------------------

        @Override
        public void entryInserted(MapEvent<Object, Object> mapEvent)
            {
            f_listenerWrapped.entryInserted(mapEvent);
            }

        @Override
        public void entryUpdated(MapEvent<Object, Object> mapEvent)
            {
            f_listenerWrapped.entryUpdated(mapEvent);
            }

        @Override
        public void entryDeleted(MapEvent<Object, Object> mapEvent)
            {
            f_listenerWrapped.entryDeleted(mapEvent);
            }

        // ----- data members -----------------------------------------------

        /**
         * The wrapped {@link MapListener}.
         */
        protected final MapListener<Object, Object> f_listenerWrapped;
        }

    // ----- constants ------------------------------------------------------

    /**
     * Constant to indicate that the listener is registered for "lite" events.
     */
    public static final int LITE = 1;

    /**
     * Constant to indicate that the listener is registered for "priming" events.
     */
    public static final int PRIMING = 2;

    // ----- data members ---------------------------------------------------

    protected volatile boolean m_fCompleted;

    /**
     * The owning {@link NamedCacheService}.
     */
    protected final NamedCacheService f_service;

    /**
     * The gRPC context active when this listener stream was created.
     */
    protected final Context f_context = Context.current();

    /**
     * The {@link StreamObserver} to stream {@link com.tangosol.util.MapEvent} instances to.
     */
    protected final SafeStreamObserver<MapListenerResponse> f_observer;

    /**
     * The gRPC error-disclosure policy.
     */
    private final String f_sErrorDisclosure;

    /**
     * The map of {@link Filter Filters} that this {@link MapListenerProxy} was registered with.
     */
    protected final ConcurrentMap<Filter<?>, FilterInfo> f_mapFilter;

    /**
     * The map of keys that this {@link MapListenerProxy} was registered with.
     */
    protected final ConcurrentMap<Object, Integer> f_mapKeys;

    /**
     * The set of keys that this {@link MapListenerProxy} was registered with.
     */
    protected final Set<Object> f_setKeys;

    /**
     * The listener used to detect cache deactivation.
     */
    protected final MapListener<Object, Object> f_listenerDeactivation;

    /**
     * The {@link CacheRequestHolder} to hold the {@link MapListenerRequest}
     * that can convert between different serialization formats.
     */
    protected CacheRequestHolder<MapListenerRequest, Void> m_holder;

    /** Whether the serialized null value has been computed. */
    private volatile boolean m_fNullSerialized;

    /** The serialized null value for the request serializer. */
    private Binary m_binNull;

    /**
     * Wrapper map event listener. This listener registration should force a synthetic
     * event containing the current value to the requesting client.
     */
    protected volatile WrapperPrimingListener m_primingListener;

    /**
     * The lock to control thread safety.
     */
    private final Lock f_lock = new ReentrantLock();

    /**
     * The frequency in millis to send heartbeats to the client.
     */
    protected long m_nHeartbeatMillis;
    }
