/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy.common.cache;

import com.google.protobuf.Any;
import com.google.protobuf.BytesValue;
import com.google.protobuf.ByteString;
import com.oracle.coherence.common.base.Exceptions;
import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.GrpcSecurityContext;
import com.oracle.coherence.grpc.GrpcService;
import com.oracle.coherence.grpc.NamedCacheProtocol;

import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesRequest;
import com.oracle.coherence.grpc.messages.cache.v1.GuardedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.ContinuousAggregationRequest;
import com.oracle.coherence.grpc.messages.cache.v1.ExecuteRequest;
import com.oracle.coherence.grpc.messages.cache.v1.IndexRequest;
import com.oracle.coherence.grpc.messages.cache.v1.KeyOrFilter;
import com.oracle.coherence.grpc.messages.cache.v1.KeysOrFilter;
import com.oracle.coherence.grpc.messages.cache.v1.MapEventMessage;
import com.oracle.coherence.grpc.messages.cache.v1.MapListenerRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.cache.v1.PutAllRequest;
import com.oracle.coherence.grpc.messages.cache.v1.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageDefinition;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageResponse;
import com.oracle.coherence.grpc.messages.cache.v1.ReplaceMappingRequest;
import com.oracle.coherence.grpc.messages.cache.v1.ResponseType;
import com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue;
import com.oracle.coherence.grpc.messages.common.v1.CollectionOfBytesValues;
import com.oracle.coherence.grpc.messages.common.v1.OptionalValue;

import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;

import com.oracle.coherence.grpc.proxy.common.BaseCacheServiceProxyProtocol;

import com.tangosol.coherence.component.net.extend.Channel;
import com.tangosol.application.ContainerContext;

import com.tangosol.coherence.component.net.extend.Connection;
import com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory;
import com.tangosol.coherence.component.net.extend.proxy.GrpcExtendProxy;
import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.coherence.component.net.extend.proxy.serviceProxy.CacheServiceProxy;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.grpcAcceptor.GrpcConnection;
import com.tangosol.internal.net.NamedCacheDeactivationListener;
import com.tangosol.internal.net.ContinuousAggregationDefinition;
import com.tangosol.internal.net.ContinuousAggregationSupport;
import com.tangosol.internal.net.QueryPageSupport;
import com.tangosol.internal.net.QueryPageAggregator;
import com.tangosol.internal.util.DistributedAsyncNamedCache;

import com.tangosol.internal.util.collection.ConvertingNamedCache;
import com.tangosol.internal.util.processor.BinaryProcessors;
import com.tangosol.internal.util.processor.CacheProcessors;
import com.tangosol.internal.util.security.RemoteInstallGate;

import com.tangosol.io.Serializer;
import com.tangosol.io.SerializationRole;

import com.tangosol.net.CacheService;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.cache.TypeAssertion;

import com.tangosol.net.cache.CacheMap;

import com.tangosol.net.messaging.ConnectionManager;
import com.tangosol.util.Base;
import com.tangosol.util.Binary;
import com.tangosol.util.Converter;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Filter;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.LongArray;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.SimpleMapEntry;

import com.tangosol.util.SparseArray;
import com.tangosol.util.UUID;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.PriorityAggregator;
import com.tangosol.util.filter.AlwaysFilter;

import com.tangosol.util.filter.InKeySetFilter;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.net.SocketException;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.LongStream;

/**
 * The server side {@link NamedCacheProtocol} implementation.
 */
