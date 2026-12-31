/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package grpc.client;

import com.oracle.bedrock.testsupport.deferred.Eventually;

import com.tangosol.io.Serializer;

import com.tangosol.net.BackingMapContext;
import com.tangosol.net.NamedCache;

import com.tangosol.net.grpc.GrpcDependencies;

import com.tangosol.util.InvocableMap;
import com.tangosol.util.MapIndex;
import com.tangosol.util.ValueExtractor;

import com.tangosol.util.aggregator.CompositeAggregator;
import com.tangosol.util.aggregator.Count;
import com.tangosol.util.aggregator.PriorityAggregator;
import com.tangosol.util.aggregator.ReducerAggregator;

import com.tangosol.util.comparator.SafeComparator;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.extractor.UniversalExtractor;

import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.NeverFilter;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

import static org.hamcrest.collection.IsMapContaining.hasKey;

/**
 * An abstract class of integration tests to verify the gRPC client.
 * <p>
 * These tests are run by subclasses that can configure the gRPC client
 * in different ways.
 *
 * @author Jonathan Knight  2019.11.25
 * @since 20.06
 */
@SuppressWarnings({"rawtypes", "resource"})
abstract class BaseNamedCacheClientIT
        extends AbstractGrpcClientIT
    {
    protected BaseNamedCacheClientIT(ServerHelper serverHelper)
        {
        this(serverHelper, GrpcDependencies.DEFAULT_SCOPE);
        }

    public BaseNamedCacheClientIT(ServerHelper serverHelper, String sScopeName)
        {
        super(sScopeName);
        f_serverHelper = serverHelper;
        }

    // ----- test methods ---------------------------------------------------

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("serializers")
    void shouldAddIndex(String sSerializerName, Serializer serializer)
        {
        String                          cacheName = "add-index-cache";
        NamedCache                      cache     = ensureCache(cacheName);
        Map<ValueExtractor, MapIndex>   indexMap  = removeIndexes(cache);
        ValueExtractor<String, Integer> extractor = new UniversalExtractor<>("length()");

        NamedCache<String, String> grpcClient = createClient(cacheName, sSerializerName, serializer);
        grpcClient.addIndex(extractor, false, null);

        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(false));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("serializers")
    void shouldAddSortedIndex(String sSerializerName, Serializer serializer)
        {
        String                          cacheName = "add-sorted-index-cache";
        NamedCache                      cache     = ensureCache(cacheName);
        Map<ValueExtractor, MapIndex>   indexMap  = removeIndexes(cache);
        ValueExtractor<String, Integer> extractor = new UniversalExtractor<>("length()");

        NamedCache<String, String> grpcClient = createClient(cacheName, sSerializerName, serializer);
        grpcClient.addIndex(extractor, true, null);

        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("serializers")
    @SuppressWarnings("unchecked")
    void shouldAddSortedIndexWithComparator(String sSerializerName, Serializer serializer)
        {
        String                          cacheName  = "add-comparator-index-cache";
        NamedCache<?, ?>                cache      = ensureCache(cacheName);
        Map<ValueExtractor, MapIndex>   indexMap   = removeIndexes(cache);
        ValueExtractor<String, Integer> extractor  = new UniversalExtractor<>("length()");
        Comparator<Integer>             comparator = SafeComparator.INSTANCE();

        NamedCache<String, String> grpcClient = createClient(cacheName, sSerializerName, serializer);
        grpcClient.addIndex(extractor, true, comparator);

        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));
        assertThat(indexMap.get(extractor).isOrdered(), is(true));
        assertThat(indexMap.get(extractor).getComparator(), is(comparator));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("serializers")
    void shouldRemoveIndexWhenIndexExists(String sSerializerName, Serializer serializer)
        {
        String           cacheName = "remove-index-cache";
        NamedCache<?, ?> cache     = ensureCache(cacheName);
        cache.clear();

        Map<ValueExtractor, MapIndex> indexMap = removeIndexes(cache);

        ValueExtractor<String, Integer> extractor = new UniversalExtractor<>("length()");

        // Add the index using the normal cache
        cache.addIndex(extractor, false, null);
        Eventually.assertDeferred(() -> indexMap, hasKey(extractor));

        NamedCache<String, String> grpcClient = createClient(cacheName, sSerializerName, serializer);
        grpcClient.removeIndex(extractor);

        assertThat(indexMap.isEmpty(), is(true));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("serializers")
    void shouldRemoveIndexWhenIndexDoesNotExist(String sSerializerName, Serializer serializer)
        {
        String     cacheName = "remove-index-cache";
        NamedCache cache     = ensureCache(cacheName);
        cache.clear();

        Map<ValueExtractor, MapIndex> indexMap = removeIndexes(cache);

        ValueExtractor<String, Integer> extractor = new UniversalExtractor<>("length()");

        NamedCache<String, String> grpcClient = createClient(cacheName, sSerializerName, serializer);
        grpcClient.removeIndex(extractor);

        assertThat(indexMap.isEmpty(), is(true));
        }

    // These regressions require the server built from this source tree.
    // The released-server compatibility TCK inherits AbstractGrpcClientIT only.

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("reducerSerializers")
    public void shouldReduceEmptyCache(String sSerializerName, Serializer serializer)
        {
        String cacheName = createCacheName("empty-reducer");
        NamedCache<String, Integer> cache = ensureCache(cacheName);
        cache.clear();
        NamedCache<String, Integer> client = createClient(cacheName, sSerializerName, serializer);
        ReducerAggregator<String, Integer, Integer, Integer> reducer =
                new ReducerAggregator<>(IdentityExtractor.INSTANCE());

        assertThat(client.aggregate(AlwaysFilter.INSTANCE(), reducer), is(Collections.emptyMap()));
        client.put("answer", 42);
        assertThat(client.aggregate(AlwaysFilter.INSTANCE(), reducer), is(Collections.singletonMap("answer", 42)));
        assertThat(client.get("answer"), is(42));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("reducerSerializers")
    public void shouldReduceNoMatchingEntries(String sSerializerName, Serializer serializer)
        {
        String cacheName = createCacheName("no-match-reducer");
        NamedCache<String, Integer> cache = ensureCache(cacheName);
        cache.clear();
        cache.put("answer", 42);
        NamedCache<String, Integer> client = createClient(cacheName, sSerializerName, serializer);
        ReducerAggregator<String, Integer, Integer, Integer> reducer =
                new ReducerAggregator<>(IdentityExtractor.INSTANCE());

        assertThat(client.aggregate(NeverFilter.INSTANCE(), reducer), is(Collections.emptyMap()));
        assertThat(client.aggregate(AlwaysFilter.INSTANCE(), reducer), is(Collections.singletonMap("answer", 42)));
        assertThat(client.get("answer"), is(42));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("reducerSerializers")
    public void shouldReduceMissingKeys(String sSerializerName, Serializer serializer)
        {
        String cacheName = createCacheName("missing-key-reducer");
        NamedCache<String, Integer> cache = ensureCache(cacheName);
        cache.clear();
        cache.put("answer", 42);
        NamedCache<String, Integer> client = createClient(cacheName, sSerializerName, serializer);
        ReducerAggregator<String, Integer, Integer, Integer> reducer =
                new ReducerAggregator<>(IdentityExtractor.INSTANCE());

        assertThat(client.aggregate(Collections.singleton("absent"), reducer), is(Collections.emptyMap()));
        assertThat(client.aggregate(Collections.singleton("answer"), reducer), is(Collections.singletonMap("answer", 42)));
        assertThat(client.get("answer"), is(42));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("reducerSerializers")
    public void shouldReduceEmptyNestedResults(String sSerializerName, Serializer serializer)
        {
        String cacheName = createCacheName("nested-empty-reducer");
        NamedCache<String, Integer> cache = ensureCache(cacheName);
        cache.clear();
        cache.put("answer", 42);
        NamedCache<String, Integer> client = createClient(cacheName, sSerializerName, serializer);
        ReducerAggregator<String, Integer, Integer, Integer> reducer =
                new ReducerAggregator<>(IdentityExtractor.INSTANCE());

        assertThat(client.aggregate(NeverFilter.INSTANCE(), new PriorityAggregator<>(reducer)), is(Collections.emptyMap()));
        CompositeAggregator composite = CompositeAggregator.createInstance(
                new InvocableMap.EntryAggregator[] {reducer, new Count()});
        assertThat(client.aggregate(NeverFilter.INSTANCE(), composite), is(Arrays.asList(Collections.emptyMap(), 0)));
        assertThat(client.aggregate(AlwaysFilter.INSTANCE(), new Count()), is(1));
        assertThat(client.get("answer"), is(42));
        }

    /**
     * Explicit serializer names keep the client and server aligned when the
     * backing service uses a different default serializer.
     *
     * @return the named serializers for reducer tests
     */
    public static Stream<Arguments> reducerSerializers()
        {
        return serializers().filter(arguments -> !"".equals(arguments.get()[0]));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("removeMappingSerializers")
    void shouldNotRemoveMissingNullMapping(String sSerializerName, Serializer serializer)
        {
        String                     cacheName = createCacheName();
        NamedCache<String, String> cache     = ensureCache(cacheName);
        NamedCache<String, String> client    = createClient(cacheName, sSerializerName, serializer);
        cache.clear();
        cache.put("sibling", "marker");

        assertThat(client.remove("missing", null), is(false));
        assertThat(client.remove("missing", null), is(false));
        assertThat(client.remove("missing", "value"), is(false));
        assertThat(cache.containsKey("missing"), is(false));
        assertThat(cache.size(), is(1));
        assertThat(client.get("sibling"), is("marker"));
        client.put("reuse", "value");
        assertThat(cache.get("reuse"), is("value"));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("removeMappingSerializers")
    void shouldRemovePresentNullMappingOnce(String sSerializerName, Serializer serializer)
        {
        String                     cacheName = createCacheName();
        NamedCache<String, String> cache     = ensureCache(cacheName);
        NamedCache<String, String> client    = createClient(cacheName, sSerializerName, serializer);
        cache.clear();
        cache.put("key", null);
        assertThat(cache.containsKey("key"), is(true));

        assertThat(client.remove("key", "different"), is(false));
        assertThat(cache.containsKey("key"), is(true));
        assertThat(client.remove("key", null), is(true));
        assertThat(cache.containsKey("key"), is(false));
        assertThat(client.remove("key", null), is(false));
        assertThat(cache.size(), is(0));
        }

    @ParameterizedTest(name = "{index} serializer={0}")
    @MethodSource("removeMappingSerializers")
    void shouldPreserveConditionalRemoveNonNullValues(String sSerializerName, Serializer serializer)
        {
        String                     cacheName = createCacheName();
        NamedCache<String, String> cache     = ensureCache(cacheName);
        NamedCache<String, String> client    = createClient(cacheName, sSerializerName, serializer);
        cache.clear();
        cache.put("key", "value");

        assertThat(client.remove("key", null), is(false));
        assertThat(client.remove("key", "different"), is(false));
        assertThat(cache.get("key"), is("value"));
        assertThat(client.remove("key", "value"), is(true));
        assertThat(cache.containsKey("key"), is(false));
        assertThat(client.remove("key", null), is(false));
        assertThat(client.remove("key", "value"), is(false));
        client.put("key", "reused");
        assertThat(client.get("key"), is("reused"));
        }

    /**
     * Return explicitly named serializers for conditional removal tests.
     *
     * @return the named serializers
     */
    public static Stream<Arguments> removeMappingSerializers()
        {
        return serializers().filter(arguments -> !"".equals(arguments.get()[0]));
        }

    // ----- helper methods -------------------------------------------------

    protected <K, V> NamedCache<K, V> createClient(String sCacheName, String sSerializerName, Serializer serializer)
        {
        return f_serverHelper.createClient(f_sScopeName, sCacheName, sSerializerName, serializer);
        }

    protected <K, V> NamedCache<K, V> ensureCache(String sName, ClassLoader loader)
        {
        return f_serverHelper.getSession().getCache(sName);
        }

    /**
     * Remove all the indexes from the cache and return its index map.
     *
     * @param cache  the cache to remove indexes from
     *
     * @return the cache's index map
     */
    @SuppressWarnings("unchecked")
    protected Map<ValueExtractor, MapIndex> removeIndexes(NamedCache cache)
        {
        cache.clear();

        BackingMapContext ctx = cache.getCacheService()
                .getBackingMapManager()
                .getContext()
                .getBackingMapContext(cache.getCacheName());

        Map<ValueExtractor, MapIndex> indexMap = ctx.getIndexMap();
        for (Map.Entry<ValueExtractor, MapIndex> entry : indexMap.entrySet())
            {
            cache.removeIndex(entry.getKey());
            }
        return indexMap;
        }

    // ----- data members ---------------------------------------------------

    protected final ServerHelper f_serverHelper;
    }
