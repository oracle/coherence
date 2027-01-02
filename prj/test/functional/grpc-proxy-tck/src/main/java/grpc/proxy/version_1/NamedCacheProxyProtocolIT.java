/*
 * Copyright (c) 2000, 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package grpc.proxy.version_1;

import com.google.protobuf.Any;
import com.google.protobuf.BoolValue;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.google.protobuf.Empty;
import com.google.protobuf.Int32Value;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;

import com.oracle.bedrock.OptionsByType;
import com.oracle.bedrock.runtime.LocalPlatform;
import com.oracle.bedrock.runtime.coherence.CoherenceCacheServer;
import com.oracle.bedrock.runtime.coherence.CoherenceClusterMember;
import com.oracle.bedrock.runtime.coherence.options.ClusterName;
import com.oracle.bedrock.runtime.console.FileWriterApplicationConsole;
import com.oracle.bedrock.runtime.java.options.ClassName;
import com.oracle.bedrock.runtime.java.options.SystemProperty;
import com.oracle.bedrock.runtime.options.DisplayName;
import com.oracle.bedrock.testsupport.deferred.Eventually;
import com.oracle.coherence.common.base.Objects;
import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.ErrorsHelper;
import com.oracle.coherence.grpc.NamedCacheProtocol;

import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesRequest;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapabilitiesResponse;
import com.oracle.coherence.grpc.messages.cache.v1.CacheCapability;
import com.oracle.coherence.grpc.messages.cache.v1.GuardedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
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
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageDefinition;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageRequest;
import com.oracle.coherence.grpc.messages.cache.v1.QueryPageResponse;
import com.oracle.coherence.grpc.messages.cache.v1.ReplaceMappingRequest;
import com.oracle.coherence.grpc.messages.cache.v1.ResponseType;
import com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue;
import com.oracle.coherence.grpc.messages.common.v1.CollectionOfBytesValues;
import com.oracle.coherence.grpc.messages.common.v1.OptionalValue;
import com.oracle.coherence.grpc.messages.common.v1.ErrorMessage;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;

import com.oracle.coherence.io.json.JsonSerializer;
import com.oracle.coherence.testing.BedrockInvocationProperties;
import com.oracle.coherence.testing.util.CoherenceModeHelper;

import com.oracle.coherence.grpc.proxy.common.ProxyServiceChannel;
import com.oracle.coherence.grpc.proxy.common.cache.NamedCacheProxyProtocol;

import com.tangosol.internal.util.CoherenceMode;
import com.tangosol.io.Serializer;

import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.net.Coherence;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.DefaultCacheServer;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.RequestIncompleteException;

import com.tangosol.net.cache.CacheEvent;
import com.tangosol.net.cache.CacheMap;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.Extractors;
import com.tangosol.util.Filter;
import com.tangosol.util.Filters;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapEvent;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;
import com.tangosol.util.aggregator.Count;
import com.tangosol.util.aggregator.ReducerAggregator;
import com.tangosol.util.comparator.ExtractorComparator;
import com.tangosol.util.comparator.InverseComparator;
import com.tangosol.util.comparator.SafeComparator;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.UniversalExtractor;

import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.EqualsFilter;
import com.tangosol.util.filter.InKeySetFilter;
import com.tangosol.util.filter.LimitFilter;
import com.tangosol.util.filter.MapEventFilter;
import com.tangosol.util.processor.ExtractorProcessor;
import grpc.proxy.GetEntryExpiry;
import grpc.proxy.Person;
import grpc.proxy.PersonMapTrigger;
import grpc.proxy.TestStreamObserver;

import io.grpc.stub.StreamObserver;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.oracle.coherence.testing.matcher.CoherenceMatchers.cacheEvents;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;

import static org.hamcrest.collection.IsIterableContainingInAnyOrder.containsInAnyOrder;
import static org.hamcrest.collection.IsMapContaining.hasEntry;
import static org.hamcrest.collection.IsMapContaining.hasKey;

import static org.hamcrest.number.OrderingComparison.greaterThan;
import static org.hamcrest.number.OrderingComparison.lessThan;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SuppressWarnings({"rawtypes", "unchecked", "DuplicatedCode", "resource", "UnusedReturnValue"})
public class NamedCacheProxyProtocolIT
        extends BaseVersionOneGrpcServiceIT
    {
    @Test
    public void shouldKeepOlderCacheStreamsUsable() throws Exception
        {
        String name = ensureUniqueName("legacy-capability");
        String scope = Coherence.DEFAULT_SCOPE;
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        cache.put("legacy", 17);
        for (int version = 1; version <= 3; version++)
            {
            var observer = new TestProxyResponseStreamObserver();
            var channel = openChannel(observer);
            try
                {
                channel.onNext(ProxyRequest.newBuilder().setId(m_messageID.incrementAndGet())
                        .setInit(InitRequest.newBuilder().setProtocol(NamedCacheProtocol.PROTOCOL_NAME)
                                .setProtocolVersion(version).setSupportedProtocolVersion(1)
                                .setFormat(new JsonSerializer().getName()).setScope(scope)).build());
                observer.awaitCount(1, 1, TimeUnit.MINUTES);
                assertThat(observer.values().get(0).getInit().getProtocolVersion(), is(version));
                int id = ensureCache(channel, observer, name);
                assertThrows(RequestIncompleteException.class, () -> discover(channel, observer, id));
                assertThrows(RequestIncompleteException.class, () -> sendCacheRequest(channel, observer,
                        id, NamedCacheRequestType.ExecuteGuarded, GuardedCacheRequest.getDefaultInstance()));
                NamedCacheResponse size = sendCacheRequest(channel, observer, id, NamedCacheRequestType.Size,
                        Empty.getDefaultInstance());
                assertThat(size.getMessage().unpack(Int32Value.class).getValue(), is(1));
                }
            finally
                {
                channel.onCompleted();
                }
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldBindCacheCapabilitiesToThisRoute(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("effective-capabilities");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        var observer = new TestProxyResponseStreamObserver();
        var channel = openChannel(observer);
        var otherObserver = new TestProxyResponseStreamObserver();
        var other = openChannel(otherObserver);
        try
            {
            init(channel, observer, serializer, scope);
            init(other, otherObserver, serializer, scope);
            assertThat(observer.values().get(0).getInit().getProtocolVersion(), is(4));
            int id = ensureCache(channel, observer, name);
            int sibling = ensureCache(channel, observer, name);
            int replacement = ensureCache(other, otherObserver, name);
            var report = discover(channel, observer, id);
            assertThat(report.getResultsList().stream().map(CacheCapability::getStateValue).toList(),
                    is(List.of(1, 1, 1, 1, 2, 0)));
            assertThat(discover(channel, observer, id), is(report));
            assertThat(cache.isEmpty(), is(true));

            var put = PutAllRequest.newBuilder().setTtl(-1).addEntries(BinaryKeyAndValue.newBuilder()
                    .setKey(toByteString("bulk", serializer)).setValue(toByteString(12, serializer))).build();
            var guarded = guarded(report, 2, put);
            assertThrows(RequestIncompleteException.class, () -> execute(other, otherObserver, replacement, guarded));
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, sibling, guarded));
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id,
                    guarded.toBuilder().setOperation(3).build()));
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id,
                    guarded(report, 2, put.toBuilder().setTtl(0).build())));
            assertThat(cache.isEmpty(), is(true));

            execute(channel, observer, id, guarded);
            assertThat(cache.get("bulk"), is(12));
            var conditional = PutRequest.newBuilder().setTtl(60000).setKey(toByteString("absent", serializer))
                    .setValue(toByteString(33, serializer)).build();
            execute(channel, observer, id, guarded(report, 3, conditional));
            assertThat(cache.get("absent"), is(33));

            var open = queryPageOpen(21, 1, 4096, QueryPageDefinition.OrderingTarget.Key, false);
            NamedCacheResponse row = (NamedCacheResponse) execute(channel, observer, id, guarded(report, 1, open));
            QueryPageResponse page = row.getMessage().unpack(QueryPageResponse.class);
            assertThat(page.getEntriesCount(), is(1));
            assertThat(page.getEnd(), is(false));
            var release = QueryPageRequest.newBuilder().setReleaseQueryId(open.getOpen().getQueryId()).build();
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, guarded(report, 1, release)));
            queryPage(channel, observer, id, release);

            sendCacheRequest(channel, observer, id, NamedCacheRequestType.Truncate, Empty.getDefaultInstance());
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, guarded));
            assertThat(cache.isEmpty(), is(true));
            var current = discover(channel, observer, id);
            assertThat(current.getResults(1).getGuard(), is(not(report.getResults(1).getGuard())));
            assertThat(current.getResults(1).getState(), is(CacheCapability.State.SUPPORTED));
            }
        finally
            {
            other.onCompleted();
            channel.onCompleted();
            }
        }

    @Test
    public void shouldInvalidateGuardsDuringRollingOwnershipChanges() throws Exception
        {
        String scope = Coherence.DEFAULT_SCOPE;
        String name = ensureUniqueName("rolling-capabilities");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        PartitionedService service = (PartitionedService) cache.getCacheService();
        var actual = (com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache)
                ((com.tangosol.coherence.component.util.SafeService) service).getService();
        Map config = actual.getThisMemberConfigMap();
        String key = com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.BULK_EXPIRY_VERSION;
        Object version = config.get(key);
        assertThat(version, is(Integer.valueOf(1)));
        var observer = new TestProxyResponseStreamObserver();
        var channel = openChannel(observer);
        Serializer serializer = new JsonSerializer();
        try
            {
            init(channel, observer, serializer, scope);
            int id = ensureCache(channel, observer, name);
            var write = PutAllRequest.newBuilder().setTtl(60000).addEntries(BinaryKeyAndValue.newBuilder()
                    .setKey(toByteString("rolling", serializer)).setValue(toByteString(42, serializer))).build();
            var before = guarded(discover(channel, observer, id), 2, write);
            GuardedCacheRequest during;
            try (var second = launchQueryOwner(name, service.getSerializer().getName()))
                {
                Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(2));
                Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().stream()
                        .allMatch(owner -> service.getOwnedPartitions(owner).cardinality() > 0), is(true));
                assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, before));
                // the first primary can move while other transfers are still in flight
                Eventually.assertDeferred(actual::isDistributionStable, is(true));
                var supported = discover(channel, observer, id);
                assertThat(supported.getResults(1).getState(), is(CacheCapability.State.SUPPORTED));
                var held = guarded(supported, 2, write);
                config.remove(key);
                var missing = discover(channel, observer, id);
                assertThat(missing.getResults(1).getState(), is(CacheCapability.State.UNKNOWN));
                assertThat(missing.getResults(2).getState(), is(CacheCapability.State.SUPPORTED));
                assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, held));
                config.put(key, 0);
                assertThat(discover(channel, observer, id).getResults(1).getState(), is(CacheCapability.State.UNSUPPORTED));
                config.put(key, version);
                var restored = guarded(discover(channel, observer, id), 2, write);
                config.remove(key);
                config.put(key, version);
                // no intervening probe, all member IDs and current values are identical
                assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, restored));
                during = guarded(discover(channel, observer, id), 2, write);
                }
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(1));
            Eventually.assertDeferred(() -> service.getOwnedPartitions(CacheFactory.getCluster().getLocalMember())
                    .cardinality(), is(service.getPartitionCount()));
            Eventually.assertDeferred(actual::isDistributionStable, is(true));
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, during));
            assertThrows(RequestIncompleteException.class, () -> execute(channel, observer, id, before));
            assertThat(cache.isEmpty(), is(true));
            execute(channel, observer, id, guarded(discover(channel, observer, id), 2, write));
            assertThat(cache.get("rolling"), is(42));
            }
        finally
            {
            config.put(key, version);
            channel.onCompleted();
            }
        }

    private CacheCapabilitiesResponse discover(StreamObserver<ProxyRequest> channel,
            TestProxyResponseStreamObserver observer, int id) throws Exception
        {
        var ids = List.of(1, 2, 3, 4, 5, -1);
        var payload = CacheCapabilitiesRequest.newBuilder().addAllOperations(ids).build();
        ProxyRequest request = newRequest(NamedCacheRequest.newBuilder().setCacheId(id)
                .setType(NamedCacheRequestType.CacheCapabilities).setMessage(Any.pack(payload)).build());
        var terminal = observer.addListener(r -> r.getId() == request.getId() && (r.hasComplete() || r.hasError()));
        channel.onNext(request);
        var end = terminal.get(1, TimeUnit.MINUTES);
        var frames = observer.values().stream().filter(r -> r.getId() == request.getId()).toList();
        if (end.hasError())
            {
            assertThat(frames.size(), is(1));
            throw new RequestIncompleteException(end.getError().getMessage());
            }
        assertThat(frames.size(), is(2));
        assertThat(frames.get(1).hasComplete(), is(true));
        var envelope = frames.get(0).getMessage().unpack(NamedCacheResponse.class);
        assertThat(envelope.getCacheId(), is(id));
        assertThat(envelope.getType(), is(ResponseType.Message));
        var report = envelope.getMessage().unpack(CacheCapabilitiesResponse.class);
        assertThat(report.getResultsList().stream().map(CacheCapability::getOperation).toList(), is(ids));
        for (var entry : report.getResultsList())
            {
            assertThat(entry.getGuard().size(), is(entry.getState() == CacheCapability.State.SUPPORTED ? 16 : 0));
            }
        return report;
        }

    private GuardedCacheRequest guarded(CacheCapabilitiesResponse report, int id, Message payload)
        {
        var capability = report.getResults(id - 1);
        assertThat(capability.getOperation(), is(id));
        assertThat(capability.getState(), is(CacheCapability.State.SUPPORTED));
        return GuardedCacheRequest.newBuilder().setOperation(id).setGuard(capability.getGuard())
                .setMessage(Any.pack(payload)).build();
        }

    private Message execute(StreamObserver<ProxyRequest> channel, TestProxyResponseStreamObserver observer,
            int id, GuardedCacheRequest request) throws Exception
        {
        return sendCacheRequest(channel, observer, id, NamedCacheRequestType.ExecuteGuarded, request);
        }

    private CoherenceClusterMember launchQueryOwner(String name, String storageName) throws Exception
        {
        LocalPlatform platform = LocalPlatform.get();
        int clusterPort = CacheFactory.getCluster().getDependencies().getGroupPort();
        Path output = Files.createDirectories(Path.of("target", "test-output", name));
        OptionsByType options = BedrockInvocationProperties.inherit(OptionsByType.of(
                ClassName.of(DefaultCacheServer.class),
                DisplayName.of("query-page-owner"),
                ClusterName.of(CacheFactory.getCluster().getClusterName()),
                SystemProperty.of("coherence.localhost", "127.0.0.1"),
                SystemProperty.of("coherence.ttl", "0"),
                SystemProperty.of("coherence.wka", "127.0.0.1"),
                SystemProperty.of("coherence.clusterport", clusterPort),
                SystemProperty.of("test.multicast.port", clusterPort),
                SystemProperty.of("test.unicast.port", 0),
                SystemProperty.of("coherence.cacheconfig", "coherence-config.xml"),
                SystemProperty.of("coherence.override", "test-coherence-override.xml"),
                SystemProperty.of("coherence.pof.config", "test-pof-config.xml"),
                SystemProperty.of("coherence.distributed.localstorage", "true"),
                SystemProperty.of("test.grpc.storage.serializer", storageName),
                SystemProperty.of("coherence.grpc.enabled", "false"),
                SystemProperty.of("coherence.topic.enabled", "false"),
                FileWriterApplicationConsole.builder(output.toAbsolutePath().toString(), null)));
        return platform.launch(CoherenceCacheServer.class, options.asArray());
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldTraverseOrderedQueryPagesAndReplay(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-pages");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        for (int i = 0; i < 17; i++) cache.put("key-" + i, i % 4 == 0 ? null : i % 4);
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            for (boolean descending : new boolean[] {false, true})
                {
                QueryPageRequest open = queryPageOpen(descending ? 2 : 1, 3, 4096,
                        QueryPageDefinition.OrderingTarget.Value, descending);
                QueryPageRequest request = open;
                List<String> actual = new ArrayList<>();
                long ordinal = 0;
                while (true)
                    {
                    QueryPageResponse response = queryPage(channel, observer, cacheId, request);
                    assertThat(response.getOrdinal(), is(ordinal++));
                    assertThat(response.getSerializedSize() <= 4096, is(true));
                    assertThat(response.getEntriesCount() <= 3, is(true));
                    assertThat(queryPage(channel, observer, cacheId, request), is(response));
                    for (BinaryKeyAndValue entry : response.getEntriesList())
                        {
                        String key = BinaryHelper.fromByteString(entry.getKey(), serializer);
                        Integer value = BinaryHelper.fromByteString(entry.getValue(), serializer);
                        assertThat(value, is(cache.get(key)));
                        actual.add(key);
                        }
                    if (response.getEnd()) break;
                    request = QueryPageRequest.newBuilder().setContinuation(response.getContinuation()).build();
                    }
                List<String> expected = new ArrayList<>(cache.keySet());
                Serializer storage = cache.getCacheService().getSerializer();
                expected.sort((a, b) ->
                    {
                    int n = SafeComparator.INSTANCE.compare(cache.get(a), cache.get(b));
                    return n == 0 ? ExternalizableHelper.toBinary(a, storage)
                            .compareTo(ExternalizableHelper.toBinary(b, storage)) : descending ? -n : n;
                    });
                assertThat(actual, is(expected));
                assertQueryPageRefusal("This query operation is no longer replayable",
                        () -> queryPage(channel, observer, cacheId, open));
                queryPage(channel, observer, cacheId, QueryPageRequest.newBuilder()
                        .setReleaseQueryId(open.getOpen().getQueryId()).build());
                }
            }
        finally
            {
            channel.onCompleted();
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldKeepQueryAnchorAfterDeletionAndRejectChangedOpen(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-anchor");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        for (int i = 0; i < 9; i++) cache.put("key-" + i, i);
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            QueryPageRequest open = queryPageOpen(1, 3, 4096, QueryPageDefinition.OrderingTarget.Value, false);
            QueryPageResponse first = queryPage(channel, observer, cacheId, open);
            String anchor = BinaryHelper.fromByteString(first.getEntries(2).getKey(), serializer);
            cache.remove(anchor);
            QueryPageRequest changed = open.toBuilder().setOpen(open.getOpen().toBuilder().setRowLimit(4)).build();
            assertQueryPageRefusal("Query ID is already bound to different controls",
                    () -> queryPage(channel, observer, cacheId, changed));
            QueryPageResponse second = queryPage(channel, observer, cacheId,
                    QueryPageRequest.newBuilder().setContinuation(first.getContinuation()).build());
            List<Integer> values = second.getEntriesList().stream().map(e ->
                    (Integer) BinaryHelper.fromByteString(e.getValue(), serializer)).collect(Collectors.toList());
            assertThat(values, is(Arrays.asList(3, 4, 5)));
            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Truncate, Empty.getDefaultInstance());
            // Check both continuation and cached replay before waiting for the lifecycle event.
            assertQueryPageRefusal("Unknown or expired continuation", () -> queryPage(channel, observer, cacheId,
                    QueryPageRequest.newBuilder().setContinuation(second.getContinuation()).build()));
            assertQueryPageRefusal("Unknown or expired continuation", () -> queryPage(channel, observer, cacheId,
                    QueryPageRequest.newBuilder().setContinuation(first.getContinuation()).build()));
            assertThat(cache.isEmpty(), is(true));
            Eventually.assertDeferred(() -> observer.values().stream().filter(ProxyResponse::hasMessage)
                    .map(r -> unpack(r.getMessage(), NamedCacheResponse.class))
                    .anyMatch(r -> r.getCacheId() == cacheId && r.getType() == ResponseType.Truncated), is(true));
            assertQueryPageRefusal("Unknown or expired continuation", () -> queryPage(channel, observer, cacheId,
                    QueryPageRequest.newBuilder().setContinuation(second.getContinuation()).build()));
            List<NamedCacheResponse> lifecycle = observer.values().stream()
                    .filter(r -> r.getId() == 0 && r.hasMessage())
                    .map(r -> unpack(r.getMessage(), NamedCacheResponse.class))
                    .filter(r -> r.getCacheId() == cacheId)
                    .collect(Collectors.toList());
            assertThat(lifecycle.size(), is(1));
            assertThat(lifecycle.get(0).getType(), is(ResponseType.Truncated));
            assertThat(lifecycle.get(0).hasMessage(), is(false));
            }
        finally
            {
            channel.onCompleted();
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldOrderQueryPagesByKeyAndEntry(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-target");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        cache.put("alpha", 7);
        cache.put("bravo", 3);
        cache.put("charlie", 1);
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            for (QueryPageDefinition.OrderingTarget target : new QueryPageDefinition.OrderingTarget[] {
                    QueryPageDefinition.OrderingTarget.Key, QueryPageDefinition.OrderingTarget.Entry})
                {
                QueryPageRequest open = queryPageOpen(target.getNumber(), 10, 4096, target, false);
                if (target == QueryPageDefinition.OrderingTarget.Entry)
                    {
                    Comparator comparator = new ExtractorComparator(new com.tangosol.util.extractor.KeyExtractor(
                            IdentityExtractor.INSTANCE));
                    open = open.toBuilder().setOpen(open.getOpen().toBuilder()
                            .setComparator(toByteString(comparator, serializer))).build();
                    }
                QueryPageResponse response = queryPage(channel, observer, cacheId, open);
                List<String> keys = response.getEntriesList().stream().map(e ->
                        (String) BinaryHelper.fromByteString(e.getKey(), serializer)).collect(Collectors.toList());
                assertThat(keys, is(Arrays.asList("alpha", "bravo", "charlie")));
                assertThat(response.getEnd(), is(true));
                }
            }
        finally
            {
            channel.onCompleted();
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldBoundQueryPageBytesAndKeepEmptyFinalReplay(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-bytes");
        NamedCache<String, String> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            QueryPageRequest empty = queryPageOpen(1, 10, 256, QueryPageDefinition.OrderingTarget.Key, false);
            QueryPageResponse response = queryPage(channel, observer, cacheId, empty);
            assertThat(response.getEnd(), is(true));
            assertThat(response.getEntriesCount(), is(0));
            cache.put("alpha", "x".repeat(128));
            cache.put("bravo", "y".repeat(128));
            assertThat(queryPage(channel, observer, cacheId, empty), is(response));
            QueryPageResponse limited = queryPage(channel, observer, cacheId,
                    queryPageOpen(2, 10, 256, QueryPageDefinition.OrderingTarget.Key, false));
            assertThat(limited.getEntriesCount(), is(1));
            assertThat(limited.getEnd(), is(false));
            assertThat(limited.getSerializedSize() <= 256, is(true));
            cache.put("alpha", "z".repeat(300));
            assertQueryPageRefusal("Ordered query row exceeds the requested encoded byte limit",
                    () -> queryPage(channel, observer, cacheId,
                            queryPageOpen(3, 10, 256, QueryPageDefinition.OrderingTarget.Key, false)));
            }
        finally
            {
            channel.onCompleted();
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldRequireQueryPageProtocolAndCurrentOwnerCapability(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-capability");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        cache.put("alpha", 1);
        for (int version : new int[] {1, 2})
            {
            TestProxyResponseStreamObserver oldObserver = new TestProxyResponseStreamObserver();
            StreamObserver<ProxyRequest> oldChannel = openChannel(oldObserver);
            try
                {
                oldChannel.onNext(ProxyRequest.newBuilder().setId(m_messageID.incrementAndGet())
                        .setInit(InitRequest.newBuilder().setProtocol(NamedCacheProtocol.PROTOCOL_NAME)
                                .setProtocolVersion(version).setSupportedProtocolVersion(version)
                                .setFormat(serializer.getName()).setScope(scope)).build());
                oldObserver.awaitCount(1, 1, TimeUnit.MINUTES);
                assertThat(oldObserver.values().get(0).getInit().getProtocolVersion(), is(version));
                int cacheId = ensureCache(oldChannel, oldObserver, name);
                assertQueryPageRefusal("ordered query pages require CacheService protocol version 3",
                        () -> queryPage(oldChannel, oldObserver, cacheId,
                                queryPageOpen(1, 2, 4096, QueryPageDefinition.OrderingTarget.Key, false)));
                NamedCacheResponse size = sendCacheRequest(oldChannel, oldObserver, cacheId,
                        NamedCacheRequestType.Size, Empty.getDefaultInstance());
                assertThat(size.getMessage().unpack(Int32Value.class).getValue(), is(1));
                }
            finally
                {
                oldChannel.onCompleted();
                }
            }

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache service =
                (com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache)
                ((com.tangosol.coherence.component.util.SafeService) cache.getCacheService()).getService();
        String capability = com.tangosol.internal.net.QueryPageSupport.MEMBER_CONFIG_KEY;
        Map config = service.getThisMemberConfigMap();
        Object saved = config.get(capability);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            QueryPageRequest open = queryPageOpen(2, 2, 4096, QueryPageDefinition.OrderingTarget.Key, false);
            QueryPageResponse first = queryPage(channel, observer, cacheId, open);
            config.remove(capability);
            assertThrows(RequestIncompleteException.class, () -> queryPage(channel, observer, cacheId, open));
            config.put(capability, saved);
            assertThat(queryPage(channel, observer, cacheId, open), is(first));
            }
        finally
            {
            config.put(capability, saved);
            channel.onCompleted();
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReportQueryPageRefusalsUnderSafeDisclosure(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("ordered-refusals");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        cache.put("alpha", 1);
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        try
            {
            init(channel, observer, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            int otherId = ensureCache(channel, observer, name + "-other");
            QueryPageRequest open = queryPageOpen(1, 2, 4096, QueryPageDefinition.OrderingTarget.Key, false);
            assertQueryPageRefusal("Invalid ordered query controls or limits", () -> queryPage(channel, observer,
                    cacheId, open.toBuilder().setOpen(open.getOpen().toBuilder().setRowLimit(0)).build()));
            assertQueryPageRefusal("Expected an open request or a 16-byte continuation", () -> queryPage(channel,
                    observer, cacheId, QueryPageRequest.newBuilder().setContinuation(ByteString.EMPTY).build()));
            QueryPageResponse first = queryPage(channel, observer, cacheId, open);
            assertThat(first.getEntriesCount(), is(1));
            assertQueryPageRefusal("Query belongs to a different cache incarnation",
                    () -> queryPage(channel, observer, otherId, open));
            QueryPageRequest release = QueryPageRequest.newBuilder()
                    .setReleaseQueryId(open.getOpen().getQueryId()).build();
            assertQueryPageRefusal("Query belongs to a different cache",
                    () -> queryPage(channel, observer, otherId, release));
            assertThat(queryPage(channel, observer, cacheId, open), is(first));
            queryPage(channel, observer, cacheId, release);
            assertQueryPageRefusal("Query expired, was released, or its cache was invalidated",
                    () -> queryPage(channel, observer, cacheId, open));
            NamedCacheResponse size = sendCacheRequest(channel, observer, cacheId,
                    NamedCacheRequestType.Size, Empty.getDefaultInstance());
            assertThat(size.getMessage().unpack(Int32Value.class).getValue(), is(1));
            }
        finally
            {
            channel.onCompleted();
            }
        }

    private static void assertQueryPageRefusal(String expected, org.junit.jupiter.api.function.Executable action)
        {
        RequestIncompleteException failure = assertThrows(RequestIncompleteException.class, action);
        assertThat(failure.getMessage(), is(expected));
        }

    private QueryPageRequest queryPageOpen(int id, int rows, int bytes,
            QueryPageDefinition.OrderingTarget target, boolean descending)
        {
        ByteString queryId = ByteString.copyFrom(java.nio.ByteBuffer.allocate(16).putInt(id).array());
        return QueryPageRequest.newBuilder().setOpen(QueryPageDefinition.newBuilder().setQueryId(queryId)
                .setTarget(target).setDescending(descending).setRowLimit(rows).setByteLimit(bytes)
                .setTimeoutMillis(30_000)).build();
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPageFilteredEntriesAndBindContinuationToConnection(String ignored, Serializer serializer, String scope)
            throws Exception
        {
        String name = ensureUniqueName("filtered-continuation");
        NamedCache<String, Integer> cache = ensureEmptyCache(scope, name);
        assertThat(cache.getCacheService().getSerializer().getName(),
                is(System.getProperty("test.grpc.storage.serializer", "pof")));
        for (int i = 0; i < 25; i++) cache.put("key-" + i, i % 5);
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        TestProxyResponseStreamObserver otherObserver = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        StreamObserver<ProxyRequest> other = openChannel(otherObserver);
        try
            {
            init(channel, observer, serializer, scope);
            init(other, otherObserver, serializer, scope);
            int cacheId = ensureCache(channel, observer, name);
            int otherId = ensureCache(other, otherObserver, name);
            Filter filter = Filters.greater(Extractors.identity(), 1);
            QueryPageRequest open = queryPageOpen(1, 4, 4096, QueryPageDefinition.OrderingTarget.Value, false);
            open = open.toBuilder().setOpen(open.getOpen().toBuilder().setFilter(toByteString(filter, serializer))
                    .setComparator(toByteString(new ExtractorComparator(IdentityExtractor.INSTANCE), serializer))).build();
            QueryPageResponse response = queryPage(channel, observer, cacheId, open);
            QueryPageRequest token = QueryPageRequest.newBuilder().setContinuation(response.getContinuation()).build();
            assertQueryPageRefusal("Unknown or expired continuation",
                    () -> queryPage(other, otherObserver, otherId, token));
            List<String> actual = new ArrayList<>();
            while (true)
                {
                for (BinaryKeyAndValue entry : response.getEntriesList())
                    {
                    String key = BinaryHelper.fromByteString(entry.getKey(), serializer);
                    int value = BinaryHelper.fromByteString(entry.getValue(), serializer);
                    assertThat(value > 1, is(true));
                    assertThat(value, is(cache.get(key)));
                    actual.add(key);
                    }
                if (response.getEnd()) break;
                response = queryPage(channel, observer, cacheId,
                        QueryPageRequest.newBuilder().setContinuation(response.getContinuation()).build());
                }
            assertThat(actual.size(), is(15));
            assertThat(new java.util.HashSet<>(actual), is(cache.keySet(filter)));
            NamedCacheResponse size = sendCacheRequest(channel, observer, cacheId,
                    NamedCacheRequestType.Size, Empty.getDefaultInstance());
            assertThat(size.getMessage().unpack(Int32Value.class).getValue(), is(25));
            }
        finally
            {
            channel.onCompleted();
            other.onCompleted();
            }
        }

    @Test
    public void shouldMergeQueryPagesAcrossStorageOwners() throws Exception
        {
        String name = ensureUniqueName("distributed-ordered-pages");
        String storageName = System.getProperty("test.grpc.storage.serializer", "pof");
        NamedCache<String, Integer> cache = ensureEmptyCache(Coherence.DEFAULT_SCOPE, name);
        PartitionedService service = (PartitionedService) cache.getCacheService();
        Serializer storage = service.getSerializer();
        assertThat(storage.getName(), is(storageName));
        try (CoherenceClusterMember member = launchQueryOwner(name, storageName))
            {
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(2));
            Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().stream()
                    .allMatch(owner -> service.getOwnedPartitions(owner).cardinality() > 0), is(true));
            Map<String, Integer> values = new HashMap<>();
            for (int i = 0; i < 300; i++)
                {
                values.put("key-" + i, i % 19 == 0 ? null : i % 11);
                }
            cache.putAll(values);
            for (Serializer serializer : new Serializer[] {new JsonSerializer(),
                    new com.tangosol.io.pof.ConfigurablePofContext("test-pof-config.xml")})
                {
                TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
                StreamObserver<ProxyRequest> channel = openChannel(observer);
                try
                    {
                    init(channel, observer, serializer, Coherence.DEFAULT_SCOPE);
                    int cacheId = ensureCache(channel, observer, name);
                    for (boolean descending : new boolean[] {false, true})
                        {
                        QueryPageRequest request = queryPageOpen(descending ? 2 : 1, 23, 4096,
                                QueryPageDefinition.OrderingTarget.Value, descending);
                        List<String> actual = new ArrayList<>();
                        while (true)
                            {
                            QueryPageResponse response = queryPage(channel, observer, cacheId, request);
                            assertThat(response.getEntriesCount() <= 23, is(true));
                            assertThat(response.getSerializedSize() <= 4096, is(true));
                            for (BinaryKeyAndValue entry : response.getEntriesList())
                                {
                                String key = BinaryHelper.fromByteString(entry.getKey(), serializer);
                                Integer value = BinaryHelper.fromByteString(entry.getValue(), serializer);
                                assertThat(values.containsKey(key), is(true));
                                assertThat(value, is(values.get(key)));
                                actual.add(key);
                                }
                            if (response.getEnd())
                                {
                                break;
                                }
                            request = QueryPageRequest.newBuilder()
                                    .setContinuation(response.getContinuation()).build();
                            }
                        List<String> expected = new ArrayList<>(values.keySet());
                        expected.sort((a, b) ->
                            {
                            int n = SafeComparator.INSTANCE.compare(values.get(a), values.get(b));
                            return n == 0 ? ExternalizableHelper.toBinary(a, storage)
                                    .compareTo(ExternalizableHelper.toBinary(b, storage)) : descending ? -n : n;
                            });
                        assertThat(actual, is(expected));
                        assertThat(new java.util.HashSet<>(actual).size(), is(300));
                        }
                    }
                finally
                    {
                    channel.onCompleted();
                    }
                }
            }
        Eventually.assertDeferred(() -> service.getOwnershipEnabledMembers().size(), is(1));
        }

    @Test
    public void shouldRejectQueryKeyConversionThatLosesStoredIdentity() throws Exception
        {
        // Java storage deliberately distinguishes equal-valued Integer and Long keys.
        // JSON's bare integer materialization cannot round-trip both identities.
        String name = ensureUniqueName("java-bulk-ordered-key-identity");
        NamedCache<Number, Integer> cache = ensureEmptyCache(Coherence.DEFAULT_SCOPE, name);
        assertThat(cache.getCacheService().getSerializer().getName(), is("java"));
        cache.put(Integer.valueOf(1), 7);
        cache.put(Long.valueOf(1), 42);
        assertThat(cache.size(), is(2));
        for (Serializer serializer : new Serializer[] {new JsonSerializer(), new com.tangosol.io.DefaultSerializer()})
            {
            TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
            StreamObserver<ProxyRequest> channel = openChannel(observer);
            try
                {
                init(channel, observer, serializer, Coherence.DEFAULT_SCOPE);
                int cacheId = ensureCache(channel, observer, name);
                QueryPageRequest request = queryPageOpen(1, 10, 4096,
                        QueryPageDefinition.OrderingTarget.Value, false);
                if (serializer instanceof JsonSerializer)
                    {
                    assertThrows(RequestIncompleteException.class,
                            () -> queryPage(channel, observer, cacheId, request));
                    }
                else
                    {
                    QueryPageResponse response = queryPage(channel, observer, cacheId, request);
                    assertThat(response.getEnd(), is(true));
                    assertThat(response.getEntriesCount(), is(2));
                    Number first = BinaryHelper.fromByteString(response.getEntries(0).getKey(), serializer);
                    Number second = BinaryHelper.fromByteString(response.getEntries(1).getKey(), serializer);
                    assertThat(first, instanceOf(Integer.class));
                    assertThat(second, instanceOf(Long.class));
                    assertThat(cache.get(first), is(7));
                    assertThat(cache.get(second), is(42));
                    }
                NamedCacheResponse size = sendCacheRequest(channel, observer, cacheId,
                        NamedCacheRequestType.Size, Empty.getDefaultInstance());
                assertThat(size.getMessage().unpack(Int32Value.class).getValue(), is(2));
                }
            finally
                {
                channel.onCompleted();
                }
            }
        }

    private QueryPageResponse queryPage(StreamObserver<ProxyRequest> channel, TestProxyResponseStreamObserver observer,
            int cacheId, QueryPageRequest page) throws Exception
        {
        ProxyRequest request = newRequest(NamedCacheRequest.newBuilder().setCacheId(cacheId)
                .setType(NamedCacheRequestType.QueryPage).setMessage(Any.pack(page)).build());
        CompletableFuture<ProxyResponse> terminal = observer.addListener(r -> r.getId() == request.getId()
                && (r.hasComplete() || r.hasError()));
        channel.onNext(request);
        ProxyResponse result = terminal.get(1, TimeUnit.MINUTES);
        List<ProxyResponse> replies = observer.values().stream().filter(r -> r.getId() == request.getId())
                .collect(Collectors.toList());
        if (result.hasError())
            {
            assertThat(replies.size(), is(1));
            assertThat(result.getError().getError().isEmpty(), is(true));
            throw new RequestIncompleteException(result.getError().getMessage());
            }
        List<ProxyResponse> rows = replies.stream().filter(ProxyResponse::hasMessage).collect(Collectors.toList());
        assertThat(rows.size(), is(page.hasReleaseQueryId() ? 0 : 1));
        return rows.isEmpty() ? null : rows.get(0).getMessage().unpack(NamedCacheResponse.class)
                .getMessage().unpack(QueryPageResponse.class);
        }

    @Test
    public void shouldCheckWriteableBeforePutAllDispatch()
        {
        NamedCache       cache = ensureEmptyCache(Coherence.DEFAULT_SCOPE, ensureUniqueName("read-only-put-all"));
        NamedCacheProxy proxy = new NamedCacheProxy();
        proxy.setNamedCache(cache);
        proxy.setReadOnly(true);

        PutAllRequest putAll = PutAllRequest.newBuilder()
                .addEntries(BinaryKeyAndValue.newBuilder()
                        .setKey(ByteString.copyFromUtf8("key"))
                        .setValue(ByteString.copyFromUtf8("value")))
                .build();
        NamedCacheRequest request = NamedCacheRequest.newBuilder().setMessage(Any.pack(putAll)).build();

        assertThrows(SecurityException.class, () -> new PutAllWriteGuardProtocol().putAll(proxy, request));
        assertThat(cache.isEmpty(), is(true));
        }

    private static final class PutAllWriteGuardProtocol extends NamedCacheProxyProtocol
        {
        private void putAll(NamedCacheProxy proxy, NamedCacheRequest request)
            {
            onPutAll(proxy, request, null);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldFailIfCacheNotEnsured(String ignored, Serializer serializer, String sScope) throws Exception
        {
        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        observer.awaitCount(1, 1, TimeUnit.MINUTES);

        RequestIncompleteException ex = assertThrows(RequestIncompleteException.class,
                () -> sendCacheRequest(channel, observer, 0, NamedCacheRequestType.Get, BytesValue.getDefaultInstance()));

        if (CoherenceMode.isSecurityHardeningEnabled())
            {
            assertThat(ex.getMessage(), is(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE));
            assertThat(ex.getCause(), is(nullValue()));
            }
        else
            {
            assertThat(ex.getMessage(), startsWith("Missing channel id in request"));
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddIndex(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String          sCacheName = ensureUniqueName( "add-index-cache");
        NamedCache<?,?> cache      = ensureEmptyCache(sScope, sCacheName);

        Map<ValueExtractor, MapIndex> indexMap = removeIndexes(cache);

        ValueExtractor extractor    = new UniversalExtractor("foo");
        ByteString     binExtractor = toByteString(extractor, serializer);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        IndexRequest indexRequest = IndexRequest.newBuilder()
                .setAdd(true)
                .setExtractor(binExtractor)
                .setSorted(false)
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Index, indexRequest);
        
        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(false));
        }



    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddSortedIndex(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String     sCacheName = ensureUniqueName( "add-index-cache");
        NamedCache cache      = ensureEmptyCache(sScope, sCacheName);

        Map<ValueExtractor, MapIndex> indexMap = removeIndexes(cache);

        ValueExtractor extractor    = new UniversalExtractor("foo");
        ByteString     binExtractor = toByteString(extractor, serializer);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        IndexRequest indexRequest = IndexRequest.newBuilder()
                .setAdd(true)
                .setExtractor(binExtractor)
                .setSorted(true)
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Index, indexRequest);
        
        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddSortedIndexWithComparator(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String     sCacheName = ensureUniqueName("add-index-cache");
        NamedCache cache      = ensureEmptyCache(sScope, sCacheName);

        Map<ValueExtractor, MapIndex> indexMap = removeIndexes(cache);

        ValueExtractor extractor     = new UniversalExtractor("foo");
        ByteString binExtractor  = toByteString(extractor, serializer);
        Comparator comparator    = new SafeComparator(new UniversalExtractor("bar"));
        ByteString binComparator = toByteString(comparator, serializer);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        IndexRequest indexRequest = IndexRequest.newBuilder()
                .setAdd(true)
                .setExtractor(binExtractor)
                .setComparator(binComparator)
                .setSorted(true)
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Index, indexRequest);

        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(true));
        assertThat(indexMap.get(extractor).getComparator(), is(comparator));
        }

    // ----- Aggregate ------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithFilterExpectingSingleResult(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);

        cache.clear();

        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");

        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        InvocableMap.EntryAggregator<String, Person, Integer> aggregator = new Count<>();

        Filter<Person> filter   = Filters.equal("age", 25);
        int            expected = cache.aggregate(filter, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setFilter(BinaryHelper.toByteString(filter, serializer)).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();
        
        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Integer.class)));
        assertThat(oResult, is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithFilterMatchingNoEntriesExpectingSingleResult(String     ignored,
                                                                                    Serializer serializer,
                                                                                    String     sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("people");
        NamedCache<String, Person>  cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        InvocableMap.EntryAggregator<String, Person, Integer> aggregator = new Count<>();

        Filter<Person> filter    = Filters.equal("age", 100);
        int            cExpected = cache.aggregate(filter, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);
        
        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setFilter(BinaryHelper.toByteString(filter, serializer)).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Integer.class)));
        assertThat(oResult, is(cExpected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithKeysExpectingSingleResult(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        InvocableMap.EntryAggregator<String, Person, Integer> aggregator = new Count<>();

        List<String> listKeys = Arrays.asList(person1.getLastName(), person2.getLastName());
        List<ByteString> listSerializedKeys = listKeys.stream()
                .map(k -> BinaryHelper.toByteString(k, serializer))
                .collect(Collectors.toList());

        int nExpected = cache.aggregate(listKeys, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        CollectionOfBytesValues keys = CollectionOfBytesValues.newBuilder()
                .addAllValues(listSerializedKeys)
                .build();

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setKeys(keys).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Integer.class)));
        assertThat(oResult, is(nExpected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithKeysMatchingNoEntriesExpectingSingleResult(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        InvocableMap.EntryAggregator<String, Person, Integer> aggregator = new Count<>();

        List<String>     listKeys           = Arrays.asList("foo", "bar");
        List<ByteString> listSerializedKeys = listKeys.stream()
                .map(k -> BinaryHelper.toByteString(k, serializer))
                .collect(Collectors.toList());

        int nExpected = cache.aggregate(listKeys, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        CollectionOfBytesValues keys = CollectionOfBytesValues.newBuilder()
                .addAllValues(listSerializedKeys)
                .build();

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setKeys(keys).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Integer.class)));
        assertThat(oResult, is(nExpected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithNoKeysOrFilterExpectingSingleResult(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        InvocableMap.EntryAggregator<String, Person, Integer> aggregator = new Count<>();

        int nExpected = cache.aggregate(aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Integer.class)));
        assertThat(oResult, is(nExpected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithFilterExpectingMapResult(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        ValueExtractor<Person, String> extractor = Extractors.extract("getFirstName()");

        InvocableMap.EntryAggregator<String, Person, Map<String, String>> aggregator =
                new ReducerAggregator<>(extractor);

        Filter<Person>      filter      = Filters.equal("age", 25);
        Map<String, String> mapExpected = cache.aggregate(filter, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setFilter(BinaryHelper.toByteString(filter, serializer)).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Map.class)));
        assertThat(oResult, is(mapExpected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallAggregateWithKeysExpectingMapResult(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        ValueExtractor<Person, String> extractor = Extractors.extract("getFirstName()");

        InvocableMap.EntryAggregator<String, Person, Map<String, String>> aggregator =
                new ReducerAggregator<>(extractor);

        List<String>        listKeys           = Arrays.asList(person1.getLastName(), person2.getLastName());
        List<ByteString>    listSerializedKeys = listKeys.stream()
                .map(k -> BinaryHelper.toByteString(k, serializer))
                .collect(Collectors.toList());
        Map<String, String> nExpected          = cache.aggregate(listKeys, aggregator);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        CollectionOfBytesValues keys = CollectionOfBytesValues.newBuilder()
                .addAllValues(listSerializedKeys)
                .build();

        ExecuteRequest execute = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setKeys(keys).build())
                .setAgent(BinaryHelper.toByteString(aggregator, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Aggregate, execute);

        assertThat(list.size(), is(1));
        NamedCacheResponse response   = list.get(0);
        BytesValue         bytesValue = response.getMessage().unpack(BytesValue.class);
        Object             oResult    = BinaryHelper.fromBytesValue(bytesValue, serializer);
        assertThat(oResult, is(instanceOf(Map.class)));
        assertThat(oResult, is(nExpected));
        }

    // ----- Clear ----------------------------------------------------------

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldClearEmptyCache(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String     sCacheName = ensureUniqueName("test-cache");
        NamedCache cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Clear, Empty.getDefaultInstance());

        assertThat(cache.isEmpty(), is(true));
        }

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldClearPopulatedCache(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 10);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Clear, Empty.getDefaultInstance());

        assertThat(cache.isEmpty(), is(true));
        }

    // ----- Contains Entry -------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldContainEntryWhenMappingPresent(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString        key         = toByteString("key-1", serializer);
        ByteString        value       = toByteString("value-1", serializer);
        BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsEntry, keyAndValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldNotContainEntryWhenMappingHasDifferentValue(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString        key         = toByteString("key-1", serializer);
        ByteString        value       = toByteString("not-value-1", serializer);
        BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsEntry, keyAndValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(false));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldNotContainEntryWhenMappingNotPresent(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString        key         = toByteString("key-100", serializer);
        ByteString        value       = toByteString("value-100", serializer);
        BinaryKeyAndValue keyAndValue = BinaryKeyAndValue.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsEntry, keyAndValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(false));
        }

    // ----- Contains Key ---------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnTrueForContainsKeyWithExistingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString  key   = toByteString("key-2", serializer);
        BytesValue binKey = BytesValue.newBuilder().setValue(key).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsKey, binKey);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(true));
        }


    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnFalseForContainsKeyWithNonExistentMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key    = toByteString("bad-key", serializer);
        BytesValue binKey = BytesValue.newBuilder().setValue(key).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsKey, binKey);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(false));
        }

    // ----- Contains Value -------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldContainValueWhenValuePresent(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString  value   = toByteString("value-2", serializer);
        BytesValue binValue = BytesValue.newBuilder().setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsValue, binValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldContainValueWhenValuePresentMultipleTimes(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.put("key-1", "value-1");
        cache.put("key-2", "value-2");
        cache.put("key-11", "value-1");
        cache.put("key-22", "value-2");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString value    = toByteString("value-2", serializer);
        BytesValue binValue = BytesValue.newBuilder().setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsValue, binValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldNotContainValueWhenMappingNotPresent(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString value   = toByteString("value-100", serializer);
        BytesValue binValue = BytesValue.newBuilder().setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ContainsValue, binValue);

        BoolValue boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(false));
        }

    // ----- Destroy --------------------------------------------------------

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldDestroyCache(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String     sCacheName = ensureUniqueName("test-cache");
        NamedCache cache      = ensureEmptyCache(sScope, sCacheName);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        int count = observer.valueCount();
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Destroy, Empty.getDefaultInstance());

        Optional<NamedCacheResponse> destroyedEvent = observer.values()
                .stream()
                .skip(count)
                .filter(ProxyResponse::hasMessage)
                .map(m ->
                    {
                    try
                        {
                        return m.getMessage().unpack(NamedCacheResponse.class);
                        }
                    catch (InvalidProtocolBufferException e)
                        {
                        throw new RuntimeException(e);
                        }
                    })
                .filter(m -> m.getCacheId() == cacheId)
                .filter(m -> m.getType() == ResponseType.Destroyed)
                .findFirst();

        Eventually.assertDeferred(cache::isDestroyed, is(true));
        assertThat(destroyedEvent.isPresent(), is(true));
        }

    // ----- entrySet(Filter) -----------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallEntrySetWithFilterWhenSomeEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>                 filter   = new EqualsFilter<>(new UniversalExtractor<>("age"), 25);
        Set<Map.Entry<String, Person>> expected = cache.entrySet(filter);

        ByteString   filterBytes  = BinaryHelper.toByteString(filter, serializer);
        QueryRequest queryRequest = QueryRequest.newBuilder().setFilter(filterBytes).build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        observer.assertComplete()
                .assertNoErrors();

        Map<String, Person> oResult = toMap(list, serializer);
        assertThat(oResult.entrySet(), is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallEntrySetWithFilterWhenAllEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>                 filter   = Filters.always();
        Set<Map.Entry<String, Person>> expected = cache.entrySet(filter);

        ByteString   filterBytes  = BinaryHelper.toByteString(filter, serializer);
        QueryRequest queryRequest = QueryRequest.newBuilder().setFilter(filterBytes).build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        observer.assertComplete()
                .assertNoErrors();

        Map<String, Person> oResult = toMap(list, serializer);
        assertThat(oResult.entrySet(), is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallEntrySetWithFilterWhenNoEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>                 filter   = new EqualsFilter<>(new UniversalExtractor<>("age"), 100);
        Set<Map.Entry<String, Person>> expected = cache.entrySet(filter);

        ByteString   filterBytes  = BinaryHelper.toByteString(filter, serializer);
        QueryRequest queryRequest = QueryRequest.newBuilder().setFilter(filterBytes).build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        observer.assertComplete()
                .assertNoErrors();

        Map<String, Person> oResult = toMap(list, serializer);
        assertThat(oResult.entrySet(), is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallEntrySetWithFilterAndComparatorWhenSomeEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter     = Filters.greater(Extractors.identity(), 50);
        Comparator<Integer> comparator = (Comparator<Integer>) IdentityExtractor.INSTANCE().fromKey();

        Set<Map.Entry<String, Integer>>  expected     = cache.entrySet(filter, comparator);
        List<Map.Entry<String, Integer>> expectedList = new ArrayList<>(expected);
        expectedList.sort(Map.Entry.comparingByKey());

        ByteString   filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString   comparatorBytes = BinaryHelper.toByteString(comparator, serializer);
        QueryRequest queryRequest    = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        List<Map.Entry<String, Integer>> listResult = toListOfEntries(list, serializer);
        listResult.sort(Map.Entry.comparingByKey());
        assertThat(listResult.size(), is(expectedList.size()));
        assertThat(listResult, is(expectedList));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallEntrySetWithFilterAndComparatorWhenAllEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter     = Filters.always();
        Comparator<Integer> comparator = IdentityExtractor.INSTANCE();

        Set<Map.Entry<String, Integer>>  expected     = cache.entrySet(filter, comparator);
        List<Map.Entry<String, Integer>> expectedList = new ArrayList<>(expected);
        expectedList.sort(Map.Entry.comparingByKey());

        ByteString   filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString   comparatorBytes = BinaryHelper.toByteString(comparator, serializer);
        QueryRequest queryRequest    = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        List<Map.Entry<String, Integer>> listResult = toListOfEntries(list, serializer);
        listResult.sort(Map.Entry.comparingByKey());
        assertThat(listResult.size(), is(expectedList.size()));
        assertThat(listResult, is(expectedList));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallEntrySetWithFilterAndComparatorWhenNoEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter     = Filters.greater(Extractors.identity(), 500);
        Comparator<Integer> comparator = IdentityExtractor.INSTANCE();

        Set<Map.Entry<String, Integer>>  expected     = cache.entrySet(filter, comparator);
        List<Map.Entry<String, Integer>> expectedList = new ArrayList<>(expected);

        ByteString   filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString   comparatorBytes = BinaryHelper.toByteString(comparator, serializer);
        QueryRequest queryRequest    = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryEntries, queryRequest);

        List<Map.Entry<String, Integer>> listResult = toListOfEntries(list, serializer);
        assertThat(listResult, is(expectedList));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPreserveComparatorOrderForSignedAndDuplicateValues(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                       sCacheName = ensureUniqueName("sorted-signed-values");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        int[] anValue = {-69, 75, -1, 3, 2048, 999, 128, -57, 3};
        for (int i = 0; i < anValue.length; i++)
            {
            cache.put("key-" + i, anValue[i]);
            }

        Filter<Integer>     filter     = Filters.greater(Extractors.identity(), -1000);
        Comparator<Integer> comparator = new ExtractorComparator<>(IdentityExtractor.INSTANCE());
        List<Integer>       expected   = Arrays.asList(-69, -57, -1, 3, 3, 75, 128, 999, 2048);
        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(BinaryHelper.toByteString(filter, serializer))
                .setComparator(BinaryHelper.toByteString(comparator, serializer))
                .build();

        List<NamedCacheResponse> entries = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryEntries, request);
        List<Integer> entryValues = this.<String, Integer>toListOfEntries(entries, serializer).stream()
                .map(Map.Entry::getValue).collect(Collectors.toList());
        assertThat(entryValues, is(expected));

        List<NamedCacheResponse> values = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryValues, request);
        List<Integer> actual = values.stream()
                .map(response -> unpack(response.getMessage(), BytesValue.class))
                .map(value -> (Integer) BinaryHelper.fromBytesValue(value, serializer))
                .collect(Collectors.toList());
        assertThat(actual, is(expected));

        LimitFilter<Integer> pageFilter = new LimitFilter<>(filter, 3);
        QueryRequest pageRequest = QueryRequest.newBuilder()
                .setFilter(BinaryHelper.toByteString(pageFilter, serializer))
                .setComparator(BinaryHelper.toByteString(comparator, serializer))
                .build();
        List<NamedCacheResponse> pageEntries = querySorted(serializer, sScope, sCacheName,
                NamedCacheRequestType.QueryEntries, pageRequest);
        List<Integer> page = this.<String, Integer>toListOfEntries(pageEntries, serializer).stream()
                .map(Map.Entry::getValue).collect(Collectors.toList());
        assertThat(page, is(expected.subList(0, 3)));

        List<NamedCacheResponse> pageValues = querySorted(serializer, sScope, sCacheName,
                NamedCacheRequestType.QueryValues, pageRequest);
        List<Integer> pageValueList = pageValues.stream()
                .map(response -> unpack(response.getMessage(), BytesValue.class))
                .map(value -> (Integer) BinaryHelper.fromBytesValue(value, serializer))
                .collect(Collectors.toList());
        assertThat(pageValueList, is(expected.subList(0, 3)));

        pageFilter.setPage(1);
        QueryRequest nextPageRequest = QueryRequest.newBuilder()
                .setFilter(BinaryHelper.toByteString(pageFilter, serializer))
                .setComparator(BinaryHelper.toByteString(comparator, serializer))
                .build();
        List<NamedCacheResponse> nextPageEntries = querySorted(serializer, sScope, sCacheName,
                NamedCacheRequestType.QueryEntries, nextPageRequest);
        List<Integer> nextPage = this.<String, Integer>toListOfEntries(nextPageEntries, serializer).stream()
                .map(Map.Entry::getValue).collect(Collectors.toList());
        assertThat(nextPage, is(expected.subList(3, 6)));

        List<NamedCacheResponse> nextPageValues = querySorted(serializer, sScope, sCacheName,
                NamedCacheRequestType.QueryValues, nextPageRequest);
        List<Integer> nextPageValueList = nextPageValues.stream()
                .map(response -> unpack(response.getMessage(), BytesValue.class))
                .map(value -> (Integer) BinaryHelper.fromBytesValue(value, serializer))
                .collect(Collectors.toList());
        assertThat(nextPageValueList, is(expected.subList(3, 6)));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPageLimitedEntries(String serializerName, Serializer serializer, String sScope)
            throws Exception
        {
        assertLimitedQueryPages(serializerName, serializer, sScope, "entries", false, false);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPageLimitedKeys(String serializerName, Serializer serializer, String sScope)
            throws Exception
        {
        assertLimitedQueryPages(serializerName, serializer, sScope, "keys", false, false);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPageLimitedValues(String serializerName, Serializer serializer, String sScope)
            throws Exception
        {
        assertLimitedQueryPages(serializerName, serializer, sScope, "values", false, false);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPageSortedLimitedQueries(String serializerName, Serializer serializer, String sScope)
            throws Exception
        {
        for (boolean fFilterComparator : new boolean[] {false, true})
            {
            assertLimitedQueryPages(serializerName, serializer, sScope, "entries", true, fFilterComparator);
            assertLimitedQueryPages(serializerName, serializer, sScope, "values", true, fFilterComparator);
            }
        }

    private void assertLimitedQueryPages(String serializerName, Serializer serializer, String sScope,
                                         String sQuery, boolean fSorted, boolean fFilterComparator)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("limit-pages-" + sQuery);
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        int[]                       anValue    = {0, 10, 1, 2, 2, 20, 2, 3, 4};
        for (int i = 0; i < anValue.length; i++)
            {
            cache.put(Integer.toString(i), anValue[i]);
            }

        List<Integer>       expected   = Arrays.asList(1, 2, 2, 2, 3, 4, 10, 20);
        Set<String>         keys       = new LinkedHashSet<>();
        List<Integer>       values     = new ArrayList<>();
        Comparator<Integer> comparator = new SafeComparator<>();
        ByteString comparatorBytes = fSorted ? BinaryHelper.toByteString(comparator, serializer) : ByteString.EMPTY;
        for (int nPage = 0; nPage < 5; nPage++)
            {
            // each RPC carries a fresh filter; no server-side paging state is shared
            LimitFilter<Integer> filter = new LimitFilter<>(Filters.greater(Extractors.identity(), 0), 2);
            filter.setPage(nPage);
            if (fFilterComparator)
                {
                filter.setComparator(comparator);
                }
            ByteString    filterBytes = BinaryHelper.toByteString(filter, serializer);
            List<Integer> pageValues  = new ArrayList<>();
            int           cExpected   = nPage == 4 ? 0 : 2;
            TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
            StreamObserver<ProxyRequest> channel = openChannel(observer);
            init(channel, observer, serializer, sScope);
            int cacheId = ensureCache(channel, observer, sCacheName);
            QueryRequest request = QueryRequest.newBuilder().setFilter(filterBytes)
                    .setComparator(comparatorBytes).build();
            NamedCacheRequestType type = "entries".equals(sQuery) ? NamedCacheRequestType.QueryEntries
                    : "keys".equals(sQuery) ? NamedCacheRequestType.QueryKeys : NamedCacheRequestType.QueryValues;
            List<NamedCacheResponse> results = sendStreamCacheRequest(channel, observer, cacheId, type, request);
            channel.onCompleted();
            assertThat(results.size(), is(cExpected));
            if ("entries".equals(sQuery))
                {
                for (Map.Entry<String, Integer> entry : this.<String, Integer>toListOfEntries(results, serializer))
                    {
                    assertThat(keys.add(entry.getKey()), is(true));
                    assertThat(entry.getValue(), is(cache.get(entry.getKey())));
                    pageValues.add(entry.getValue());
                    }
                }
            else
                {
                for (NamedCacheResponse response : results)
                    {
                    BytesValue result = unpack(response.getMessage(), BytesValue.class);
                    if ("keys".equals(sQuery))
                        {
                        assertThat(keys.add(BinaryHelper.fromBytesValue(result, serializer)), is(true));
                        }
                    else
                        {
                        pageValues.add(BinaryHelper.fromBytesValue(result, serializer));
                        }
                    }
                }
            if (!"keys".equals(sQuery))
                {
                assertThat(pageValues.size(), is(cExpected));
                if (fSorted)
                    {
                    assertThat(pageValues, is(expected.subList(nPage * 2, nPage * 2 + cExpected)));
                    }
                values.addAll(pageValues);
                }
            }

        if (!"values".equals(sQuery))
            {
            assertThat(keys, containsInAnyOrder("1", "2", "3", "4", "5", "6", "7", "8"));
            }
        if (!"keys".equals(sQuery))
            {
            Collections.sort(values);
            assertThat(values, is(expected));
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPreserveSerializedNullValuesWhenSorting(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("sorted-null-values");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("three", 3);
        cache.put("null", null);
        cache.put("minus-one", -1);

        Filter<Integer>     filter     = Filters.always();
        Comparator<Integer> comparator = new ExtractorComparator<>(IdentityExtractor.INSTANCE());
        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(BinaryHelper.toByteString(filter, serializer))
                .setComparator(BinaryHelper.toByteString(comparator, serializer))
                .build();
        ByteString nullBytes = BinaryHelper.toByteString(null, serializer);
        List<ByteString> expected = Arrays.asList(nullBytes,
                BinaryHelper.toByteString(-1, serializer), BinaryHelper.toByteString(3, serializer));

        List<NamedCacheResponse> entries = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryEntries, request);
        List<ByteString> encodedEntries = entries.stream()
                .map(response -> unpack(response.getMessage(), BinaryKeyAndValue.class))
                .map(BinaryKeyAndValue::getValue).collect(Collectors.toList());
        assertThat(encodedEntries, is(expected));

        List<NamedCacheResponse> values = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryValues, request);
        List<ByteString> encodedValues = values.stream()
                .map(response -> unpack(response.getMessage(), BytesValue.class))
                .map(BytesValue::getValue).collect(Collectors.toList());
        assertThat(encodedValues, is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPreserveExtractorComparatorOrderForEntriesAndValues(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("sorted-people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        int[] anAge = {75, 44, 67, 52, 48, 80, 99, 61, 52};
        for (int i = 0; i < anAge.length; i++)
            {
            cache.put("person-" + i, new Person("Person", "" + i, anAge[i], "unknown"));
            }

        Filter<Person>     filter    = Filters.greater(new UniversalExtractor<>("age"), 41);
        Comparator<Person> ascending = new SafeComparator<>(new UniversalExtractor<>("age"));
        assertPersonOrder(serializer, sScope, sCacheName, filter, ascending,
                Arrays.asList(44, 48, 52, 52, 61, 67, 75, 80, 99));
        assertPersonOrder(serializer, sScope, sCacheName, filter, new InverseComparator<>(ascending),
                Arrays.asList(99, 80, 75, 67, 61, 52, 52, 48, 44));
        }

    private void assertPersonOrder(Serializer serializer, String sScope, String sCacheName,
                                   Filter<Person> filter, Comparator<Person> comparator,
                                   List<Integer> expectedAges) throws Exception
        {
        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(BinaryHelper.toByteString(filter, serializer))
                .setComparator(BinaryHelper.toByteString(comparator, serializer))
                .build();
        List<NamedCacheResponse> entries = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryEntries, request);
        List<Integer> entryAges = this.<String, Person>toListOfEntries(entries, serializer).stream()
                .map(Map.Entry::getValue).map(Person::getAge).collect(Collectors.toList());
        assertThat(entryAges, is(expectedAges));

        List<NamedCacheResponse> values = querySorted(serializer, sScope, sCacheName, NamedCacheRequestType.QueryValues, request);
        List<Integer> valueAges = values.stream()
                .map(response -> unpack(response.getMessage(), BytesValue.class))
                .map(value -> (Person) BinaryHelper.fromBytesValue(value, serializer))
                .map(Person::getAge).collect(Collectors.toList());
        assertThat(valueAges, is(expectedAges));
        }

    private List<NamedCacheResponse> querySorted(Serializer serializer, String sScope, String sCacheName,
                                                 NamedCacheRequestType type, QueryRequest request) throws Exception
        {
        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest> channel = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);
        return sendStreamCacheRequest(channel, observer, cacheId, type, request);
        }

    // ----- Events ---------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReceiveTruncateEvent(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-events");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("foo", "bar");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);
        int count = observer.valueCount();

        cache.truncate();

        Optional<NamedCacheResponse> truncatedEvent = observer.values()
                .stream()
                .skip(count)
                .filter(ProxyResponse::hasMessage)
                .map(m ->
                    {
                    try
                        {
                        return m.getMessage().unpack(NamedCacheResponse.class);
                        }
                    catch (InvalidProtocolBufferException e)
                        {
                        throw new RuntimeException(e);
                        }
                    })
                .filter(m -> m.getCacheId() == cacheId)
                .filter(m -> m.getType() == ResponseType.Truncated)
                .findFirst();

        assertThat(cache.size(), is(0));
        assertThat(truncatedEvent.isPresent(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToAllEvents(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, String> listener   = new CollectingMapListener<>();
        MapEventFilter<String, String>        filter     = new MapEventFilter<>(MapEventFilter.E_ALL, Filters.always());
        NamedCache<String, String>            cache      = ensureEmptyCache(sScope, sCacheName);

        cache.clear();
        cache.addMapListener(listener, filter, false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            // subscribe to all events
            ByteString         filterBytes = BinaryHelper.toByteString(filter, serializer);
            long               nFilterId   = 19L;
            MapListenerRequest request     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterId)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytes).build())
                    .build();

            sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            CollectingMapListener<String, String> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            // update the cache to generate events
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i);
                }
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i + "-updated");
                }
            for (int i = 0; i < 10; i++)
                {
                cache.remove("key-" + i);
                }

            // wait for the events
            Eventually.assertDeferred(listener::count, is(30));
            Eventually.assertDeferred(listenerActual::count, is(30));
            List<MapEvent<String, String>> expectedEvents = listener.safeValues();
            List<MapEvent<String, String>> actualEvents   = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listener, filter);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToSingleEventForSingleKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                                            sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, String> listener   = new CollectingMapListener<>();
        NamedCache<String, String>                                        cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.addMapListener(listener, "key-2", false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            // subscribe to events for key-2
            ByteString         keyBytes = BinaryHelper.toByteString("key-2", serializer);
            MapListenerRequest request     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                    .build();

            sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            CollectingMapListener<String, String> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            // update the cache to generate events
            cache.put("key-2", "value-2");

            // wait for the events
            Eventually.assertDeferred(listener::count, is(1));
            Eventually.assertDeferred(listenerActual::count, is(1));
            List<MapEvent<String, String>> expectedEvents = listener.safeValues();
            List<MapEvent<String, String>> actualEvents   = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listener, "key-2");
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToAllEventsForSingleKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                                            sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, String> listener   = new CollectingMapListener<>();
        NamedCache<String, String>                                        cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.addMapListener(listener, "key-2", false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            // subscribe to events for key-2
            ByteString         keyBytes = BinaryHelper.toByteString("key-2", serializer);
            MapListenerRequest request  = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                    .build();

            sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            CollectingMapListener<String, String> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            // update the cache to generate events
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i);
                }
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i + "-updated");
                }
            for (int i = 0; i < 10; i++)
                {
                cache.remove("key-" + i);
                }

            // wait for the events
            Eventually.assertDeferred(listener::count, is(3));
            Eventually.assertDeferred(listenerActual::count, is(3));
            List<MapEvent<String, String>> expectedEvents = listener.safeValues();
            List<MapEvent<String, String>> actualEvents   = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listener, "key-2");
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddPrimingListenerForNonExistentKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-events");
        String                     key        = "key-2";
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        // subscribe to events for key-2
        ByteString         keyBytes = BinaryHelper.toByteString(key, serializer);
        MapListenerRequest request  = MapListenerRequest.newBuilder()
                .setSubscribe(true)
                .setPriming(true)
                .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                .build();

        CollectingMapListener<String, String> listenerActual
                = new CollectingMapListener<>();

        observer.addListener(cache, listenerActual, serializer);

        sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

        Eventually.assertDeferred(listenerActual::count, is(1));

        MapEvent<String, String> event = listenerActual.safeValues().get(0);
        assertThat(event, is(instanceOf(CacheEvent.class)));
        CacheEvent<?, ?> cacheEvent = (CacheEvent<?, ?>) event;

        assertThat(cacheEvent.getKey(), is(key));
        assertThat(cacheEvent.isPriming(), is(true));
        assertThat(cacheEvent.isSynthetic(), is(true));
        assertThat(cacheEvent.getOldValue(), is(nullValue()));
        assertThat(cacheEvent.getNewValue(), is(nullValue()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddPrimingListenerForExistingKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-events");
        String                     key        = "key-2";
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put(key, "value-2");

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        // subscribe to events for key-2
        ByteString         keyBytes = BinaryHelper.toByteString(key, serializer);
        MapListenerRequest request  = MapListenerRequest.newBuilder()
                .setSubscribe(true)
                .setPriming(true)
                .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                .build();

        CollectingMapListener<String, String> listenerActual
                = new CollectingMapListener<>();

        observer.addListener(cache, listenerActual, serializer);

        sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

        Eventually.assertDeferred(listenerActual::count, is(1));

        MapEvent<String, String> event = listenerActual.safeValues().get(0);
        assertThat(event, is(instanceOf(CacheEvent.class)));
        CacheEvent<?, ?> cacheEvent = (CacheEvent<?, ?>) event;

        assertThat(cacheEvent.getKey(), is(key));
        assertThat(cacheEvent.isPriming(), is(true));
        assertThat(cacheEvent.isSynthetic(), is(true));
        assertThat(cacheEvent.getOldValue(), is(nullValue()));
        assertThat(cacheEvent.getNewValue(), is("value-2"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddMapTrigger(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-events");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        String     sKey         = "iron-man";
        ByteString triggerBytes = BinaryHelper.toByteString(new PersonMapTrigger(), serializer);

        MapListenerRequest requestAdd = MapListenerRequest.newBuilder()
                .setSubscribe(true)
                .setTrigger(triggerBytes)
                .build();

        CollectingMapListener<String, Person> listenerActual
                = new CollectingMapListener<>();

        observer.addListener(cache, listenerActual, serializer);

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestAdd);

        // with the trigger added the person's last name should be converted to upper case
        Person person = new Person("Tony", "Stark", 53, "male");
        cache.put(sKey, person);
        Person cached = cache.get(sKey);
        assertThat(cached.getLastName(), is(person.getLastName().toUpperCase()));

        // Now remove the trigger
        MapListenerRequest requestRemove = MapListenerRequest.newBuilder()
                .setSubscribe(false)
                .setTrigger(triggerBytes)
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestRemove);

        // with the trigger removed the person's last name should be unchanged
        cache.put(sKey, person);
        cached = cache.get(sKey);
        assertThat(cached.getLastName(), is(person.getLastName()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToEventsForMultipleKeys(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                                            sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, String> listener   = new CollectingMapListener<>();
        NamedCache<String, String>                                        cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.addMapListener(listener, "key-2", false);
        cache.addMapListener(listener, "key-4", false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);


        try
            {
            // subscribe to events for key-2
            ByteString         keyBytes = BinaryHelper.toByteString("key-2", serializer);
            MapListenerRequest request  = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                    .build();

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            // subscribe to events for key-4
            keyBytes = BinaryHelper.toByteString("key-4", serializer);
            request  = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                    .build();

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            CollectingMapListener<String, String> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            // update the cache to generate events
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i);
                }
            for (int i = 0; i < 10; i++)
                {
                cache.put("key-" + i, "value-" + i + "-updated");
                }
            for (int i = 0; i < 10; i++)
                {
                cache.remove("key-" + i);
                }

            // wait for the events
            Eventually.assertDeferred(listenerActual::count, is(6));
            Eventually.assertDeferred(listener::count, is(6));
            List<MapEvent<String, String>> expectedEvents = listener.safeValues();
            List<MapEvent<String, String>> actualEvents   = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listener, "key-2");
            cache.removeMapListener(listener, "key-4");
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToEventsForFilter(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                                             sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, Integer> listener   = new CollectingMapListener<>();
        NamedCache<String, Integer>                                        cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        MapEventFilter<String, Integer> filter      = new MapEventFilter<>(Filters.less(Extractors.identity(), 10));
        ByteString                      filterBytes = BinaryHelper.toByteString(filter, serializer);
        cache.addMapListener(listener, filter, false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            // subscribe to all events
            long               nFilterId = 19L;
            MapListenerRequest request   = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterId)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytes).build())
                    .build();

            CollectingMapListener<String, Integer> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

            // update the cache to generate events
            for (int i = 0; i < 20; i++)
                {
                cache.put("key-" + i, i);
                }
            for (int i = 0; i < 20; i++)
                {
                cache.put("key-" + i, i + 100);
                }
            for (int i = 0; i < 20; i++)
                {
                cache.remove("key-" + i);
                }

            // wait for the events
            Eventually.assertDeferred(listener::count, is(20));
            Eventually.assertDeferred(listenerActual::count, is(20));
            List<MapEvent<String, Integer>> expectedEvents = listener.safeValues();
            List<MapEvent<String, Integer>> actualEvents   = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listener, filter);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToEventsForKeyAndFilter(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                sCacheName = ensureUniqueName("test-events");
        String                                                            key         = "key-2";
        CollectingMapListener<String, Person> listenerOne = new CollectingMapListener<>();
        CollectingMapListener<String, Person> listenerTwo = new CollectingMapListener<>();
        NamedCache<String, Person>                                        cache       = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        MapEventFilter<String, Person> filter      = new MapEventFilter<>(Filters.equal(
                Extractors.extract("getAge()"), 10));
        ByteString                     filterBytes = BinaryHelper.toByteString(filter, serializer);
        ByteString                     keyBytes    = BinaryHelper.toByteString(key, serializer);
        cache.addMapListener(listenerOne, filter, false);
        cache.addMapListener(listenerTwo, key, false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            // subscribe to all events
            long               lFilterIdOne = 19L;
            MapListenerRequest requestOne   = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(lFilterIdOne)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytes).build())
                    .build();

            MapListenerRequest requestTwo   = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setKey(keyBytes).build())
                    .build();

            CollectingMapListener<String, Person> listenerActual
                    = new CollectingMapListener<>();

            observer.addListener(cache, listenerActual, serializer);

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestOne);
            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestTwo);

            // update the cache to generate events
            cache.put("key-1", new Person("first", "last", 10, ""));
            cache.put(key, new Person("first", "last", 20, ""));

            // wait for the events
            listenerOne.awaitCount(1);
            listenerTwo.awaitCount(1);
            Eventually.assertDeferred(listenerActual::count, is(2));

            List<MapEvent<String, Person>> expectedEvents = new ArrayList<>();
            expectedEvents.addAll(listenerOne.safeValues());
            expectedEvents.addAll(listenerTwo.safeValues());
            List<MapEvent<String, Person>> actualEvents = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listenerOne, filter);
            cache.removeMapListener(listenerTwo, key);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToEventsForMultipleFilters(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                sCacheName  = ensureUniqueName("test-events");
        CollectingMapListener<String, Person> listenerOne = new CollectingMapListener<>();
        CollectingMapListener<String, Person> listenerTwo = new CollectingMapListener<>();
        NamedCache<String, Person>            cache       = ensureEmptyCache(sScope, sCacheName);
        MapEventFilter<String, Person>        filterOne   = new MapEventFilter<>(Filters.equal(Extractors.extract("getAge()"), 10));
        MapEventFilter<String, Person>        filterTwo   = new MapEventFilter<>(Filters.equal(Extractors.extract("getAge()"), 20));

        cache.clear();
        cache.addMapListener(listenerOne, filterOne, false);
        cache.addMapListener(listenerTwo, filterTwo, false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            long               nFilterIdOne   = 19L;
            ByteString         filterBytesOne = BinaryHelper.toByteString(filterOne, serializer);
            MapListenerRequest requestOne     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterIdOne)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytesOne).build())
                    .build();

            long               nFilterIdTwo   = 20L;
            ByteString         filterBytesTwo = BinaryHelper.toByteString(filterTwo, serializer);
            MapListenerRequest requestTwo     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterIdTwo)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytesTwo).build())
                    .build();
            
            CollectingMapListener<String, Person> listenerActual = new CollectingMapListener<>();
            observer.addListener(cache, listenerActual, serializer);

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestOne);
            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestTwo);
            
            // update the cache to generate events
            cache.put("key-1", new Person("first", "last", 10, ""));
            cache.put("key-2", new Person("first", "last", 20, ""));

            // wait for the events
            Eventually.assertDeferred(listenerActual::count, is(2));
            listenerOne.awaitCount(1);
            listenerTwo.awaitCount(1);

            List<MapEventMessage> eventsOne = eventsFrom(observer.safeValues(), nFilterIdOne);
            List<MapEventMessage> eventsTwo = eventsFrom(observer.safeValues(), nFilterIdTwo);
            assertThat(eventsOne.size(), is(1));
            assertThat(eventsTwo.size(), is(1));

            List<MapEvent<String, Person>> expectedEvents = new ArrayList<>();
            expectedEvents.addAll(listenerOne.safeValues());
            expectedEvents.addAll(listenerTwo.safeValues());
            List<MapEvent<String, Person>> actualEvents = listenerActual.safeValues();
            assertThat(actualEvents, cacheEvents(expectedEvents));
            }
        finally
            {
            cache.removeMapListener(listenerOne, filterOne);
            cache.removeMapListener(listenerTwo, filterTwo);
            }
        }


    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldSubscribeToEventsForMultipleOverlappingFilters(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                                sCacheName = ensureUniqueName("test-events");
        CollectingMapListener<String, Person> listenerOne = new CollectingMapListener<>();
        CollectingMapListener<String, Person> listenerTwo = new CollectingMapListener<>();
        NamedCache<String, Person>            cache       = ensureEmptyCache(sScope, sCacheName);
        MapEventFilter<String, Person>        filterOne   = new MapEventFilter<>(AlwaysFilter.INSTANCE());
        MapEventFilter<String, Person>        filterTwo   = new MapEventFilter<>(Filters.equal(Extractors.extract("getAge()"), 20));

        cache.clear();
        cache.addMapListener(listenerOne, filterOne, false);
        cache.addMapListener(listenerTwo, filterTwo, false);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        try
            {
            long               nFilterIdOne   = 19L;
            ByteString         filterBytesOne = BinaryHelper.toByteString(filterOne, serializer);
            MapListenerRequest requestOne     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterIdOne)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytesOne).build())
                    .build();

            long               nFilterIdTwo   = 20L;
            ByteString         filterBytesTwo = BinaryHelper.toByteString(filterTwo, serializer);
            MapListenerRequest requestTwo     = MapListenerRequest.newBuilder()
                    .setSubscribe(true)
                    .setFilterId(nFilterIdTwo)
                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytesTwo).build())
                    .build();

            CollectingMapListener<String, Person> listenerActual = new CollectingMapListener<>();
            observer.addListener(cache, listenerActual, serializer);

            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestOne);
            sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, requestTwo);

            // update the cache to generate events
            cache.put("key-1", new Person("first", "last", 10, ""));
            cache.put("key-2", new Person("first", "last", 20, ""));

            // wait for the events
            Eventually.assertDeferred(listenerActual::count, is(2));
            listenerOne.awaitCount(2);
            listenerTwo.awaitCount(1);

            List<MapEventMessage> eventsOne = eventsFrom(observer.safeValues(), nFilterIdOne);
            List<MapEventMessage> eventsTwo = eventsFrom(observer.safeValues(), nFilterIdTwo);
            assertThat(eventsOne.size(), is(2));
            assertThat(eventsTwo.size(), is(1));
            }
        finally
            {
            cache.removeMapListener(listenerOne, filterOne);
            cache.removeMapListener(listenerTwo, filterTwo);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldAddPrimingListenerWithFilter(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-events");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-4", "value-4");

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);
        // Only InKeySet filters are allowed for a priming listener
        Set<String>            keys        = new LinkedHashSet<>(Arrays.asList("key-2", "key-4"));
        InKeySetFilter<String> filter      = new InKeySetFilter<>(Filters.always(), keys);
        ByteString             filterBytes = BinaryHelper.toByteString(filter, serializer);
        long                   nFilterId   = 19L;
        MapListenerRequest     request     = MapListenerRequest.newBuilder()
                                                    .setSubscribe(true)
                                                    .setFilterId(nFilterId)
                                                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytes).build())
                                                    .setPriming(true)
                                                    .build();

        CollectingMapListener<String, String> listenerActual = new CollectingMapListener<>();
        observer.addListener(cache, listenerActual, serializer);

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

        Eventually.assertDeferred(listenerActual::count, is(2));
        // priming events will be for a key and not have a filter id
        List<MapEventMessage> events = eventsFrom(observer.safeValues());

        assertThat(events.size(), is(2));
        MapEventMessage messageOne = events.stream()
                .filter(e -> Objects.equals("key-2", BinaryHelper.fromByteString(e.getKey(), serializer)))
                .findFirst()
                .orElse(null);

        assertThat(messageOne, is(notNullValue()));
        assertThat(messageOne.getPriming(),   is(true));
        assertThat(messageOne.getSynthetic(), is(true));
        assertThat(BinaryHelper.fromByteString(messageOne.getOldValue(), serializer),  is(nullValue()));
        assertThat(BinaryHelper.fromByteString(messageOne.getNewValue(), serializer),  is(nullValue()));

        MapEventMessage messageTwo = events.stream()
                .filter(e -> Objects.equals("key-4", BinaryHelper.fromByteString(e.getKey(), serializer)))
                .findFirst()
                .orElse(null);

        assertThat(messageTwo, is(notNullValue()));
        assertThat(messageTwo.getPriming(),   is(true));
        assertThat(messageTwo.getSynthetic(), is(true));
        assertThat(BinaryHelper.fromByteString(messageTwo.getOldValue(), serializer),  is(nullValue()));
        assertThat(messageTwo.getNewValue(),  is(BinaryHelper.toByteString("value-4", serializer)));

        // insert a value for key-2 should receive another event
        cache.put("key-2", "value-2");
        Eventually.assertDeferred(listenerActual::count, is(3));
        events = eventsFrom(observer.safeValues());
        assertThat(events.size(), is(3));

        // remove the listener
        request = MapListenerRequest.newBuilder()
                                    .setSubscribe(false)
                                    .setFilterId(nFilterId)
                                    .setKeyOrFilter(KeyOrFilter.newBuilder().setFilter(filterBytes).build())
                                    .setPriming(true)
                                    .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.MapListener, request);

        // insert a value for key-2 should not receive another event
        cache.put("key-2", "value-2.2");
        cache.put("key-4", "value-4.2");
        Eventually.assertDeferred(listenerActual::count, is(3));
        events = eventsFrom(observer.safeValues());
        assertThat(events.size(), is(3));
        }

    // ----- Get ------------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetExistingKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);

        cache.clear();
        cache.put("key-1", "value-1");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Binary     binary  = ExternalizableHelper.toBinary("key-1", serializer);
        ByteString key     = BinaryHelper.toByteString(binary);
        BytesValue request = BytesValue.newBuilder().setValue(key).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Get, request);
        OptionalValue      value    = response.getMessage().unpack(OptionalValue.class);
        assertThat(value, is(notNullValue()));
        assertThat(value.getPresent(), is(true));
        assertThat(fromByteString(value.getValue(), serializer, String.class), is("value-1"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetExistingKeyMappedToNull(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", null);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Binary     binary  = ExternalizableHelper.toBinary("key-1", serializer);
        ByteString key     = BinaryHelper.toByteString(binary);
        BytesValue request = BytesValue.newBuilder().setValue(key).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Get, request);
        OptionalValue      value    = response.getMessage().unpack(OptionalValue.class);
        assertThat(value, is(notNullValue()));
        assertThat(value.getPresent(), is(true));
        assertThat(fromByteString(value.getValue(), serializer, String.class), is(nullValue()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetNonExistentKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<Binary, Binary> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Binary     binary  = ExternalizableHelper.toBinary("key-1", serializer);
        ByteString key     = BinaryHelper.toByteString(binary);
        BytesValue request = BytesValue.newBuilder().setValue(key).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Get, request);
        OptionalValue      value    = response.getMessage().unpack(OptionalValue.class);
        assertThat(value, is(notNullValue()));
        assertThat(value.getPresent(), is(false));
        assertThat(fromByteString(value.toByteString(), serializer, String.class), is(nullValue()));
        }

    // ----- GetAll ---------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetAllForEmptyKeyCollection(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        assertGetAll(cache, serializer, sScope, Collections.emptyList());
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetAllWhenNoKeysMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 4);

        Collection<String> colKeys = Arrays.asList("key-5", "key-6");

        assertGetAll(cache, serializer, sScope, colKeys);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetAllWhenAllKeysMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 4);

        Collection<String> colKeys = Arrays.asList("key-2", "key-4");

        assertGetAll(cache, serializer, sScope, colKeys);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldGetAllWhenAllSomeKeysMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 4);

        Collection<String> colKeys = Arrays.asList("key-0", "key-2", "key-4", "key-5");

        assertGetAll(cache, serializer, sScope, colKeys);
        }

    void assertGetAll(NamedCache<String, String> cache, Serializer serializer, String sScope, Collection<String> keys)
            throws Exception
        {
        Map<String, String> mapExpected = cache.getAll(keys);

        Collection<ByteString> serializedKeys = keys.stream()
                .map(s -> toByteString(s, serializer))
                .collect(Collectors.toList());

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, cache.getCacheName());

        CollectionOfBytesValues request = CollectionOfBytesValues.newBuilder()
                .addAllValues(serializedKeys)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.GetAll, request);

        Map<String, String> mapResult = new HashMap<>();
        for (NamedCacheResponse response : list)
            {
            BinaryKeyAndValue keyAndValue = response.getMessage().unpack(BinaryKeyAndValue.class);
            String            sKey   = fromByteString(keyAndValue.getKey(), serializer, String.class);
            String            sValue = fromByteString(keyAndValue.getValue(), serializer, String.class);
            mapResult.put(sKey, sValue);
            }
        assertThat(mapResult, is(mapExpected));
        }

    // ----- Invoke ---------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvoke(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        String                     sKey       = "bb";
        Person                     person     = new Person("bob", "builder", 25, "male");
        cache.put(sKey, person);

        ValueExtractor<Person, String>                      extractor = new UniversalExtractor<>("lastName");
        InvocableMap.EntryProcessor<String, Person, String> processor = new ExtractorProcessor<>(extractor);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, cache.getCacheName());

        ByteString keyBytes = BinaryHelper.toByteString(sKey, serializer);
        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setAgent(BinaryHelper.toByteString(processor, serializer))
                .setKeys(KeysOrFilter.newBuilder()
                        .setKey(keyBytes)
                        .build())
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request);

        BinaryKeyAndValue keyAndValue = response.getMessage().unpack(BinaryKeyAndValue.class);
        assertThat(keyAndValue.getKey(), is(keyBytes));
        assertThat(keyAndValue.getValue(), is(notNullValue()));
        assertThat(BinaryHelper.fromByteString(keyAndValue.getValue(), serializer), is(person.getLastName()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvokeWithMissingEntryProcessor(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, cache.getCacheName());

        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder().setKey(BinaryHelper.toByteString("foo", serializer)).build())
                .build();

        assertThrows(RequestIncompleteException.class,
                () -> sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request));
        }

    // ----- InvokeAll ------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvokeAllWithFilter(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 35, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        ValueExtractor<Person, String>                      extractor = new UniversalExtractor<>("firstName");
        InvocableMap.EntryProcessor<String, Person, String> processor = new ExtractorProcessor<>(extractor);
        Filter<Person>                                      filter    = Filters.equal("age", 25);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setAgent(BinaryHelper.toByteString(processor, serializer))
                .setKeys(KeysOrFilter.newBuilder()
                        .setFilter(BinaryHelper.toByteString(filter, serializer))
                        .build())
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request);
        assertThat(list.size(), is(2));

        Map<String, String> map = list.stream()
                .map(r -> unpack(r.getMessage(), BinaryKeyAndValue.class))
                .collect(Collectors.toMap(keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getKey(), serializer),
                                          keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getValue(), serializer)));

        assertThat(map, hasEntry(person1.getLastName(), person1.getFirstName()));
        assertThat(map, hasEntry(person2.getLastName(), person2.getFirstName()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvokeAllWithNoFilterOrKeys(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 25, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        ValueExtractor<Person, String>                      extractor = new UniversalExtractor<>("firstName");
        InvocableMap.EntryProcessor<String, Person, String> processor = new ExtractorProcessor<>(extractor);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setAgent(BinaryHelper.toByteString(processor, serializer))
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request);
        assertThat(list.size(), is(3));

        Map<String, String> map = list.stream()
                .map(r -> unpack(r.getMessage(), BinaryKeyAndValue.class))
                .collect(Collectors.toMap(keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getKey(), serializer),
                                          keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getValue(), serializer)));

        assertThat(map, hasEntry(person1.getLastName(), person1.getFirstName()));
        assertThat(map, hasEntry(person2.getLastName(), person2.getFirstName()));
        assertThat(map, hasEntry(person3.getLastName(), person3.getFirstName()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvokeAllWithKeys(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 25, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        ValueExtractor<Person, String>                      extractor = new UniversalExtractor<>("firstName");
        InvocableMap.EntryProcessor<String, Person, String> processor = new ExtractorProcessor<>(extractor);

        List<ByteString> listKeys = Arrays.asList(BinaryHelper.toByteString(person1.getLastName(), serializer),
                                                  BinaryHelper.toByteString(person2.getLastName(), serializer));

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setAgent(BinaryHelper.toByteString(processor, serializer))
                .setKeys(KeysOrFilter.newBuilder()
                        .setKeys(CollectionOfBytesValues.newBuilder().addAllValues(listKeys).build())
                        .build())
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request);

        Map<String, String> map = list.stream()
                .map(r -> unpack(r.getMessage(), BinaryKeyAndValue.class))
                .collect(Collectors.toMap(keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getKey(), serializer),
                                          keyAndValue -> BinaryHelper.fromByteString(keyAndValue.getValue(), serializer)));

        assertThat(map, hasEntry(person1.getLastName(), person1.getFirstName()));
        assertThat(map, hasEntry(person2.getLastName(), person2.getFirstName()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallInvokeAllWithMissingProcessor(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String sCacheName = ensureUniqueName("people");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ExecuteRequest request = ExecuteRequest.newBuilder()
                .setKeys(KeysOrFilter.newBuilder()
                        .setFilter(BinaryHelper.toByteString(AlwaysFilter.INSTANCE, serializer))
                        .build())
                .build();

        assertThrows(RequestIncompleteException.class,
                () -> sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Invoke, request));
        }

    // ----- IsEmpty --------------------------------------------------------

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldBeEmpty(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        NamedCacheResponse response  = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.IsEmpty, Empty.getDefaultInstance());
        BoolValue          boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(true));
        }

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldNotBeEmpty(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 10);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        NamedCacheResponse response  = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.IsEmpty, Empty.getDefaultInstance());
        BoolValue          boolValue = response.getMessage().unpack(BoolValue.class);
        assertThat(boolValue.getValue(), is(false));
        }

    // ----- keySet(Filter) -------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallKeySetWithFilterWhenSomeEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person> filter       = new EqualsFilter<>(new UniversalExtractor<>("age"), 25);
        List<String>   listExpected = new ArrayList<>(cache.keySet(filter));
        ByteString     filterBytes  = BinaryHelper.toByteString(filter, serializer);
        QueryRequest   request      = QueryRequest.newBuilder()
                                                .setFilter(filterBytes)
                                                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryKeys, request);
        assertThat(list.size(), is(listExpected.size()));

        List<String> oResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(v -> (String) BinaryHelper.fromBytesValue(v, serializer))
                .collect(Collectors.toList());

        assertThat(oResult, containsInAnyOrder(listExpected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallKeySetWithFilterWhenAllEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person> filter       = Filters.always();
        List<String>   listExpected = new ArrayList<>(cache.keySet(filter));
        ByteString     filterBytes  = BinaryHelper.toByteString(filter, serializer);
        QueryRequest   request      = QueryRequest.newBuilder()
                                                .setFilter(filterBytes)
                                                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryKeys, request);
        assertThat(list.size(), is(listExpected.size()));

        List<String> oResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(v -> (String) BinaryHelper.fromBytesValue(v, serializer))
                .collect(Collectors.toList());

        assertThat(oResult, containsInAnyOrder(listExpected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallKeySetWithFilterWhenNoEntriesMatch(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person> filter      = new EqualsFilter<>(new UniversalExtractor<>("age"), 100);
        ByteString     filterBytes = BinaryHelper.toByteString(filter, serializer);
        QueryRequest   request     = QueryRequest.newBuilder()
                                                .setFilter(filterBytes)
                                                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryKeys, request);
        assertThat(list.isEmpty(), is(true));
        }

    // ----- Put ------------------------------------------------------------

    @Test
    public void shouldInsertNewEntryWithJsonSerializerInProd() throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache-json");
        NamedCache<String, String> cache      = ensureEmptyCache(null, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        JsonSerializer                  serializer = new JsonSerializer();

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            init(channel, observer, serializer, "");
            int cacheId = ensureCache(channel, observer, sCacheName);

            PutRequest request = PutRequest.newBuilder()
                    .setKey(toByteString("key-1", serializer))
                    .setValue(toByteString("value-1", serializer))
                    .build();

            NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Put,
                    request);
            BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
            assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));
            assertThat(cache.get("key-1"), is("value-1"));
            }
        }

    @Test
    public void shouldRejectJsonClassMetadataGadgetInProd() throws Exception
        {
        String sCacheName = ensureUniqueName("test-cache-json-gadget");
        ensureEmptyCache(null, sCacheName);

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        JsonSerializer                  serializer = new JsonSerializer();

        try (CoherenceModeHelper.ModeScope ignored = CoherenceModeHelper.securityHardened())
            {
            init(channel, observer, serializer, "");
            int cacheId = ensureCache(channel, observer, sCacheName);

            BytesValue binKey = BytesValue.newBuilder()
                    .setValue(jsonPayload("{\"@class\":\"internal.util.invoke.RemoteConstructor\"}"))
                    .build();
            NamedCacheRequest request = NamedCacheRequest.newBuilder()
                    .setCacheId(cacheId)
                    .setType(NamedCacheRequestType.ContainsKey)
                    .setMessage(Any.pack(binKey))
                    .build();
            ProxyRequest proxyRequest = newRequest(request);

            int cResponse = observer.valueCount() + 1;
            channel.onNext(proxyRequest);
            observer.awaitCount(cResponse, 1, TimeUnit.MINUTES);

            ProxyResponse response = observer.values().stream()
                    .filter(r -> r.getId() == proxyRequest.getId())
                    .findFirst()
                    .orElseThrow();
            assertThat(response.getResponseCase(), is(ProxyResponse.ResponseCase.ERROR));
            ErrorMessage error = response.getError();
            assertThat(error.getMessage(), is(ErrorsHelper.SAFE_INTERNAL_ERROR_MESSAGE));
            }
        }

    private static ByteString jsonPayload(String sJson)
        {
        return ByteString.copyFrom(new byte[] {(byte) ExternalizableHelper.FMT_EXT})
                .concat(ByteString.copyFromUtf8(sJson));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldInsertNewEntry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key   = toByteString("key-1", serializer);
        ByteString value = toByteString("value-1", serializer);

        PutRequest request = PutRequest.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Put, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));
        assertThat(cache.get("key-1"), is("value-1"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldUpdateEntry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", "value-1");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key   = toByteString("key-1", serializer);
        ByteString value = toByteString("value-2", serializer);

        PutRequest request = PutRequest.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Put, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is("value-1"));
        assertThat(cache.get("key-1"), is("value-2"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldUpdateEntryPreviouslyMappedToNull(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", null);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString                  key      = toByteString("key-1", serializer);
        ByteString                  value    = toByteString("value-2", serializer);

        PutRequest request = PutRequest.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Put, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));

        assertThat(cache.get("key-1"), is("value-2"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldUpdateEntryWithNullValue(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        ByteString                 key        = toByteString("key-1", serializer);
        ByteString                 value      = toByteString(null, serializer);

        cache.clear();
        cache.put("key-1", "value-1");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutRequest request = PutRequest.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Put, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is("value-1"));
        assertThat(cache.get("key-1"), is(nullValue()));
        }

    // ----- PutAll ---------------------------------------------------------

    protected static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> bulkKeySerializers()
        {
        return serializers().filter(args -> args.get()[1] instanceof com.tangosol.io.pof.PofContext);
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("bulkKeySerializers")
    public void shouldPutAllPreservingBinaryAndArrayKeys(String ignored, Serializer serializer, String sScope) throws Exception
        {
        Object[] keys = {new Binary(new byte[] {0, -1}), Binary.NO_BINARY, new byte[] {0, -1}, new int[] {1, 2}};
        for (String prefix : new String[] {"java-bulk-", "pof-bulk-"})
            {
            for (Object key : keys)
                {
                for (boolean reversed : new boolean[] {false, true})
                    {
                    for (boolean explicitZero : new boolean[] {false, true})
                        {
                        String sName = ensureUniqueName(prefix);
                        NamedCache<Object, Integer> cache = ensureEmptyCache(sScope, sName);
                        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
                        StreamObserver<ProxyRequest> channel = openChannel(observer);
                        init(channel, observer, serializer, sScope);
                        int cacheId = ensureCache(channel, observer, sName);
                        Object first = reversed ? "one" : key;
                        Object second = reversed ? key : "one";
                        PutAllRequest.Builder request = PutAllRequest.newBuilder()
                                .addEntries(BinaryKeyAndValue.newBuilder().setKey(toByteString(first, serializer))
                                        .setValue(toByteString(11, serializer)))
                                .addEntries(BinaryKeyAndValue.newBuilder().setKey(toByteString(second, serializer))
                                        .setValue(toByteString(12, serializer)));
                        if (explicitZero)
                            {
                            request.setTtl(0);
                            }
                        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutAll, request.build());
                        assertThat(cache.size(), is(2));
                        assertThat(cache.get(first), is(11));
                        assertThat(cache.get(second), is(12));
                        Map<Binary, Binary> expected = new HashMap<>();
                        Serializer storageSerializer = cache.getCacheService().getSerializer();
                        expected.put(ExternalizableHelper.toBinary(first, storageSerializer), ExternalizableHelper.toBinary(11, storageSerializer));
                        expected.put(ExternalizableHelper.toBinary(second, storageSerializer), ExternalizableHelper.toBinary(12, storageSerializer));
                        assertThat(new HashMap<>(ensurePassThruCache(sScope, sName)), is(expected));
                        channel.onCompleted();
                        cache.destroy();
                        }
                    }
                }
            }
        }



    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutAll(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        ByteString  key1    = toByteString("key-1", serializer);
        ByteString  value1  = toByteString("value-1", serializer);
        ByteString  key2    = toByteString("key-2", serializer);
        ByteString  value2  = toByteString("value-2", serializer);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutAllRequest request = PutAllRequest.newBuilder()
                .setTtl(CacheMap.EXPIRY_DEFAULT)
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key1).setValue(value1).build())
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key2).setValue(value2).build())
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutAll, request);

        assertThat(cache.get("key-1"), is("value-1"));
        assertThat(cache.get("key-2"), is("value-2"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutAllWithExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        ByteString key1    = toByteString("key-1", serializer);
        ByteString value1  = toByteString("value-1", serializer);
        ByteString key2    = toByteString("key-2", serializer);
        ByteString value2  = toByteString("value-2", serializer);
        ByteString key3    = toByteString("key-3", serializer);
        ByteString value3  = toByteString(null, serializer);
        long       cMillis = 50000L;

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        assertThat(cache.put("key-1", "old-value"), is(nullValue()));

        PutAllRequest request = PutAllRequest.newBuilder()
                .setTtl(cMillis)
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key1).setValue(value1).build())
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key2).setValue(value2).build())
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key3).setValue(value3).build())
                .build();

        long nExpire = System.currentTimeMillis() + cMillis -1;
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutAll, request);

        assertThat(cache.get("key-1"), is("value-1"));
        assertThat(cache.get("key-2"), is("value-2"));
        assertThat(cache.containsKey("key-3"), is(true));
        assertThat(cache.get("key-3"), is(nullValue()));
        assertThat(cache.size(), is(3));
        assertThat((long) cache.invoke("key-1", GetEntryExpiry.INSTANCE), is(greaterThan(nExpire)));
        assertThat((long) cache.invoke("key-2", GetEntryExpiry.INSTANCE), is(greaterThan(nExpire)));
        assertThat((long) cache.invoke("key-3", GetEntryExpiry.INSTANCE), is(greaterThan(nExpire)));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutAllWithNeverExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        ByteString key1   = toByteString("key-1", serializer);
        ByteString value1 = toByteString("value-1", serializer);
        ByteString key2   = toByteString("key-2", serializer);
        ByteString value2 = toByteString("value-2", serializer);
        ByteString key3   = toByteString("key-3", serializer);
        ByteString value3 = toByteString(null, serializer);

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        assertThat(cache.put("key-1", "old-value"), is(nullValue()));

        PutAllRequest request = PutAllRequest.newBuilder()
                .setTtl(CacheMap.EXPIRY_NEVER)
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key1).setValue(value1).build())
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key2).setValue(value2).build())
                .addEntries(BinaryKeyAndValue.newBuilder().setKey(key3).setValue(value3).build())
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutAll, request);

        assertThat(cache.size(), is(3));
        assertThat(cache.get("key-1"), is("value-1"));
        assertThat(cache.get("key-2"), is("value-2"));
        assertThat(cache.containsKey("key-3"), is(true));
        assertThat(cache.get("key-3"), is(nullValue()));
        assertThat((long) cache.invoke("key-1", GetEntryExpiry.INSTANCE), is(0L));
        assertThat((long) cache.invoke("key-2", GetEntryExpiry.INSTANCE), is(0L));
        assertThat((long) cache.invoke("key-3", GetEntryExpiry.INSTANCE), is(0L));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutAllWithZeroEntries(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutAllRequest request = PutAllRequest.newBuilder().build();
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutAll, request);

        assertThat(cache.isEmpty(), is(true));
        }

    // ----- PutIfAbsent ----------------------------------------------------

    @Test
    public void shouldRejectPutIfAbsentForReadOnlyProxyBeforeRequestProcessing()
        {
        NamedCacheProxy proxy = new NamedCacheProxy();
        NamedCache       cache = org.mockito.Mockito.mock(NamedCache.class);
        org.mockito.Mockito.when(cache.getCacheName()).thenReturn("read-only");
        proxy.setNamedCache(cache);
        proxy.setReadOnly(true);

        assertThrows(SecurityException.class,
                () -> new ExposedNamedCacheProxyProtocol().putIfAbsent(proxy));
        }

    private static class ExposedNamedCacheProxyProtocol
            extends NamedCacheProxyProtocol
        {
        void putIfAbsent(NamedCacheProxy proxy)
            {
            onPutIfAbsent(proxy, NamedCacheRequest.getDefaultInstance(), null);
            }
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentForNonExistentKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key     = toByteString("key-1", serializer);
        ByteString value   = toByteString("value-1", serializer);
        PutRequest request = PutRequest.newBuilder().setKey(key).setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));
        assertThat(cache.get("key-1"), is("value-1"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentForExistingKey(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", "value-1");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key     = toByteString("key-1", serializer);
        ByteString value   = toByteString("value-2", serializer);
        PutRequest request = PutRequest.newBuilder().setKey(key).setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is("value-1"));
        assertThat(cache.get("key-1"), is("value-1"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentForExistingKeyMappedToNull(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", null);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString key     = toByteString("key-1", serializer);
        ByteString value   = toByteString("value-2", serializer);
        PutRequest request = PutRequest.newBuilder().setKey(key).setValue(value).build();

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, request);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);
        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));
        assertThat(cache.get("key-1"), is("value-2"));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentWithPositiveExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        long nTtl    = 30_000L;
        long nNow    = System.currentTimeMillis();
        long nExpiry = nNow + nTtl - 1_000L;
        PutRequest request = PutRequest.newBuilder()
                .setKey(toByteString("key-1", serializer))
                .setValue(toByteString("value-1", serializer))
                .setTtl(nTtl)
                .build();
        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId,
                NamedCacheRequestType.PutIfAbsent, request);
        BytesValue previous = response.getMessage().unpack(BytesValue.class);

        assertThat(previous.getValue().isEmpty(), is(true));
        assertThat(cache.get("key-1"), is("value-1"));
        long nActualExpiry = (long) cache.invoke("key-1", GetEntryExpiry.INSTANCE);
        assertThat(nActualExpiry, is(greaterThan(nExpiry)));
        assertThat(nActualExpiry, is(lessThan(nNow + nTtl + 5_000L)));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentWithDefaultExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("control", "value");

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutRequest omitted = PutRequest.newBuilder()
                .setKey(toByteString("omitted", serializer))
                .setValue(toByteString("value", serializer))
                .build();
        PutRequest explicitDefault = PutRequest.newBuilder()
                .setKey(toByteString("default", serializer))
                .setValue(toByteString("value", serializer))
                .setTtl(0L)
                .build();
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, omitted);
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, explicitDefault);

        long nControlExpiry = (long) cache.invoke("control", GetEntryExpiry.INSTANCE);
        assertThat((long) cache.invoke("omitted", GetEntryExpiry.INSTANCE), is(nControlExpiry));
        assertThat((long) cache.invoke("default", GetEntryExpiry.INSTANCE), is(nControlExpiry));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentWithNeverExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutRequest request = PutRequest.newBuilder()
                .setKey(toByteString("key-1", serializer))
                .setValue(toByteString("value-1", serializer))
                .setTtl(-1L)
                .build();
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, request);

        assertThat(cache.get("key-1"), is("value-1"));
        assertThat((long) cache.invoke("key-1", GetEntryExpiry.INSTANCE), is(0L));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentPreserveExistingExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", "existing", 30_000L);
        long nExpiry = (long) cache.invoke("key-1", GetEntryExpiry.INSTANCE);

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutRequest request = PutRequest.newBuilder()
                .setKey(toByteString("key-1", serializer))
                .setValue(toByteString("replacement", serializer))
                .setTtl(-1L)
                .build();
        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId,
                NamedCacheRequestType.PutIfAbsent, request);
        BytesValue previous = response.getMessage().unpack(BytesValue.class);

        assertThat(fromBytesValue(previous, serializer, String.class), is("existing"));
        assertThat(cache.get("key-1"), is("existing"));
        assertThat((long) cache.invoke("key-1", GetEntryExpiry.INSTANCE), is(nExpiry));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldPutIfAbsentReplaceMappedNullAndApplyExpiry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", null);

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        long nNow = System.currentTimeMillis();
        PutRequest request = PutRequest.newBuilder()
                .setKey(toByteString("key-1", serializer))
                .setValue(toByteString("value-1", serializer))
                .setTtl(30_000L)
                .build();
        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId,
                NamedCacheRequestType.PutIfAbsent, request);
        BytesValue previous = response.getMessage().unpack(BytesValue.class);

        boolean fCompatible = ExternalizableHelper.isSerializerCompatible(serializer, cache.getCacheService().getSerializer());
        assertThat(previous.getValue().isEmpty(), is(!fCompatible));
        if (fCompatible)
            {
            assertThat(previous.getValue(), is(BinaryHelper.toByteString(null, serializer)));
            }
        assertThat(fromBytesValue(previous, serializer, String.class), is(nullValue()));
        assertThat(cache.get("key-1"), is("value-1"));
        long nActualExpiry = (long) cache.invoke("key-1", GetEntryExpiry.INSTANCE);
        assertThat(nActualExpiry, is(greaterThan(nNow + 29_000L)));
        assertThat(nActualExpiry, is(lessThan(nNow + 35_000L)));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldEventuallyExpirePutIfAbsentValue(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>    channel  = openChannel(observer);
        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        PutRequest request = PutRequest.newBuilder()
                .setKey(toByteString("key-1", serializer))
                .setValue(toByteString("value-1", serializer))
                .setTtl(1_000L)
                .build();
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.PutIfAbsent, request);

        assertThat(cache.get("key-1"), is("value-1"));
        Eventually.assertDeferred(() -> cache.get("key-1"), is(nullValue()));
        }

    // ----- Remove ---------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldRemoveOnNonExistentEntry(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        int count = 10;
        clearAndPopulate(cache, count);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        BytesValue         key      = BytesValue.newBuilder().setValue(toByteString("key-100", serializer)).build();
        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Remove, key);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);

        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is(nullValue()));
        assertThat(cache.size(), is(count));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnPreviousValueForRemoveOnExistingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        int cCount = 10;
        clearAndPopulate(cache, cCount);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        BytesValue         key      = BytesValue.newBuilder().setValue(toByteString("key-1", serializer)).build();
        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Remove, key);
        BytesValue         oResult  = response.getMessage().unpack(BytesValue.class);

        assertThat(oResult, is(notNullValue()));
        assertThat(fromBytesValue(oResult, serializer, String.class), is("value-1"));
        assertThat(cache.get("key-1"), is(nullValue()));
        assertThat(cache.size(), is(cCount - 1));
        }

    // ----- Remove Mapping -------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnFalseForRemoveMappingOnNonExistentMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<Binary, Binary> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString         key         = toByteString("key-1", serializer);
        ByteString         value       = toByteString("value-123", serializer);
        BinaryKeyAndValue  keyAndValue = BinaryKeyAndValue.newBuilder().setKey(key).setValue(value).build();
        NamedCacheResponse response    = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.RemoveMapping, keyAndValue);
        BoolValue          oResult     = response.getMessage().unpack(BoolValue.class);

        assertThat(oResult, is(notNullValue()));
        assertThat(oResult.getValue(), is(false));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnFalseForRemoveMappingOnNonMatchingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", "value-1");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString         key         = toByteString("key-1", serializer);
        ByteString         value       = toByteString("value-123", serializer);
        BinaryKeyAndValue  keyAndValue = BinaryKeyAndValue.newBuilder().setKey(key).setValue(value).build();
        NamedCacheResponse response    = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.RemoveMapping, keyAndValue);
        BoolValue          oResult     = response.getMessage().unpack(BoolValue.class);

        assertThat(oResult, is(notNullValue()));
        assertThat(oResult.getValue(), is(false));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnTrueForRemoveMappingOnMatchingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        cache.put("key-1", "value-123");

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString         key         = toByteString("key-1", serializer);
        ByteString         value       = toByteString("value-123", serializer);
        BinaryKeyAndValue  keyAndValue = BinaryKeyAndValue.newBuilder().setKey(key).setValue(value).build();
        NamedCacheResponse response    = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.RemoveMapping, keyAndValue);
        BoolValue          oResult     = response.getMessage().unpack(BoolValue.class);

        assertThat(oResult, is(notNullValue()));
        assertThat(oResult.getValue(), is(true));
        }

    // ----- RemoveIndex ----------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldRemoveIndexWhenIndexExists(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                        sCacheName = ensureUniqueName("add-index-cache");
        NamedCache                    cache      = ensureEmptyCache(sScope, sCacheName);
        Map<ValueExtractor, MapIndex> indexMap   = removeIndexes(cache);

        ValueExtractor extractor    = new UniversalExtractor("foo");
        ByteString     binExtractor = toByteString(extractor, serializer);

        // Add the index using the normal cache
        cache.addIndex(extractor, false, null);
        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        IndexRequest request = IndexRequest.newBuilder()
                .setAdd(false)
                .setExtractor(binExtractor)
                .build();

        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Index, request);

        assertThat(indexMap.isEmpty(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldRemoveIndexWhenIndexDoesNotExist(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                        sCacheName = ensureUniqueName("add-index-cache");
        NamedCache                    cache      = ensureEmptyCache(sScope, sCacheName);
        Map<ValueExtractor, MapIndex> indexMap   = removeIndexes(cache);

        ValueExtractor extractor    = new UniversalExtractor("foo");
        ByteString     binExtractor = toByteString(extractor, serializer);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        IndexRequest request = IndexRequest.newBuilder()
                .setAdd(false)
                .setExtractor(binExtractor)
                .build();
        
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Index, request);

        assertThat(indexMap.isEmpty(), is(true));
        }

    // ----- Replace --------------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnNullValueForReplaceOnNonExistentMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString         key         = toByteString("key-1", serializer);
        ByteString         value       = toByteString("value-123", serializer);
        BinaryKeyAndValue  keyAndValue = BinaryKeyAndValue.newBuilder().setKey(key).setValue(value).build();
        NamedCacheResponse response    = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Replace, keyAndValue);
        BytesValue         binResult   = response.getMessage().unpack(BytesValue.class);

        assertThat(binResult, is(notNullValue()));
        assertThat(fromBytesValue(binResult, serializer, String.class), is(nullValue()));
        assertThat(cache.get("key-1"), is(nullValue()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnNonNullForReplaceOnExistingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString         key         = toByteString("key-1", serializer);
        ByteString         value       = toByteString("value-123", serializer);
        BinaryKeyAndValue  keyAndValue = BinaryKeyAndValue.newBuilder().setKey(key).setValue(value).build();
        NamedCacheResponse response    = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Replace, keyAndValue);
        BytesValue         binResult   = response.getMessage().unpack(BytesValue.class);

        assertThat(binResult, is(notNullValue()));
        assertThat(fromBytesValue(binResult, serializer, String.class), is("value-1"));
        assertThat(cache.get("key-1"), is("value-123"));
        }

    // ----- Replace Value --------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnFalseForReplaceMappingOnNonExistentMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString            key       = toByteString("key-1", serializer);
        ByteString            prevValue = toByteString("value-1", serializer);
        ByteString            newValue  = toByteString("value-123", serializer);
        ReplaceMappingRequest request   = ReplaceMappingRequest.newBuilder()
                .setKey(key)
                .setPreviousValue(prevValue)
                .setNewValue(newValue)
                .build();

        NamedCacheResponse response  = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ReplaceMapping, request);
        BoolValue          boolValue = response.getMessage().unpack(BoolValue.class);

        assertThat(boolValue, is(notNullValue()));
        assertThat(boolValue.getValue(), is(false));
        assertThat(cache.get("key-1"), is(nullValue()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnFalseForReplaceMappingOnNonMatchingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString            key       = toByteString("key-1", serializer);
        ByteString            prevValue = toByteString("value-123", serializer);
        ByteString            newValue  = toByteString("value-456", serializer);
        ReplaceMappingRequest request   = ReplaceMappingRequest.newBuilder()
                .setKey(key)
                .setPreviousValue(prevValue)
                .setNewValue(newValue)
                .build();


        NamedCacheResponse response  = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ReplaceMapping, request);
        BoolValue          boolValue = response.getMessage().unpack(BoolValue.class);

        assertThat(boolValue, is(notNullValue()));
        assertThat(boolValue.getValue(), is(false));
        assertThat(cache.get("key-1"), is("value-1"));
        }


    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldReturnTrueForReplaceMappingOnMatchingMapping(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        ByteString            key       = toByteString("key-1", serializer);
        ByteString            prevValue = toByteString("value-1", serializer);
        ByteString            newValue  = toByteString("value-123", serializer);
        ReplaceMappingRequest request   = ReplaceMappingRequest.newBuilder()
                .setKey(key)
                .setPreviousValue(prevValue)
                .setNewValue(newValue)
                .build();

        NamedCacheResponse response  = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.ReplaceMapping, request);
        BoolValue          boolValue = response.getMessage().unpack(BoolValue.class);

        assertThat(boolValue, is(notNullValue()));
        assertThat(boolValue.getValue(), is(true));
        assertThat(cache.get("key-1"), is("value-123"));
        }

    // ----- Size -----------------------------------------------------------

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldGetSizeOfEmptyCache(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Size, Empty.getDefaultInstance());
        Int32Value         nSize    = response.getMessage().unpack(Int32Value.class);

        assertThat(nSize, is(notNullValue()));
        assertThat(nSize.getValue(), is(0));
        }

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldGetSizeOfPopulatedCache(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 10);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        NamedCacheResponse response = sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Size, Empty.getDefaultInstance());
        Int32Value         nSize    = response.getMessage().unpack(Int32Value.class);

        assertThat(nSize, is(notNullValue()));
        assertThat(nSize.getValue(), is(cache.size()));
        }

    // ----- Truncate -------------------------------------------------------

    @ParameterizedTest(name = "{index} scope={0}")
    @MethodSource("serializers")
    public void shouldTruncate(String ignored, Serializer serializer, String sScope) throws Exception
        {
        String                     sCacheName = ensureUniqueName("test-cache");
        NamedCache<String, String> cache      = ensureEmptyCache(sScope, sCacheName);
        clearAndPopulate(cache, 5);

        ListenableStreamObserver     observer = new ListenableStreamObserver();
        StreamObserver<ProxyRequest> channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        assertThat(cache.isEmpty(), is(false));
        sendCacheRequest(channel, observer, cacheId, NamedCacheRequestType.Truncate, Empty.getDefaultInstance());

        assertThat(cache.isEmpty(), is(true));
        }

    // ----- values(Filter) -------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallValuesWithFilterWhenSomeEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>     filter      = new EqualsFilter<>(new UniversalExtractor<>("age"), 25);
        Collection<Person> colExpected = cache.values(filter);
        ByteString         filterBytes = BinaryHelper.toByteString(filter, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(colExpected.size()));

        List<Person> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Person) BinaryHelper.fromBytesValue(bv, serializer))
                .toList();

        assertThat(listResult, containsInAnyOrder(colExpected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallValuesWithFilterWhenAllEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>     filter      = Filters.always();
        Collection<Person> colExpected = cache.values(filter);

        ByteString                     filterBytes = BinaryHelper.toByteString(filter, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(colExpected.size()));

        List<Person> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Person) BinaryHelper.fromBytesValue(bv, serializer))
                .toList();

        assertThat(listResult, containsInAnyOrder(colExpected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    public void shouldCallValuesWithFilterWhenNoEntriesMatch(String ignored, Serializer serializer, String sScope)
            throws Exception
        {
        String                     sCacheName = ensureUniqueName("people");
        NamedCache<String, Person> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        Person person1 = new Person("Arthur", "Dent", 25, "male");
        Person person2 = new Person("Dirk", "Gently", 25, "male");
        Person person3 = new Person("Ford", "Prefect", 50, "male");
        cache.put(person1.getLastName(), person1);
        cache.put(person2.getLastName(), person2);
        cache.put(person3.getLastName(), person3);

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Person>                 filter      = new EqualsFilter<>(new UniversalExtractor<>("age"), 100);
        Collection<Person>             colExpected = cache.values(filter);
        ByteString                     filterBytes = BinaryHelper.toByteString(filter, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(colExpected.size()));

        List<Person> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Person) BinaryHelper.fromBytesValue(bv, serializer))
                .toList();

        assertThat(listResult, containsInAnyOrder(colExpected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallValuesWithFilterAndComparatorWhenSomeEntriesMatch(String     ignored,
                                                                            Serializer serializer,
                                                                            String     sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter          = Filters.greater(Extractors.identity(), 50);
        Comparator<Integer> comparator      = IdentityExtractor.INSTANCE();
        List<Integer>       expected        = new ArrayList<>(cache.values(filter, comparator));
        ByteString          filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString          comparatorBytes = BinaryHelper.toByteString(comparator, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(expected.size()));
        
        List<Integer> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Integer) BinaryHelper.fromBytesValue(bv, serializer))
                .sorted()
                .toList();

        expected.sort(Comparator.naturalOrder());
        assertThat(listResult.size(), is(expected.size()));
        assertThat(listResult, is(expected));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallValuesWithFilterAndComparatorWhenAllEntriesMatch(String     ignored,
                                                                           Serializer serializer,
                                                                           String     sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter          = Filters.always();
        Comparator<Integer> comparator      = IdentityExtractor.INSTANCE();
        Collection<Integer> expected        = cache.values(filter, comparator);
        ByteString          filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString          comparatorBytes = BinaryHelper.toByteString(comparator, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(expected.size()));

        List<Integer> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Integer) BinaryHelper.fromBytesValue(bv, serializer))
                .collect(Collectors.toList());

        assertThat(listResult, containsInAnyOrder(expected.toArray()));
        }

    @ParameterizedTest(name = "{index} serializer={0} scope={2}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    public void shouldCallValuesWithFilterAndComparatorWhenNoEntriesMatch(String     ignored,
                                                                          Serializer serializer,
                                                                          String     sScope)
            throws Exception
        {
        String                      sCacheName = ensureUniqueName("numbers");
        NamedCache<String, Integer> cache      = ensureEmptyCache(sScope, sCacheName);
        cache.clear();
        for (int i = 0; i < 100; i++)
            {
            cache.put("key-" + i, i);
            }

        TestProxyResponseStreamObserver   observer = new TestProxyResponseStreamObserver();
        StreamObserver<ProxyRequest>      channel  = openChannel(observer);

        init(channel, observer, serializer, sScope);
        int cacheId = ensureCache(channel, observer, sCacheName);

        Filter<Integer>     filter          = Filters.greater(Extractors.identity(), 500);
        Comparator<Integer> comparator      = IdentityExtractor.INSTANCE();
        Collection<Integer> expected        = cache.values(filter, comparator);
        ByteString          filterBytes     = BinaryHelper.toByteString(filter, serializer);
        ByteString          comparatorBytes = BinaryHelper.toByteString(comparator, serializer);

        QueryRequest request = QueryRequest.newBuilder()
                .setFilter(filterBytes)
                .setComparator(comparatorBytes)
                .build();

        List<NamedCacheResponse> list = sendStreamCacheRequest(channel, observer, cacheId, NamedCacheRequestType.QueryValues, request);
        assertThat(list.size(), is(expected.size()));

        List<Integer> listResult = list.stream()
                .map(r -> unpack(r.getMessage(), BytesValue.class))
                .map(bv -> (Integer) BinaryHelper.fromBytesValue(bv, serializer))
                .toList();

        assertThat(listResult, containsInAnyOrder(expected.toArray()));
        }

    // ----- helper methods -------------------------------------------------

    protected <Resp extends Message> Resp sendCacheRequest(StreamObserver<ProxyRequest> channel,
            TestProxyResponseStreamObserver observer, int cacheId, NamedCacheRequestType type,
            Message message) throws Exception
        {
        NamedCacheRequest request = NamedCacheRequest.newBuilder()
                .setCacheId(cacheId)
                .setType(type)
                .setMessage(Any.pack(message))
                .build();

        int count      = observer.valueCount();
        int responseId = count + 1;

        ProxyRequest proxyRequest = newRequest(request);
        long         requestId    = proxyRequest.getId();

        CompletableFuture<ProxyResponse> future = observer.addListener(r -> r.getId() == requestId);
        channel.onNext(proxyRequest);

        future.get(1, TimeUnit.MINUTES);
        observer.awaitCount(responseId, 1, TimeUnit.MINUTES);

        observer.assertNoErrors();

        ProxyResponse[] aResponse = observer.values().stream()
                .filter(r -> r.getId() == requestId)
                .toArray(ProxyResponse[]::new);

        ProxyResponse proxyResponse = aResponse[0];
        if (proxyResponse.getResponseCase() == ProxyResponse.ResponseCase.ERROR)
            {
            ErrorMessage error = proxyResponse.getError();
            Throwable    cause = null;
            if (error.hasError())
                {
                ProxyServiceChannel proxy = null;
                if (channel instanceof ProxyServiceChannel)
                    {
                    proxy = (ProxyServiceChannel) channel;
                    }
                if (channel instanceof ProxyServiceChannel.AsyncWrapper)
                    {
                    proxy = ((ProxyServiceChannel.AsyncWrapper) channel).getWrapped();
                    }
                if (proxy != null)
                    {
                    cause = BinaryHelper.fromByteString(error.getError(), proxy.getSerializer());
                    }
                }
            throw new RequestIncompleteException(error.getMessage(), cause);
            }
        if (proxyResponse.getResponseCase() == ProxyResponse.ResponseCase.COMPLETE)
            {
            return (Resp) proxyResponse.getComplete();
            }
        return (Resp) proxyResponse.getMessage().unpack(NamedCacheResponse.class);
        }

    protected <Resp extends Message> List<Resp> sendStreamCacheRequest(StreamObserver<ProxyRequest> channel,
            TestProxyResponseStreamObserver observer, int cacheId, NamedCacheRequestType type, Message message) throws Exception
        {
        NamedCacheRequest request = NamedCacheRequest.newBuilder()
                .setCacheId(cacheId)
                .setType(type)
                .setMessage(Any.pack(message))
                .build();

        int count      = observer.valueCount();
        int responseId = count + 1;

        List<Resp> list = new ArrayList<>();

        channel.onNext(newRequest(request));
        
        while (true)
            {
            observer.awaitCount(responseId, 1, TimeUnit.MINUTES);
            observer.assertNoErrors();

            ProxyResponse proxyResponse = observer.valueAt(responseId - 1);
            if (proxyResponse.getResponseCase() == ProxyResponse.ResponseCase.ERROR)
                {
                ErrorMessage error = proxyResponse.getError();
                Throwable    cause = null;
                if (error.hasError())
                    {
                    ProxyServiceChannel proxy = null;
                    if (channel instanceof ProxyServiceChannel)
                        {
                        proxy = (ProxyServiceChannel) channel;
                        }
                    if (channel instanceof ProxyServiceChannel.AsyncWrapper)
                        {
                        proxy = ((ProxyServiceChannel.AsyncWrapper) channel).getWrapped();
                        }
                    if (proxy != null)
                        {
                        cause = BinaryHelper.fromByteString(error.getError(), proxy.getSerializer());
                        }
                    }
                throw new RequestIncompleteException(error.getMessage(), cause);
                }
            if (proxyResponse.getResponseCase() == ProxyResponse.ResponseCase.COMPLETE)
                {
                break;
                }
            list.add((Resp) proxyResponse.getMessage().unpack(NamedCacheResponse.class));
            responseId++;
            }
        observer.onCompleted();
        return list;
        }

    protected int ensureCache(StreamObserver<ProxyRequest> channel, TestStreamObserver<ProxyResponse> observer,
            String sCacheName) throws Exception
        {
        EnsureCacheRequest ensureCacheRequest = EnsureCacheRequest.newBuilder()
                .setCache(sCacheName)
                .build();

        NamedCacheRequest request = NamedCacheRequest.newBuilder()
                .setType(NamedCacheRequestType.EnsureCache)
                .setMessage(Any.pack(ensureCacheRequest))
                .build();

        int count      = observer.valueCount();
        int responseId = count + 1;

        channel.onNext(newRequest(request));
        observer.awaitCount(responseId, 1, TimeUnit.MINUTES);
        observer.assertNoErrors();

        ProxyResponse      proxyResponse = observer.valueAt(responseId - 1);
        NamedCacheResponse response      = proxyResponse.getMessage().unpack(NamedCacheResponse.class);
        int                cacheId       = response.getCacheId();

        assertThat(cacheId, is(not(0)));
        return cacheId;
        }

    protected void init(StreamObserver<ProxyRequest> channel, TestStreamObserver<ProxyResponse> observer,
            Serializer serializer, String sScope) throws Exception
        {
        InitRequest initRequest = InitRequest.newBuilder()
                .setProtocol(NamedCacheProtocol.PROTOCOL_NAME)
                .setProtocolVersion(NamedCacheProtocol.VERSION)
                .setFormat(serializer.getName())
                .setScope(sScope)
                .build();

        ProxyRequest request = ProxyRequest.newBuilder()
                .setId(m_messageID.incrementAndGet())
                .setInit(initRequest)
                .build();

        channel.onNext(request);
        observer.awaitCount(1, 1, TimeUnit.MINUTES);
        observer.assertNoErrors();
        }
    }
