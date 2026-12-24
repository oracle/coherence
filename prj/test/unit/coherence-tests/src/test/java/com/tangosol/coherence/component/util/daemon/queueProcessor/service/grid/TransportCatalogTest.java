/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.oracle.coherence.common.internal.net.ProtocolIdentifiers;
import com.oracle.coherence.common.internal.net.socketbus.AbstractSocketBus;
import com.oracle.coherence.common.internal.net.socketbus.BufferedSocketBus;
import com.oracle.coherence.common.internal.net.socketbus.SocketBusDriver;
import com.oracle.coherence.common.internal.net.socketbus.SocketMessageBus;
import com.oracle.coherence.common.io.BufferSequence;
import com.oracle.coherence.common.io.SingleBufferSequence;
import com.oracle.coherence.common.net.TcpSocketProvider;

import com.tangosol.coherence.component.net.Cluster;
import com.tangosol.coherence.component.net.Member;
import com.tangosol.coherence.component.net.Packet;
import com.tangosol.io.ByteArrayReadBuffer;

import org.junit.Test;

import java.io.IOException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Inventory the packet dispatch and TCP message bus framing exposed by this checkout.
 */
public class TransportCatalogTest
    {
    @Test
    public void shouldMatchCheckedInCatalog()
            throws Exception
        {
        var packets = inspectPackets();
        var trints  = constants(Packet.class, "TRINT_");
        var bus     = inspectBus();

        check("transport-formats.md", markdown(packets, trints, bus));
        check("transport-formats.json", json(packets, trints, bus));
        }

    private static List<PacketFormat> inspectPackets()
            throws Exception
        {
        var packets = new ArrayList<PacketFormat>();
        for (Constant constant : constants(Packet.class, "TYPE_"))
            {
            int        type  = constant.value();
            ByteBuffer bytes = ByteBuffer.allocate(64).putInt(type);
            switch (type)
                {
                case Packet.TYPE_DIRECTED_ONE, Packet.TYPE_SEQUEL_ONE -> bytes.putShort((short) MEMBER_ID);
                case Packet.TYPE_DIRECTED_FEW, Packet.TYPE_SEQUEL_FEW ->
                    bytes.put((byte) 1).putShort((short) MEMBER_ID);
                case Packet.TYPE_DIRECTED_MANY ->
                    bytes.put((byte) 1).putInt(Member.calcByteMask(MEMBER_ID)).putShort((short) 1);
                case Packet.TYPE_SEQUEL_MANY -> bytes.put((byte) 1).putInt(Member.calcByteMask(MEMBER_ID));
                default ->
                    {
                    // zero-filled fields suffice for the remaining packet headers
                    }
                }

            var input = new ByteArrayReadBuffer(bytes.array()).getBufferInput();
            String handler = switch (type)
                {
                case Packet.TYPE_NAME_SERVICE   -> "Cluster.NameService.onDatagramLookup";
                case Packet.TYPE_TEST_MULTICAST -> "Cluster.PacketListenerBU.onPacket";
                default                        -> null;
                };
            Class<?> source;
            String   decoder = null;
            if (handler == null)
                {
                Packet packet = Packet.instantiate(input, MEMBER_ID);
                assertEquals(constant.name(), type, packet.getPacketType());
                source  = packet.getClass();
                decoder = source.getName();
                }
            else
                {
                assertThrows(constant.name(), IOException.class, () -> Packet.instantiate(input, MEMBER_ID));
                source = Cluster.class;
                }
            packets.add(new PacketFormat(constant, decoder, handler, source));
            }
        assertEquals("Unique packet IDs", packets.size(), packets.stream()
                .map(packet -> packet.constant().value()).distinct().count());
        packets.sort(Comparator.comparingInt(packet -> packet.constant().value()));
        return packets;
        }

    private static BusFormat inspectBus()
            throws Exception
        {
        try (var ordinary = new FormatBus(SocketBusDriver.PeerIdentityMode.DISABLED);
             var identity = new FormatBus(SocketBusDriver.PeerIdentityMode.ENABLED))
            {
            int minimum = ordinary.getMinimumProtocolVersion();
            int maximum = ordinary.getMaximumProtocolVersion();
            int withId  = identity.getMaximumProtocolVersion();
            int id      = ordinary.getProtocolIdentifier();
            assertEquals(ProtocolIdentifiers.SOCKET_MESSAGE_BUS, id);
            assertEquals(id, identity.getProtocolIdentifier());
            assertEquals(minimum, identity.getMinimumProtocolVersion());

            var versions = new ArrayList<BusVersion>();
            for (int version = minimum; version <= Math.max(maximum, withId); version++)
                {
                var bus        = version <= maximum ? ordinary : identity;
                var connection = bus.new FormatConnection(version);
                int header     = connection.getMessageHeaderSize();
                int receipt    = connection.getReceiptSize();
                long size      = (long) Integer.MAX_VALUE + 1;

                assertEquals(size - 1, bodyLength(connection.header(size - 1)));
                assertThrows(UnsupportedOperationException.class, () -> connection.header(-1));
                boolean wide;
                try
                    {
                    assertEquals(size, bodyLength(connection.header(size)));
                    wide = true;
                    }
                catch (UnsupportedOperationException e)
                    {
                    wide = false;
                    }
                versions.add(new BusVersion(version, header, receipt, wide ? Long.BYTES : Integer.BYTES,
                        identity.usesPeerIdentity(version)));
                }
            var codes = new ArrayList<>(constants(AbstractSocketBus.class, "CONNECT_"));
            codes.addAll(constants(BufferedSocketBus.class, "MSG_"));
            codes.addAll(constants(BufferedSocketBus.class, "SYNC_CMD_"));
            return new BusFormat(id, minimum, maximum, withId, codes, versions);
            }
        }

    private static long bodyLength(ByteBuffer header)
        {
        return header.remaining() == Integer.BYTES ? header.getInt() : header.getLong();
        }

    private static List<Constant> constants(Class<?> owner, String prefix)
            throws ReflectiveOperationException
        {
        var constants = new ArrayList<Constant>();
        for (var field : owner.getDeclaredFields())
            {
            int modifiers = field.getModifiers();
            if (field.getName().startsWith(prefix) && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers))
                {
                field.setAccessible(true);
                constants.add(new Constant(field.getName(), ((Number) field.get(null)).intValue(), owner));
                }
            }
        assertTrue(owner.getSimpleName() + " has constants with prefix " + prefix, !constants.isEmpty());
        constants.sort(Comparator.comparing(Constant::name));
        return constants;
        }

    private static String markdown(List<PacketFormat> packets, List<Constant> trints, BusFormat bus)
        {
        var out = new StringBuilder(format("""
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

                [Packet.instantiate](%s) reads the four-byte packet type. The
                name-service lookup and multicast binding marker take separate paths.

                | Constant | ID | Decoder or handler |
                | --- | --- | --- |
                """, source(Packet.class)));
        for (PacketFormat packet : packets)
            {
            var constant = packet.constant();
            String name  = packet.decoder() == null ? packet.handler() : packet.source().getSimpleName();
            out.append(format("| `%s` | `%s` | [`%s`](%s) |\n",
                    constant.name(), hex(constant.value()), name, source(packet.source())));
            }

        out.append("""

                ### Three-byte integers

                TCMP uses unsigned three-byte integers for counters and packet identifiers
                within a datagram. `Packet.translateTrint` reconstructs a long ID around
                the caller's reference value.

                | Constant | Value |
                | --- | ---: |
                """);
        for (Constant constant : trints)
            {
            out.append(format("| `%s` | `%s` |\n", constant.name(), hex(constant.value())));
            }

        out.append(format("""

                ## TCP message bus

                [SocketMessageBus](%s) identifies itself with
                [`SOCKET_MESSAGE_BUS`](%s) (`%s`).
                [AbstractSocketBus](%s) negotiates the highest version both peers
                support. The default driver advertises versions %d through %d.
                Drivers that enable peer identity advertise an upper limit of %d.

                | Version | Frame header (bytes) | Signed body length (bytes) | Receipt frame (bytes) | Peer identity |
                | ---: | ---: | ---: | ---: | --- |
                """, source(SocketMessageBus.class), source(ProtocolIdentifiers.class), hex(bus.id()),
                        source(AbstractSocketBus.class), bus.minimum(), bus.maximum(), bus.identityMaximum()));
        for (BusVersion version : bus.versions())
            {
            out.append(format("| %d | %d | %d | %d | %s |\n", version.version(), version.header(),
                    version.lengthBytes(), version.receipt(), version.identity() ? "Bus UUID" : "Endpoint"));
            }
        out.append("""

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
                """);
        for (Constant constant : bus.codes())
            {
            String kind = constant.name().startsWith("CONNECT_") ? "Connection type"
                    : constant.name().startsWith("MSG_") ? "Control message" : "Sync command";
            out.append(format("| %s | `%s` | %d | [%s](%s) |\n", kind,
                    constant.name(), constant.value(), constant.owner().getSimpleName(), source(constant.owner())));
            }
        return out.toString();
        }

    private static String json(List<PacketFormat> packets, List<Constant> trints, BusFormat bus)
        {
        String packetRows = packets.stream().map(packet -> {
            var constant = packet.constant();
            return format("    {\"name\":\"%s\",\"id\":%d,\"hex\":\"%s\",\"decoder\":%s,\"handler\":%s,\"source\":\"%s\"}",
                    constant.name(), constant.value(), hex(constant.value()),
                    jsonString(packet.decoder()), jsonString(packet.handler()), source(packet.source()));
        }).collect(Collectors.joining(",\n"));
        String versionRows = bus.versions().stream().map(version ->
                format("      {\"version\":%d,\"headerBytes\":%d,\"lengthBytes\":%d,\"receiptFrameBytes\":%d,\"peerIdentity\":%s}",
                        version.version(), version.header(), version.lengthBytes(), version.receipt(),
                        version.identity())).collect(Collectors.joining(",\n"));

        return format("""
                {
                  "schemaVersion": 1,
                  "packets": [
                %s
                  ],
                  "trintConstants": [
                %s
                  ],
                  "socketMessageBus": {
                    "protocolId": %d,
                    "minimumVersion": %d,
                    "defaultMaximumVersion": %d,
                    "peerIdentityMaximumVersion": %d,
                    "framingConstants": [
                %s
                    ],
                    "versions": [
                %s
                    ]
                  }
                }
                """, packetRows, jsonConstants(trints, "    "), bus.id(), bus.minimum(), bus.maximum(),
                bus.identityMaximum(), jsonConstants(bus.codes(), "      "), versionRows);
        }

    private static String jsonConstants(List<Constant> constants, String indent)
        {
        return constants.stream().map(constant ->
                indent + format("{\"name\":\"%s\",\"value\":%d,\"source\":\"%s\"}",
                        constant.name(), constant.value(), source(constant.owner())))
                .collect(Collectors.joining(",\n"));
        }

    private static String jsonString(String value)
        {
        // values come from Java class and member names
        return value == null ? "null" : "\"" + value + "\"";
        }

    private static String source(Class<?> type)
        {
        String module = type.getName().startsWith("com.tangosol.coherence.component.")
                ? "coherence-core-components" : "coherence-core";
        return "../../../" + module + "/src/main/java/" + type.getName().replace('.', '/') + ".java";
        }

    private static String hex(int value)
        {
        return format("0x%08X", value);
        }

    private static String format(String template, Object... args)
        {
        return String.format(Locale.ROOT, template, args);
        }

    private static void check(String name, String expected)
            throws IOException
        {
        Path file = REFERENCE.resolve(name);
        if (Boolean.getBoolean("coherence.catalog.update"))
            {
            Files.writeString(file, expected);
            }
        else
            {
            assertEquals(name + " differs. Review the transport change and regenerate with "
                    + "-Dcoherence.catalog.update=true.", expected, Files.readString(file).replace("\r\n", "\n"));
            }
        }

    private record Constant(String name, int value, Class<?> owner)
        {
        }

    private record PacketFormat(Constant constant, String decoder, String handler, Class<?> source)
        {
        }

    private record BusVersion(int version, int header, int receipt, int lengthBytes, boolean identity)
        {
        }

    private record BusFormat(int id, int minimum, int maximum, int identityMaximum,
                             List<Constant> codes, List<BusVersion> versions)
        {
        }

    private static final class FormatBus
            extends SocketMessageBus
            implements AutoCloseable
        {
        FormatBus(SocketBusDriver.PeerIdentityMode mode)
                throws IOException
            {
            this(new SocketBusDriver(new SocketBusDriver.DefaultDependencies()
                    .setMessageBusProtocol("tmb")
                    .setMemoryBusProtocol("trb")
                    .setSocketProvider(TcpSocketProvider.INSTANCE)
                    .isCrcEnabled(false), mode));
            }

        private FormatBus(SocketBusDriver driver)
                throws IOException
            {
            super(driver, driver.resolveSocketEndPoint("tmb://127.0.0.1:0"));
            }

        @Override
        protected short getMinimumProtocolVersion()
            {
            return super.getMinimumProtocolVersion();
            }

        @Override
        protected short getMaximumProtocolVersion()
            {
            return super.getMaximumProtocolVersion();
            }

        @Override
        protected int getProtocolIdentifier()
            {
            return super.getProtocolIdentifier();
            }

        @Override
        protected boolean usesPeerIdentity(int version)
            {
            return super.usesPeerIdentity(version);
            }

        @Override
        public void close()
            {
            // release the bound loopback socket without opening a bus or dispatcher
            halt();
            }

        private final class FormatConnection
                extends MessageConnection
            {
            FormatConnection(int version)
                {
                super(FormatBus.this.getSocketDriver().resolveSocketEndPoint("tmb://127.0.0.1:1"));
                setProtocolVersion(version);
                }

            ByteBuffer header(long length)
                    throws Exception
                {
                var method = MessageConnection.class.getDeclaredMethod("prepareHeader", BufferSequence.class);
                method.setAccessible(true);

                // represent the body length without allocating or sending a large payload
                var body = new SingleBufferSequence(null, ByteBuffer.allocate(0))
                    {
                    @Override
                    public long getLength()
                        {
                        return length;
                        }
                    };
                try
                    {
                    return (ByteBuffer) method.invoke(this, body);
                    }
                catch (InvocationTargetException e)
                    {
                    if (e.getCause() instanceof RuntimeException cause)
                        {
                        throw cause;
                        }
                    throw e;
                    }
                }

            @Override
            protected int getReceiptSize()
                {
                return super.getReceiptSize();
                }
            }
        }

    private static final int MEMBER_ID = 1;

    private static final Path REFERENCE = Path.of(System.getProperty("basedir", "."))
            .resolve("../../../docs/internals/reference").toAbsolutePath().normalize();
    }
