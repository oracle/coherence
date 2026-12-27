/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package netty.grpc.proxy;

import com.google.protobuf.ByteString;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.GrpcSecurityContext;
import com.oracle.coherence.grpc.v0.Requests;

import com.oracle.coherence.grpc.messages.cache.v0.MapEventResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerErrorResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerRequest;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerSubscribedResponse;
import com.oracle.coherence.grpc.messages.cache.v0.MapListenerUnsubscribedResponse;

import com.oracle.coherence.grpc.proxy.common.ConfigurableCacheFactorySuppliers;
import com.oracle.coherence.grpc.proxy.common.v0.MapListenerProxy;
import com.oracle.coherence.grpc.proxy.common.v0.NamedCacheService;
import com.oracle.coherence.testing.util.CoherenceModeHelper;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.GrpcAcceptor;
import com.tangosol.internal.util.CoherenceMode;
import com.tangosol.internal.util.security.SecurityConfig;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.io.NamedSerializerFactory;
import com.tangosol.io.Serializer;
import com.tangosol.io.SerializationRole;
import com.tangosol.io.internal.SerializationTelemetry;

import com.tangosol.io.pof.ConfigurablePofContext;

import com.tangosol.net.AsyncNamedCache;
import com.tangosol.net.BackingMapManager;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.CacheService;
import com.tangosol.net.ConfigurableCacheFactory;
import com.tangosol.net.NamedCache;

import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.cache.WrapperNamedCache;

import com.tangosol.net.grpc.GrpcDependencies;
import com.tangosol.util.Base;
import com.tangosol.util.Binary;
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
import com.tangosol.util.OperationReason;
import com.tangosol.util.ResourceRegistry;
import com.tangosol.util.SimpleResourceRegistry;

import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.InKeySetFilter;
import com.tangosol.util.function.Remote;

import grpc.proxy.TestNamedCacheServiceProvider;
import grpc.proxy.TestStreamObserver;
import io.grpc.Context;
import io.grpc.Status;

import java.io.Serializable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import javax.security.auth.Subject;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import static org.hamcrest.CoreMatchers.endsWith;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.sameInstance;

import static org.hamcrest.MatcherAssert.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.ArgumentMatchers.same;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Jonathan Knight  2019.12.03
 * @since 20.06
 */
