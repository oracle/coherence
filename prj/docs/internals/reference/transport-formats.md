<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Transport formats

This inventory describes the formats implemented in this checkout. See
[member transport](../protocols/transport.md) for the send and receive paths
and [the JSON inventory](transport-formats.json) for the same identifiers
and limits in machine-readable form.

## TCMP packet types

[Packet.instantiate](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Packet.java) reads the four-byte packet type. The
name-service lookup and multicast binding marker take separate paths.

| Constant | ID | Decoder or handler |
| --- | --- | --- |
| `TYPE_DIAGNOSTIC` | `0x0DDF00D0` | [`DiagnosticPacket`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/DiagnosticPacket.java) |
| `TYPE_ACK` | `0x0DDF00D1` | [`Ack`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/notifyPacket/Ack.java) |
| `TYPE_BROADCAST` | `0x0DDF00D2` | [`Broadcast`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Broadcast.java) |
| `TYPE_DIRECTED_FEW` | `0x0DDF00D3` | [`Directed`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Directed.java) |
| `TYPE_DIRECTED_MANY` | `0x0DDF00D4` | [`Directed`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Directed.java) |
| `TYPE_DIRECTED_ONE` | `0x0DDF00D5` | [`Directed`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Directed.java) |
| `TYPE_REQUEST` | `0x0DDF00D6` | [`Request`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/notifyPacket/Request.java) |
| `TYPE_SEQUEL_FEW` | `0x0DDF00D7` | [`Sequel`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Sequel.java) |
| `TYPE_SEQUEL_MANY` | `0x0DDF00D8` | [`Sequel`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Sequel.java) |
| `TYPE_SEQUEL_ONE` | `0x0DDF00D9` | [`Sequel`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/packet/messagePacket/Sequel.java) |
| `TYPE_NAME_SERVICE` | `0x0DDF00DA` | [`Cluster.NameService.onDatagramLookup`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) |
| `TYPE_TEST_MULTICAST` | `0x74657374` | [`Cluster.PacketListenerBU.onPacket`](../../../coherence-core-components/src/main/java/com/tangosol/coherence/component/net/Cluster.java) |

### Three-byte integers

TCMP uses unsigned three-byte integers for counters and packet identifiers
within a datagram. `Packet.translateTrint` reconstructs a long ID around
the caller's reference value.

| Constant | Value |
| --- | ---: |
| `TRINT_DOMAIN_SPAN` | `0x01000000` |
| `TRINT_MAX_VALUE` | `0x00FFFFFF` |
| `TRINT_MAX_VARIANCE` | `0x00800000` |

## TCP message bus

[SocketMessageBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/SocketMessageBus.java) identifies itself with
[`SOCKET_MESSAGE_BUS`](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/ProtocolIdentifiers.java) (`0x5AC1E001`).
[AbstractSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java) negotiates the highest version both peers
support. The default driver advertises versions 0 through 5.
Drivers that enable peer identity advertise an upper limit of 6.

| Version | Frame header (bytes) | Signed body length (bytes) | Receipt frame (bytes) | Peer identity |
| ---: | ---: | ---: | ---: | --- |
| 0 | 4 | 4 | 13 | Endpoint |
| 1 | 4 | 4 | 13 | Endpoint |
| 2 | 4 | 4 | 13 | Endpoint |
| 3 | 4 | 4 | 13 | Endpoint |
| 4 | 4 | 4 | 13 | Endpoint |
| 5 | 16 | 8 | 25 | Endpoint |
| 6 | 16 | 8 | 25 | Bus UUID |

The legacy signed four-byte length limits a data frame body to
`Integer.MAX_VALUE` bytes. The newer header uses a signed eight-byte
length followed by a four-byte body CRC and a four-byte header CRC.
These are field widths. Buffer and memory availability constrain usable
message sizes.

A negative body length marks a control frame. Its first body byte
identifies the control message. Connect types are carried in the
introduction, starting in version 1. Sync commands are carried in the
sync frame, starting in version 3.

| Field | Constant | Value | Source |
| --- | --- | ---: | --- |
| Connection type | `CONNECT_MIGRATE` | 1 | [AbstractSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java) |
| Connection type | `CONNECT_NEW` | 0 | [AbstractSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/AbstractSocketBus.java) |
| Control message | `MSG_RECEIPT` | 1 | [BufferedSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) |
| Control message | `MSG_SYNC` | 2 | [BufferedSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) |
| Sync command | `SYNC_CMD_DUMP` | 1 | [BufferedSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) |
| Sync command | `SYNC_CMD_NONE` | 0 | [BufferedSocketBus](../../../coherence-core/src/main/java/com/oracle/coherence/common/internal/net/socketbus/BufferedSocketBus.java) |
