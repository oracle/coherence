/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.oracle.coherence.grpc.NamedCacheProtocol;
import com.oracle.coherence.grpc.messages.cache.v0.Entry;
import com.oracle.coherence.grpc.messages.cache.v0.EntrySetRequest;
import com.oracle.coherence.grpc.messages.cache.v0.GetRequest;
import com.oracle.coherence.grpc.messages.cache.v0.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v0.RemoveRequest;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;
import com.oracle.coherence.grpc.messages.cache.v1.QueryRequest;
import com.oracle.coherence.grpc.messages.common.v1.OptionalValue;
import com.oracle.coherence.grpc.messages.proxy.v1.InitRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.services.cache.v0.NamedCacheServiceGrpc;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceGrpc;
import com.oracle.coherence.io.json.JsonSerializer;
import grpc.client.interop.conversion.Account;
import com.tangosol.io.Serializer;
import com.tangosol.net.CacheFactory;
import com.tangosol.io.pof.ConfigurablePofContext;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.filter.GreaterFilter;
import com.tangosol.util.extractor.IdentityExtractor;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Persistent, deliberately bounded Java reference peer for the S4 process contract.
 *
 * @author Aleks Seovic  2026.12.27
 * @since 27.01
 */
public final class JavaS4Peer
    {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private static final String FIXTURE_SHA = "dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19";

    private final String host;
    private final int port;
    private final String cache;
    private final String format;
    private final String role;
    private final Serializer serializer;
    private final ManagedChannel channel;
    private String protocol;
    private NamedCacheServiceGrpc.NamedCacheServiceBlockingStub v0;
    private StreamObserver<ProxyRequest> v1;
    private LinkedBlockingQueue<Object> v1Responses;
    private int cacheId;
    private long nextRequestId = 1;
    private boolean closed;
    private final Set<String> requestIds = new HashSet<>();
    private long operationDeadlineNanos;
    private String operationName = "request";

    private JavaS4Peer(String[] args)
        {
        if (args.length != 5 || !("pof".equals(args[3]) || "json".equals(args[3]))
                || !("writer".equals(args[4]) || "reader".equals(args[4]) || "subscriber".equals(args[4])))
            {
            throw new IllegalArgumentException("Expected HOST PORT CACHE FORMAT ROLE");
            }
        host       = args[0];
        port       = Integer.parseInt(args[1]);
        cache      = args[2];
        format     = args[3];
        role       = args[4];
        serializer = "pof".equals(format)
                ? new ConfigurablePofContext("grpc/client/interop/conversion/pof-config.xml")
                : new JsonSerializer();
        channel    = ManagedChannelBuilder.forAddress(host, port).usePlaintext().build();
        }

    public static void main(String[] args) throws Exception
        {
        JavaS4Peer peer = new JavaS4Peer(args);
        peer.loop();
        }

    private void loop() throws Exception
        {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = input.readLine()) != null)
            {
            long start = System.nanoTime();
            operationName = "request";
            String id = null;
            try
                {
                JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                if (!request.has("id") || !request.get("id").isJsonPrimitive()
                        || !request.get("id").getAsJsonPrimitive().isString())
                    {
                    throw new IllegalArgumentException("request requires a string id");
                    }
                String requestId = request.get("id").getAsString();
                if (requestId.isEmpty())
                    {
                    throw new IllegalArgumentException("request id must be nonempty");
                    }
                id = requestId;
                if (!requestIds.add(id)) throw new IllegalArgumentException("request id must be unique");
                if (!request.has("op") || !request.get("op").isJsonPrimitive()
                        || !request.get("op").getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("op must be a string");
                operationName = request.get("op").getAsString();
                if (!request.has("args") || !request.get("args").isJsonObject())
                    throw new IllegalArgumentException("args must be an object");
                JsonObject args = request.getAsJsonObject("args");
                long deadline = request.has("deadlineMs") ? exactLong(request.get("deadlineMs"), "deadlineMs") : 15000;
                if (deadline < 1 || deadline > 120000)
                    {
                    throw new IllegalArgumentException("deadlineMs must be in [1,120000]");
                    }
                operationDeadlineNanos = start + TimeUnit.MILLISECONDS.toNanos(deadline);
                Object result = dispatch(operationName, args, deadline);
                remainingMs();
                emitSuccess(id, result, start);
                if (closed)
                    {
                    return;
                    }
                }
            catch (Exception error)
                {
                if (id == null)
                    {
                    System.err.println("fatal JSONL request: " + error);
                    closeChannel();
                    System.exit(2);
                    }
                emitError(id, error, start);
                if (isTimeout(error))
                    {
                    closeChannel();
                    System.exit(3);
                    }
                }
            }
        closeChannel();
        }

    private Object dispatch(String op, JsonObject args, long deadlineMs) throws Exception
        {
        return switch (op)
            {
            case "hello" -> hello(args);
            case "put" -> put(args, deadlineMs);
            case "get" -> get(args, deadlineMs);
            case "remove" -> remove(args, deadlineMs);
            case "query" -> query(args, deadlineMs);
            case "editAccountV1" -> editAccount(args, deadlineMs);
            case "close" ->
                {
                closed = true;
                closeChannel();
                yield Map.of("closed", true);
                }
            default -> throw new UnsupportedOperationException("Unsupported Java authority operation: " + op);
            };
        }

    private Object hello(JsonObject args) throws Exception
        {
        if (protocol != null)
            {
            throw new IllegalArgumentException("hello may be sent only once");
            }
        if (!args.has("contractVersion") || exactLong(args.get("contractVersion"), "contractVersion") != 1)
            throw new UnsupportedOperationException("only contractVersion 1 is supported");
        String selected = requiredString(args, "protocol");
        if (!("v0".equals(selected) || "v1".equals(selected)))
            {
            throw new UnsupportedOperationException("Java peer supports v0 and v1");
            }
        if ("v0".equals(selected))
            {
            v0 = NamedCacheServiceGrpc.newBlockingStub(channel);
            String probeKey = "__s4_hello_" + UUID.randomUUID();
            v0.withDeadlineAfter(remainingMs(), TimeUnit.MILLISECONDS).get(GetRequest.newBuilder()
                    .setScope("").setCache(cache).setFormat(format).setKey(encode(probeKey, serializer)).build());
            }
        else
            {
            openV1();
            }
        protocol = selected;
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("protocols", List.of("v0", "v1"));
        capabilities.put("formats", List.of("json", "pof"));
        capabilities.put("view", false);
        capabilities.put("nearCache", false);
        capabilities.put("events", false);
        capabilities.put("interrupt", false);
        capabilities.put("accountV1Edit", "pof".equals(format));
        capabilities.put("rawWireEvidence", "pof".equals(format));
        capabilities.put("ackUidAvailable", false);
        capabilities.put("previousPresence", "unavailable");
        capabilities.put("barriers", List.of());
        return Map.of("contractVersion", 1, "protocol", protocol, "format", format, "role", role,
                "client", Map.of("name", "java-reference", "version", "s4-jsonl-v1",
                        "revision", implementationIdentity(), "runtime", Map.of("java", System.getProperty("java.runtime.version"),
                        "coherence", coherenceVersion())),
                "fixture", Map.of("revision", "1.1.0", "sha256", FIXTURE_SHA), "capabilities", capabilities);
        }

    private Object put(JsonObject args, long deadlineMs) throws Exception
        {
        requireReady();
        String key = requiredString(args, "key");
        if (!args.has("value")) throw new IllegalArgumentException("put requires value; use null for present null");
        ByteString keyBytes = encode(key, serializer);
        ByteString valueBytes = encodeContractValue(args.get("value"), serializer);
        Previous previous;
        String presenceSource;
        if (preflight(args))
            {
            RawValue before = getRaw(keyBytes, remainingMs());
            previous = previous(before);
            presenceSource = "preflight-serialized";
            putRaw(keyBytes, valueBytes, remainingMs());
            }
        else
            {
            previous = previous(putRaw(keyBytes, valueBytes, remainingMs()));
            presenceSource = "unavailable";
            }
        return previousResult(previous, presenceSource);
        }

    private Object get(JsonObject args, long deadlineMs) throws Exception
        {
        requireReady();
        RawValue found = getRaw(encode(requiredString(args, "key"), serializer), remainingMs());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("present", found.present());
        if (found.present())
            {
            Object value = decode(found.bytes(), serializer);
            result.put("value", toContractValue(value));
            if ("pof".equals(format))
                {
                result.put("wireEvidence", Map.of("source", "gRPC " + protocol + " Get response",
                        "pofHex", HexFormat.of().formatHex(found.bytes().toByteArray())));
                if (value instanceof Account)
                    result.put("reencodedPofHex", HexFormat.of().formatHex(encode(value, serializer).toByteArray()));
                }
            }
        return result;
        }

    private Object remove(JsonObject args, long deadlineMs) throws Exception
        {
        requireReady();
        ByteString key = encode(requiredString(args, "key"), serializer);
        Previous previous;
        String source;
        if (preflight(args))
            {
            RawValue before = getRaw(key, remainingMs());
            previous = previous(before);
            source = "preflight-serialized";
            removeRaw(key, remainingMs());
            }
        else
            {
            previous = previous(removeRaw(key, remainingMs()));
            source = "unavailable";
            }
        return previousResult(previous, source);
        }

    private Object query(JsonObject args, long deadlineMs) throws Exception
        {
        requireReady();
        JsonObject predicate = args.getAsJsonObject("predicate");
        if (predicate == null || !"greaterThan".equals(requiredString(predicate, "kind")))
            throw new IllegalArgumentException("query requires greaterThan predicate");
        Object threshold = decodeContractValue(predicate.get("threshold"), true);
        if (!(threshold instanceof Integer)) throw new IllegalArgumentException("greaterThan threshold must be an integer score");
        ByteString filter = encode(new GreaterFilter<>(IdentityExtractor.INSTANCE, (Comparable) threshold), serializer);
        List<Map<String, Object>> entries = queryRaw(filter, remainingMs());
        entries.sort(Comparator.comparing(e -> ((String) e.get("key")).getBytes(StandardCharsets.UTF_8), JavaS4Peer::compareBytes));
        return Map.of("entries", entries);
        }

    private Object editAccount(JsonObject args, long deadlineMs) throws Exception
        {
        requireReady();
        if (!"pof".equals(format)) throw new UnsupportedOperationException("editAccountV1 is POF-only");
        if (!args.has("typeId") || exactLong(args.get("typeId"), "typeId") != 10002
                || !args.has("readerVersion") || exactLong(args.get("readerVersion"), "readerVersion") != 1)
            throw new IllegalArgumentException("expected Account typeId 10002 readerVersion 1");
        String key = requiredString(args, "key");
        RawValue found = getRaw(encode(key, serializer), remainingMs());
        if (!found.present()) throw new IllegalArgumentException("Account entry is absent");
        ConfigurablePofContext v1Context = new ConfigurablePofContext("grpc/client/interop/pof-config-v1.xml");
        PortableFixtures.AccountV1 retained = ExternalizableHelper.fromBinary(new Binary(found.bytes().toByteArray()), v1Context);
        if (!args.has("patch") || !args.get("patch").isJsonObject()
                || !args.getAsJsonObject("patch").has("balance")
                || !args.getAsJsonObject("patch").get("balance").isJsonPrimitive()
                || !args.getAsJsonObject("patch").get("balance").getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("patch.balance must be a decimal string");
        String balance = args.getAsJsonObject("patch").get("balance").getAsString();
        retained.balance = Long.parseLong(balance);
        Binary v1Edited = ExternalizableHelper.toBinary(retained, v1Context);
        putRaw(encode(key, serializer), ByteString.copyFrom(v1Edited.toByteArray()), remainingMs());
        Map<String, Object> fields = Map.of("owner", retained.owner, "balance", Long.toString(retained.balance));
        return Map.of("value", Map.of("typeId", 10002, "version", 1, "fields", fields),
                "dataVersion", retained.getDataVersion());
        }

    private RawValue getRaw(ByteString key, long deadlineMs) throws Exception
        {
        if ("v0".equals(protocol))
            {
            var response = v0.withDeadlineAfter(effectiveMs(deadlineMs), TimeUnit.MILLISECONDS)
                    .get(GetRequest.newBuilder().setScope("").setCache(cache).setFormat(format).setKey(key).build());
            return new RawValue(response.getPresent(), response.getPresent() ? response.getValue() : ByteString.EMPTY);
            }
        List<NamedCacheResponse> responses = sendV1(NamedCacheRequestType.Get, BytesValue.of(key), deadlineMs);
        OptionalValue value = payload(responses.get(0), OptionalValue.class);
        return new RawValue(value.getPresent(), value.getPresent() ? value.getValue() : ByteString.EMPTY);
        }

    private ByteString putRaw(ByteString key, ByteString value, long deadlineMs) throws Exception
        {
        if ("v0".equals(protocol))
            {
            return v0.withDeadlineAfter(effectiveMs(deadlineMs), TimeUnit.MILLISECONDS).put(PutRequest.newBuilder()
                    .setScope("").setCache(cache).setFormat(format).setKey(key).setValue(value).build()).getValue();
            }
        else
            {
            List<NamedCacheResponse> response = sendV1(NamedCacheRequestType.Put,
                    com.oracle.coherence.grpc.messages.cache.v1.PutRequest.newBuilder().setKey(key).setValue(value).build(), deadlineMs);
            return payload(response.get(0), BytesValue.class).getValue();
            }
        }

    private ByteString removeRaw(ByteString key, long deadlineMs) throws Exception
        {
        if ("v0".equals(protocol))
            {
            return v0.withDeadlineAfter(effectiveMs(deadlineMs), TimeUnit.MILLISECONDS).remove(RemoveRequest.newBuilder()
                    .setScope("").setCache(cache).setFormat(format).setKey(key).build()).getValue();
            }
        else
            {
            List<NamedCacheResponse> response = sendV1(NamedCacheRequestType.Remove, BytesValue.of(key), deadlineMs);
            return payload(response.get(0), BytesValue.class).getValue();
            }
        }

    private List<Map<String, Object>> queryRaw(ByteString filter, long deadlineMs) throws Exception
        {
        List<Map<String, Object>> result = new ArrayList<>();
        if ("v0".equals(protocol))
            {
            var iterator = v0.withDeadlineAfter(effectiveMs(deadlineMs), TimeUnit.MILLISECONDS).entrySet(EntrySetRequest.newBuilder()
                    .setScope("").setCache(cache).setFormat(format).setFilter(filter).build());
            while (iterator.hasNext())
                {
                remainingMs();
                Entry entry = iterator.next();
                result.add(queryEntry(decode(entry.getKey(), serializer), decode(entry.getValue(), serializer)));
                }
            }
        else
            {
            for (NamedCacheResponse response : sendV1(NamedCacheRequestType.QueryEntries,
                    QueryRequest.newBuilder().setFilter(filter).build(), effectiveMs(deadlineMs)))
                {
                remainingMs();
                if (response.hasMessage())
                    {
                    var pair = response.getMessage().unpack(com.oracle.coherence.grpc.messages.common.v1.BinaryKeyAndValue.class);
                    result.add(queryEntry(decode(pair.getKey(), serializer), decode(pair.getValue(), serializer)));
                    }
                }
            }
        return result;
        }

    private void openV1() throws Exception
        {
        v1Responses = new LinkedBlockingQueue<>();
        v1 = ProxyServiceGrpc.newStub(channel).subChannel(new StreamObserver<>()
            {
            public void onNext(ProxyResponse response) { v1Responses.add(response); }
            public void onError(Throwable error) { v1Responses.add(error); }
            public void onCompleted() { v1Responses.add(End.INSTANCE); }
            });
        long id = nextRequestId++;
        v1.onNext(ProxyRequest.newBuilder().setId(id).setInit(InitRequest.newBuilder().setScope("")
                .setFormat(format).setProtocol(NamedCacheProtocol.PROTOCOL_NAME).setProtocolVersion(1)
                .setSupportedProtocolVersion(1)).build());
        ProxyResponse response = takeV1(remainingMs());
        if (response.getId() != id || !response.hasInit() || response.getInit().getProtocolVersion() != 1)
            throw new IllegalStateException("v1 init did not negotiate protocol version 1");
        List<NamedCacheResponse> ensured = sendV1(NamedCacheRequestType.EnsureCache,
                EnsureCacheRequest.newBuilder().setCache(cache).build(), remainingMs());
        cacheId = ensured.get(0).getCacheId();
        }

    private List<NamedCacheResponse> sendV1(NamedCacheRequestType type, com.google.protobuf.Message payload,
            long deadlineMs) throws Exception
        {
        long id = nextRequestId++;
        NamedCacheRequest.Builder request = NamedCacheRequest.newBuilder().setType(type).setMessage(Any.pack(payload));
        if (type != NamedCacheRequestType.EnsureCache) request.setCacheId(cacheId);
        v1.onNext(ProxyRequest.newBuilder().setId(id).setMessage(Any.pack(request.build())).build());
        List<NamedCacheResponse> result = new ArrayList<>();
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveMs(deadlineMs));
        while (true)
            {
            long left = end - System.nanoTime();
            if (left <= 0) throw new PeerTimeout("gRPC v1 operation timed out: " + type);
            Object item = v1Responses.poll(left, TimeUnit.NANOSECONDS);
            if (item == null) throw new PeerTimeout("gRPC v1 operation timed out: " + type);
            if (item instanceof Exception error) throw error;
            if (item instanceof Throwable error) throw new IllegalStateException("gRPC v1 channel failed", error);
            if (item == End.INSTANCE) throw new IllegalStateException("gRPC v1 channel completed unexpectedly");
            ProxyResponse response = (ProxyResponse) item;
            if (response.getId() != id) throw new IllegalStateException("unexpected gRPC v1 response id " + response.getId());
            if (response.hasError()) throw new RemoteRpcException(response.getError().getMessage());
            if (response.hasComplete()) return result;
            if (response.hasMessage()) result.add(response.getMessage().unpack(NamedCacheResponse.class));
            }
        }

    private ProxyResponse takeV1(long deadlineMs) throws Exception
        {
        Object item = v1Responses.poll(deadlineMs, TimeUnit.MILLISECONDS);
        if (item instanceof ProxyResponse response) return response;
        if (item instanceof Exception error) throw error;
        if (item instanceof Throwable error) throw new IllegalStateException("v1 channel failed", error);
        throw new PeerTimeout("v1 initialization timed out");
        }

    private static <T extends com.google.protobuf.Message> T payload(NamedCacheResponse response, Class<T> type) throws Exception
        {
        return response.getMessage().unpack(type);
        }

    private static Object decode(ByteString bytes, Serializer serializer)
        {
        return ExternalizableHelper.fromBinary(new Binary(bytes.toByteArray()), serializer);
        }

    private static ByteString encode(Object value, Serializer serializer)
        {
        return ByteString.copyFrom(ExternalizableHelper.toBinary(value, serializer).toByteArray());
        }

    private Object decodeContractValue(JsonElement element, boolean allowPofIntegerShorthand)
        {
        if (element == null || element.isJsonNull()) return null;
        if (element.isJsonObject() && element.getAsJsonObject().has("typeId"))
            {
            JsonObject account = element.getAsJsonObject();
            requireKeys(account, "Account", "typeId", "version", "fields");
            if (!"pof".equals(format) || !account.has("typeId") || exactLong(account.get("typeId"), "typeId") != 10002
                    || !account.has("version") || exactLong(account.get("version"), "version") != 2
                    || !account.has("fields") || !account.get("fields").isJsonObject())
                throw new IllegalArgumentException("only POF Account typeId 10002 version 2 is supported");
            JsonObject fields = account.getAsJsonObject("fields");
            requireKeys(fields, "Account fields", "owner", "balance", "currency");
            String owner = requiredString(fields, "owner");
            String balance = requiredString(fields, "balance");
            String currency = requiredString(fields, "currency");
            return new Account(owner, Long.parseLong(balance), currency);
            }
        if (element.isJsonObject() && element.getAsJsonObject().has("root"))
            {
            if (!"pof".equals(format)) throw new IllegalArgumentException("POF root tags require pof format");
            JsonObject tagged = element.getAsJsonObject();
            requireKeys(tagged, "POF root tag", "root", "value");
            String root = requiredString(tagged, "root");
            if (!tagged.has("value")) throw new IllegalArgumentException("POF root tag requires value");
            JsonElement value = tagged.get("value");
            return switch (root)
                {
                case "Integer" -> exactInt(value, "POF Integer value");
                case "Long" -> Long.parseLong(requiredString(tagged, "value"));
                case "Boolean" -> requiredBoolean(value, "POF Boolean value");
                case "String" -> requiredString(tagged, "value");
                default -> throw new IllegalArgumentException("unsupported POF root " + root);
                };
            }
        if ("pof".equals(format) && allowPofIntegerShorthand && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isNumber())
            {
            return exactInt(element, "POF Integer shorthand");
            }
        if ("pof".equals(format)) throw new IllegalArgumentException("POF scalar values require an explicit root tag");
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()) return element.getAsBoolean();
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) return exactInt(element, "JSON integer value");
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) return element.getAsString();
        throw new IllegalArgumentException("unsupported contract value shape");
        }

    private ByteString encodeContractValue(JsonElement element, Serializer serializer)
        {
        return encode(decodeContractValue(element, false), serializer);
        }

    private Object toContractValue(Object value)
        {
        if (!"pof".equals(format) || value == null) return value;
        if (value instanceof Account account)
            return Map.of("typeId", 10002, "version", 2, "fields", Map.of("owner", account.getOwner(),
                    "balance", Long.toString(account.getBalance()), "currency", account.getCurrency()));
        if (value instanceof Integer) return Map.of("root", "Integer", "value", value);
        if (value instanceof Long) return Map.of("root", "Long", "value", value.toString());
        if (value instanceof Boolean) return Map.of("root", "Boolean", "value", value);
        if (value instanceof String) return Map.of("root", "String", "value", value);
        return value;
        }

    private static String requiredString(JsonObject json, String name)
        {
        if (json == null || !json.has(name) || !json.get(name).isJsonPrimitive()
                || !json.get(name).getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("missing string " + name);
        return json.get(name).getAsString();
        }

    private static long exactLong(JsonElement value, String name)
        {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException(name + " must be an integer number");
        try
            {
            return value.getAsBigDecimal().longValueExact();
            }
        catch (ArithmeticException error)
            {
            throw new IllegalArgumentException(name + " must be an in-range integer", error);
            }
        }

    private static int exactInt(JsonElement value, String name)
        {
        long number = exactLong(value, name);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE)
            throw new IllegalArgumentException(name + " is outside int32 range");
        return (int) number;
        }

    private static void requireKeys(JsonObject object, String name, String... keys)
        {
        Set<String> expected = Set.of(keys);
        if (object.size() != expected.size() || !object.keySet().equals(expected))
            throw new IllegalArgumentException(name + " must contain exactly " + expected);
        }

    private static boolean requiredBoolean(JsonElement value, String name)
        {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException(name + " must be a boolean");
        return value.getAsBoolean();
        }

    private boolean preflight(JsonObject args)
        {
        if (!args.has("preflightPresence")) return false;
        if (!args.get("preflightPresence").isJsonPrimitive()
                || !args.get("preflightPresence").getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("preflightPresence must be a boolean");
        return args.get("preflightPresence").getAsBoolean();
        }

    private Previous previous(ByteString bytes)
        {
        if (bytes.isEmpty()) return new Previous(null, null);
        Object value = decode(bytes, serializer);
        return value == null ? new Previous(null, null) : new Previous(true, toContractValue(value));
        }

    private Previous previous(RawValue value)
        {
        return value.present() ? new Previous(true, toContractValue(decode(value.bytes(), serializer)))
                : new Previous(false, null);
        }

    private static Map<String, Object> previousResult(Previous previous, String source)
        {
        Map<String, Object> prior = new LinkedHashMap<>();
        prior.put("present", previous.present());
        if (Boolean.TRUE.equals(previous.present()) || previous.present() == null) prior.put("value", previous.value());
        return Map.of("previous", prior, "presenceSource", source);
        }

    private int effectiveMs(long requestedMs)
        {
        return Math.max(1, Math.min(remainingMs(), (int) Math.min(Integer.MAX_VALUE, requestedMs)));
        }

    private int remainingMs()
        {
        if (operationDeadlineNanos == 0) return 15000;
        long remaining = TimeUnit.NANOSECONDS.toMillis(operationDeadlineNanos - System.nanoTime());
        if (remaining <= 0) throw new PeerTimeout("request deadline expired during " + operationName);
        return (int) Math.min(Integer.MAX_VALUE, remaining);
        }

    private static boolean isTimeout(Exception error)
        {
        return error instanceof PeerTimeout || error instanceof StatusRuntimeException status
                && status.getStatus().getCode() == Status.Code.DEADLINE_EXCEEDED;
        }

    private void requireReady()
        {
        if (protocol == null || closed) throw new IllegalStateException("send hello before operations");
        }

    private static int compareBytes(byte[] a, byte[] b)
        {
        int length = Math.min(a.length, b.length);
        for (int i = 0; i < length; i++)
            {
            int difference = Byte.toUnsignedInt(a[i]) - Byte.toUnsignedInt(b[i]);
            if (difference != 0) return difference;
            }
        return Integer.compare(a.length, b.length);
        }

    private static String implementationIdentity()
        {
        try (InputStream input = JavaS4Peer.class.getResourceAsStream("JavaS4Peer.class"))
            {
            if (input == null) throw new IllegalStateException("peer class resource is unavailable");
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));
            }
        catch (Exception error)
            {
            throw new IllegalStateException("cannot hash loaded peer class", error);
            }
        }

    private static String coherenceVersion()
        {
        return CacheFactory.VERSION;
        }

    private Map<String, Object> queryEntry(Object key, Object value)
        {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("key", key);
        entry.put("value", toContractValue(value));
        return entry;
        }

    private static void emitSuccess(String id, Object result, long start)
        {
        System.out.println(GSON.toJson(Map.of("id", id, "ok", true, "result", result, "ms", elapsed(start))));
        }

    private void emitError(String id, Exception error, long start)
        {
        String code = isTimeout(error) ? "TIMEOUT"
                : error instanceof UnsupportedOperationException ? "UNSUPPORTED"
                : error instanceof StatusRuntimeException || error instanceof RemoteRpcException ? "RPC" : "INVALID_REQUEST";
        Map<String, Object> detail = Map.of("code", code, "message", String.valueOf(error.getMessage()), "phase", operationName);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", id); response.put("ok", false); response.put("error", detail); response.put("ms", elapsed(start));
        System.out.println(GSON.toJson(response));
        }

    private static long elapsed(long start)
        {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }

    private void closeChannel()
        {
        if (v1 != null) v1.onCompleted();
        channel.shutdownNow();
        try { channel.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

    private enum End { INSTANCE }
    private record RawValue(boolean present, ByteString bytes) {}
    private record Previous(Boolean present, Object value) {}
    private static final class RemoteRpcException extends RuntimeException
        {
        private RemoteRpcException(String message) { super(message); }
        }
    private static final class PeerTimeout extends RuntimeException
        {
        private PeerTimeout(String message) { super(message); }
        }
    }
