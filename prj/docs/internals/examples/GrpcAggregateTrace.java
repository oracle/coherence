/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.google.protobuf.Any;
import com.google.protobuf.BytesValue;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.messages.cache.v1.ExecuteRequest;
import com.oracle.coherence.grpc.messages.cache.v1.KeysOrFilter;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue;
import com.oracle.coherence.grpc.messages.common.v1.CollectionOfBytesValues;
import com.oracle.coherence.grpc.proxy.common.cache.NamedCacheProxyProtocol;

import com.tangosol.coherence.component.net.extend.proxy.NamedCacheProxy;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.cache.WrapperNamedCache;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap.EntryAggregator;
import com.tangosol.util.aggregator.Count;

import io.grpc.stub.StreamObserver;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;

/** Compare three request shapes at the CacheService dispatcher, without a transport. */
public class GrpcAggregateTrace extends NamedCacheProxyProtocol
    {
    public static void main(String[] args) throws Exception
        {
        new GrpcAggregateTrace().runTrace();
        }

    private void runTrace() throws Exception
        {
        m_serializer = new DefaultSerializer();
        m_nProtocolVersion = 1;

        // stand in for the binary result conversion normally provided by the cache service
        var proxy = new NamedCacheProxy()
            {
            @Override
            @SuppressWarnings("rawtypes")
            public Object aggregate(Collection keys, EntryAggregator aggregator)
                {
                return ExternalizableHelper.toBinary(super.aggregate(keys, aggregator), m_serializer);
                }
            };
        var cache = new WrapperNamedCache<Binary, Binary>("colors");
        var sky = BinaryHelper.toByteString("sky", m_serializer);
        var sea = BinaryHelper.toByteString("sea", m_serializer);
        var blue = ExternalizableHelper.toBinary("blue", m_serializer);
        cache.put(BinaryHelper.toBinary(sky), blue);
        cache.put(BinaryHelper.toBinary(sea), blue);
        proxy.setNamedCache(cache);
        proxy.setCacheId(7);
        m_aProxy.set(7, proxy);

        var keys = CollectionOfBytesValues.newBuilder().addValues(sky).addValues(sea).build();
        var execute = ExecuteRequest.newBuilder().setAgent(BinaryHelper.toByteString(new Count<>(), m_serializer));
        var request = NamedCacheRequest.newBuilder().setCacheId(7).setType(NamedCacheRequestType.Aggregate);

        execute.setKeys(KeysOrFilter.newBuilder().setKey(sky));
        var single = dispatch(request.setMessage(Any.pack(execute.build())).build(), 1);
        var pair = single.getFirst().unpack(BinaryKeyAndValue.class);
        if (!pair.getKey().equals(sky)
                || !Integer.valueOf(1).equals(BinaryHelper.fromByteString(pair.getValue(), m_serializer)))
            {
            throw new AssertionError("Expected the selected key and count 1");
            }

        execute.setKeys(KeysOrFilter.newBuilder().setKeys(keys));
        var multiple = dispatch(request.setMessage(Any.pack(execute.build())).build(), 1);
        var count = multiple.getFirst().unpack(BytesValue.class);
        if (!Integer.valueOf(2).equals(BinaryHelper.fromByteString(count.getValue(), m_serializer)))
            {
            throw new AssertionError("Expected one count of 2");
            }

        var values = dispatch(request.setType(NamedCacheRequestType.GetAll).setMessage(Any.pack(keys)).build(), 2);
        var remaining = new HashSet<>(keys.getValuesList());
        for (var value : values)
            {
            var entry = value.unpack(BinaryKeyAndValue.class);
            if (!remaining.remove(entry.getKey()) || !entry.getValue().equals(BinaryHelper.toByteString(blue)))
                {
                throw new AssertionError("Expected blue once per key");
                }
            }

        // version 1 must reject this operation before unpacking its payload
        var unsupported = request.setType(NamedCacheRequestType.ContinuousAggregation).clearMessage().build();
        try
            {
            dispatch(unsupported, 0);
            throw new AssertionError("Expected rejection at version 1");
            }
        catch (UnsupportedOperationException expected)
            {
            System.out.println(expected.getMessage());
            }
        }

    private List<Any> dispatch(NamedCacheRequest request, int expected)
        {
        var messages = new ArrayList<Any>();
        var observer = new StreamObserver<NamedCacheResponse>()
            {
            int completions;

            public void onNext(NamedCacheResponse response)
                {
                if (completions != 0)
                    {
                    throw new AssertionError("Result after completion");
                    }
                messages.add(response.getMessage());
                System.out.println(request.getType() + " cacheId=" + response.getCacheId()
                        + " " + response.getMessage().getTypeUrl());
                }

            public void onCompleted()
                {
                completions++;
                System.out.println("complete");
                }

            public void onError(Throwable error)
                {
                throw new AssertionError(error);
                }
            };
        onRequest(request, observer);
        if (observer.completions != 1 || messages.size() != expected)
            {
            throw new AssertionError("Unexpected callbacks for " + request.getType());
            }
        return messages;
        }
    }
