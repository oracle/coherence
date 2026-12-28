/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.grpc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.EnumDescriptor;
import com.google.protobuf.Descriptors.EnumValueDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FileDescriptor;

import com.oracle.coherence.grpc.messages.cache.v0.Messages;
import com.oracle.coherence.grpc.messages.cache.v1.CacheServiceMessagesV1;
import com.oracle.coherence.grpc.messages.common.v1.CommonMessagesV1;
import com.oracle.coherence.grpc.messages.concurrent.queue.v1.QueueServiceMessagesV1;
import com.oracle.coherence.grpc.messages.proxy.v1.ProxyServiceMessagesV1;
import com.oracle.coherence.grpc.messages.topic.v1.TopicServiceMessagesV1;
import com.oracle.coherence.grpc.services.cache.v0.Services;
import com.oracle.coherence.grpc.services.proxy.v1.ProxyServiceV1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Checks the checked-in gRPC wire reference against the compiled protobuf descriptors.
 *
 * @author Aleks Seovic  2026.12.23
 * @since 27.01
 */
class GrpcMessageCatalogTest
    {
    @Test
    void shouldMatchCheckedInCatalog() throws IOException
        {
        List<FileDescriptor> descriptors = Stream.of(
                Messages.getDescriptor(), Services.getDescriptor(), CacheServiceMessagesV1.getDescriptor(),
                CommonMessagesV1.getDescriptor(), QueueServiceMessagesV1.getDescriptor(),
                ProxyServiceMessagesV1.getDescriptor(), ProxyServiceV1.getDescriptor(), TopicServiceMessagesV1.getDescriptor())
                .sorted(Comparator.comparing(FileDescriptor::getPackage).thenComparing(FileDescriptor::getName))
                .toList();

        try (var paths = Files.walk(MODULE.resolve("src/main/proto")))
            {
            assertEquals(
                    paths.filter(path -> path.toString().endsWith(".proto"))
                            .map(path -> MODULE.resolve("src/main/proto").relativize(path).toString().replace('\\', '/'))
                            .sorted().toList(),
                    descriptors.stream().map(FileDescriptor::getName).sorted().toList(),
                    "Add each Coherence protobuf source file to the catalog");
            }

        List<Protocol> protocols = List.of(
                new Protocol(NamedCacheProtocol.PROTOCOL_NAME, NamedCacheProtocol.SUPPORTED_VERSION,
                        NamedCacheProtocol.VERSION, "coherence.cache.v1", protocolSource("NamedCacheProtocol")),
                new Protocol(NamedQueueProtocol.PROTOCOL_NAME, NamedQueueProtocol.SUPPORTED_VERSION,
                        NamedQueueProtocol.VERSION, "coherence.concurrent.queue.v1", protocolSource("NamedQueueProtocol")),
                new Protocol(NamedTopicProtocol.PROTOCOL_NAME, NamedTopicProtocol.SUPPORTED_VERSION,
                        NamedTopicProtocol.VERSION, "coherence.topic.v1", protocolSource("NamedTopicProtocol")));

        List<ProtoFile> files = descriptors.stream().map(GrpcMessageCatalogTest::inspect).toList();
        compareOrUpdate("grpc-messages.md", markdown(protocols, files));
        compareOrUpdate("grpc-messages.json", json(protocols, files));
        }

    private static ProtoFile inspect(FileDescriptor file)
        {
        List<Descriptor> messages = messages(file.getMessageTypes()).toList();
        var enums = Stream.concat(file.getEnumTypes().stream(), messages.stream().flatMap(m -> m.getEnumTypes().stream()))
                .map(GrpcMessageCatalogTest::inspect).toList();
        var rpcs = file.getServices().stream()
                .flatMap(service -> service.getMethods().stream()
                        .map(method -> new Rpc("/" + service.getFullName() + "/" + method.getName(),
                                method.getInputType().getFullName(), method.getOutputType().getFullName(),
                                method.isClientStreaming(), method.isServerStreaming())))
                .toList();
        var types = messages.stream()
                .map(message -> new Message(message.getFullName(),
                        message.getFields().stream().sorted(Comparator.comparingInt(FieldDescriptor::getNumber))
                                .map(GrpcMessageCatalogTest::inspect).toList()))
                .toList();
        return new ProtoFile(file.getPackage(), "../../../coherence-grpc/src/main/proto/" + file.getName(), rpcs, types, enums);
        }

    private static Stream<Descriptor> messages(Collection<Descriptor> descriptors)
        {
        return descriptors.stream()
                .filter(message -> !message.getOptions().getMapEntry())
                .flatMap(message -> Stream.concat(Stream.of(message), messages(message.getNestedTypes())));
        }

    private static ProtoEnum inspect(EnumDescriptor type)
        {
        return new ProtoEnum(type.getFullName(), type.getValues().stream()
                .sorted(Comparator.comparingInt(EnumValueDescriptor::getNumber))
                .map(value -> new EnumValue(value.getName(), value.getNumber())).toList());
        }

    private static Field inspect(FieldDescriptor field)
        {
        var oneof = field.getRealContainingOneof();
        return new Field(field.getName(), field.getNumber(), type(field),
                field.isRepeated() && !field.isMapField(), field.toProto().getProto3Optional(),
                oneof == null ? null : oneof.getName());
        }

    private static String type(FieldDescriptor field)
        {
        if (field.isMapField())
            {
            var entry = field.getMessageType();
            return "map<" + type(entry.findFieldByNumber(1)) + ", " + type(entry.findFieldByNumber(2)) + ">";
            }
        return switch (field.getType())
            {
            case MESSAGE, GROUP -> field.getMessageType().getFullName();
            case ENUM -> field.getEnumType().getFullName();
            default -> field.getType().name().toLowerCase(Locale.ROOT);
            };
        }

    private static String markdown(List<Protocol> protocols, List<ProtoFile> files)
        {
        StringBuilder text = new StringBuilder("""
                <!--
                  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

                  Licensed under the Universal Permissive License v 1.0 as shown at
                  https://oss.oracle.com/licenses/upl.
                  -->

                # gRPC message catalog

                Generated by [GrpcMessageCatalogTest](../../../coherence-grpc/src/test/java/com/oracle/coherence/grpc/GrpcMessageCatalogTest.java)
                from the compiled Coherence gRPC protobuf descriptors. Use the
                [JSON index](grpc-messages.json) for programmatic lookup and the
                [gRPC walkthrough](../protocols/grpc.md) for dispatch, tests and regeneration.

                Identify an RPC by its full method path. On a `ProxyService/subChannel`
                stream, identify an operation by the negotiated protocol, enum name and
                enum number. Field tags are local to each message. Packages ending in
                `.v1` are protobuf namespaces. The table below gives the separate
                Coherence protocol versions negotiated on the stream.

                The `coherence` package contains the legacy NamedCache RPCs and messages.
                The catalog covers the Coherence schema files. Imported well-known types
                are named where used, and library services such as gRPC health and
                Channelz have their own schemas.

                ## Negotiated protocols

                | Protocol | Minimum | Current | Protobuf package | Version declaration |
                | --- | ---: | ---: | --- | --- |
                """);
        for (Protocol protocol : protocols)
            {
            text.append("| `%s` | %d | %d | `%s` | [Java source](%s) |\n".formatted(
                    protocol.name(), protocol.minimum(), protocol.current(), protocol.namespace(), protocol.source()));
            }

        for (ProtoFile file : files)
            {
            String name = Path.of(file.source()).getFileName().toString();
            text.append("\n## ").append(name).append("\n\n");
            text.append("Package `%s`. [Protobuf source](%s).\n".formatted(file.namespace(), file.source()));
            if (!file.rpcs().isEmpty())
                {
                text.append("""

                        | RPC path | Request | Response |
                        | --- | --- | --- |
                        """);
                for (Rpc rpc : file.rpcs())
                    {
                    text.append("| `%s` | %s | %s |\n".formatted(rpc.path(),
                            rpcType(rpc.request(), rpc.clientStreaming()), rpcType(rpc.response(), rpc.serverStreaming())));
                    }
                }
            if (!file.messages().isEmpty())
                {
                text.append("""

                        | Message | Fields by tag |
                        | --- | --- |
                        """);
                for (Message message : file.messages())
                    {
                    String fields = message.fields().stream().map(GrpcMessageCatalogTest::markdownField)
                            .collect(Collectors.joining(", "));
                    text.append("| `%s` | %s |\n".formatted(message.name(), fields.isEmpty() ? "Empty" : fields));
                    }
                }
            for (ProtoEnum type : file.enums())
                {
                text.append("\n### ").append(type.name()).append("\n\n");
                text.append("| Number | Value |\n| ---: | --- |\n");
                for (EnumValue value : type.values())
                    {
                    text.append("| %d | `%s` |\n".formatted(value.number(), value.name()));
                    }
                }
            }
        return text.toString();
        }

    private static String rpcType(String type, boolean streaming)
        {
        return (streaming ? "stream " : "") + "`" + type + "`";
        }

    private static String markdownField(Field field)
        {
        String label = field.repeated() ? "repeated " : field.optional() ? "optional " : "";
        String oneof = field.oneof() == null ? "" : " (oneof `" + field.oneof() + "`)";
        return "`%d` `%s` %s`%s`%s".formatted(field.tag(), field.name(), label, field.type(), oneof);
        }

    private static String json(List<Protocol> protocols, List<ProtoFile> files)
        {
        StringBuilder text = new StringBuilder("{\n  \"schemaVersion\": 1,\n  \"protocols\": [\n");
        text.append(jsonRows(protocols, "    ")).append("\n  ],\n  \"files\": [\n");
        text.append(files.stream().map(file -> """
                    {
                      "namespace": %s,
                      "source": %s,
                      "rpcs": [%s],
                      "messages": [%s],
                      "enums": [%s]
                    }
                """.formatted(GSON.toJson(file.namespace()), GSON.toJson(file.source()),
                jsonSection(file.rpcs()), jsonSection(file.messages()), jsonSection(file.enums())).stripTrailing())
                .collect(Collectors.joining(",\n")));
        return text.append("\n  ]\n}\n").toString();
        }

    private static String jsonSection(List<?> rows)
        {
        return rows.isEmpty() ? "" : "\n" + jsonRows(rows, "        ") + "\n      ";
        }

    private static String jsonRows(List<?> rows, String indent)
        {
        return rows.stream().map(row -> indent + GSON.toJson(row)).collect(Collectors.joining(",\n"));
        }

    private static void compareOrUpdate(String name, String expected) throws IOException
        {
        Path path = MODULE.resolve("../docs/internals/reference").resolve(name);
        if (Boolean.getBoolean("coherence.catalog.update"))
            {
            Files.writeString(path, expected);
            return;
            }

        if (!Files.isRegularFile(path) || !expected.equals(Files.readString(path).replace("\r\n", "\n")))
            {
            fail(name + " is missing or stale. Review the descriptor changes, then run GrpcMessageCatalogTest "
                    + "with -Dcoherence.catalog.update=true to regenerate both files.");
            }
        }

    private static String protocolSource(String name)
        {
        return "../../../coherence-grpc/src/main/java/com/oracle/coherence/grpc/" + name + ".java";
        }

    private record Protocol(String name, int minimum, int current, String namespace, String source) {}
    private record ProtoFile(String namespace, String source, List<Rpc> rpcs, List<Message> messages, List<ProtoEnum> enums) {}
    private record Rpc(String path, String request, String response, boolean clientStreaming, boolean serverStreaming) {}
    private record Message(String name, List<Field> fields) {}
    private record Field(String name, int tag, String type, boolean repeated, boolean optional, String oneof) {}
    private record ProtoEnum(String name, List<EnumValue> values) {}
    private record EnumValue(String name, int number) {}

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Path MODULE = Path.of(System.getProperty("basedir", "."));
    }