public class NamedCacheProxyProtocol
        extends BaseCacheServiceProxyProtocol<NamedCacheRequest, NamedCacheResponse>
        implements NamedCacheProtocol<NamedCacheRequest, NamedCacheResponse>
    {
    @Override
    public Class<NamedCacheRequest> getRequestType()
        {
        return NamedCacheRequest.class;
        }

    @Override
    public Class<NamedCacheResponse> getResponseType()
        {
        return NamedCacheResponse.class;
        }

    @Override
    public Serializer getSerializer()
        {
        return m_serializer;
        }

    @Override
    public void close()
        {
        f_lock.lock();
        try
            {
            m_fClosed = true;
            f_queryPages.close();
            for (NamedCacheProxy proxy : m_aProxy)
                {
                com.tangosol.net.messaging.Channel channel = proxy.getChannel();
                invalidateCapabilities(proxy);
                proxy.unregisterChannel(channel);
                NamedCache<?, ?> cache = proxy.getNamedCache();
                if (cache != null && cache.isActive())
                    {
                    proxy.removeMapListener(new CacheListener(proxy.getCacheId()));
                    }
                }
            m_aProxy.clear();
            }
        finally
            {
            f_lock.unlock();
            }
        super.close();
        }

    @Override
    protected GrpcExtendProxy<NamedCacheResponse> initInternal(GrpcService service, InitRequest request, int nVersion, UUID clientUUID)
        {
        m_nProtocolVersion = nVersion;
        super.initInternal(service, request, nVersion, clientUUID);
        return m_proxy;
        }

    @Override
    protected NamedCacheResponse response(int id, Any any)
        {
        return NamedCacheResponse.newBuilder()
                .setType(ResponseType.Message)
                .setMessage(any)
                .build();
        }

    @Override
    protected Any getMessage(NamedCacheRequest request)
        {
        return request.getMessage();
        }

    @Override
    protected void onRequestInternal(NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        NamedCacheRequestType requestType = request.getType();
        int                   cacheId     = request.getCacheId();

        if (requestType == NamedCacheRequestType.EnsureCache)
            {
            onEnsureCache(unpack(request, EnsureCacheRequest.class), observer);
            }
        else
            {
            if (cacheId == 0)
                {
                throw new IllegalArgumentException("Missing channel id in request, has an EnsureCache request been sent" + requestType);
                }

            if (m_destroyedIds.contains(cacheId))
                {
                throw new IllegalStateException("The cache with id " + cacheId + " has been explicitly destroyed");
                }

            NamedCacheProxy proxy = m_aProxy.get(cacheId);
            if (proxy == null)
                {
                throw new IllegalStateException("No cache proxy exist for id " + cacheId + " request=" + requestType);
                }

            if (requestType == NamedCacheRequestType.CacheCapabilities
                    || requestType == NamedCacheRequestType.ExecuteGuarded)
                {
                if (m_nProtocolVersion < 4)
                    {
                    throw Status.UNIMPLEMENTED.withDescription("cache capabilities require CacheService protocol version 4")
                            .asRuntimeException();
                    }
                ChannelStub channel = (ChannelStub) proxy.getChannel();
                if (m_fClosed || channel == null)
                    {
                    throw Status.FAILED_PRECONDITION.withDescription("Cache channel is closed").asRuntimeException();
                    }

                CacheCapabilities capabilities = channel.f_capabilities;
                if (requestType == NamedCacheRequestType.CacheCapabilities)
                    {
                    var probe = unpack(request, CacheCapabilitiesRequest.class);
                    var result = capabilities.discover(probe, () -> CacheCapabilities.inspect(proxy));
                    observer.onNext(response(proxy).setMessage(Any.pack(result)).build());
                    observer.onCompleted();
                    return;
                    }

                // the operation fixes both the message type and handler
                GuardedCacheRequest guarded = unpack(request, GuardedCacheRequest.class);
                requestType = capabilities.validate(guarded, () -> CacheCapabilities.inspect(proxy));
                request = NamedCacheRequest.newBuilder().setCacheId(cacheId).setType(requestType)
                        .setMessage(guarded.getMessage()).build();
                }

            switch (requestType)
                {
                case Aggregate:
                    onAggregate(proxy, request, observer);
                    break;
                case ContinuousAggregation:
                    onContinuousAggregation(proxy, request, observer);
                    break;
                case QueryPage:
                    onQueryPage(proxy, request, observer);
                    break;
                case Clear:
                    onClear(proxy, observer);
                    break;
                case ContainsEntry:
                    onContainsEntry(proxy, request, observer);
                    break;
                case ContainsKey:
                    onContainsKey(proxy, request, observer);
                    break;
                case ContainsValue:
                    onContainsValue(proxy, request, observer);
                    break;
                case Destroy:
                    onDestroyCache(cacheId, observer);
                    break;
                case Get:
                    onGet(proxy, request, observer);
                    break;
                case GetAll:
                    onGetAll(proxy, request, observer);
                    break;
                case Index:
                    onIndex(proxy, request, observer);
                    break;
                case Invoke:
                    onInvoke(proxy, request, observer);
                    break;
                case IsEmpty:
                    onIsEmpty(proxy, observer);
                    break;
                case IsReady:
                    onIsReady(proxy, observer);
                    break;
                case MapListener:
                    onMapListener(proxy, request, observer);
                    break;
                case PageOfEntries:
                    onPageOfEntries(proxy, request, observer);
                    break;
                case PageOfKeys:
                    onPageOfKeys(proxy, request, observer);
                    break;
                case Put:
                    onPut(proxy, request, observer);
                    break;
                case PutAll:
                    onPutAll(proxy, request, observer);
                    break;
                case PutIfAbsent:
                    onPutIfAbsent(proxy, request, observer);
                    break;
                case QueryEntries:
                    onQueryEntrySet(proxy, request, observer);
                    break;
                case QueryKeys:
                    onQueryKeySet(proxy, request, observer);
                    break;
                case QueryValues:
                    onQueryValues(proxy, request, observer);
                    break;
                case Remove:
                    onRemove(proxy, request, observer);
                    break;
                case RemoveMapping:
                    onRemoveMapping(proxy, request, observer);
                    break;
                case Replace:
                    onReplace(proxy, request, observer);
                    break;
                case ReplaceMapping:
                    onReplaceMapping(proxy, request, observer);
                    break;
                case Size:
                    onSize(proxy, observer);
                    break;
                case Truncate:
                    onTruncate(proxy, observer);
                    break;
                case UNRECOGNIZED:
                case Unknown:
                default:
                    throw new IllegalArgumentException("Unrecognized request: " + requestType);
                }
            }
        }

    @SuppressWarnings({"rawtypes", "unchecked"})
    protected void onContinuousAggregation(NamedCacheProxy proxy,
            NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        if (m_nProtocolVersion < 2)
            {
            throw new UnsupportedOperationException(
                    "continuous aggregation requires gRPC CacheService protocol version 2"
                    + " (Coherence "
                    + ContinuousAggregationSupport.getMinimumVersionDescription() + ')');
            }

        ContinuousAggregationRequest continuous =
                unpack(request, ContinuousAggregationRequest.class);
        Filter<?> filter = fromByteString(continuous.getFilter());
        Object oAggregator = fromByteString(continuous.getAggregator());
        if (!(oAggregator instanceof InvocableMap.StreamingAggregator))
            {
            throw new IllegalArgumentException(
                    "continuous aggregation requires a StreamingAggregator");
            }

        InvocableMap.StreamingAggregator aggregator =
                (InvocableMap.StreamingAggregator) oAggregator;
        RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
        RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);

        ContinuousAggregationDefinition definition =
                new ContinuousAggregationDefinition(filter, aggregator);
        ContinuousAggregationSupport support = proxy;
        switch (continuous.getOperation())
            {
            case Register:
                support.registerContinuousAggregation(definition);
                observer.onCompleted();
                break;
            case Remove:
                support.removeContinuousAggregation(definition);
                observer.onCompleted();
                break;
            case Query:
                complete((Binary) support.aggregateContinuousAggregation(definition),
                        proxy.getCacheId(), observer);
                break;
            case Unknown:
            case UNRECOGNIZED:
            default:
                throw new IllegalArgumentException(
                        "unknown continuous aggregation operation: "
                        + continuous.getOperation());
            }
        }

    // ----- helper methods -------------------------------------------------

    @SuppressWarnings({"rawtypes", "unchecked"})
    protected void onAggregate(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        ExecuteRequest               execute    = unpack(request, ExecuteRequest.class);
        InvocableMap.EntryAggregator aggregator = fromByteString(execute.getAgent());

        if (execute.hasKeys())
            {
            KeysOrFilter keysOrFilter = execute.getKeys();
            if (keysOrFilter.hasKey())
                {
                RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);
                Binary binKey    = BinaryHelper.toBinary(keysOrFilter.getKey());
                Binary binResult = (Binary) proxy.aggregate(List.of(binKey), aggregator);
                completeKeyValue(binKey, binResult, proxy.getCacheId(), observer);
                }
            else if (keysOrFilter.hasKeys())
                {
                RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);
                CollectionOfBytesValues keys     = keysOrFilter.getKeys();
                List<Binary>            listKeys = keys.getValuesList().stream()
                                                        .map(BinaryHelper::toBinary)
                                                        .toList();

                Binary binResult = (Binary) proxy.aggregate(listKeys, aggregator);
                complete(binResult, proxy.getCacheId(), observer);
                }
            else if (keysOrFilter.hasFilter())
                {
                Filter<?> filter    = fromByteString(keysOrFilter.getFilter());
                RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
                RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);
                Binary    binResult = (Binary) proxy.aggregate(Objects.requireNonNullElse(filter, AlwaysFilter.INSTANCE()), aggregator);
                complete(binResult, proxy.getCacheId(), observer);
                }
            else
                {
                RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);
                Binary    binResult = (Binary) proxy.aggregate(aggregator);
                complete(binResult, proxy.getCacheId(), observer);
                }
            }
        else
            {
            RemoteInstallGate.enforceCacheAggregatorInstall(aggregator, SerializationRole.GRPC, null);
            Binary    binResult = (Binary) proxy.aggregate(aggregator);
            complete(binResult, proxy.getCacheId(), observer);
            }
        }

    protected void onClear(NamedCacheProxy proxy, StreamObserver<NamedCacheResponse> observer)
        {
        proxy.clear();
        observer.onCompleted();
        }

    protected void onContainsEntry(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        BinaryKeyAndValue keyAndValue = unpack(request, BinaryKeyAndValue.class);
        Binary            binKey      = BinaryHelper.toBinary(keyAndValue.getKey());
        Binary            binValue    = BinaryHelper.toBinary(keyAndValue.getValue());
        boolean           fContains   = proxy.entrySet().contains(new SimpleMapEntry<>(binKey, binValue));
        complete(fContains, proxy.getCacheId(), observer);
        }

    protected void onContainsKey(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        Binary binKey = unpackBinary(request);
        complete(proxy.containsKey(binKey), proxy.getCacheId(), observer);
        }

    protected void onContainsValue(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        Binary binValue = unpackBinary(request);
        complete(proxy.containsValue(binValue), proxy.getCacheId(), observer);
        }

    @SuppressWarnings("resource")
    protected void onDestroyCache(int nId, StreamObserver<NamedCacheResponse> observer)
        {
        f_lock.lock();
        try
            {
            if (m_fClosed)
                {
                throw new IllegalStateException("this proxy channel is closed");
                }
            NamedCacheProxy proxy = m_aProxy.remove(nId);
            f_queryPages.invalidate(nId);
            if (proxy != null)
                {
                invalidateCapabilities(proxy);
                proxy.getNamedCache().destroy();
                }
            m_destroyedIds.add(nId);
            }
        finally
            {
            f_lock.unlock();
            }
        observer.onCompleted();
        }

    protected void onEnsureCache(EnsureCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        f_lock.lock();
        try
            {
            if (m_fClosed)
                {
                throw new IllegalStateException("this proxy channel is closed");
                }

            int cacheId;
            do
                {
                cacheId = Base.getRandom().nextInt(Integer.MAX_VALUE);
                }
            while (cacheId == 0 || m_aProxy.get(cacheId) != null || m_destroyedIds.contains(cacheId));

            GrpcConnection<?> connection = (GrpcConnection<?>) m_proxy.getChannel().getConnection();
            Member            member     = connection.getMember();
            NamedCache<?, ?>  cache      = m_proxy.ensureCache(request.getCache(), null, member);
            NamedCacheProxy   cacheProxy = new NamedCacheProxy();
            cacheProxy.setNamedCache(cache);
            cacheProxy.setCacheId(cacheId);

            Serializer serializerThis = m_proxy.getSerializer();
            Serializer serializerThat = CacheServiceProxy.getSerializer(cache);
            boolean    fCompatible    = ExternalizableHelper.isSerializerCompatible(serializerThis, serializerThat);

            ChannelStub channelStub = new ChannelStub(cacheId, fCompatible);
            channelStub.setSubject(getSubject());
            cacheProxy.addMapListener(new CacheListener(cacheId, channelStub.f_capabilities));
            cacheProxy.registerChannel(channelStub);

            m_aProxy.set(cacheId, cacheProxy);

            observer.onNext(response(cacheId).build());
            observer.onCompleted();
            }
        finally
            {
            f_lock.unlock();
            }
        }

    @SuppressWarnings("unchecked")
    protected void onGet(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        Binary                binKey    = unpackBinary(request);
        OptionalValue.Builder builder   = OptionalValue.newBuilder();
        ChannelStub           channel   = (ChannelStub) proxy.getChannel();
        Binary                binResult = null;

        if (channel.isSerializerCompatible())
            {
            binResult = (Binary) proxy.get(binKey);
            }
        else
            {
            ConvertingNamedCache cache = (ConvertingNamedCache) proxy.getNamedCache();
            Binary binKeyConv = (Binary) cache.getConverterKeyUp().convert(cache.getConverterKeyDown().convert(binKey));
            Binary binary = (Binary) cache.invokePassThru(binKeyConv, BinaryProcessors.get());
            if (binary != null)
                {
                Object oResult = ExternalizableHelper.fromBinary(binary, cache.getService().getSerializer());
                binResult = (Binary) cache.getConverterValueUp().convert(oResult);
                }
            }

        if (binResult == null || Binary.NO_BINARY.equals(binKey))
            {
            builder.setPresent(false);
            }
        else
            {
            builder.setPresent(true);
            builder.setValue(BinaryHelper.toByteString(binResult));
            }

        observer.onNext(response(proxy.getCacheId())
                .setType(ResponseType.Message)
                .setMessage(Any.pack(builder.build()))
                .build());
        observer.onCompleted();
        }

    @SuppressWarnings("unchecked")
    protected void onGetAll(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        int                     cacheId  = proxy.getCacheId();
        CollectionOfBytesValues colKeys  = unpack(request, CollectionOfBytesValues.class);
        List<Binary>            listKeys = colKeys.getValuesList().stream()
                .map(BinaryHelper::toBinary)
                .toList();

        BiConsumer<? super Binary, ? super Binary> callback = (k, v) ->
            {
            BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                    .setKey(BinaryHelper.toByteString(k))
                    .setValue(BinaryHelper.toByteString(v))
                    .build();

            observer.onNext(NamedCacheResponse.newBuilder()
                    .setCacheId(cacheId)
                    .setType(ResponseType.Message)
                    .setMessage(Any.pack(keyAndValue))
                    .build());
            };

        proxy.getAll(listKeys).forEach(callback);
        observer.onCompleted();
        }

    protected void onIndex(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        IndexRequest         indexRequest = unpack(request, IndexRequest.class);
        ValueExtractor<?, ?> extractor    = fromByteString(indexRequest.getExtractor());

        RemoteInstallGate.enforceCacheExtractorInstall(extractor, SerializationRole.GRPC, null);
        if (indexRequest.getAdd())
            {
            boolean       fSorted    = indexRequest.getSorted();
            Comparator<?> comparator = fromByteString(indexRequest.getComparator());

            RemoteInstallGate.enforceCacheComparatorInstall(comparator, SerializationRole.GRPC, null);
            proxy.addIndex(extractor, fSorted, comparator);
            }
        else
            {
            proxy.removeIndex(extractor);
            }
        observer.onCompleted();
        }

    @SuppressWarnings({"rawtypes", "unchecked"})
    protected void onInvoke(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        ExecuteRequest               execute      = unpack(request, ExecuteRequest.class);
        InvocableMap.EntryProcessor  processor    = fromByteString(execute.getAgent());
        KeysOrFilter                 keysOrFilter = execute.getKeys();
        KeysOrFilter.KeyOrFilterCase type         = keysOrFilter.getKeyOrFilterCase();

        if (type == KeysOrFilter.KeyOrFilterCase.KEY)
            {
            RemoteInstallGate.enforceCacheProcessorInstall(processor, SerializationRole.GRPC, null);
            Binary binKey   = BinaryHelper.toBinary(keysOrFilter.getKey());
            Binary binValue = (Binary) proxy.invoke(binKey, processor);
            completeKeyValue(binKey, binValue, proxy.getCacheId(), observer);
            }
        else if (type == KeysOrFilter.KeyOrFilterCase.KEYS)
            {
            RemoteInstallGate.enforceCacheProcessorInstall(processor, SerializationRole.GRPC, null);
            CollectionOfBytesValues keys     = keysOrFilter.getKeys();
            List<Binary>            listKeys = keys.getValuesList().stream()
                                                    .map(BinaryHelper::toBinary)
                                                    .toList();
            Map<Binary, Binary> map = proxy.invokeAll(listKeys, processor);
            completeMapStream(map, proxy.getCacheId(), observer);
            }
        else // either a Filter or nothing specified (i.e. AlwaysFilter)
            {
            Filter<?> filter = keysOrFilter.hasFilter()
                    ? BinaryHelper.fromByteString(keysOrFilter.getFilter(), m_serializer)
                    : AlwaysFilter.INSTANCE();

            RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
            RemoteInstallGate.enforceCacheProcessorInstall(processor, SerializationRole.GRPC, null);
            Map<Binary, Binary> map = proxy.invokeAll(filter, processor);
            completeMapStream(map, proxy.getCacheId(), observer);
            }
        }

    protected void onIsEmpty(NamedCacheProxy proxy, StreamObserver<NamedCacheResponse> observer)
        {
        complete(proxy.isEmpty(), proxy.getCacheId(), observer);
        }

    protected void onIsReady(NamedCacheProxy proxy, StreamObserver<NamedCacheResponse> observer)
        {
        complete(proxy.isReady(), proxy.getCacheId(), observer);
        }

    protected void onMapListener(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        MapListenerRequest listenerRequest = unpack(request, MapListenerRequest.class);
        boolean            fAdd            = listenerRequest.getSubscribe();
        KeyOrFilter        keyOrFilter     = listenerRequest.getKeyOrFilter();

        if (keyOrFilter.getKeyOrFilterCase() == KeyOrFilter.KeyOrFilterCase.KEY)
            {
            NamedCacheFactory.ListenerKeyRequest listenerKeyRequest = createListenerKeyRequest(proxy, listenerRequest);
            listenerKeyRequest.setAdd(fAdd);
            listenerKeyRequest.run();
            complete(listenerKeyRequest, observer);
            }
        else
            {
            NamedCacheFactory.ListenerFilterRequest listenerFilterRequest = createListenerFilterRequest(proxy, listenerRequest);
            listenerFilterRequest.setAdd(fAdd);
            listenerFilterRequest.run();
            complete(listenerFilterRequest, observer);
            }
        }


    protected NamedCacheFactory.ListenerKeyRequest createListenerKeyRequest(NamedCacheProxy proxy, MapListenerRequest request)
        {
        NamedCacheFactory.ListenerKeyRequest listenerKeyRequest = new NamedCacheFactory.ListenerKeyRequest();
        listenerKeyRequest.setNamedCache(proxy);
        listenerKeyRequest.setChannel(proxy.getChannel());

        Binary binKey = BinaryHelper.toBinary(request.getKeyOrFilter().getKey());
        listenerKeyRequest.setKey(binKey);
        listenerKeyRequest.setLite(request.getLite());
        listenerKeyRequest.setPriming(request.getPriming());
        listenerKeyRequest.setNamedCache(proxy);
        return listenerKeyRequest;
        }

    protected NamedCacheFactory.ListenerFilterRequest createListenerFilterRequest(NamedCacheProxy proxy, MapListenerRequest request)
        {
        MapTrigger<?, ?> trigger     = fromByteString(request.getTrigger());
        Filter<?>        dflt        = trigger == null ? AlwaysFilter.INSTANCE : null;
        KeyOrFilter      keyOrFilter = request.getKeyOrFilter();
        Filter<?>        filter      = keyOrFilter.getKeyOrFilterCase() == KeyOrFilter.KeyOrFilterCase.FILTER
                                                ? fromByteString(keyOrFilter.getFilter(), dflt) : null;

        if (filter instanceof InKeySetFilter<?>)
            {
            InKeySetFilter<?> filterKeys = new InKeySetFilter<>(null, ((InKeySetFilter<?>) filter).getKeys());
            filterKeys.ensureConverted(k -> ExternalizableHelper.toBinary(k, m_serializer));
            filter = filterKeys;
            }

        NamedCacheFactory.ListenerFilterRequest listenerFilterRequest = new NamedCacheFactory.ListenerFilterRequest();
        listenerFilterRequest.setNamedCache(proxy);
        listenerFilterRequest.setChannel(proxy.getChannel());
        listenerFilterRequest.setFilter(filter);
        listenerFilterRequest.setFilterId(request.getFilterId());
        listenerFilterRequest.setLite(request.getLite());
        listenerFilterRequest.setPriming(request.getPriming());
        listenerFilterRequest.setNamedCache(proxy);
        listenerFilterRequest.setTrigger(trigger);
        return listenerFilterRequest;
        }

    @SuppressWarnings("unchecked")
    protected void onPageOfEntries(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        BytesValue cookieBytes = request.hasMessage() ? unpack(request, BytesValue.class) : null;
        Binary     binCookie   = cookieBytes == null || cookieBytes.getValue().isEmpty()
                                    ? null : BinaryHelper.toBinary(cookieBytes);

        NamedCacheFactory.QueryRequest qr = new NamedCacheFactory.QueryRequest();
        qr.setCookie(binCookie);
        qr.setKeysOnly(false);
        qr.setNamedCache(proxy);
        qr.setChannel(proxy.getChannel());

        Binary              cookie;
        Map<Binary, Binary> map;
        while (true)
            {
            qr.run();
            if (qr.ensureResponse().isFailure())
                {
                complete(qr, observer);
                return;
                }

            NamedCacheFactory.PartialResponse response = (NamedCacheFactory.PartialResponse) qr.ensureResponse();
            map    = (Map<Binary, Binary>) response.getResult();
            cookie = response.getCookie();
            if (!map.isEmpty() || cookie == null)
                {
                break;
                }
            else
                {
                qr.setCookie(response.getCookie());
                }
            }


        observer.onNext(response(proxy)
                .setMessage(Any.pack(BinaryHelper.toBytesValue(cookie)))
                .build());

        completeMapStream(map, proxy.getCacheId(), observer);
        }

    @SuppressWarnings("unchecked")
    protected void onPageOfKeys(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        BytesValue cookieBytes = request.hasMessage() ? unpack(request, BytesValue.class) : null;
        Binary     binCookie   = cookieBytes == null || cookieBytes.getValue().isEmpty()
                                    ? null : BinaryHelper.toBinary(cookieBytes);

        NamedCacheFactory.QueryRequest qr = new NamedCacheFactory.QueryRequest();
        qr.setCookie(binCookie);
        qr.setKeysOnly(true);
        qr.setNamedCache(proxy);
        qr.setChannel(proxy.getChannel());

        Binary      cookie;
        Set<Binary> set;
        while (true)
            {
            qr.run();
            if (qr.ensureResponse().isFailure())
                {
                complete(qr, observer);
                return;
                }

            NamedCacheFactory.PartialResponse response = (NamedCacheFactory.PartialResponse) qr.ensureResponse();
            set    = (Set<Binary>) response.getResult();
            cookie = response.getCookie();
            if (!set.isEmpty() || cookie == null)
                {
                break;
                }
            else
                {
                qr.setCookie(response.getCookie());
                }
            }

        observer.onNext(response(proxy)
                .setMessage(Any.pack(BinaryHelper.toBytesValue(cookie)))
                .build());

        completeSetStream(set, proxy.getCacheId(), observer);
        }

    protected void onPut(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        PutRequest putRequest = unpack(request, PutRequest.class);
        long       ttl        = putRequest.hasTtl() ? putRequest.getTtl() : CacheMap.EXPIRY_DEFAULT;
        Binary     binKey     = BinaryHelper.toBinary(putRequest.getKey());
        Binary     binValue   = BinaryHelper.toBinary(putRequest.getValue());
        Binary     binResult  = (Binary) proxy.put(binKey, binValue, ttl);
        complete(binResult, proxy.getCacheId(), observer);
        }

    @SuppressWarnings("unchecked")
    protected void onPutAll(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        PutAllRequest           putRequest = unpack(request, PutAllRequest.class);
        List<BinaryKeyAndValue> entries    = putRequest.getEntriesList();
        if (!entries.isEmpty())
            {
            proxy.assertWriteable();
            Map<Binary, Binary> map = new HashMap<>();
            for (BinaryKeyAndValue keyAndValue : entries)
                {
                map.put(BinaryHelper.toBinary(keyAndValue.getKey()), BinaryHelper.toBinary(keyAndValue.getValue()));
                }
            long ttl = putRequest.getTtl();
            if (ttl == NamedCache.EXPIRY_DEFAULT)
                {
                proxy.putAll(map);
                }
            else if (((ChannelStub) proxy.getChannel()).isSerializerCompatible())
                {
                // The request keys and values are already serialized in the cache's format.
                // Convert keys to the same internal form used by the pass-through cache view,
                // but leave values as their existing serialized Binary form.
                NamedCache cache = proxy.getNamedCache();
                if (cache.getCacheService() instanceof PartitionedService)
                    {
                    CacheService service = cache.getCacheService();
                    if (!service.isVersionCompatible(DistributedAsyncNamedCache.IS_BINARY_PROCESSOR_COMPATIBLE))
                        {
                        int nVersion = service.getMinimumServiceVersion();
                        throw new UnsupportedOperationException("the whole cluster is not running a compatible version to execute "
                                + "this method (version=\"" + com.tangosol.internal.util.VersionHelper.toVersionString(nVersion, true)
                                + "\" encoded=" + nVersion + ")");
                        }
                    Converter<Binary, Binary> converter =
                            ((PartitionedService) cache.getCacheService()).instantiateKeyToBinaryConverter(null, true);
                    Map<Binary, Binary> mapInternal = new HashMap<>(map.size());
                    for (Map.Entry<Binary, Binary> entry : map.entrySet())
                        {
                        mapInternal.put(converter.convert(entry.getKey()), entry.getValue());
                        }
                    proxy.async().invokeAll(mapInternal.keySet(), BinaryProcessors.putAll(mapInternal, ttl)).join();
                    }
                else
                    {
                    proxy.async().putAll(map, ttl).join();
                    }
                }
            else
                {
                // The serializers differ, so convert each request Binary to the cache's
                // logical key/value types before invoking the normal typed cache operation.
                ConvertingNamedCache cache = (ConvertingNamedCache) proxy.getNamedCache();
                Map<Object, Object> mapConverted = new HashMap<>(map.size());
                for (Map.Entry<Binary, Binary> entry : map.entrySet())
                    {
                    mapConverted.put(cache.getConverterKeyDown().convert(entry.getKey()),
                            cache.getConverterValueDown().convert(entry.getValue()));
                    }
                cache.getNamedCache().async().putAll(mapConverted, ttl).join();
                }
            }
        observer.onCompleted();
        }

    @SuppressWarnings("unchecked")
    protected void onPutIfAbsent(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        proxy.assertWriteable();
        PutRequest putRequest = unpack(request, PutRequest.class);
        long       ttl        = putRequest.hasTtl() ? putRequest.getTtl() : CacheMap.EXPIRY_DEFAULT;
        Binary     binKey     = BinaryHelper.toBinary(putRequest.getKey());
        Binary     binValue   = BinaryHelper.toBinary(putRequest.getValue());
        Binary     binResult;

        if (((ChannelStub) proxy.getChannel()).isSerializerCompatible())
            {
            binResult = (Binary) proxy.invoke(binKey, BinaryProcessors.putIfAbsent(binValue, ttl));
            binResult = ExternalizableHelper.fromBinary(binResult, proxy.getCacheService().getSerializer());
            }
        else
            {
            ConvertingNamedCache cache       = (ConvertingNamedCache) proxy.getNamedCache();
            Binary                binKeyConv = (Binary) cache.getConverterKeyUp().convert(cache.getConverterKeyDown().convert(binKey));
            Object                oValue     = cache.getConverterValueDown().convert(binValue);
            Binary                binValueConv = ExternalizableHelper.toBinary(oValue, cache.getService().getSerializer());
            Binary                binary     = (Binary) cache.invokePassThru(binKeyConv, BinaryProcessors.putIfAbsent(binValueConv, ttl));
            if (binary != null)
                {
                Object oResult = ExternalizableHelper.fromBinary(binary, cache.getService().getSerializer());
                binResult = oResult == null ? null : (Binary) cache.getConverterValueUp().convert(oResult);
                }
            else
                {
                binResult = null;
                }
            }
        complete(binResult, proxy.getCacheId(), observer);
        }

    /**
     * Execute or replay a bounded ordered page on this connection.
     */
    protected void onQueryPage(NamedCacheProxy proxy, NamedCacheRequest request,
            StreamObserver<NamedCacheResponse> observer)
        {
        if (m_nProtocolVersion < 3)
            {
            throw Status.UNIMPLEMENTED.withDescription("ordered query pages require CacheService protocol version 3")
                    .asRuntimeException();
            }
        QueryPageRequest page = unpack(request, QueryPageRequest.class);
        int cacheId = proxy.getCacheId();
        if (!page.getUnknownFields().asMap().isEmpty())
            {
            throw Status.INVALID_ARGUMENT.withDescription("Unknown ordered query request fields").asRuntimeException();
            }
        if (page.hasReleaseQueryId())
            {
            f_queryPages.release(cacheId, page.getReleaseQueryId());
            observer.onCompleted();
            return;
            }
        NamedCache<?, ?> cache = getNonPassThruCache(proxy);
        if (!(cache instanceof QueryPageSupport))
            {
            throw Status.UNIMPLEMENTED.withDescription("this cache does not support ordered query pages")
                    .asRuntimeException();
            }
        QueryPageSupport support = (QueryPageSupport) cache;
        Object identity = queryPageIdentity(support);
        Context context = Context.current();
        f_queryPages.fetch(cacheId, identity, page,
                fetch -> selectQueryPage(cache, support, identity, fetch, context))
                .whenComplete((response, error) ->
                    {
                    try
                        {
                        inQueryContext(context, () ->
                            {
                            if (error == null)
                                {
                                observer.onNext(NamedCacheResponse.newBuilder().setCacheId(cacheId)
                                        .setType(ResponseType.Message).setMessage(Any.pack(response)).build());
                                observer.onCompleted();
                                }
                            else
                                {
                                observer.onError(error);
                                }
                            return null;
                            });
                        }
                    catch (Throwable failure)
                        {
                        observer.onError(failure);
                        }
                    });
        }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private CompletableFuture<QueryPageRegistry.Page> selectQueryPage(NamedCache cache, QueryPageSupport support,
            Object identity, QueryPageRegistry.Fetch fetch, Context context)
        {
        QueryPageDefinition definition = fetch.definition;
        Filter filter = definition.hasFilter() ? fromByteString(definition.getFilter()) : AlwaysFilter.INSTANCE;
        Comparator comparator = definition.hasComparator() ? fromByteString(definition.getComparator()) : null;
        if (filter == null || definition.hasComparator() && comparator == null)
            {
            throw Status.INVALID_ARGUMENT.withDescription("Ordered query controls must not encode null")
                    .asRuntimeException();
            }
        if (filter instanceof com.tangosol.util.filter.LimitFilter)
            {
            throw Status.INVALID_ARGUMENT.withDescription("Ordered query continuation does not accept numbered LimitFilter pages")
                    .asRuntimeException();
            }
        RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
        RemoteInstallGate.enforceCacheComparatorInstall(comparator, SerializationRole.GRPC, null);
        Serializer storageSerializer = cache.getCacheService().getSerializer();
        QueryPageAggregator aggregator = new QueryPageAggregator(comparator, definition.getTargetValue(),
                definition.getDescending(), definition.getRowLimit() + 1, fetch.anchor, storageSerializer);
        if (context.isCancelled())
            {
            throw Status.CANCELLED.withDescription("Query connection was cancelled").asRuntimeException();
            }
        PriorityAggregator priority = new PriorityAggregator(aggregator);
        priority.setRequestTimeoutMillis(definition.getTimeoutMillis());
        priority.setExecutionTimeoutMillis(definition.getTimeoutMillis());
        CompletableFuture<Object[]> result = cache.async().aggregate(filter, priority);
        return result.thenApply(rows -> inQueryContext(context,
                () -> encodeQueryPage(cache, support, identity, fetch, storageSerializer, rows)));
        }

    private QueryPageRegistry.Page encodeQueryPage(NamedCache cache, QueryPageSupport support,
            Object identity, QueryPageRegistry.Fetch fetch, Serializer storageSerializer, Object[] result)
        {
        QueryPageDefinition definition = fetch.definition;
        List<?> rows = (List<?>) result[0];
        boolean more = (Boolean) result[1];
        QueryPageResponse.Builder builder = QueryPageResponse.newBuilder()
                .setQueryId(definition.getQueryId()).setOrdinal(fetch.ordinal)
                .setRowLimit(definition.getRowLimit()).setByteLimit(definition.getByteLimit())
                .setExpiresAtMillis(fetch.expiresAt).setContinuation(fetch.nextToken);
        boolean compatible = ExternalizableHelper.isSerializerCompatible(storageSerializer, getSerializer());
        Set<ByteString> keys = new HashSet<>();
        Binary[] anchor = fetch.anchor;
        for (Object candidate : rows)
            {
            Binary[] row = QueryPageAggregator.binaryPair(candidate);
            if (builder.getEntriesCount() == definition.getRowLimit())
                {
                more = true;
                break;
                }
            Binary key = row[0];
            Binary value = row[1];
            if (!compatible)
                {
                key = ExternalizableHelper.toBinary(ExternalizableHelper.fromBinary(key, storageSerializer), getSerializer());
                Binary roundTrip = ExternalizableHelper.toBinary(
                        ExternalizableHelper.fromBinary(key, getSerializer()), storageSerializer);
                if (!QueryPageAggregator.keyIdentity(roundTrip).equals(row[0]))
                    {
                    throw Status.FAILED_PRECONDITION.withDescription("Query key identity cannot be preserved by this serializer")
                            .asRuntimeException();
                    }
                value = ExternalizableHelper.toBinary(ExternalizableHelper.fromBinary(value, storageSerializer), getSerializer());
                }
            if (value == null)
                {
                value = ExternalizableHelper.toBinary(null, getSerializer());
                }
            BinaryKeyAndValue entry = BinaryKeyAndValue.newBuilder().setKey(BinaryHelper.toByteString(key))
                    .setValue(BinaryHelper.toByteString(value)).build();
            if (!keys.add(entry.getKey()))
                {
                throw Status.FAILED_PRECONDITION.withDescription("Query serialization produced duplicate key identities")
                        .asRuntimeException();
                }
            builder.addEntries(entry);
            if (builder.build().getSerializedSize() > definition.getByteLimit())
                {
                builder.removeEntries(builder.getEntriesCount() - 1);
                if (builder.getEntriesCount() == 0)
                    {
                    throw Status.RESOURCE_EXHAUSTED.withDescription("Ordered query row exceeds the requested encoded byte limit")
                            .asRuntimeException();
                    }
                more = true;
                break;
                }
            anchor = row;
            }
        if (!more)
            {
            builder.setEnd(true).clearContinuation();
            }
        if (Context.current().isCancelled() || queryPageIdentity(support) != identity)
            {
            throw Status.FAILED_PRECONDITION.withDescription("Ordered query cache incarnation or connection changed during fetch")
                    .asRuntimeException();
            }
        return new QueryPageRegistry.Page(builder.build(), anchor);
        }

    /**
     * Read the cache incarnation. A storage-owner refusal is a status so safe
     * disclosure keeps its message.
     */
    private static Object queryPageIdentity(QueryPageSupport support)
        {
        try
            {
            return support.getQueryPageIdentity();
            }
        catch (UnsupportedOperationException e)
            {
            // only the two public owner preconditions are safe to disclose
            String message = e.getMessage();
            if ("ordered query pages require support from every storage owner".equals(message)
                    || "ordered query pages require available storage owners".equals(message))
                {
                throw Status.FAILED_PRECONDITION.withDescription(message).asRuntimeException();
                }
            throw e;
            }
        }

    /** Retain the authenticated subject, gRPC cancellation and container on completion. */
    private <T> T inQueryContext(Context context, Supplier<T> action)
        {
        Context previous = context.attach();
        try
            {
            ContainerContext container = m_service.getDependencies().getContext()
                    .map(com.tangosol.application.Context::getContainerContext).orElse(null);
            Supplier<T> contextual = () -> GrpcSecurityContext.supplyAs(getSubject(), action);
            return container == null ? contextual.get() : container.runInDomainPartitionContext(contextual::get);
            }
        finally
            {
            context.detach(previous);
            }
        }

    @SuppressWarnings("unchecked")
    protected void onQueryEntrySet(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        QueryRequest  query      = unpack(request, QueryRequest.class);
        Filter<?>     filter     = query.hasFilter() ? fromByteString(query.getFilter()) : AlwaysFilter.INSTANCE();
        Comparator<?> comparator = query.hasComparator() ? fromByteString(query.getComparator()) : null;
        int           cacheId    = proxy.getCacheId();

        RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
        RemoteInstallGate.enforceCacheComparatorInstall(comparator, SerializationRole.GRPC, null);
        Consumer<Map.Entry<? extends Binary, ? extends Binary>> callback = entry ->
            {
            BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                    .setKey(BinaryHelper.toByteString(entry.getKey()))
                    .setValue(BinaryHelper.toByteString(entry.getValue()))
                    .build();

            observer.onNext(NamedCacheResponse.newBuilder()
                    .setCacheId(cacheId)
                    .setType(ResponseType.Message)
                    .setMessage(Any.pack(keyAndValue))
                    .build());
            };

        if (comparator == null)
            {
            Set<Map.Entry<Binary, Binary>> set = proxy.entrySet(filter);
            for (Map.Entry<Binary, Binary> entry : set)
                {
                callback.accept(entry);
                }
            }
        else
            {
            NamedCache<?, ?> cache = getNonPassThruCache(proxy);
            for (Map.Entry<?, ?> entry : cache.entrySet(filter, comparator))
                {
                sendEntry(proxy, entry, observer);
                }
            }
        observer.onCompleted();
        }

    @SuppressWarnings("unchecked")
    protected void onQueryKeySet(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        QueryRequest query   = unpack(request, QueryRequest.class);
        Filter<?>    filter  = query.hasFilter() ? fromByteString(query.getFilter()) : AlwaysFilter.INSTANCE();
        int          cacheId = proxy.getCacheId();

        RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
        Consumer<Binary> callback = binary ->
            {
            observer.onNext(NamedCacheResponse.newBuilder()
                    .setCacheId(cacheId)
                    .setType(ResponseType.Message)
                    .setMessage(Any.pack(BinaryHelper.toBytesValue(binary)))
                    .build());
            };

        Set<Binary> set = proxy.keySet(filter);
        set.forEach(callback);
        observer.onCompleted();
        }

    @SuppressWarnings("unchecked")
    protected void onQueryValues(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        QueryRequest  query      = unpack(request, QueryRequest.class);
        Filter<?>     filter     = query.hasFilter() ? fromByteString(query.getFilter()) : AlwaysFilter.INSTANCE();
        Comparator<?> comparator = query.hasComparator() ? fromByteString(query.getComparator()) : null;

        RemoteInstallGate.enforceCacheFilterInstall(filter, SerializationRole.GRPC, null);
        RemoteInstallGate.enforceCacheComparatorInstall(comparator, SerializationRole.GRPC, null);
        if (comparator == null)
            {
            Consumer<Binary> callback = binary -> sendValue(proxy, binary, observer);
            proxy.values(filter).forEach(callback);
            }
        else
            {
            NamedCache<?, ?> cache = getNonPassThruCache(proxy);
            for (Map.Entry<?, ?> entry : cache.entrySet(filter, comparator))
                {
                sendValue(proxy, ExternalizableHelper.toBinary(entry.getValue(), getSerializer()), observer);
                }
            }
        observer.onCompleted();
        }

    /**
     * Obtain the non-pass-through cache used to execute object queries.
     *
     * @param proxy  the cache proxy
     *
     * @return the non-pass-through cache
     */
    protected NamedCache<?, ?> getNonPassThruCache(NamedCacheProxy proxy)
        {
        return m_ccf.ensureTypedCache(proxy.getCacheName(), m_ccf.getConfigClassLoader(), TypeAssertion.WITHOUT_TYPE_CHECKING);
        }

    /**
     * Send an entry serialized using the protocol serializer.
     *
     * @param proxy     the cache proxy
     * @param entry     the entry to send
     * @param observer  the response observer
     */
    protected void sendEntry(NamedCacheProxy proxy, Map.Entry<?, ?> entry, StreamObserver<NamedCacheResponse> observer)
        {
        BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                .setKey(BinaryHelper.toByteString(ExternalizableHelper.toBinary(entry.getKey(), getSerializer())))
                .setValue(BinaryHelper.toByteString(ExternalizableHelper.toBinary(entry.getValue(), getSerializer())))
                .build();

        observer.onNext(NamedCacheResponse.newBuilder()
                .setCacheId(proxy.getCacheId())
                .setType(ResponseType.Message)
                .setMessage(Any.pack(keyAndValue))
                .build());
        }

    /**
     * Send a value serialized using the protocol serializer.
     *
     * @param proxy     the cache proxy
     * @param value     the value to send
     * @param observer  the response observer
     */
    protected void sendValue(NamedCacheProxy proxy, Binary value, StreamObserver<NamedCacheResponse> observer)
        {
        observer.onNext(NamedCacheResponse.newBuilder()
                .setCacheId(proxy.getCacheId())
                .setType(ResponseType.Message)
                .setMessage(Any.pack(BinaryHelper.toBytesValue(value)))
                .build());
        }

    protected void onRemove(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        Binary binKey    = unpackBinary(request);
        Binary binResult = (Binary) proxy.remove(binKey);
        complete(binResult, proxy.getCacheId(), observer);
        }

    protected void onRemoveMapping(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        BinaryKeyAndValue keyAndValue = unpack(request, BinaryKeyAndValue.class);
        Binary            binKey      = BinaryHelper.toBinary(keyAndValue.getKey());
        Object            oValue      = fromByteString(keyAndValue.getValue());
        Binary            binResult   = (Binary) proxy.invoke(binKey, CacheProcessors.remove(oValue));
        Boolean           fRemoved    = fromBinary(binResult);
        complete(fRemoved, proxy.getCacheId(), observer);
        }

    @SuppressWarnings("unchecked")
    protected void onReplace(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        BinaryKeyAndValue keyAndValue = unpack(request, BinaryKeyAndValue.class);
        Binary            binKey      = BinaryHelper.toBinary(keyAndValue.getKey());
        Binary            binValue    = BinaryHelper.toBinary(keyAndValue.getValue());
        Object            oValue      = fromBinary(binValue);
        Binary            binResult   = (Binary) proxy.replace(binKey, oValue);
        complete(binResult, proxy.getCacheId(), observer);
        }

    protected void onReplaceMapping(NamedCacheProxy proxy, NamedCacheRequest request, StreamObserver<NamedCacheResponse> observer)
        {
        ReplaceMappingRequest mappingRequest = unpack(request, ReplaceMappingRequest.class);
        Binary                binKey         = BinaryHelper.toBinary(mappingRequest.getKey());
        Binary                binValuePrev   = BinaryHelper.toBinary(mappingRequest.getPreviousValue());
        Object                oValuePrev     = fromBinary(binValuePrev);
        Binary                binValueNew    = BinaryHelper.toBinary(mappingRequest.getNewValue());
        Object                oValueNew      = fromBinary(binValueNew);

        Binary  binResult = (Binary) proxy.invoke(binKey, CacheProcessors.replace(oValuePrev, oValueNew));
        boolean fReplaced = fromBinary(binResult);
        complete(fReplaced, proxy.getCacheId(), observer);
        }

    protected void onSize(NamedCacheProxy proxy, StreamObserver<NamedCacheResponse> observer)
        {
        complete(proxy.size(), proxy.getCacheId(), observer);
        }

    private void invalidateCapabilities(NamedCacheProxy proxy)
        {
        if (proxy.getChannel() instanceof ChannelStub channel)
            {
            channel.f_capabilities.invalidate();
            }
        }

    protected void onTruncate(NamedCacheProxy proxy, StreamObserver<NamedCacheResponse> observer)
        {
        proxy.truncate();
        invalidateCapabilities(proxy);
        // The lifecycle callback may arrive after the caller's next request.
        f_queryPages.invalidate(proxy.getCacheId());
        observer.onCompleted();
        }

    /**
     * Create a {@link NamedCacheResponse.Builder} with the cache
     * identifier set to the value of the cache identifier of
     * a specified {@link NamedCacheProxy}.
     *
     * @param proxy  the {@link NamedCacheProxy} to use to set the
     *               cache identifier
     *
     * @return a {@link NamedCacheResponse.Builder} with the cache
     *         identifier set to the {@link NamedCacheProxy} cache
     *         identifier
     */
    protected NamedCacheResponse.Builder response(NamedCacheProxy proxy)
        {
        return response(proxy.getCacheId());
        }

    /**
     * Create a {@link NamedCacheResponse.Builder} with the cache
     * identifier set to the specified value.
     *
     * @param cacheId  the cache identifier
     *
     * @return a {@link NamedCacheResponse.Builder} with the cache
     *         identifier set to the specified value
     */
    protected NamedCacheResponse.Builder response(int cacheId)
        {
        return NamedCacheResponse.newBuilder().setCacheId(cacheId);
        }

    /**
     * Return a {@link BytesValue} from a {@link NamedCacheRequest}
     * converted to a {@link Binary}.
     *
     * @param request  the {@link NamedCacheRequest} to get the {@link BytesValue} from
     * @return the {@link BytesValue} from a {@link NamedCacheRequest}
     *         converted to a {@link Binary}
     */
    protected Binary unpackBinary(NamedCacheRequest request)
        {
        BytesValue binaryValue = unpack(request, BytesValue.class);
        return BinaryHelper.toBinary(binaryValue.getValue());
        }

    // ----- inner class: ChannelStub ---------------------------------------

    /**
     * A stub of an Extend {@link Channel} used to handle event messages.
     */
    public class ChannelStub
            extends Channel
        {
        private final CacheCapabilities f_capabilities = new CacheCapabilities();

        /**
         * Create the {@link ChannelStub}.
         *
         * @param cacheId      the cache identifier
         * @param fCompatible  {@code true} if the client's serializer is compatible with the
         *                     underlying cache service serializer
         */
        public ChannelStub(int cacheId, boolean fCompatible)
            {
            com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol protocol
                    = new com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol();

            NamedCacheFactory factory = new NamedCacheFactory();
            factory.setProtocol(protocol);
            factory.setVersion(protocol.getCurrentVersion());
            setMessageFactory(factory);
            m_cacheId     = cacheId;
            m_fCompatible = fCompatible;
            }

        @Override
        public void send(com.tangosol.net.messaging.Message message)
            {
            if (message instanceof NamedCacheFactory.MapEvent event)
                {
                // CacheListener owns truncate notification and query invalidation.
                // The Extend lifecycle marker is not an entry event.
                if (event.isTruncate())
                    {
                    return;
                    }
                int     nId        = event.getId();
                boolean fSynthetic = event.isSynthetic();
                boolean fPriming   = event.isPriming();
                boolean fUpdate    = nId == MapEvent.ENTRY_UPDATED;
                Object  oKey       = event.getKey();
                Object  oValueOld  = event.getValueOld();
                Object  oValueNew  = event.getValueNew();

                boolean fVersionUpdate = fSynthetic && fPriming && fUpdate &&
                                oKey == null && oValueNew == null && oValueOld == null;

                MapEventMessage.Builder builder = MapEventMessage.newBuilder()
                        .setId(nId)
                        .setKey(BinaryHelper.toByteString((Binary) event.getKey()))
                        .setPriming(fPriming)
                        .setSynthetic(fSynthetic)
                        .setExpired(event.isExpired())
                        .setVersionUpdate(fVersionUpdate)
                        .setTransformationState(MapEventMessage.TransformationState.forNumber(event.getTransformationState()));

                Binary binOld = (Binary) event.getValueOld();
                if (binOld != null)
                    {
                    builder.setOldValue(BinaryHelper.toByteString(binOld));
                    }

                Binary binNew = (Binary) event.getValueNew();
                if (binNew != null)
                    {
                    builder.setNewValue(BinaryHelper.toByteString(binNew));
                    }

                long[] filterIds = event.getFilterIds();
                if (filterIds != null && filterIds.length > 0)
                    {
                    builder.addAllFilterIds(LongStream.of(filterIds).boxed().toList());
                    }

                NamedCacheResponse response = NamedCacheResponse.newBuilder()
                        .setCacheId(m_cacheId)
                        .setType(ResponseType.MapEvent)
                        .setMessage(Any.pack(builder.build()))
                        .build();

                m_eventObserver.onNext(response);
                }
            }

        @Override
        public com.tangosol.net.messaging.Connection getConnection()
            {
            return new ConnectionStub();
            }

        @Override
        public Peer getConnectionManager()
            {
            return new ConnectionManagerStub();
            }

        /**
         * Return {@code true} if the client's serializer is compatible with the
         * underlying cache service serializer.
         *
         * @return {@code true} if the client's serializer is compatible with the
         *         underlying cache service serializer
         */
        public boolean isSerializerCompatible()
            {
            return m_fCompatible;
            }

        // ----- data members -----------------------------------------------

        /**
         * The cache identifier.
         */
        protected final int m_cacheId;

        /**
         * {@code true} if the client's serializer is compatible with the underlying cache service serializer.
         */
        protected final boolean m_fCompatible;
        }

    // ----- inner class: ConnectionStub ------------------------------------

    /**
     * A stub for a {@link Connection}.
     */
    protected static class ConnectionStub
            extends Connection
        {
        @Override
        public String toString()
            {
            return "GrpcConnection";
            }

        @Override
        public ConnectionManager getConnectionManager()
            {
            return new ConnectionManagerStub();
            }
        }

    // ----- inner class: ConnectionManagerStub -----------------------------

    /**
     * A stub for a {@link ConnectionManager}.
     */
    protected static class ConnectionManagerStub
            extends Acceptor
        {
        public ConnectionManagerStub()
            {
            super("GrpcAcceptor", null, false);
            }

        @Override
        public String toString()
            {
            return "GrpcAcceptor";
            }
        }

    // ----- inner class: CacheListener -------------------------------------

    /**
     * A {@link NamedCacheDeactivationListener} to receive truncate and destroy
     * events for the cache.
     */
    @SuppressWarnings("rawtypes")
    protected class CacheListener
            implements NamedCacheDeactivationListener
        {
        public CacheListener(int cacheId)
            {
            this(cacheId, null);
            }

        private CacheListener(int cacheId, CacheCapabilities capabilities)
            {
            m_cacheId = cacheId;
            f_capabilities = capabilities;
            }

        private void invalidate()
            {
            if (f_capabilities != null)
                {
                f_capabilities.invalidate();
                }
            f_queryPages.invalidate(m_cacheId);
            }

        private final CacheCapabilities f_capabilities;

        @Override
        public void entryInserted(MapEvent evt)
            {
            // unused
            }

        @Override
        public void entryUpdated(MapEvent evt)
            {
            // Cache truncated
            invalidate();
            send(ResponseType.Truncated);
            }

        @Override
        public void entryDeleted(MapEvent evt)
            {
            invalidate();
            // Deactivation also dispatches entryDeleted when a cache is released
            // or its local cache service stops; only report true destruction.
            Object source = evt.getSource();
            if (source instanceof NamedCache && ((NamedCache) source).isDestroyed())
                {
                send(ResponseType.Destroyed);
                }
            }

        private void send(ResponseType type)
            {
            NamedCacheResponse event = NamedCacheResponse.newBuilder()
                    .setCacheId(m_cacheId)
                    .setType(type)
                    .build();
            try
                {
                m_eventObserver.onNext(event);
                }
            catch (Exception e)
                {
                Throwable cause = Exceptions.getRootCause(e);
                if (!(cause instanceof SocketException))
                    {
                    throw Exceptions.ensureRuntimeException(e);
                    }
                }
            }

        @Override
        public boolean equals(Object o)
            {
            if (o == null || getClass() != o.getClass()) return false;
            CacheListener that = (CacheListener) o;
            return m_cacheId == that.m_cacheId;
            }

        @Override
        public int hashCode()
            {
            return Objects.hashCode(m_cacheId);
            }

        // ----- data members -----------------------------------------------

        /**
         * The cache identifier.
         */
        private final int m_cacheId;
        }

    // ----- data members ---------------------------------------------------

    /**
     * An array of {@link NamedCacheProxy} instances indexed by the cache identifier.
     */
    protected final LongArray<NamedCacheProxy> m_aProxy = new SparseArray<>();

    /** Connection-bound ordered query state, including final-page replay. */
    private final QueryPageRegistry f_queryPages = new QueryPageRegistry();

    /**
     * The negotiated CacheService protocol version.
     */
    protected int m_nProtocolVersion;

    /**
     * A flag indicating whether this proxy protocol is closed.
     */
    protected volatile boolean m_fClosed;
    }
