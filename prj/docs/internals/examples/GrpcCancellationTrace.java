/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Message;
import com.google.protobuf.StringValue;

import com.oracle.coherence.grpc.client.common.GrpcConnection;
import com.oracle.coherence.grpc.client.common.GrpcRemoteCacheService;
import com.oracle.coherence.grpc.client.common.v1.GrpcConnectionV1;
import com.oracle.coherence.grpc.messages.common.v1.Complete;
import com.oracle.coherence.grpc.messages.common.v1.ErrorMessage;
import com.oracle.coherence.grpc.messages.common.v1.HeartbeatMessage;
import com.oracle.coherence.grpc.messages.proxy.v1.InitResponse;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyRequest;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyResponse;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceGrpc;

import com.tangosol.internal.net.grpc.DefaultRemoteGrpcCacheServiceDependencies;
import com.tangosol.io.DefaultSerializer;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.RequestIncompleteException;
import com.tangosol.util.UUID;

import io.grpc.Context;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;

import java.util.ArrayList;
import java.util.List;

/** Compare a per-request terminal reply with cancellation of a live subChannel. */
public class GrpcCancellationTrace
    {
    public static void main(String[] args) throws Exception
        {
        String name = InProcessServerBuilder.generateName();
        var peer = new Peer();
        var server = InProcessServerBuilder.forName(name).directExecutor().addService(peer).build().start();
        var channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try (var context = Context.current().withCancellation())
            {
            var service = new GrpcRemoteCacheService();
            service.setCluster(CacheFactory.getCluster());
            var deps = new GrpcConnection.DefaultDependencies("Trace", new DefaultRemoteGrpcCacheServiceDependencies(),
                    channel, 1, 1, new DefaultSerializer());
            var connection = new GrpcConnectionV1(service, deps, StringValue.class);
            context.run(connection::connect);

            var complete = new Probe();
            var rejected = new Probe();
            var pending  = new Probe();
            var heartbeat = new Probe();
            var noAck = new Probe();
            var awaitingAck = new Probe();
            connection.poll(StringValue.of("complete"), complete);
            connection.poll(StringValue.of("reject"), rejected);
            connection.poll(StringValue.of("hold"), pending);
            connection.poll(HeartbeatMessage.newBuilder().setAck(true).build(), heartbeat);
            complete.check("result", "complete");
            rejected.check("request error");
            pending.check("result");

            connection.poll(HeartbeatMessage.newBuilder().setAck(false).build(), noAck);
            heartbeat.check("ack", "complete");
            noAck.check("complete");
            connection.poll(HeartbeatMessage.newBuilder().setAck(true).build(), awaitingAck);
            awaitingAck.check();
            if (peer.ackRequests != 2 || connection.getHeartbeatsAcked() != 1)
                {
                throw new AssertionError("Expected two acknowledgment requests and one reply");
                }

            // cancel the context that opened the stream after one result but before its completion
            context.cancel(null);
            complete.check("result", "complete");
            rejected.check("request error");
            System.out.println("Completed request: " + complete.events);
            System.out.println("Rejected request:  " + rejected.events);
            System.out.println("Pending request:   " + pending.events);
            System.out.println("Acknowledged heartbeat: " + heartbeat.events);
            System.out.println("No-ack heartbeat: " + noAck.events);
            System.out.println("Heartbeat awaiting acknowledgment: " + awaitingAck.events);
            if (connection.isConnected() || peer.status != Status.Code.CANCELLED)
                {
                throw new AssertionError("Expected stream cancellation on both sides");
                }
            pending.check("result", "CANCELLED");
            heartbeat.check("ack", "complete");
            noAck.check("complete");
            awaitingAck.check("CANCELLED");
            }
        finally
            {
            channel.shutdownNow();
            server.shutdownNow();
            }
        }

    private static class Probe implements StreamObserver<Message>
        {
        public void onNext(Message value)
            {
            events.add(value instanceof HeartbeatMessage ? "ack" : ((StringValue) value).getValue());
            }

        public void onError(Throwable error)
            {
            events.add(error instanceof RequestIncompleteException
                    ? "request error" : Status.fromThrowable(error).getCode().name());
            }

        public void onCompleted()
            {
            events.add("complete");
            }

        void check(String... expected)
            {
            if (!events.equals(List.of(expected)))
                {
                throw new AssertionError("Expected " + List.of(expected) + " but observed " + events);
                }
            }

        final List<String> events = new ArrayList<>();
        }

    // the peer scripts the replies but uses the generated bidirectional RPC
    private static class Peer extends ProxyServiceGrpc.ProxyServiceImplBase
        {
        public StreamObserver<ProxyRequest> subChannel(StreamObserver<ProxyResponse> replies)
            {
            return new StreamObserver<>()
                {
                public void onNext(ProxyRequest request)
                    {
                    var reply = ProxyResponse.newBuilder().setId(request.getId());
                    if (request.hasInit())
                        {
                        replies.onNext(reply.setInit(InitResponse.newBuilder().setProtocolVersion(1)
                                .setUuid(ByteString.copyFrom(new UUID().toByteArray()))).build());
                        }
                    else if (request.hasHeartbeat())
                        {
                        // acknowledge only the first request and leave the next waiting for cancellation
                        if (request.getHeartbeat().getAck() && ++ackRequests == 1)
                            {
                            replies.onNext(reply.setHeartbeat(HeartbeatMessage.getDefaultInstance()).build());
                            }
                        }
                    else if (request.getMessage().equals(Any.pack(StringValue.of("reject"))))
                        {
                        replies.onNext(reply.setError(ErrorMessage.newBuilder().setMessage("rejected")).build());
                        }
                    else
                        {
                        replies.onNext(reply.setMessage(Any.pack(StringValue.of("result"))).build());
                        if (request.getMessage().equals(Any.pack(StringValue.of("complete"))))
                            {
                            replies.onNext(reply.setComplete(Complete.getDefaultInstance()).build());
                            }
                        }
                    }

                public void onError(Throwable error)
                    {
                    status = Status.fromThrowable(error).getCode();
                    }

                public void onCompleted()
                    {
                    replies.onCompleted();
                    }
                };
            }

        int ackRequests;
        Status.Code status;
        }
    }
