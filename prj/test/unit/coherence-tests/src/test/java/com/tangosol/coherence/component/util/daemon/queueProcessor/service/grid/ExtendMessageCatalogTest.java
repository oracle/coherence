/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.coherence.component.net.Cluster;
import com.tangosol.coherence.component.net.extend.Message;
import com.tangosol.coherence.component.net.extend.MessageFactory;
import com.tangosol.coherence.component.net.extend.message.Request;
import com.tangosol.coherence.component.net.extend.message.Response;
import com.tangosol.coherence.component.net.extend.protocol.CacheServiceProtocol;
import com.tangosol.coherence.component.net.extend.protocol.InvocationServiceProtocol;
import com.tangosol.coherence.component.net.extend.protocol.NameServiceProtocol;
import com.tangosol.coherence.component.net.extend.protocol.NamedCacheProtocol;
import com.tangosol.coherence.component.net.extend.protocol.NamedTopicProtocol;
import com.tangosol.coherence.component.net.extend.protocol.TopicServiceProtocol;
import com.tangosol.coherence.component.util.NameService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Peer;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.acceptor.TcpAcceptor;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.peer.initiator.TcpInitiator;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.net.messaging.Protocol;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Compare the declared component children with the initialized TCP Extend
 * message factories. No peer starts or sends a message.
 */
