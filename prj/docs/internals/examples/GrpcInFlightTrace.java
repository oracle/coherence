/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package internals;

import com.google.protobuf.Any;
import com.google.protobuf.BytesValue;

import com.oracle.coherence.grpc.BinaryHelper;
import com.oracle.coherence.grpc.NamedCacheProtocol;
import com.oracle.coherence.grpc.client.common.GrpcConnection;
import com.oracle.coherence.grpc.client.common.GrpcRemoteCacheService;
import com.oracle.coherence.grpc.client.common.v1.GrpcConnectionV1;
import com.oracle.coherence.grpc.messages.cache.v1.EnsureCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.PutRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequest;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheRequestType;
import com.oracle.coherence.grpc.messages.cache.v1.NamedCacheResponse;

import com.tangosol.internal.net.grpc.DefaultRemoteGrpcCacheServiceDependencies;
import com.tangosol.internal.net.service.grid.ProxyServiceDependencies;
import com.tangosol.internal.net.service.peer.acceptor.GrpcAcceptorDependencies;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.Coherence;
import com.tangosol.net.grpc.GrpcDependencies;
import com.tangosol.util.MapTrigger;
import com.tangosol.util.MapTriggerListener;

import io.grpc.Context;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** Cancel a Netty stream while the storage worker is inside a map trigger. */
public class GrpcInFlightTrace
    {
    private static final CompletableFuture<String> entered = new CompletableFuture<>();
    private static final CompletableFuture<Void> release = new CompletableFuture<>();

    public record Hold() implements MapTrigger<String, String>
        {
        public void process(MapTrigger.Entry<String, String> entry)
            {
            if (!"sky".equals(entry.getKey()) || !"blue".equals(entry.getOriginalValue())
                    || !"green".equals(entry.getValue()))
                {
                throw new AssertionError("Expected the proposed change from blue to green");
                }
            entered.complete(Thread.currentThread().getName());
            release.orTimeout(30, TimeUnit.SECONDS).join();
            }
        }

    @SuppressWarnings("unchecked") // MapTriggerListener implements the raw listener interface.
    public static void main(String[] args) throws Exception
        {
        if (args.length != 1 || !List.of("complete", "cancel").contains(args[0]))
            {
            throw new IllegalArgumentException("Use complete or cancel in a fresh JVM");
            }
        boolean cancel = args[0].equals("cancel");
        System.setProperty("coherence.cluster", "rpc-in-flight-" + UUID.randomUUID());
        System.setProperty("coherence.localhost", "127.0.0.1");
        System.setProperty("coherence.wka", "127.0.0.1");
        System.setProperty("coherence.management", "none");
        System.setProperty("coherence.distributed.request.timeout", "40s");
        System.setProperty("coherence.grpc.server.address", "127.0.0.1");
        System.setProperty("coherence.grpc.server.port", "0");
        System.setProperty("coherence.grpc.serializer.allowlist", "java");
        System.setProperty("coherence.serialization.allowed", Hold.class.getName());
        try (var member = Coherence.clusterMember())
            {
            member.startAndWait();
            var map = member.getSession().<String, String>getMap("colors");
            map.put("sky", "blue");
            map.addMapListener(new MapTriggerListener(new Hold()));
            var cluster = CacheFactory.getCluster();
            var proxy = cluster.getService(GrpcDependencies.SCOPED_PROXY_SERVICE_NAME);
            var config = (ProxyServiceDependencies) proxy.getDependencies();
            var acceptor = (GrpcAcceptorDependencies) config.getAcceptorDependencies();
            int port = acceptor.getController().getLocalPort();
            var channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
            var service = new GrpcRemoteCacheService();
            service.setCluster(cluster);
            var serializer = new DefaultSerializer();
            var deps = new GrpcConnection.DefaultDependencies(NamedCacheProtocol.PROTOCOL_NAME,
                    new DefaultRemoteGrpcCacheServiceDependencies(), channel,
                    NamedCacheProtocol.VERSION, NamedCacheProtocol.VERSION, serializer);
            var connection = new GrpcConnectionV1(service, deps, NamedCacheResponse.class);
            var result = new Probe();
            var expected = cancel ? List.of("CANCELLED") : List.of("value", "complete");
            try (var context = Context.current().withCancellation())
                {
                context.run(connection::connect);
                var ensure = new Probe();
                connection.poll(NamedCacheRequest.newBuilder().setType(NamedCacheRequestType.EnsureCache)
                        .setMessage(Any.pack(EnsureCacheRequest.newBuilder().setCache("colors").build())).build(), ensure);
                ensure.check(List.of("value", "complete"));
                int id = ensure.response.getCacheId();
                var request = PutRequest.newBuilder().setKey(BinaryHelper.toByteString("sky", serializer))
                        .setValue(BinaryHelper.toByteString("green", serializer)).build();
                connection.poll(NamedCacheRequest.newBuilder().setType(NamedCacheRequestType.Put)
                        .setCacheId(id).setMessage(Any.pack(request)).build(), result);
                CompletableFuture.anyOf(entered, result.done).get(20, TimeUnit.SECONDS);
                if (!entered.isDone())
                    {
                    throw new AssertionError("No trigger, callbacks " + result.events);
                    }
                System.out.println("Trigger entered on " + entered.join());
                if (!result.events.isEmpty())
                    {
                    throw new AssertionError("Early reply " + result.events);
                    }
                if (cancel)
                    {
                    context.cancel(null);
                    result.check(expected);
                    }
                release.complete(null);
                if (!cancel)
                    {
                    result.check(expected);
                    var prior = result.response.getMessage().unpack(BytesValue.class);
                    if (!"blue".equals(BinaryHelper.fromByteString(prior.getValue(), serializer)))
                        {
                        throw new AssertionError("Expected the previous value");
                        }
                    }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (!"green".equals(map.get("sky")))
                    {
                    if (System.nanoTime() >= deadline)
                        {
                        throw new AssertionError("The mutation did not become visible");
                        }
                    Thread.sleep(10);
                    }
                }
            finally
                {
                release.complete(null);
                connection.close();
                channel.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
                }
            result.check(expected);
            System.out.println("Put " + result.events + " on " + result.thread + ", stored " + map.get("sky"));
            }
        }

    private static class Probe implements StreamObserver<NamedCacheResponse>
        {
        final List<String> events = new CopyOnWriteArrayList<>();
        final CompletableFuture<Void> done = new CompletableFuture<>();
        NamedCacheResponse response;
        String thread;

        public void onNext(NamedCacheResponse value)
            {
            response = value;
            events.add("value");
            }

        public void onError(Throwable error)
            {
            thread = Thread.currentThread().getName();
            events.add(Status.fromThrowable(error).getCode().name());
            done.complete(null);
            }

        public void onCompleted()
            {
            thread = Thread.currentThread().getName();
            events.add("complete");
            done.complete(null);
            }

        void check(List<String> expected) throws Exception
            {
            done.get(15, TimeUnit.SECONDS);
            if (!events.equals(expected))
                {
                throw new AssertionError("Unexpected callbacks " + events);
                }
            }
        }
    }
