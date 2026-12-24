<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Extend message catalog

[Trace an Extend request](../protocols/extend.md) · [JSON](extend-messages.json)
· [Check or regenerate the catalog](catalog.md)

For a `Response`, compare [local control work](behavior.md#local-peer-responses),
[name and invocation results](behavior.md#name-and-invocation-results),
[cache results](behavior.md#cache-service-and-cache-results) and
[topic results](behavior.md#topic-service-and-topic-results).

Find the channel's protocol and negotiated version before looking up the
type ID. Use the factory for the receiving TCP peer for MessagingProtocol.
The proxy acceptor and the two NameService acceptor classes have separate
mappings. The other protocols use a shared factory on both peers.
Negative MessagingProtocol IDs identify local control work. A factory's
ability to create a type does not establish when a peer sends it or which
fields it encodes. Code can condition both on the negotiated version.

The handler column identifies the class declaring `onRun(Response)` for a
request and `run()` for other messages. The JSON also records where
`readExternal` and `writeExternal` are declared. Source links point to the
outer Java file. Find the named nested class within that file.

## MessagingProtocol (initiator)

[`Peer.Protocol`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer]

Versions 2–4 · [`TcpInitiator.MessageFactory`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.initiator.TcpInitiator]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| -10 | `EncodedMessage` | [`Peer.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -9 | `Response` | [`Peer.MessageFactory.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -8 | `OpenConnection` | [`Initiator.MessageFactory.OpenConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Initiator] | Same class |
| -7 | `OpenChannel` | [`Peer.MessageFactory.OpenChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -6 | `NotifyStartup` | [`Peer.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -5 | `NotifyShutdown` | [`Peer.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -4 | `CreateChannel` | [`Peer.MessageFactory.CreateChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -3 | `CloseConnection` | [`Peer.MessageFactory.CloseConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -2 | `CloseChannel` | [`Peer.MessageFactory.CloseChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -1 | `AcceptChannel` | [`Peer.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 0 | `OpenConnectionResponse` | [`TcpInitiator.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.initiator.TcpInitiator] | Same class |
| 1 | `OpenConnectionRequest` | [`TcpInitiator.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.initiator.TcpInitiator] | [`Initiator.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Initiator] |
| 3 | `PingRequest` | [`Peer.MessageFactory.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 4 | `PingResponse` | [`Peer.MessageFactory.PingResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 10 | `NotifyConnectionClosed` | [`Peer.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 11 | `OpenChannelRequest` | [`Peer.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 12 | `OpenChannelResponse` | [`Peer.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 13 | `AcceptChannelRequest` | [`Peer.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 14 | `AcceptChannelResponse` | [`Peer.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 20 | `NotifyChannelClosed` | [`Peer.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |

## MessagingProtocol (acceptor)

[`Peer.Protocol`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer]

Versions 2–4 · [`TcpAcceptor.MessageFactory`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| -10 | `EncodedMessage` | [`Peer.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -9 | `Response` | [`Peer.MessageFactory.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -8 | `OpenConnection` | [`Acceptor.MessageFactory.OpenConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] | Same class |
| -7 | `OpenChannel` | [`Peer.MessageFactory.OpenChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -6 | `NotifyStartup` | [`Peer.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -5 | `NotifyShutdown` | [`Peer.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -4 | `CreateChannel` | [`Peer.MessageFactory.CreateChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -3 | `CloseConnection` | [`Peer.MessageFactory.CloseConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -2 | `CloseChannel` | [`Peer.MessageFactory.CloseChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| -1 | `AcceptChannel` | [`Peer.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 0 | `OpenConnectionResponse` | [`TcpAcceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] | [`Acceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] |
| 1 | `OpenConnectionRequest` | [`TcpAcceptor.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] | Same class |
| 3 | `PingRequest` | [`TcpAcceptor.MessageFactory.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] | Same class |
| 4 | `PingResponse` | [`Peer.MessageFactory.PingResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 10 | `NotifyConnectionClosed` | [`Peer.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 11 | `OpenChannelRequest` | [`Peer.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 12 | `OpenChannelResponse` | [`Peer.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 13 | `AcceptChannelRequest` | [`Peer.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 14 | `AcceptChannelResponse` | [`Peer.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |
| 20 | `NotifyChannelClosed` | [`Peer.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] | Same class |

## MessagingProtocol (name-service)

[`Peer.Protocol`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer]

Versions 2–4 · [`NameService.TcpAcceptor.MessageFactory`][com.tangosol.coherence.component.util.NameService]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| -10 | `EncodedMessage` | [`NameService.TcpAcceptor.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -9 | `Response` | [`NameService.TcpAcceptor.MessageFactory.Response`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -8 | `OpenConnection` | [`NameService.TcpAcceptor.MessageFactory.OpenConnection`][com.tangosol.coherence.component.util.NameService] | [`Acceptor.MessageFactory.OpenConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] |
| -7 | `OpenChannel` | [`NameService.TcpAcceptor.MessageFactory.OpenChannel`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.OpenChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -6 | `NotifyStartup` | [`NameService.TcpAcceptor.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -5 | `NotifyShutdown` | [`NameService.TcpAcceptor.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -4 | `CreateChannel` | [`NameService.TcpAcceptor.MessageFactory.CreateChannel`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.CreateChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -3 | `CloseConnection` | [`NameService.TcpAcceptor.MessageFactory.CloseConnection`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.CloseConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -2 | `CloseChannel` | [`NameService.TcpAcceptor.MessageFactory.CloseChannel`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.CloseChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -1 | `AcceptChannel` | [`NameService.TcpAcceptor.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 0 | `OpenConnectionResponse` | [`NameService.TcpAcceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.NameService] | [`Acceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] |
| 1 | `OpenConnectionRequest` | [`NameService.TcpAcceptor.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.NameService] | [`TcpAcceptor.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] |
| 3 | `PingRequest` | [`NameService.TcpAcceptor.MessageFactory.PingRequest`][com.tangosol.coherence.component.util.NameService] | [`TcpAcceptor.MessageFactory.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] |
| 4 | `PingResponse` | [`NameService.TcpAcceptor.MessageFactory.PingResponse`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.PingResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 10 | `NotifyConnectionClosed` | [`NameService.TcpAcceptor.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 11 | `OpenChannelRequest` | [`NameService.TcpAcceptor.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 12 | `OpenChannelResponse` | [`NameService.TcpAcceptor.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 13 | `AcceptChannelRequest` | [`NameService.TcpAcceptor.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 14 | `AcceptChannelResponse` | [`NameService.TcpAcceptor.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 20 | `NotifyChannelClosed` | [`NameService.TcpAcceptor.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.util.NameService] | [`Peer.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |

## MessagingProtocol (cluster-name-service)

[`Cluster.NameService.TcpAcceptor.Protocol`][com.tangosol.coherence.component.net.Cluster]

Versions 2–3 · [`Cluster.NameService.TcpAcceptor.MessageFactory`][com.tangosol.coherence.component.net.Cluster]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| -10 | `EncodedMessage` | [`Cluster.NameService.TcpAcceptor.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.EncodedMessage`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -9 | `Response` | [`Cluster.NameService.TcpAcceptor.MessageFactory.Response`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.Response`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -8 | `OpenConnection` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenConnection`][com.tangosol.coherence.component.net.Cluster] | [`Acceptor.MessageFactory.OpenConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] |
| -7 | `OpenChannel` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenChannel`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.OpenChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -6 | `NotifyStartup` | [`Cluster.NameService.TcpAcceptor.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.NotifyStartup`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -5 | `NotifyShutdown` | [`Cluster.NameService.TcpAcceptor.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.NotifyShutdown`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -4 | `CreateChannel` | [`Cluster.NameService.TcpAcceptor.MessageFactory.CreateChannel`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.CreateChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -3 | `CloseConnection` | [`Cluster.NameService.TcpAcceptor.MessageFactory.CloseConnection`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.CloseConnection`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -2 | `CloseChannel` | [`Cluster.NameService.TcpAcceptor.MessageFactory.CloseChannel`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.CloseChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| -1 | `AcceptChannel` | [`Cluster.NameService.TcpAcceptor.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.AcceptChannel`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 0 | `OpenConnectionResponse` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.net.Cluster] | [`Acceptor.MessageFactory.OpenConnectionResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor] |
| 1 | `OpenConnectionRequest` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.net.Cluster] | [`TcpAcceptor.MessageFactory.OpenConnectionRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] |
| 3 | `PingRequest` | [`Cluster.NameService.TcpAcceptor.MessageFactory.PingRequest`][com.tangosol.coherence.component.net.Cluster] | [`TcpAcceptor.MessageFactory.PingRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor] |
| 4 | `PingResponse` | [`Cluster.NameService.TcpAcceptor.MessageFactory.PingResponse`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.PingResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 10 | `NotifyConnectionClosed` | [`Cluster.NameService.TcpAcceptor.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.NotifyConnectionClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 11 | `OpenChannelRequest` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.OpenChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 12 | `OpenChannelResponse` | [`Cluster.NameService.TcpAcceptor.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.OpenChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 13 | `AcceptChannelRequest` | [`Cluster.NameService.TcpAcceptor.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.AcceptChannelRequest`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 14 | `AcceptChannelResponse` | [`Cluster.NameService.TcpAcceptor.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.AcceptChannelResponse`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |
| 20 | `NotifyChannelClosed` | [`Cluster.NameService.TcpAcceptor.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.net.Cluster] | [`Peer.MessageFactory.NotifyChannelClosed`][com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer] |

## NameServiceProtocol

[`NameServiceProtocol`][com.tangosol.coherence.component.net.extend.protocol.NameServiceProtocol]

Version 1 · [`NameServiceFactory`][com.tangosol.coherence.component.net.extend.messageFactory.NameServiceFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`NameServiceFactory.Response`][com.tangosol.coherence.component.net.extend.messageFactory.NameServiceFactory] | Same class |
| 1 | `LookupRequest` | [`NameServiceFactory.LookupRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NameServiceFactory] | Same class |
| 2 | `BindRequest` | [`NameServiceFactory.BindRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NameServiceFactory] | Same class |

## CacheServiceProtocol

[`CacheServiceProtocol`][com.tangosol.coherence.component.net.extend.protocol.CacheServiceProtocol]

Versions 1–2 · [`CacheServiceFactory`][com.tangosol.coherence.component.net.extend.messageFactory.CacheServiceFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`CacheServiceFactory.Response`][com.tangosol.coherence.component.net.extend.messageFactory.CacheServiceFactory] | Same class |
| 1 | `EnsureCacheRequest` | [`CacheServiceFactory.EnsureCacheRequest`][com.tangosol.coherence.component.net.extend.messageFactory.CacheServiceFactory] | Same class |
| 2 | `DestroyCacheRequest` | [`CacheServiceFactory.DestroyCacheRequest`][com.tangosol.coherence.component.net.extend.messageFactory.CacheServiceFactory] | Same class |

## NamedCacheProtocol

[`NamedCacheProtocol`][com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol]

Versions 2–13 · [`NamedCacheFactory`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`NamedCacheFactory.Response`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 1 | `SizeRequest` | [`NamedCacheFactory.SizeRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 2 | `ContainsKeyRequest` | [`NamedCacheFactory.ContainsKeyRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 3 | `ContainsValueRequest` | [`NamedCacheFactory.ContainsValueRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 4 | `GetRequest` | [`NamedCacheFactory.GetRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 5 | `PutRequest` | [`NamedCacheFactory.PutRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 6 | `RemoveRequest` | [`NamedCacheFactory.RemoveRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 7 | `PutAllRequest` | [`NamedCacheFactory.PutAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 8 | `ClearRequest` | [`NamedCacheFactory.ClearRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 9 | `ContainsAllRequest` | [`NamedCacheFactory.ContainsAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 10 | `RemoveAllRequest` | [`NamedCacheFactory.RemoveAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 11 | `ListenerKeyRequest` | [`NamedCacheFactory.ListenerKeyRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 12 | `ListenerFilterRequest` | [`NamedCacheFactory.ListenerFilterRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 13 | `MapEvent` | [`NamedCacheFactory.MapEvent`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 21 | `GetAllRequest` | [`NamedCacheFactory.GetAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 31 | `LockRequest` | [`NamedCacheFactory.LockRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 32 | `UnlockRequest` | [`NamedCacheFactory.UnlockRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 41 | `QueryRequest` | [`NamedCacheFactory.QueryRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 42 | `IndexRequest` | [`NamedCacheFactory.IndexRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 51 | `AggregateAllRequest` | [`NamedCacheFactory.AggregateAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 52 | `AggregateFilterRequest` | [`NamedCacheFactory.AggregateFilterRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 53 | `InvokeRequest` | [`NamedCacheFactory.InvokeRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 54 | `InvokeAllRequest` | [`NamedCacheFactory.InvokeAllRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 55 | `InvokeFilterRequest` | [`NamedCacheFactory.InvokeFilterRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 56 | `NoStorageMembers` | [`NamedCacheFactory.NoStorageMembers`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 61 | `ReadyRequest` | [`NamedCacheFactory.ReadyRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 62 | `ContinuousAggregationRequest` | [`NamedCacheFactory.ContinuousAggregationRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |
| 1000 | `PartialResponse` | [`NamedCacheFactory.PartialResponse`][com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory] | Same class |

## InvocationServiceProtocol

[`InvocationServiceProtocol`][com.tangosol.coherence.component.net.extend.protocol.InvocationServiceProtocol]

Version 1 · [`InvocationServiceFactory`][com.tangosol.coherence.component.net.extend.messageFactory.InvocationServiceFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`InvocationServiceFactory.Response`][com.tangosol.coherence.component.net.extend.messageFactory.InvocationServiceFactory] | Same class |
| 1 | `InvocationRequest` | [`InvocationServiceFactory.InvocationRequest`][com.tangosol.coherence.component.net.extend.messageFactory.InvocationServiceFactory] | Same class |

## TopicServiceProtocol

[`TopicServiceProtocol`][com.tangosol.coherence.component.net.extend.protocol.TopicServiceProtocol]

Version 1 · [`TopicServiceFactory`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`BaseTopicMessageFactory.TopicsResponse`][com.tangosol.coherence.component.net.extend.messageFactory.BaseTopicMessageFactory] | Same class |
| 1 | `ChannelCountRequest` | [`TopicServiceFactory.ChannelCountRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 3 | `DestroyTopicRequest` | [`TopicServiceFactory.DestroyTopicRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 4 | `EnsureChannelCountRequest` | [`TopicServiceFactory.EnsureChannelCountRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 5 | `EnsureTopicRequest` | [`TopicServiceFactory.EnsureTopicRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 6 | `GetSubscriberGroupsRequest` | [`TopicServiceFactory.GetSubscriberGroupsRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 8 | `EnsurePublisherRequest` | [`TopicServiceFactory.EnsurePublisherRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | Same class |
| 9 | `EnsureSubscriberRequest` | [`TopicServiceFactory.EnsureSubscriberRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | [`TopicServiceFactory.BaseEnsureSubscriberRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] |
| 12 | `EnsureSimpleSubscriberRequest` | [`TopicServiceFactory.EnsureSimpleSubscriberRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] | [`TopicServiceFactory.BaseEnsureSubscriberRequest`][com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory] |

## NamedTopicProtocol

[`NamedTopicProtocol`][com.tangosol.coherence.component.net.extend.protocol.NamedTopicProtocol]

Version 1 · [`NamedTopicFactory`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory]

| ID | Registered name | Message class | Handler owner |
| ---: | --- | --- | --- |
| 0 | `Response` | [`BaseTopicMessageFactory.TopicsResponse`][com.tangosol.coherence.component.net.extend.messageFactory.BaseTopicMessageFactory] | Same class |
| 1 | `GetRemainingMessagesRequest` | [`NamedTopicFactory.GetRemainingMessagesRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 2 | `EnsureSubscriberGroupRequest` | [`NamedTopicFactory.EnsureSubscriberGroupRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 3 | `DestroySubscriberGroupRequest` | [`NamedTopicFactory.DestroySubscriberGroupRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 4 | `DestroyEvent` | [`NamedTopicFactory.DestroyEvent`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 6 | `PublisherEvent` | [`NamedTopicFactory.PublisherEvent`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 7 | `PublishRequest` | [`NamedTopicFactory.PublishRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 10 | `InitializeSubscriptionRequest` | [`NamedTopicFactory.InitializeSubscriptionRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 11 | `EnsureSubscriptionRequest` | [`NamedTopicFactory.EnsureSubscriptionRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 12 | `GetSubscriptionRequest` | [`NamedTopicFactory.GetSubscriptionRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 13 | `GetOwnedChannelsRequest` | [`NamedTopicFactory.GetOwnedChannelsRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 14 | `ReceiveRequest` | [`NamedTopicFactory.ReceiveRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 16 | `PeekRequest` | [`NamedTopicFactory.PeekRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 17 | `CommitRequest` | [`NamedTopicFactory.CommitRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 19 | `IsCommitedRequest` | [`NamedTopicFactory.IsCommitedRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 20 | `GetLastCommitedRequest` | [`NamedTopicFactory.GetLastCommitedRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 21 | `GetHeadsRequest` | [`NamedTopicFactory.GetHeadsRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 22 | `GetTailsRequest` | [`NamedTopicFactory.GetTailsRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 23 | `SeekRequest` | [`NamedTopicFactory.SeekRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 24 | `HeartbeatRequest` | [`NamedTopicFactory.HeartbeatRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 25 | `SubscriberEvent` | [`NamedTopicFactory.SubscriberChannelEvent`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |
| 26 | `SimpleReceiveRequest` | [`NamedTopicFactory.SimpleReceiveRequest`][com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory] | Same class |

[com.tangosol.coherence.component.net.Cluster]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java
[com.tangosol.coherence.component.net.extend.message.Request]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Request.java
[com.tangosol.coherence.component.net.extend.message.Response]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/Response.java
[com.tangosol.coherence.component.net.extend.message.request.CacheServiceRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/request/CacheServiceRequest.java
[com.tangosol.coherence.component.net.extend.message.request.TopicServiceRequest]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/message/request/TopicServiceRequest.java
[com.tangosol.coherence.component.net.extend.messageFactory.BaseTopicMessageFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/BaseTopicMessageFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.CacheServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/CacheServiceFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.InvocationServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/InvocationServiceFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.NameServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NameServiceFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.NamedCacheFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedCacheFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.NamedTopicFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/NamedTopicFactory.java
[com.tangosol.coherence.component.net.extend.messageFactory.TopicServiceFactory]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/messageFactory/TopicServiceFactory.java
[com.tangosol.coherence.component.net.extend.protocol.CacheServiceProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/CacheServiceProtocol.java
[com.tangosol.coherence.component.net.extend.protocol.InvocationServiceProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/InvocationServiceProtocol.java
[com.tangosol.coherence.component.net.extend.protocol.NameServiceProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/NameServiceProtocol.java
[com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/NamedCacheProtocol.java
[com.tangosol.coherence.component.net.extend.protocol.NamedTopicProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/NamedTopicProtocol.java
[com.tangosol.coherence.component.net.extend.protocol.TopicServiceProtocol]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/protocol/TopicServiceProtocol.java
[com.tangosol.coherence.component.util.NameService]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/NameService.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/Peer.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Acceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Acceptor.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.Initiator]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/Initiator.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/acceptor/TcpAcceptor.java
[com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.initiator.TcpInitiator]: ../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/util/daemon/queueProcessor/service/peer/initiator/TcpInitiator.java
