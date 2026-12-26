/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;
import com.oracle.coherence.grpc.NamedCacheProtocol;
import com.oracle.coherence.grpc.messages.cache.v0.Entry;
import com.oracle.coherence.grpc.messages.cache.v0.GetAllRequest;
import com.oracle.coherence.grpc.messages.cache.v0.GetRequest;
import com.oracle.coherence.grpc.messages.cache.v0.PutAllRequest;
import com.oracle.coherence.grpc.messages.cache.v0.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue;
import com.oracle.coherence.grpc.messages.common.v1.CollectionOfBytesValues;
import com.oracle.coherence.grpc.messages.common.v1.OptionalValue;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.services.cache.v0.NamedCacheServiceGrpc;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceGrpc;
import com.oracle.coherence.io.json.JsonSerializer;
import com.tangosol.io.Serializer;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.util.ExternalizableHelper;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Small external reference client for the gRPC interop cache fixture.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class InteropReferenceClient
    {
    private static final String SCOPE = "";

    private InteropReferenceClient()
        {
        }

    public static void main(String[] args) throws Exception
        {
        if (args.length != 6)
            {
            throw new IllegalArgumentException("Expected HOST PORT v0|v1 pof|json CACHE OP");
            }
        String host = args[0];
        int port = Integer.parseInt(args[1]);
        String protocol = args[2];
        String format = args[3];
        require("pof".equals(format) || "json".equals(format), "Expected pof or json");
        String cache = args[4];
        String operation = args[5];
        Serializer serializer = "pof".equals(format)
                ? new ConfigurablePofContext("grpc/client/interop/conversion/pof-config.xml")
                : new JsonSerializer();
        ManagedChannel channel = ManagedChannelBuilder.forAddress(host, port).usePlaintext().build();
        try
            {
            if ("v0".equals(protocol))
                {
                run(NamedCacheServiceGrpc.newBlockingStub(channel).withDeadlineAfter(25, TimeUnit.SECONDS), serializer, format, cache, operation);
                }
            else if ("v1".equals(protocol))
                {
                runV1(ProxyServiceGrpc.newStub(channel).withDeadlineAfter(25, TimeUnit.SECONDS), serializer, format, cache, operation);
                }
            else
                {
                throw new IllegalArgumentException("Unknown protocol: " + protocol);
                }
            }
        finally
            {
            channel.shutdownNow();
            channel.awaitTermination(5, TimeUnit.SECONDS);
            }
        }

    private static void run(NamedCacheServiceGrpc.NamedCacheServiceBlockingStub stub, Serializer serializer,
            String format, String cache, String operation)
        {
        Account v42 = new Account("Ada", 42L, "EUR");
        Account v43 = new Account("Ada", 43L, "EUR");
        ByteString a = encode("a", serializer);
        ByteString b = encode("b", serializer);
        switch (operation)
            {
            case "put" -> {
                BytesValue previous = stub.put(PutRequest.newBuilder().setScope(SCOPE).setCache(cache)
                        .setFormat(format).setKey(a).setValue(encode(v42, serializer)).build());
                require(previous.getValue().isEmpty(), "put expected empty previous value");
                result(operation, "previous=empty; key=" + hex(a) + "; value=" + hex(encode(v42, serializer)));
                }
            case "overwrite" -> {
                BytesValue previous = stub.put(PutRequest.newBuilder().setScope(SCOPE).setCache(cache)
                        .setFormat(format).setKey(a).setValue(encode(v43, serializer)).build());
                require(decode(previous.getValue(), serializer).equals(v42), "overwrite expected previous balance 42");
                result(operation, "previous=" + hex(previous.getValue()) + "; value=" + hex(encode(v43, serializer)));
                }
            case "get" -> {
                com.oracle.coherence.grpc.messages.cache.v0.OptionalValue response = stub.get(GetRequest.newBuilder().setScope(SCOPE).setCache(cache)
                        .setFormat(format).setKey(a).build());
                require(response.getPresent() && decode(response.getValue(), serializer).equals(v43), "get expected balance 43");
                result(operation, "value=" + hex(response.getValue()));
                }
            case "putall" -> {
                PutAllRequest request = PutAllRequest.newBuilder().setScope(SCOPE).setCache(cache).setFormat(format)
                        .addEntry(Entry.newBuilder().setKey(a).setValue(encode(v42, serializer)))
                        .addEntry(Entry.newBuilder().setKey(b).setValue(encode(v43, serializer))).build();
                stub.putAll(request);
                result(operation, "a=" + hex(encode(v42, serializer)) + "; b=" + hex(encode(v43, serializer)));
                }
            case "getall" -> {
                var response = stub.getAll(GetAllRequest.newBuilder().setScope(SCOPE).setCache(cache).setFormat(format)
                        .addKey(a).addKey(b).build());
                Map<String, ByteString> values = new LinkedHashMap<>();
                response.forEachRemaining(entry ->
                    {
                    String key = (String) decode(entry.getKey(), serializer);
                    require(values.put(key, entry.getValue()) == null, "Duplicate key " + key);
                    });
                require(values.size() == 2, "getall expected two results");
                require(v42.equals(decode(values.get("a"), serializer)), "getall expected a=42");
                require(v43.equals(decode(values.get("b"), serializer)), "getall expected b=43");
                result(operation, "a=" + hex(values.get("a")) + "; b=" + hex(values.get("b")));
                }
            default -> throw new IllegalArgumentException("Unknown OP: " + operation);
            }
        }

    private static ByteString encode(Object value, Serializer serializer)
        {
        return ByteString.copyFrom(ExternalizableHelper.toBinary(value, serializer).toByteArray());
        }

    private static Object decode(ByteString bytes, Serializer serializer)
        {
        return ExternalizableHelper.fromBinary(new com.tangosol.util.Binary(bytes.toByteArray()), serializer);
        }

    private static String hex(ByteString bytes)
        {
        return HexFormat.of().formatHex(bytes.toByteArray());
        }

    private static void require(boolean test, String message)
        {
        if (!test)
            {
            throw new AssertionError(message);
            }
        }

    private static void result(String op, String detail)
        {
        System.out.println("INTEROP RESULT protocol=v0 operation=" + op + " " + detail);
        }

    private static void runV1(ProxyServiceGrpc.ProxyServiceStub stub, Serializer serializer,
            String format, String cache, String operation) throws Exception
        {
        var responses = new LinkedBlockingQueue<Object>();
        var outbound = stub.subChannel(new io.grpc.stub.StreamObserver<>()
            {
            public void onNext(ProxyResponse response) { responses.add(response); }
            public void onError(Throwable error) { responses.add(error); }
            public void onCompleted() { responses.add(new IllegalStateException("v1 stream ended")); }
            });
        long id = 1;
        outbound.onNext(ProxyRequest.newBuilder().setId(id).setInit(InitRequest.newBuilder()
                .setScope(SCOPE).setFormat(format).setProtocol(NamedCacheProtocol.PROTOCOL_NAME).setProtocolVersion(1)
                .setSupportedProtocolVersion(1)).build());
        ProxyResponse init = nextResponse(responses, 30);
        require(init != null && init.hasInit() && init.getInit().getProtocolVersion() == 1,
                "v1 init did not complete: " + init);
        id++;
        ProxyResponse ensured = sendV1(outbound, responses, id++, 0, NamedCacheRequestType.EnsureCache,
                EnsureCacheRequest.newBuilder().setCache(cache).build()).get(0);
        NamedCacheResponse cacheResponse = ensured.getMessage().unpack(NamedCacheResponse.class);
        int cacheId = cacheResponse.getCacheId();

        Account v42 = new Account("Ada", 42L, "EUR");
        Account v43 = new Account("Ada", 43L, "EUR");
        ByteString a = encode("a", serializer);
        ByteString b = encode("b", serializer);
        switch (operation)
            {
            case "put", "overwrite" -> {
                Account value = "put".equals(operation) ? v42 : v43;
                var replies = sendV1(outbound, responses, id++, cacheId, NamedCacheRequestType.Put,
                        com.oracle.coherence.grpc.messages.cache.v1.PutRequest.newBuilder().setKey(a).setValue(encode(value, serializer)).build());
                BytesValue previous = cachePayload(replies.get(0), BytesValue.class);
                if ("put".equals(operation))
                    {
                    // A converting proxy can serialize a missing previous value as a null root.
                    require(previous.getValue().isEmpty() || decode(previous.getValue(), serializer) == null,
                            "put returned an unexpected previous value");
                    }
                else
                    {
                    require(v42.equals(decode(previous.getValue(), serializer)), "overwrite expected previous balance 42");
                    }
                resultV1(operation, "previous=" + hex(previous.getValue()) + "; value=" + hex(encode(value, serializer)));
                }
            case "get" -> {
                var replies = sendV1(outbound, responses, id++, cacheId, NamedCacheRequestType.Get,
                        com.google.protobuf.BytesValue.of(a));
                var got = cachePayload(replies.get(0), OptionalValue.class);
                require(got.getPresent() && decode(got.getValue(), serializer).equals(v43), "get expected balance 43");
                resultV1(operation, "value=" + hex(got.getValue()));
                }
            case "putall" -> {
                var req = com.oracle.coherence.grpc.messages.cache.v1.PutAllRequest.newBuilder()
                        .addEntries(BinaryKeyAndValue.newBuilder().setKey(a).setValue(encode(v42, serializer)))
                        .addEntries(BinaryKeyAndValue.newBuilder().setKey(b).setValue(encode(v43, serializer))).build();
                sendV1(outbound, responses, id++, cacheId, NamedCacheRequestType.PutAll, req);
                resultV1(operation, "a=" + hex(encode(v42, serializer)) + "; b=" + hex(encode(v43, serializer)));
                }
            case "getall" -> {
                var req = CollectionOfBytesValues.newBuilder().addValues(a).addValues(b).build();
                var replies = sendV1(outbound, responses, id++, cacheId, NamedCacheRequestType.GetAll, req);
                Map<String, ByteString> values = new LinkedHashMap<>();
                for (ProxyResponse response : replies)
                    {
                    if (response.hasMessage())
                        {
                        var ncr = response.getMessage().unpack(NamedCacheResponse.class);
                        if (ncr.hasMessage())
                            {
                            var entry = ncr.getMessage().unpack(BinaryKeyAndValue.class);
                            values.put(decode(entry.getKey(), serializer).toString(), entry.getValue());
                            }
                        }
                    }
                require(replies.size() == 2 && values.size() == 2, "getall expected two results");
                require(decode(values.get("a"), serializer).equals(v42), "getall expected a=42");
                require(decode(values.get("b"), serializer).equals(v43), "getall expected b=43");
                resultV1(operation, "a=" + hex(values.get("a")) + "; b=" + hex(values.get("b")));
                }
            default -> throw new IllegalArgumentException("Unknown OP: " + operation);
            }
        outbound.onCompleted();
        }

    private static java.util.List<ProxyResponse> sendV1(io.grpc.stub.StreamObserver<ProxyRequest> outbound,
            LinkedBlockingQueue<Object> responses, long id, int cacheId, NamedCacheRequestType type,
            Message payload) throws Exception
        {
        NamedCacheRequest.Builder request = NamedCacheRequest.newBuilder().setType(type).setMessage(Any.pack(payload));
        if (type != NamedCacheRequestType.EnsureCache)
            {
            request.setCacheId(cacheId);
            }
        outbound.onNext(ProxyRequest.newBuilder().setId(id).setMessage(Any.pack(request.build())).build());
        var result = new java.util.ArrayList<ProxyResponse>();
        while (true)
            {
            ProxyResponse response = nextResponse(responses, 30);
            if (response == null)
                {
                throw new AssertionError("Timed out waiting for v1 " + type);
                }
            require(response.getId() == id, "Unexpected response id " + response.getId());
            if (response.hasError())
                {
                throw new AssertionError("v1 error: " + response.getError());
                }
            if (response.hasComplete())
                {
                break;
                }
            result.add(response);
            }
        return result;
        }

    private static ProxyResponse nextResponse(LinkedBlockingQueue<Object> responses, long timeoutSeconds)
            throws Exception
        {
        Object item = responses.poll(timeoutSeconds, TimeUnit.SECONDS);
        if (item == null)
            {
            return null;
            }
        if (item instanceof Throwable error)
            {
            throw new RuntimeException("v1 channel failed", error);
            }
        return (ProxyResponse) item;
        }

    private static <T extends Message> T cachePayload(ProxyResponse response, Class<T> type)
            throws InvalidProtocolBufferException
        {
        return response.getMessage().unpack(NamedCacheResponse.class).getMessage()
                .unpack(type);
        }

    private static void resultV1(String op, String details)
        {
        System.out.println("INTEROP RESULT protocol=v1 operation=" + op + " " + details);
        }
    }