public class ExtendMessageCatalogTest
    {
    @Test
    public void shouldMatchCheckedInCatalog()
            throws Exception
        {
        // initialize only the protocol and its factories, using the peers' static child mappings
        var initiator = new Peer.Protocol("Protocol", new TcpInitiator(null, null, false), true);
        var acceptor  = new Peer.Protocol("Protocol", new TcpAcceptor(null, null, false), true);
        var naming = new Peer.Protocol("Protocol", new NameService.TcpAcceptor(null, null, false), true);
        var clusterNaming = new Cluster.NameService.TcpAcceptor.Protocol("Protocol",
                new Cluster.NameService.TcpAcceptor(null, null, false), true);
        var protocols = List.of(new Registry(initiator, "initiator"),
                new Registry(acceptor, "acceptor"),
                new Registry(naming, "name-service"),
                new Registry(clusterNaming, "cluster-name-service"),
                new Registry(NameServiceProtocol.getInstance(), "shared"),
                new Registry(CacheServiceProtocol.getInstance(), "shared"),
                new Registry(NamedCacheProtocol.getInstance(), "shared"),
                new Registry(InvocationServiceProtocol.getInstance(), "shared"),
                new Registry(TopicServiceProtocol.getInstance(), "shared"),
                new Registry(NamedTopicProtocol.getInstance(), "shared"));

        var sources = new TreeMap<String, String>();
        var tables  = new StringBuilder(HEADER);
        var groups  = new ArrayList<String>();
        var names   = new HashSet<String>();
        for (Registry registry : protocols)
            {
            Protocol protocol = registry.protocol();
            String name = protocol.getName();
            tables.append("## ").append(name);
            if (!registry.peer().equals("shared"))
                {
                tables.append(" (").append(registry.peer()).append(")");
                }
            tables.append("\n\n").append(link(protocol.getClass(), sources)).append("\n\n");

            for (Snapshot snapshot : snapshots(protocol))
                {
                snapshot.entries().forEach(entry -> names.add(entry.name()));
                groups.add(render(registry, snapshot, sources, tables));
                }
            }

        var paths = new ArrayList<String>();
        for (var source : sources.entrySet())
            {
            String path = source.getValue();
            assertTrue("Missing source " + path, Files.isRegularFile(REFERENCE.resolve(path)));
            tables.append("[").append(source.getKey()).append("]: ").append(path).append("\n");
            paths.add("    " + quote(source.getKey()) + ": " + quote(path));
            }

        check("extend-messages.md", tables.toString());
        check("extend-messages.json", "{\n  \"schemaVersion\": 1,\n  \"sources\": {\n"
                + String.join(",\n", paths) + "\n  },\n  \"registries\": [\n"
                + String.join(",\n", groups) + "\n  ]\n}\n");
        MessageOperations.check(REFERENCE.resolve("extend-operations.md"), names);
        }

    private static List<Snapshot> snapshots(Protocol protocol)
            throws ReflectiveOperationException
        {
        var snapshots = new ArrayList<Snapshot>();
        for (int version = protocol.getSupportedVersion(); version <= protocol.getCurrentVersion(); version++)
            {
            var factory = (MessageFactory) protocol.getMessageFactory(version);
            assertSame(protocol, factory.getProtocol());
            assertEquals(version, factory.getVersion());

            var entries = inspect(factory);
            var current = new Snapshot(version, version, factory.getClass(), entries);
            if (!snapshots.isEmpty())
                {
                var previous = snapshots.get(snapshots.size() - 1);
                if (previous.factory() == current.factory() && previous.entries().equals(entries))
                    {
                    snapshots.remove(snapshots.size() - 1);
                    current = new Snapshot(previous.first(), version, factory.getClass(), entries);
                    }
                }
            snapshots.add(current);
            }
        return snapshots;
        }

    private static List<Entry> inspect(MessageFactory factory)
            throws ReflectiveOperationException
        {
        var entries = new TreeMap<Integer, Entry>();
        var names   = factory._enumChildNames();
        while (names.hasMoreElements())
            {
            String name   = (String) names.nextElement();
            Class<?> type = factory._findChildClass(name);
            if (!Message.class.isAssignableFrom(type))
                {
                continue;
                }

            int id = ((Message) type.getConstructor().newInstance()).getTypeId();
            String key = factory + " " + name + " (" + id + ")";
            var message = (Message) factory.createMessage(id);
            assertSame(key, type, message.getClass());
            assertEquals(key, id, message.getTypeId());
            assertEquals(key, factory.getVersion(), message.getImplVersion());
            Class<?> handler = message instanceof Request ? requestHandler(type)
                    : type.getMethod("run").getDeclaringClass();
            var entry = new Entry(id, name, type, handler,
                    type.getMethod("readExternal", PofReader.class).getDeclaringClass(),
                    type.getMethod("writeExternal", PofWriter.class).getDeclaringClass());
            assertNull("Duplicate type " + key, entries.put(id, entry));
            }

        // read the full initialized array, including internal types on the messaging factories
        var accessor = MessageFactory.class.getDeclaredMethod("getMessageClass");
        accessor.setAccessible(true);
        Class<?>[] registered = (Class<?>[]) accessor.invoke(factory);
        int offset = factory instanceof Peer.MessageFactory ? Peer.MessageFactory.MESSAGE_OFFSET : 0;
        long count = 0;
        for (int i = 0; i < registered.length; i++)
            {
            if (registered[i] != null)
                {
                int id = i - offset;
                var entry = entries.get(id);
                assertSame("Unexpected registration " + factory + " " + id,
                        entry == null ? null : entry.type(), registered[i]);
                count++;
                }
            }
        assertEquals(factory.toString(), entries.size(), count);
        return List.copyOf(entries.values());
        }

    private static Class<?> requestHandler(Class<?> type)
            throws NoSuchMethodException
        {
        for (Class<?> candidate = type; Request.class.isAssignableFrom(candidate);
                candidate = candidate.getSuperclass())
            {
            try
                {
                return candidate.getDeclaredMethod("onRun", Response.class).getDeclaringClass();
                }
            catch (NoSuchMethodException ignored)
                {
                // continue to the inherited request handler
                }
            }
        throw new NoSuchMethodException(type.getName() + ".onRun");
        }

    private static String render(Registry registry, Snapshot snapshot, Map<String, String> sources,
                                 StringBuilder tables)
        {
        tables.append(snapshot.first() == snapshot.last() ? "Version " + snapshot.first()
                : "Versions " + snapshot.first() + "–" + snapshot.last());
        tables.append(" · ").append(link(snapshot.factory(), sources)).append("\n\n")
              .append("| ID | Registered name | Message class | Handler owner |\n")
              .append("| ---: | --- | --- | --- |\n");

        var rows = new ArrayList<String>();
        for (Entry entry : snapshot.entries())
            {
            tables.append("| ").append(entry.id()).append(" | `").append(entry.name()).append("` | ")
                  .append(link(entry.type(), sources)).append(" | ")
                  .append(entry.handler() == entry.type() ? "Same class" : link(entry.handler(), sources))
                  .append(" |\n");
            source(entry.read(), sources);
            source(entry.write(), sources);
            rows.add("      {\"type\":" + entry.id() + ",\"name\":" + quote(entry.name())
                    + ",\"class\":" + quote(entry.type().getName())
                    + ",\"handler\":" + quote(entry.handler().getName())
                    + ",\"readExternal\":" + quote(entry.read().getName())
                    + ",\"writeExternal\":" + quote(entry.write().getName()) + "}");
            }
        tables.append("\n");

        return "    {\"protocol\":" + quote(registry.protocol().getName())
                + ",\"peer\":" + quote(registry.peer())
                + ",\"protocolClass\":" + quote(registry.protocol().getClass().getName())
                + ",\"factory\":" + quote(snapshot.factory().getName())
                + ",\"firstVersion\":" + snapshot.first() + ",\"lastVersion\":" + snapshot.last()
                + ",\"messages\":[\n" + String.join(",\n", rows) + "\n    ]}";
        }

    private static String source(Class<?> type, Map<String, String> sources)
        {
        String outer = type.getNestHost().getName();
        sources.putIfAbsent(outer, "../../../coherence-core-components/src/main/java/"
                + outer.replace('.', '/') + ".java");
        return outer;
        }

    private static String link(Class<?> type, Map<String, String> sources)
        {
        String name = type.getName();
        return "[`" + name.substring(name.lastIndexOf('.') + 1).replace('$', '.') + "`]["
                + source(type, sources) + "]";
        }

    // values are component identifiers or relative Java source paths
    private static String quote(String value)
        {
        assertTrue("Unexpected identifier or path " + value, value.matches("[a-zA-Z0-9_$./-]+"));
        return "\"" + value + "\"";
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
            assertEquals(name + " differs. Review the change and regenerate with -Dcoherence.catalog.update=true.",
                    expected, Files.readString(file).replace("\r\n", "\n"));
            }
        }

    private record Registry(Protocol protocol, String peer) {}

    private record Entry(int id, String name, Class<?> type, Class<?> handler, Class<?> read, Class<?> write) {}

    private record Snapshot(int first, int last, Class<?> factory, List<Entry> entries) {}

    private static final Path REFERENCE = Path.of(System.getProperty("basedir", "."))
            .resolve("../../../docs/internals/reference").toAbsolutePath().normalize();

    private static final String HEADER = """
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

            """;
    }