@SuppressWarnings({"unchecked", "rawtypes", "resource"})
class MapListenerProxyTest
    {
    // ----- test lifecycle -------------------------------------------------

    @BeforeAll
    static void setup()
        {
        // For some strange reason this is needed to ensure the correct
        // license is instantiated so we can call new GrpcAcceptor()
        CacheFactory.getCluster();

        s_binary1    = ExternalizableHelper.toBinary(ONE, SERIALIZER);
        s_binaryKey1 = s_binary1;
        s_bytesKey1  = BinaryHelper.toByteString(s_binaryKey1);
        s_bytes1     = BinaryHelper.toByteString(ONE, SERIALIZER);
        s_binary2    = ExternalizableHelper.toBinary(TWO, SERIALIZER);
        s_bytes2     = BinaryHelper.toByteString(TWO, SERIALIZER);
        s_binary3    = ExternalizableHelper.toBinary(THREE, SERIALIZER);
        s_bytes3     = BinaryHelper.toByteString(THREE, SERIALIZER);

        s_serializerProducer = mock(NamedSerializerFactory.class);
        when(s_serializerProducer.getNamedSerializer(eq(JAVA_FORMAT), any(ClassLoader.class))).thenReturn(SERIALIZER);
        when(s_serializerProducer.getNamedSerializer(eq(POF_FORMAT), any(ClassLoader.class))).thenReturn(POF_SERIALIZER);

        s_filter              = new EqualsFilter<>("foo", "bar");
        s_filterBytes         = BinaryHelper.toByteString(s_filter, SERIALIZER);
        s_inKeySetFilter      = new InKeySetFilter<>(s_filter, Collections.singleton(ONE));
        s_inKeySetFilterBytes = BinaryHelper.toByteString(s_inKeySetFilter, SERIALIZER);

        Optional<TestNamedCacheServiceProvider> optional = TestNamedCacheServiceProvider.getProvider();
        assertThat(optional.isPresent(), is(true));
        s_serviceProvider = optional.get();
        }

    @BeforeEach
    @SuppressWarnings("resource")
    void setupEach()
        {
        m_sModeOld         = System.getProperty(CoherenceMode.PROP_COHERENCE_MODE);
        m_sSecurityModeOld = System.getProperty(CoherenceMode.PROP_SECURITY_MODE);
        resetPolicyState();
        PlainFilter.INVOCATIONS.set(0);
        PlainTrigger.INVOCATIONS.set(0);

        m_testCCF       = mock(ConfigurableCacheFactory.class);
        CacheStub cache = createCache(TEST_CACHE_NAME);
        s_namedCache    = cache.getMockCache();

        when(m_testCCF.ensureCache(eq(TEST_CACHE_NAME), any(ClassLoader.class))).thenReturn(s_namedCache);
        when(m_testCCF.getScopeName()).thenReturn(GrpcDependencies.DEFAULT_SCOPE);

        m_ccfSupplier = ConfigurableCacheFactorySuppliers.fixed(m_testCCF);
        }

    @AfterEach
    void cleanupEach()
        {
        CoherenceModeHelper.restore(m_sModeOld);
        CoherenceModeHelper.restoreSecurityMode(m_sSecurityModeOld);
        resetPolicyState();
        }

    // ----- test methods ---------------------------------------------------

    @Test
    public void shouldNotAddMapListenerIfRequestHasNoCacheName()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);

        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request = MapListenerRequest.newBuilder().setUid("foo").build();
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.valueAt(0);
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.ERROR));
        MapListenerErrorResponse error = response.getError();
        assertThat(error.getMessage(), endsWith(INVALID_CACHE_NAME_MESSAGE));
        assertThat(error.getCode(),    is(Status.Code.INVALID_ARGUMENT.value()));
        assertThat(error.getUid(),     is(request.getUid()));
        }

    @Test
    public void shouldRejectPlainFilterBeforeV0Subscribe()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.addFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new PlainFilter(), SERIALIZER), 1L,
                false, false, ByteString.EMPTY);

        proxy.onNext(request);

        assertListenerError(observer, request, Status.Code.PERMISSION_DENIED);
        verify(s_namedCache, never()).addMapListener(any(MapListener.class), any(PlainFilter.class), anyBoolean());
        assertThat(PlainFilter.INVOCATIONS.get(), is(0));
        }

    @Test
    public void shouldRejectPlainFilterBeforeV0Unsubscribe()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.removeFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new PlainFilter(), SERIALIZER), 1L,
                false, false, BinaryHelper.toByteString(new AnnotatedTrigger(), SERIALIZER));

        proxy.onNext(request);

        assertListenerError(observer, request, Status.Code.PERMISSION_DENIED);
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any(PlainFilter.class));
        assertThat(PlainFilter.INVOCATIONS.get(), is(0));
        }

    @Test
    public void shouldRejectPlainTriggerForV0KeyListener()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.addKeyMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                false, false, BinaryHelper.toByteString(new PlainTrigger(), SERIALIZER));

        proxy.onNext(request);

        assertListenerError(observer, request, Status.Code.PERMISSION_DENIED);
        verify(s_namedCache, never()).addMapListener(any(MapListener.class), eq(ONE), anyBoolean());
        assertThat(PlainTrigger.INVOCATIONS.get(), is(0));
        }

    @Test
    public void shouldRejectPlainTriggerForV0FilterListenerUnsubscribe()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.removeFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new AnnotatedFilter(), SERIALIZER), 1L,
                false, false, BinaryHelper.toByteString(new PlainTrigger(), SERIALIZER));

        proxy.onNext(request);

        assertListenerError(observer, request, Status.Code.PERMISSION_DENIED);
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any(AnnotatedFilter.class));
        assertThat(PlainTrigger.INVOCATIONS.get(), is(0));
        }

    @Test
    public void shouldAllowAnnotatedFilterAndXmlTriggerAtV0Boundary()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.addFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new AnnotatedFilter(), SERIALIZER), 1L,
                false, false, BinaryHelper.toByteString(new MapTriggerStub(), SERIALIZER));

        proxy.onNext(request);

        assertListenerResponse(observer, request, MapListenerResponse.ResponseTypeCase.SUBSCRIBED);
        verify(s_namedCache).addMapListener(any(MapListener.class), any(AnnotatedFilter.class), eq(false));
        }

    @Test
    public void shouldAllowXmlFilterAndAnnotatedTriggerAtV0Boundary()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.removeFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new XmlAllowedFilter(), SERIALIZER), 1L,
                false, false, BinaryHelper.toByteString(new AnnotatedTrigger(), SERIALIZER));

        proxy.onNext(request);

        assertListenerResponse(observer, request, MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED);
        verify(s_namedCache).removeMapListener(any(MapListener.class), any(XmlAllowedFilter.class));
        }

    @Test
    public void shouldShadowEachV0FilterAndTriggerOnceInCompatibilityMode()
        {
        setMode(CoherenceMode.SECURITY_MODE_COMPATIBILITY);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest                      request  = Requests.addFilterMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                BinaryHelper.toByteString(new PlainFilter(), SERIALIZER), 1L,
                false, false, BinaryHelper.toByteString(new PlainTrigger(), SERIALIZER));

        proxy.onNext(request);

        assertListenerResponse(observer, request, MapListenerResponse.ResponseTypeCase.SUBSCRIBED);
        verify(s_namedCache).addMapListener(any(MapListener.class), any(PlainFilter.class), eq(false));
        assertThat(SerializationTelemetry.snapshot().get(wouldRejectKey(
                PlainFilter.class, OperationReason.EVALUATE_FILTER)), is(1L));
        assertThat(SerializationTelemetry.snapshot().get(wouldRejectKey(
                PlainTrigger.class, OperationReason.TRIGGER)), is(1L));
        }

    @Test
    public void shouldLeaveV0InitAndKeyOnlyRequestUnaffectedInHardenedMode()
        {
        setMode(CoherenceMode.SECURITY_MODE_HARDENED);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = newProxy(observer);
        MapListenerRequest init = Requests.initListenerChannel(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT).toBuilder()
                .setTrigger(BinaryHelper.toByteString(new PlainTrigger(), SERIALIZER))
                .build();
        MapListenerRequest key = Requests.addKeyMapListener(
                GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                false, false, ByteString.EMPTY);

        proxy.onNext(init);
        proxy.onNext(key);

        observer.awaitCount(2).assertValueCount(2).assertNoErrors().assertNotComplete();
        assertThat(observer.valueAt(0).getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        assertThat(observer.valueAt(1).getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        verify(s_namedCache).addMapListener(any(MapListener.class), eq(ONE), eq(false));
        assertThat(SerializationTelemetry.snapshot().isEmpty(), is(true));
        }

    @Test
    public void shouldAddMapListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                      s_bytes1, false, false,
                                                                                      ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(ONE), eq(false));
        }

    @Test
    public void shouldNotAddMapListenerForDifferentCache()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                "foo", JAVA_FORMAT, s_bytes1,
                                                                false, false, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.ERROR));
        MapListenerErrorResponse error = response.getError();
        assertThat(error.getCode(), is(Status.Code.INVALID_ARGUMENT.value()));
        assertThat(error.getUid(), is(request.getUid()));
        }

    @Test
    public void shouldAddMapListenerForKeyAndLiteEvents()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                      s_bytes1, true, false,
                                                                                      ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(ONE), eq(true));
        }

    @Test
    public void shouldRemoveMapListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                true, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                   TEST_CACHE_NAME, JAVA_FORMAT,
                                                                   s_bytes1, false, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), eq(ONE));
        }

    @Test
    public void shouldAddPrimingMapListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                      s_bytes1, false, true,
                                                                                      ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(ONE), eq(false));
        MapListener listener = captor.getValue();
        assertThat(MapListenerSupport.isPrimingListener(listener), is(true));
        }

    @Test
    public void shouldAddSecondPrimingMapListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request1 = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                      s_bytes1, true, true,
                                                                                      ByteString.EMPTY);
        MapListenerRequest                      request2 = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                      s_bytes1, true, true,
                                                                                      ByteString.EMPTY);
        proxy.onNext(request1);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        proxy.onNext(request2);

        observer.awaitCount(3)
                .assertValueCount(3)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request1.getUid()));

        response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.EVENT));

        response = observer.values().get(2);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request2.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(ONE), eq(true));
        MapListener listener = captor.getValue();
        assertThat(MapListenerSupport.isPrimingListener(listener), is(true));
        }

    @Test
    public void shouldRemovePrimingMapListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                false, true, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                                   true, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), eq(ONE));
        MapListener listener = captor.getValue();
        assertThat(MapListenerSupport.isPrimingListener(listener), is(true));
        }

    @Test
    public void shouldAddMapTriggerListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        MapTrigger                 trigger = new MapTriggerStub();
        ByteString                              triggerBytes = BinaryHelper.toByteString(trigger, SERIALIZER);
        TestStreamObserver<MapListenerResponse> observer     = new TestStreamObserver<>();
        MapListenerProxy                        proxy        = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request      = Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                          TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                          s_bytes1, false, false,
                                                                                          triggerBytes);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(ONE), eq(false));
        MapListener listener = captor.getValue();
        assertThat(listener, is(instanceOf(MapTriggerListener.class)));
        assertThat(((MapTriggerListener) listener).getTrigger(), is(instanceOf(MapTriggerStub.class)));
        }

    @Test
    public void shouldRemoveMapTriggerListenerForKey()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        MapTrigger                 trigger = new MapTriggerStub();
        ByteString                              triggerBytes = BinaryHelper.toByteString(trigger, SERIALIZER);
        TestStreamObserver<MapListenerResponse> observer     = new TestStreamObserver<>();
        MapListenerProxy                        proxy        = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                false, false, triggerBytes));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                                   false, triggerBytes);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), eq(ONE));
        MapListener listener = captor.getValue();
        assertThat(listener, is(instanceOf(MapTriggerListener.class)));
        assertThat(((MapTriggerListener) listener).getTrigger(), is(instanceOf(MapTriggerStub.class)));
        }

    @Test
    public void shouldAddMapListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                         TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                         s_filterBytes, 1L, false,
                                                                                         false,
                                                                                         ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(s_filter), eq(false));
        }

    @Test
    public void shouldAddMapListenerForFilterAndLiteEvents()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                         TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                         s_filterBytes, 1L, true, false,
                                                                                         ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(s_filter), eq(true));
        }

    @Test
    public void shouldRemoveMapListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                   1L, false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                      TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                                      1L, false, false, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), eq(s_filter));
        }

    @Test
    public void shouldAddPrimingMapListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                         TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                         s_inKeySetFilterBytes, 1L,
                                                                                         false, true, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), isA(InKeySetFilter.class), eq(false));
        MapListener listener = captor.getValue();
        assertThat(MapListenerSupport.isPrimingListener(listener), is(true));
        }

    @Test
    public void shouldNotAddPrimingMapListenerForNonInKeySetFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListenerRequest                      request  = Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                                         TEST_CACHE_NAME, JAVA_FORMAT,
                                                                                         s_filterBytes, 1L, false, true,
                                                                                         ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.valueAt(0);
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.ERROR));
        MapListenerErrorResponse error = response.getError();
        assertThat(error.getCode(), is(Status.Code.INVALID_ARGUMENT.value()));
        assertThat(error.getUid(), is(request.getUid()));
        }

    @Test
    public void shouldRemovePrimingMapListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_inKeySetFilterBytes,
                                                   1L, false, true, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                      s_inKeySetFilterBytes, 1L, false, true, ByteString.EMPTY);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), isA(InKeySetFilter.class));
        MapListener listener = captor.getValue();
        assertThat(MapListenerSupport.isPrimingListener(listener), is(true));
        }

    @Test
    public void shouldAddMapTriggerListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        MapTrigger                 trigger = new MapTriggerStub();
        ByteString                              triggerBytes = BinaryHelper.toByteString(trigger, SERIALIZER);
        TestStreamObserver<MapListenerResponse> observer     = new TestStreamObserver<>();
        MapListenerProxy                        proxy        = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        MapListenerRequest request = Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                                   1L, false, false, triggerBytes);
        proxy.onNext(request);

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(0);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.SUBSCRIBED));
        MapListenerSubscribedResponse subscribed = response.getSubscribed();
        assertThat(subscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captor.capture(), eq(s_filter), eq(false));
        MapListener listener = captor.getValue();
        assertThat(listener, is(instanceOf(MapTriggerListener.class)));
        assertThat(((MapTriggerListener) listener).getTrigger(), is(instanceOf(MapTriggerStub.class)));
        }

    @Test
    public void shouldRemoveMapTriggerListenerForFilter()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        MapTrigger                 trigger = new MapTriggerStub();
        ByteString                              triggerBytes = BinaryHelper.toByteString(trigger, SERIALIZER);
        TestStreamObserver<MapListenerResponse> observer     = new TestStreamObserver<>();
        MapListenerProxy                        proxy        = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                   1L, false, false, triggerBytes));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerRequest request = Requests.removeFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                                      TEST_CACHE_NAME, JAVA_FORMAT,
                                                                      s_filterBytes, 1L, false, false, triggerBytes);
        proxy.onNext(request);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors()
                .assertNotComplete();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response, is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.UNSUBSCRIBED));
        MapListenerUnsubscribedResponse unsubscribed = response.getUnsubscribed();
        assertThat(unsubscribed.getUid(), is(request.getUid()));

        ArgumentCaptor<MapListener> captor = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captor.capture(), eq(s_filter));
        MapListener listener = captor.getValue();
        assertThat(listener, is(instanceOf(MapTriggerListener.class)));
        assertThat(((MapTriggerListener) listener).getTrigger(), is(instanceOf(MapTriggerStub.class)));
        }

    @Test
    public void shouldAddDeactivationListenerOnInit()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy                = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListener<Object, Object>             deactivationListener = proxy.getDeactivationListener();
        proxy.onNext(Requests.initListenerChannel(GrpcDependencies.DEFAULT_SCOPE,TEST_CACHE_NAME, JAVA_FORMAT));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        verify(s_namedCache).addMapListener(same(deactivationListener));
        }

    @Test
    public void shouldRemoveDeactivationListenerOnCompleted()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy                = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        MapListener<Object, Object>             deactivationListener = proxy.getDeactivationListener();
        proxy.onNext(Requests.initListenerChannel(GrpcDependencies.DEFAULT_SCOPE,TEST_CACHE_NAME, JAVA_FORMAT));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        proxy.onCompleted();

        InOrder inOrder = Mockito.inOrder(s_namedCache);
        inOrder.verify(s_namedCache).addMapListener(same(deactivationListener));
        inOrder.verify(s_namedCache).removeMapListener(same(deactivationListener));
        }

    @Test
    public void shouldRemoveMapListenerForKeyOnCompleted()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1, false,
                                                false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        proxy.onCompleted();

        ArgumentCaptor<MapListener> captorAdd = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captorAdd.capture(), eq(ONE), eq(false));

        ArgumentCaptor<MapListener> captorRemove = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captorRemove.capture(), eq(ONE));

        MapListener added   = captorAdd.getValue();
        MapListener removed = captorRemove.getValue();
        assertThat(removed, is(sameInstance(added)));
        }

    @Test
    public void shouldRemoveMapListenerForFilterOnCompleted()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                   TEST_CACHE_NAME, JAVA_FORMAT,
                                                   s_filterBytes, 1L, false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        proxy.onCompleted();

        ArgumentCaptor<MapListener> captorAdd = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captorAdd.capture(), eq(s_filter), eq(false));

        ArgumentCaptor<MapListener> captorRemove = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captorRemove.capture(), eq(s_filter));

        MapListener added   = captorAdd.getValue();
        MapListener removed = captorRemove.getValue();
        assertThat(removed, is(sameInstance(added)));
        }

    @Test
    public void shouldNotRemoveMapListenerForKeyOnCompletedIfCacheInactive()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        when(s_namedCache.isActive()).thenReturn(false);

        proxy.onCompleted();

        verify(s_namedCache, never()).removeMapListener(any(MapListener.class));
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any());
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any(Filter.class));
        }

    @Test
    public void shouldNotRemoveMapListenerForFilterOnCompletedIfCacheInactive()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                   1L, false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        when(s_namedCache.isActive()).thenReturn(false);

        proxy.onCompleted();

        verify(s_namedCache, never()).removeMapListener(any(MapListener.class));
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any());
        verify(s_namedCache, never()).removeMapListener(any(MapListener.class), any(Filter.class));
        }

    @Test
    public void shouldRemoveMapListenerForKeyOnError()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT, s_bytes1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        proxy.onError(new RuntimeException("Computer says No!"));

        ArgumentCaptor<MapListener> captorAdd = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captorAdd.capture(), eq(ONE), eq(false));

        ArgumentCaptor<MapListener> captorRemove = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captorRemove.capture(), eq(ONE));

        MapListener added   = captorAdd.getValue();
        MapListener removed = captorRemove.getValue();
        assertThat(removed, is(sameInstance(added)));
        }

    @Test
    public void shouldRemoveMapListenerForFilterOnError()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                   TEST_CACHE_NAME, JAVA_FORMAT, s_filterBytes,
                                                   1L, false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        proxy.onError(new RuntimeException("Computer says No!"));

        ArgumentCaptor<MapListener> captorAdd = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).addMapListener(captorAdd.capture(), eq(s_filter), eq(false));

        ArgumentCaptor<MapListener> captorRemove = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache).removeMapListener(captorRemove.capture(), eq(s_filter));

        MapListener added   = captorAdd.getValue();
        MapListener removed = captorRemove.getValue();
        assertThat(removed, is(sameInstance(added)));
        }

    @Test
    public void shouldNotEmitDestroyedWhenCacheIsReleased() throws Exception
        {
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy proxy = newProxy(observer, Runnable::run);
        proxy.onNext(Requests.initListenerChannel(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT));
        observer.awaitCount(1, 1, TimeUnit.SECONDS).assertValueCount(1).assertNoErrors().assertNotComplete();

        MapListener deactivationListener = proxy.getDeactivationListener();
        when(s_namedCache.isReleased()).thenReturn(true);
        when(s_namedCache.isDestroyed()).thenReturn(false);
        assertThat(s_namedCache.isReleased(), is(true));
        assertThat(s_namedCache.isDestroyed(), is(false));
        deactivationListener.entryDeleted(new MapEvent<>(s_namedCache, MapEvent.ENTRY_DELETED, ONE, TWO, THREE));

        observer.assertValueCount(1).assertNoErrors().assertNotComplete();
        verify(s_namedCache, never()).removeMapListener(same(deactivationListener));

        proxy.onCompleted();
        observer.assertComplete().assertNoErrors();
        verify(s_namedCache, times(1)).removeMapListener(same(deactivationListener));
        }

    @Test
    public void shouldNotBlockDeactivationWhenCancellationIsRemovingListeners() throws Exception
        {
        assertDeactivationDoesNotBlockTerminal(proxy -> proxy.onError(Status.CANCELLED.asRuntimeException()), false);
        }

    @Test
    public void shouldNotBlockDeactivationWhenCompletionIsRemovingListeners() throws Exception
        {
        assertDeactivationDoesNotBlockTerminal(MapListenerProxy::onCompleted, true);
        }

    private void assertDeactivationDoesNotBlockTerminal(java.util.function.Consumer<MapListenerProxy> terminalAction,
                                                        boolean fCompleted) throws Exception
        {
        CountDownLatch deactivationTaskFinished = new CountDownLatch(1);
        Executor directExecutor = task ->
            {
            try
                {
                task.run();
                }
            finally
                {
                deactivationTaskFinished.countDown();
                }
            };
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy proxy = newProxy(observer, directExecutor);
        proxy.onNext(Requests.initListenerChannel(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT));
        observer.awaitCount(1, 1, TimeUnit.SECONDS).assertValueCount(1).assertNoErrors();
        proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                s_filterBytes, 1L, false, false, ByteString.EMPTY));
        observer.awaitCount(2, 1, TimeUnit.SECONDS).assertValueCount(2).assertNoErrors();

        MapListener deactivationListener = proxy.getDeactivationListener();
        when(s_namedCache.isDestroyed()).thenReturn(true);
        CountDownLatch removalEntered = new CountDownLatch(1);
        CountDownLatch allowRemoval = new CountDownLatch(1);
        CountDownLatch destroyCallbackReturned = new CountDownLatch(1);
        AtomicInteger cRemoval = new AtomicInteger();
        doAnswer(invocation ->
            {
            if (cRemoval.incrementAndGet() == 1)
                {
                removalEntered.countDown();
                if (!allowRemoval.await(5, TimeUnit.SECONDS))
                    {
                    throw new AssertionError("listener removal was not released");
                    }
                }
            return true;
            }).when(s_namedCache).removeMapListener(same(deactivationListener));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
            {
            Future<?> terminal = executor.submit(() -> terminalAction.accept(proxy));
            assertThat(removalEntered.await(2, TimeUnit.SECONDS), is(true));

            Future<?> destroy = executor.submit(() ->
                {
                try
                    {
                    deactivationListener.entryDeleted(new MapEvent<>(s_namedCache, MapEvent.ENTRY_DELETED, ONE, TWO, THREE));
                    }
                finally
                    {
                    destroyCallbackReturned.countDown();
                    }
                });

            boolean fCallbackReturned = destroyCallbackReturned.await(1, TimeUnit.SECONDS);
            allowRemoval.countDown();
            terminal.get(3, TimeUnit.SECONDS);
            destroy.get(3, TimeUnit.SECONDS);
            assertThat(deactivationTaskFinished.await(3, TimeUnit.SECONDS), is(true));

            assertThat(fCallbackReturned, is(true));
            assertThat(observer.values().stream()
                    .filter(response -> response.getResponseTypeCase() == MapListenerResponse.ResponseTypeCase.DESTROYED)
                    .count(), is(0L));
            if (fCompleted)
                {
                observer.assertComplete().assertNoErrors();
                }
            else
                {
                observer.assertNotComplete().assertNoErrors();
                }

            verify(s_namedCache, times(1)).removeMapListener(same(deactivationListener));
            ArgumentCaptor<MapListener> added = ArgumentCaptor.forClass(MapListener.class);
            verify(s_namedCache, times(1)).addMapListener(added.capture(), eq(s_filter), eq(false));
            ArgumentCaptor<MapListener> removed = ArgumentCaptor.forClass(MapListener.class);
            verify(s_namedCache, times(1)).removeMapListener(removed.capture(), eq(s_filter));
            assertThat(removed.getValue(), is(sameInstance(added.getValue())));
            }
        finally
            {
            allowRemoval.countDown();
            executor.shutdownNow();
            }
        }

    @Test
    public void shouldPreserveSubjectAndCompleteOnceWhenDestroyExecutorRejects() throws Exception
        {
        Subject subject = new Subject();
        subject.getPrincipals().add(() -> "grpc-listener-test");
        AtomicReference<Subject> deliveredSubject = new AtomicReference<>();
        AtomicReference<Subject> completedSubject = new AtomicReference<>();
        AtomicInteger cCompleted = new AtomicInteger();
        CountDownLatch rejectionCountDown = new CountDownLatch(2);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>()
            {
            @Override
            public void onNext(MapListenerResponse response)
                {
                if (response.getResponseTypeCase() == MapListenerResponse.ResponseTypeCase.DESTROYED)
                    {
                    deliveredSubject.set(GrpcSecurityContext.getCurrentSubject());
                    }
                super.onNext(response);
                }

            @Override
            public void onCompleted()
                {
                completedSubject.set(GrpcSecurityContext.getCurrentSubject());
                cCompleted.incrementAndGet();
                super.onCompleted();
                }
            };
        Executor rejectingExecutor = task ->
            {
            rejectionCountDown.countDown();
            throw new RejectedExecutionException("test executor rejects listener completion");
            };

        Context context = GrpcSecurityContext.withSubject(Context.current(), subject);
        Context previous = context.attach();
        MapListenerProxy proxy;
        try
            {
            proxy = newProxy(observer, rejectingExecutor);
            proxy.onNext(Requests.initListenerChannel(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT));
            proxy.onNext(Requests.addFilterMapListener(GrpcDependencies.DEFAULT_SCOPE, TEST_CACHE_NAME, JAVA_FORMAT,
                    s_filterBytes, 1L, false, false, ByteString.EMPTY));
            observer.awaitCount(2, 1, TimeUnit.SECONDS).assertValueCount(2).assertNoErrors();
            }
        finally
            {
            context.detach(previous);
            }

        assertThat(GrpcSecurityContext.getCurrentSubject(), is((Subject) null));
        MapListener deactivationListener = proxy.getDeactivationListener();
        when(s_namedCache.isDestroyed()).thenReturn(true);
        MapEvent event = new MapEvent<>(s_namedCache, MapEvent.ENTRY_DELETED, ONE, TWO, THREE);
        deactivationListener.entryDeleted(event);
        deactivationListener.entryDeleted(event);

        assertThat(rejectionCountDown.await(3, TimeUnit.SECONDS), is(true));
        observer.awaitDone(3, TimeUnit.SECONDS).assertComplete().assertNoErrors();
        assertThat(observer.valueCount(), is(3));
        assertThat(observer.valueAt(2).getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.DESTROYED));
        assertThat(observer.values().stream()
                .filter(response -> response.getResponseTypeCase() == MapListenerResponse.ResponseTypeCase.DESTROYED)
                .count(), is(1L));
        assertThat(cCompleted.get(), is(1));
        assertThat(deliveredSubject.get(), is(sameInstance(subject)));
        assertThat(completedSubject.get(), is(sameInstance(subject)));

        verify(s_namedCache, times(1)).removeMapListener(same(deactivationListener));
        ArgumentCaptor<MapListener> added = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache, times(1)).addMapListener(added.capture(), eq(s_filter), eq(false));
        ArgumentCaptor<MapListener> removed = ArgumentCaptor.forClass(MapListener.class);
        verify(s_namedCache, times(1)).removeMapListener(removed.capture(), eq(s_filter));
        assertThat(removed.getValue(), is(sameInstance(added.getValue())));
        }

    @Test
    public void shouldPublishInsertEvent()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytesKey1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        MapEvent event = new MapEvent<>(s_namedCache, MapEvent.ENTRY_INSERTED, ONE, TWO, THREE);
        proxy.entryInserted(event);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response,                       is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.EVENT));

        MapEventResponse eventResponse = response.getEvent();
        assertThat(eventResponse,                                                        is(notNullValue()));
        assertThat(eventResponse.getId(),                                                is(MapEvent.ENTRY_INSERTED));
        assertThat(BinaryHelper.fromByteString(eventResponse.getKey(), SERIALIZER),      is(ONE));
        assertThat(BinaryHelper.fromByteString(eventResponse.getOldValue(), SERIALIZER), is(TWO));
        assertThat(BinaryHelper.fromByteString(eventResponse.getNewValue(), SERIALIZER), is(THREE));
        assertThat(eventResponse.getSynthetic(),                                         is(false));
        assertThat(eventResponse.getPriming(),                                           is(false));
        }

    @Test
    public void shouldPublishUpdateEvent()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytesKey1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        MapEvent event = new MapEvent<>(s_namedCache, MapEvent.ENTRY_UPDATED, ONE, TWO, THREE);
        proxy.entryUpdated(event);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response,                       is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.EVENT));

        MapEventResponse eventResponse = response.getEvent();
        assertThat(eventResponse,                                                        is(notNullValue()));
        assertThat(eventResponse.getId(),                                                is(MapEvent.ENTRY_UPDATED));
        assertThat(BinaryHelper.fromByteString(eventResponse.getKey(), SERIALIZER),      is(ONE));
        assertThat(BinaryHelper.fromByteString(eventResponse.getOldValue(), SERIALIZER), is(TWO));
        assertThat(BinaryHelper.fromByteString(eventResponse.getNewValue(), SERIALIZER), is(THREE));
        assertThat(eventResponse.getSynthetic(),                                         is(false));
        assertThat(eventResponse.getPriming(),                                           is(false));
        }

    @Test
    public void shouldPublishDeleteEvent()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytesKey1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        MapEvent event = new MapEvent<>(s_namedCache, MapEvent.ENTRY_DELETED, ONE, TWO, THREE);
        proxy.entryDeleted(event);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response,                       is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.EVENT));

        MapEventResponse eventResponse = response.getEvent();
        assertThat(eventResponse,                                                        is(notNullValue()));
        assertThat(eventResponse.getId(),                                                is(MapEvent.ENTRY_DELETED));
        assertThat(BinaryHelper.fromByteString(eventResponse.getKey(), SERIALIZER),      is(ONE));
        assertThat(BinaryHelper.fromByteString(eventResponse.getOldValue(), SERIALIZER), is(TWO));
        assertThat(BinaryHelper.fromByteString(eventResponse.getNewValue(), SERIALIZER), is(THREE));
        assertThat(eventResponse.getSynthetic(),                                         is(false));
        assertThat(eventResponse.getPriming(),                                           is(false));
        }

    @Test
    public void shouldPublishCacheEvent()
        {
        NamedCacheService.DefaultDependencies deps = new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());

        NamedCacheService service = s_serviceProvider.getService(deps);
        TestStreamObserver<MapListenerResponse> observer = new TestStreamObserver<>();
        MapListenerProxy                        proxy    = new MapListenerProxy(service, observer, NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);

        proxy.onNext(Requests.addKeyMapListener(GrpcDependencies.DEFAULT_SCOPE,
                                                TEST_CACHE_NAME, JAVA_FORMAT, s_bytesKey1,
                                                false, false, ByteString.EMPTY));

        observer.awaitCount(1)
                .assertValueCount(1)
                .assertNoErrors();

        CacheEvent cacheEvent = new CacheEvent<>(s_namedCache, MapEvent.ENTRY_INSERTED, ONE, TWO, THREE,
                                                 true, CacheEvent.TransformationState.TRANSFORMABLE, true);
        MapEvent   event      = ConverterCollections.getMapEvent(s_namedCache, cacheEvent,
                                                                 NullImplementation.getConverter(),
                                                                 NullImplementation.getConverter());
        proxy.entryInserted(event);

        observer.awaitCount(2)
                .assertValueCount(2)
                .assertNoErrors();

        MapListenerResponse response = observer.values().get(1);
        assertThat(response,                       is(notNullValue()));
        assertThat(response.getResponseTypeCase(), is(MapListenerResponse.ResponseTypeCase.EVENT));

        MapEventResponse eventResponse = response.getEvent();
        assertThat(eventResponse,                                                        is(notNullValue()));
        assertThat(eventResponse.getId(),                                                is(MapEvent.ENTRY_INSERTED));
        assertThat(BinaryHelper.fromByteString(eventResponse.getKey(), SERIALIZER),      is(ONE));
        assertThat(BinaryHelper.fromByteString(eventResponse.getOldValue(), SERIALIZER), is(TWO));
        assertThat(BinaryHelper.fromByteString(eventResponse.getNewValue(), SERIALIZER), is(THREE));
        assertThat(eventResponse.getSynthetic(),                                         is(true));
        assertThat(eventResponse.getPriming(),                                           is(true));
        }

    @Test
    public void shouldProcessInsertInWrappedPrimingListener()
        {
        MapListener<Object, Object>             wrapped  = mock(MapListener.class);
        MapEvent<Object, Object>                event    = mock(MapEvent.class);
        MapListenerProxy.WrapperPrimingListener listener = new MapListenerProxy.WrapperPrimingListener(wrapped);
        listener.entryInserted(event);
        verify(wrapped).entryInserted(same(event));
        }

    @Test
    public void shouldProcessUpdateInWrappedPrimingListener()
        {
        MapListener<Object, Object>             wrapped  = mock(MapListener.class);
        MapEvent<Object, Object>                event    = mock(MapEvent.class);
        MapListenerProxy.WrapperPrimingListener listener = new MapListenerProxy.WrapperPrimingListener(wrapped);
        listener.entryUpdated(event);
        verify(wrapped).entryUpdated(same(event));
        }

    @Test
    public void shouldProcessDeleteInWrappedPrimingListener()
        {
        MapListener<Object, Object>             wrapped  = mock(MapListener.class);
        MapEvent<Object, Object>                event    = mock(MapEvent.class);
        MapListenerProxy.WrapperPrimingListener listener = new MapListenerProxy.WrapperPrimingListener(wrapped);
        listener.entryDeleted(event);
        verify(wrapped).entryDeleted(same(event));
        }

    // ----- helper methods -------------------------------------------------

    private MapListenerProxy newProxy(TestStreamObserver<MapListenerResponse> observer)
        {
        return newProxy(observer, null);
        }

    private MapListenerProxy newProxy(TestStreamObserver<MapListenerResponse> observer, Executor executor)
        {
        NamedCacheService.DefaultDependencies deps =
                new NamedCacheService.DefaultDependencies(GrpcDependencies.ServerType.Asynchronous);
        deps.setConfigurableCacheFactorySupplier(m_ccfSupplier);
        deps.setSerializerFactory(s_serializerProducer);
        deps.setAcceptor(new GrpcAcceptor());
        if (executor != null)
            {
            deps.setExecutor(executor);
            }
        return new MapListenerProxy(s_serviceProvider.getService(deps), observer,
                NamedCacheService.Dependencies.NO_EVENTS_HEARTBEAT);
        }

    private static void assertListenerError(TestStreamObserver<MapListenerResponse> observer,
            MapListenerRequest request, Status.Code code)
        {
        assertListenerResponse(observer, request, MapListenerResponse.ResponseTypeCase.ERROR);
        assertThat(observer.valueAt(0).getError().getCode(), is(code.value()));
        }

    private static void assertListenerResponse(TestStreamObserver<MapListenerResponse> observer,
            MapListenerRequest request, MapListenerResponse.ResponseTypeCase type)
        {
        observer.awaitCount(1).assertValueCount(1).assertNoErrors().assertNotComplete();
        MapListenerResponse response = observer.valueAt(0);
        assertThat(response.getResponseTypeCase(), is(type));
        switch (type)
            {
            case ERROR:
                assertThat(response.getError().getUid(), is(request.getUid()));
                break;
            case SUBSCRIBED:
                assertThat(response.getSubscribed().getUid(), is(request.getUid()));
                break;
            case UNSUBSCRIBED:
                assertThat(response.getUnsubscribed().getUid(), is(request.getUid()));
                break;
            default:
                throw new AssertionError("unsupported listener response type " + type);
            }
        }

    private static void setMode(String sSecurityMode)
        {
        CoherenceModeHelper.restore("dev");
        CoherenceModeHelper.restoreSecurityMode(sSecurityMode);
        resetPolicyState();
        }

    private static void resetPolicyState()
        {
        CoherenceModeHelper.reset();
        SerializationTelemetry.resetForTesting();
        try
            {
            var method = SecurityConfig.class.getDeclaredMethod("resetForTesting");
            method.setAccessible(true);
            method.invoke(null);
            }
        catch (ReflectiveOperationException e)
            {
            throw new AssertionError(e);
            }
        }

    private static String wouldRejectKey(Class<?> clz, OperationReason reason)
        {
        return "coh.executable.policy_check{result=would_reject,class=" + clz.getName()
                + ",reason=" + reason.name()
                + ",role=" + SerializationRole.GRPC.name() + "}";
        }

    @SuppressWarnings("SameParameterValue")
    protected <K, V> CacheStub<K, V> createCache(String sName)
        {
        return new CacheStub<>(sName);
        }

    // ----- NamedCache stub ------------------------------------------------

    protected static class CacheStub<K, V>
            extends WrapperNamedCache<K, V>
        {

        private final AsyncNamedCache<K, V> async;

        private final NamedCache mockCache;

        private CacheStub(String sName)
            {
            super(new HashMap<>(), sName, mock(CacheService.class));
            async     = mock(AsyncNamedCache.class);
            mockCache = spy(this);

            when(async.getNamedCache()).thenReturn(mockCache);

            ResourceRegistry         registry     = new SimpleResourceRegistry();
            CacheService             cacheService = getCacheService();
            BackingMapManager        bmm          = mock(BackingMapManager.class);
            BackingMapManagerContext ctx          = mock(BackingMapManagerContext.class);
            when(cacheService.getResourceRegistry()).thenReturn(registry);
            when(cacheService.getSerializer()).thenReturn(CACHE_SERIALIZER);
            when(cacheService.getContextClassLoader()).thenReturn(Base.getContextClassLoader());
            when(cacheService.getBackingMapManager()).thenReturn(bmm);
            when(bmm.getContext()).thenReturn(ctx);
            when(ctx.getKeyFromInternalConverter()).thenReturn(new ConverterUp());
            when(ctx.getValueFromInternalConverter()).thenReturn(new ConverterUp());
            when(ctx.getKeyToInternalConverter()).thenReturn(new ConverterDown());
            when(ctx.getValueToInternalConverter()).thenReturn(new ConverterDown());
            }

        private NamedCache getMockCache()
            {
            return mockCache;
            }

        @Override
        public AsyncNamedCache<K, V> async()
            {
            return async;
            }

        @Override
        public AsyncNamedCache<K, V> async(AsyncNamedCache.Option... options)
            {
            return async;
            }
        }

    protected static class ConverterDown
            implements Converter<Object, Binary>
        {
        @Override
        public Binary convert(Object o)
            {
            return ExternalizableHelper.toBinary(o, CACHE_SERIALIZER);
            }
        }

    protected static class ConverterUp
            implements Converter<Binary, Object>
        {
        @Override
        public Object convert(Binary bin)
            {
            return ExternalizableHelper.fromBinary(bin, CACHE_SERIALIZER);
            }
        }

    // ----- MapTrigger Stub ------------------------------------------------

    @Remote.Executable
    protected static class AnnotatedFilter
            implements Filter<Object>, Serializable
        {
        @Override
        public boolean evaluate(Object value)
            {
            return true;
            }
        }

    protected static class XmlAllowedFilter
            implements Filter<Object>, Serializable
        {
        @Override
        public boolean evaluate(Object value)
            {
            return true;
            }
        }

    protected static class PlainFilter
            implements Filter<Object>, Serializable
        {
        @Override
        public boolean evaluate(Object value)
            {
            INVOCATIONS.incrementAndGet();
            return true;
            }

        private static final AtomicInteger INVOCATIONS = new AtomicInteger();
        }

    @Remote.Executable
    protected static class AnnotatedTrigger
            implements MapTrigger<Object, Object>, Serializable
        {
        @Override
        public void process(Entry<Object, Object> entry)
            {
            }
        }

    protected static class PlainTrigger
            implements MapTrigger<Object, Object>, Serializable
        {
        @Override
        public void process(Entry<Object, Object> entry)
            {
            INVOCATIONS.incrementAndGet();
            }

        private static final AtomicInteger INVOCATIONS = new AtomicInteger();
        }

    protected static class MapTriggerStub
            implements MapTrigger, Serializable
        {

        @Override
        public void process(Entry entry)
            {
            }
        }

    // ----- constants ------------------------------------------------------

    protected static final String INVALID_CACHE_NAME_MESSAGE = "invalid request, cache name cannot be null or empty";

    protected static final String TEST_CACHE_NAME = "test-cache";

    protected static final String JAVA_FORMAT = "java";

    protected static final String POF_FORMAT = "pof";

    protected static final Serializer SERIALIZER = new DefaultSerializer();

    protected static final Serializer CACHE_SERIALIZER = new DefaultSerializer();

    protected static final Serializer POF_SERIALIZER = new ConfigurablePofContext("test-pof-config.xml");

    public static final String ONE = "one";

    public static final String TWO = "two";

    public static final String THREE = "three";

    // ----- data members ---------------------------------------------------

    protected static NamedSerializerFactory s_serializerProducer;
    
    protected static Function<String, ConfigurableCacheFactory> m_ccfSupplier;

    protected static Binary s_binary1;

    protected static Binary s_binaryKey1;

    protected static ByteString s_bytesKey1;

    protected static ByteString s_bytes1;

    protected static Binary s_binary2;

    protected static ByteString s_bytes2;

    protected static Binary s_binary3;

    protected static ByteString s_bytes3;

    protected static NamedCache s_namedCache;

    protected static Filter<Binary> s_filter;

    protected static ByteString s_filterBytes;

    protected static InKeySetFilter<Binary> s_inKeySetFilter;

    protected static ByteString s_inKeySetFilterBytes;
    
    protected static TestNamedCacheServiceProvider s_serviceProvider;

    protected ConfigurableCacheFactory m_testCCF;

    private String m_sModeOld;

    private String m_sSecurityModeOld;
    }
