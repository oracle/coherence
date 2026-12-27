/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.oracle.coherence.grpc.proxy;

import com.google.protobuf.ByteString;
import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.MapEventResponse;
import com.oracle.coherence.grpc.MapListenerResponse;
import com.oracle.coherence.grpc.CacheRequestHolder;
import com.oracle.coherence.grpc.MapListenerRequest;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.net.AsyncNamedCache;
import com.tangosol.net.BackingMapManager;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.DistributedCacheService;
import com.tangosol.net.NamedCache;
import com.tangosol.net.cache.CacheEvent;
import com.tangosol.util.Binary;
import com.tangosol.util.Converter;
import com.tangosol.util.ConverterCollections;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapListener;
import com.tangosol.util.NullImplementation;
import com.tangosol.util.ObservableMap;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for v0 map listener event serialization. */
class MapListenerProxyTest
    {
    @Test
    void shouldPassThroughCompatibleBinaryEventBytes()
        {
        Serializer serializer = new DefaultSerializer();
        AtomicInteger calls = new AtomicInteger();
        Converter<Object, Object> internal = value ->
            {
            calls.incrementAndGet();
            throw new AssertionError("binary event value was converted");
            };
        Binary key = binary(1, 2, 3);
        Binary oldValue = binary(4, 5, 6);
        Binary newValue = binary(7, 8, 9);
        MapEvent<?, ?> raw = new CacheEvent(observableMap(), MapEvent.ENTRY_UPDATED, key, oldValue, newValue,
                false, CacheEvent.TransformationState.NON_TRANSFORMABLE);
        MapEvent<?, ?> inner = ConverterCollections.getMapEvent(observableMap(), raw, value -> "account-key", internal);
        MapEvent<?, ?> event = ConverterCollections.getMapEvent(observableMap(), inner, value -> value,
                NullImplementation.getConverter());
        TestProxy proxy = new TestProxy(serializer, serializer, internal);
        proxy.key("account-key", false);

        MapEventResponse response = proxy.response(event);

        assertEquals(BinaryHelper.toByteString("account-key", serializer), response.getKey());
        assertEquals(ByteString.copyFrom(oldValue.toByteArray()), response.getOldValue());
        assertEquals(ByteString.copyFrom(newValue.toByteArray()), response.getNewValue());
        assertEquals(0, calls.get());
        }

    @Test
    void shouldKeepLiteEventValuesOmitted()
        {
        Serializer serializer = new DefaultSerializer();
        AtomicInteger calls = new AtomicInteger();
        Converter<Object, Object> internal = value ->
            {
            calls.incrementAndGet();
            throw new AssertionError("lite event value was converted");
            };
        Binary key = binary(1, 2, 3);
        MapEvent<?, ?> raw = new CacheEvent(observableMap(), MapEvent.ENTRY_UPDATED, key,
                binary(4, 5), binary(6, 7), false, CacheEvent.TransformationState.NON_TRANSFORMABLE);
        MapEvent<?, ?> inner = ConverterCollections.getMapEvent(observableMap(), raw,
                value -> "account-key", internal);
        MapEvent<?, ?> event = ConverterCollections.getMapEvent(observableMap(), inner,
                value -> value, NullImplementation.getConverter());
        TestProxy proxy = new TestProxy(serializer, serializer, internal);
        proxy.key("account-key", true);

        MapEventResponse response = proxy.response(event);

        assertEquals(ByteString.EMPTY, response.getOldValue());
        assertEquals(ByteString.EMPTY, response.getNewValue());
        assertEquals(0, calls.get());
        }

    @Test
    void shouldEncodeStoredPofNullAsEmptyValue()
        {
        Serializer serializer = new ConfigurablePofContext();
        Binary key = binary(1, 2, 3);
        Binary oldValue = ExternalizableHelper.toBinary("old", serializer);
        Binary nullValue = ExternalizableHelper.toBinary(null, serializer);
        MapEvent<?, ?> raw = new CacheEvent(observableMap(), MapEvent.ENTRY_UPDATED, key,
                oldValue, nullValue, false, CacheEvent.TransformationState.NON_TRANSFORMABLE);
        Converter<Object, Object> internal = value -> ExternalizableHelper.fromBinary((Binary) value, serializer);
        MapEvent<?, ?> inner = ConverterCollections.getMapEvent(observableMap(), raw,
                value -> "account-key", internal);
        MapEvent<?, ?> event = ConverterCollections.getMapEvent(observableMap(), inner,
                value -> value, NullImplementation.getConverter());
        TestProxy proxy = new TestProxy(serializer, serializer, internal);
        proxy.key("account-key", false);

        MapEventResponse response = proxy.response(event);

        assertEquals(ByteString.copyFrom(oldValue.toByteArray()), response.getOldValue());
        assertEquals(ByteString.EMPTY, response.getNewValue());
        }

    @Test
    void shouldUseSerializerFallbackForIncompatibleFormats()
        {
        Serializer requestSerializer = new DefaultSerializer();
        Serializer cacheSerializer = new ConfigurablePofContext();
        Binary key = binary(1, 2, 3);
        Binary value = binary(4, 5, 6);
        MapEvent<?, ?> raw = new CacheEvent(observableMap(), MapEvent.ENTRY_UPDATED, key, value, value,
                false, CacheEvent.TransformationState.TRANSFORMABLE);
        Converter<Object, Object> internal = item -> item;
        MapEvent<?, ?> event = ConverterCollections.getMapEvent(observableMap(), raw,
                item -> item, internal);
        TestProxy proxy = new TestProxy(requestSerializer, cacheSerializer, internal);
        proxy.key(key, false);

        MapEventResponse response = proxy.response(event);

        assertEquals(BinaryHelper.toByteString(key, requestSerializer), response.getKey());
        assertEquals(BinaryHelper.toByteString(value, requestSerializer), response.getOldValue());
        assertEquals(BinaryHelper.toByteString(value, requestSerializer), response.getNewValue());
        }

    @Test
    void shouldUseSerializerFallbackForTransformedEvent()
        {
        Serializer serializer = new DefaultSerializer();
        AtomicInteger calls = new AtomicInteger();
        Converter<Object, Object> internal = value ->
            {
            calls.incrementAndGet();
            return ExternalizableHelper.fromBinary((Binary) value, serializer);
            };
        Binary key = binary(1, 2, 3);
        Binary oldValue = ExternalizableHelper.toBinary("old", serializer);
        Binary newValue = ExternalizableHelper.toBinary("new", serializer);
        MapEvent<?, ?> raw = new CacheEvent(observableMap(), MapEvent.ENTRY_UPDATED, key,
                oldValue, newValue, false, CacheEvent.TransformationState.TRANSFORMED);
        MapEvent<?, ?> inner = ConverterCollections.getMapEvent(observableMap(), raw,
                value -> value, internal);
        MapEvent<?, ?> event = ConverterCollections.getMapEvent(observableMap(), inner,
                value -> value, NullImplementation.getConverter());
        TestProxy proxy = new TestProxy(serializer, serializer, internal);
        proxy.key(key, false);

        MapEventResponse response = proxy.response(event);

        assertEquals(BinaryHelper.toByteString("old", serializer), response.getOldValue());
        assertEquals(BinaryHelper.toByteString("new", serializer), response.getNewValue());
        assertEquals(2, calls.get());
        }

    @Test
    void shouldSerializeOrdinaryBinaryEventAndPreserveNullValue()
        {
        Serializer serializer = new DefaultSerializer();
        Binary key = binary(1, 2, 3);
        Binary oldValue = binary(4, 5, 6);
        MapEvent<?, ?> event = new CacheEvent(observableMap(), MapEvent.ENTRY_DELETED, key, oldValue, null,
                false, CacheEvent.TransformationState.TRANSFORMABLE);
        TestProxy proxy = new TestProxy(serializer, serializer, item -> item);
        proxy.key(key, false);

        MapEventResponse response = proxy.response(event);

        assertEquals(BinaryHelper.toByteString(key, serializer), response.getKey());
        assertEquals(BinaryHelper.toByteString(oldValue, serializer), response.getOldValue());
        assertEquals(ByteString.EMPTY, response.getNewValue());
        }

    @Test
    void shouldReturnFromDeactivationAndCompleteOnlyOnceForDuplicateNotifications() throws Exception
        {
        RecordingObserver observer = new RecordingObserver();
        LifecycleProxy proxy = new LifecycleProxy(observer);
        NamedCache<?, ?> cache = (NamedCache<?, ?>) Proxy.newProxyInstance(NamedCache.class.getClassLoader(),
                new Class<?>[] {NamedCache.class}, (instance, method, args) ->
                        "isDestroyed".equals(method.getName()) ? Boolean.TRUE :
                        "getCacheName".equals(method.getName()) ? "lifecycle-test" : null);
        MapListener listener = proxy.getDeactivationListener();
        MapEvent event = new MapEvent(cache, MapEvent.ENTRY_DELETED, "key", "old", null);

        listener.entryDeleted(event);
        listener.entryDeleted(event);

        assertTrue(proxy.cleanupEntered.await(5, TimeUnit.SECONDS), "cleanup was not dispatched");
        assertNotSame(Thread.currentThread(), proxy.cleanupThread.get(),
                "deactivation callback must not perform listener cleanup");
        assertEquals(1, proxy.cleanupCalls.get());

        proxy.allowCleanup.countDown();

        assertTrue(observer.completed.await(5, TimeUnit.SECONDS), "stream did not complete");
        assertEquals(1, proxy.cleanupCalls.get(), "duplicate destroy must not repeat cleanup");
        assertEquals(1, observer.destroyed.get(), "duplicate destroy must not send another terminal event");
        assertEquals(1, observer.completionCalls.get());
        }

    private static class LifecycleProxy extends MapListenerProxy
        {
        LifecycleProxy(StreamObserver<MapListenerResponse> observer)
            {
            super(null, observer);
            }

        @Override
        void removeAllListeners()
            {
            cleanupCalls.incrementAndGet();
            cleanupThread.set(Thread.currentThread());
            cleanupEntered.countDown();
            try
                {
                if (!allowCleanup.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("test did not release cleanup");
                    }
                }
            catch (InterruptedException e)
                {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
                }
            }

        private final CountDownLatch cleanupEntered = new CountDownLatch(1);
        private final CountDownLatch allowCleanup = new CountDownLatch(1);
        private final AtomicInteger cleanupCalls = new AtomicInteger();
        private final AtomicReference<Thread> cleanupThread = new AtomicReference<>();
        }

    private static class RecordingObserver implements StreamObserver<MapListenerResponse>
        {
        @Override
        public void onNext(MapListenerResponse response)
            {
            if (response.getResponseTypeCase() == MapListenerResponse.ResponseTypeCase.DESTROYED)
                {
                destroyed.incrementAndGet();
                }
            }

        @Override
        public void onError(Throwable error)
            {
            }

        @Override
        public void onCompleted()
            {
            completionCalls.incrementAndGet();
            completed.countDown();
            }

        private final CountDownLatch completed = new CountDownLatch(1);
        private final AtomicInteger destroyed = new AtomicInteger();
        private final AtomicInteger completionCalls = new AtomicInteger();
        }

    @SuppressWarnings("unchecked")
    private static ObservableMap<Object, Object> observableMap()
        {
        return (ObservableMap<Object, Object>) Proxy.newProxyInstance(ObservableMap.class.getClassLoader(),
                new Class<?>[] {ObservableMap.class}, (instance, method, args) -> null);
        }

    private static Binary binary(int... bytes)
        {
        byte[] result = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++)
            {
            result[i] = (byte) bytes[i];
            }
        return new Binary(result);
        }

    private static class TestProxy extends MapListenerProxy
        {
        TestProxy(Serializer serializer, Serializer cacheSerializer, Converter<?, ?> internal)
            {
            super(null, new NoopObserver());
            m_holder = holder(serializer, cacheSerializer, internal);
            }

        void key(Object key, boolean lite)
            {
            f_mapKeys.put(key, lite ? LITE : 0);
            }

        MapEventResponse response(MapEvent<?, ?> event)
            {
            return createMapEventResponse(event);
            }

        private static CacheRequestHolder<MapListenerRequest, Void> holder(Serializer serializer,
                Serializer cacheSerializer, Converter<?, ?> internal)
            {
            Object context = proxy(BackingMapManagerContext.class, name ->
                    "getValueFromInternalConverter".equals(name) ? internal : null);
            Object manager = proxy(BackingMapManager.class, name ->
                    "getContext".equals(name) ? context : null);
            Object service = proxy(DistributedCacheService.class, name ->
                {
                if ("getSerializer".equals(name)) return cacheSerializer;
                if ("getBackingMapManager".equals(name)) return manager;
                return null;
                });
            NamedCache<?, ?> cache = proxy(NamedCache.class, name ->
                    "getCacheService".equals(name) ? service : null);
            AsyncNamedCache<Binary, Binary> async = proxy(AsyncNamedCache.class,
                    name -> "getNamedCache".equals(name) ? cache : null);
            return new CacheRequestHolder<>(null, async, () -> cache, "java", serializer, Runnable::run);
            }

        @SuppressWarnings("unchecked")
        private static <T> T proxy(Class<T> type, Function<String, Object> handler)
            {
            return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (instance, method, args) -> handler.apply(method.getName()));
            }
        }

    private static class NoopObserver implements StreamObserver<
            com.oracle.coherence.grpc.MapListenerResponse>
        {
        public void onNext(com.oracle.coherence.grpc.MapListenerResponse value) {}
        public void onError(Throwable error) {}
        public void onCompleted() {}
        }
    }
