/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.coherence.component.net.Cluster;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.message.RequestMessage;
import com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.partialRequest.FilterRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.replicatedCache.Optimistic;
import com.tangosol.io.ReadBuffer;
import com.tangosol.io.WriteBuffer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Extract the declared message children of unstarted services and check both
 * lookup paths populated by Grid.onInit(). Never dispatch a message.
 */
final class GridMessageCatalog
    {
    record Entry(int type, String name, Class<?> implementation, Class<?> received,
                 Class<?> read, Class<?> readBody, Class<?> write, Class<?> poll)
        {
        }

    record Service(Class<?> implementation, List<Entry> messages, Map<Integer, Class<?>> rejected)
        {
        String label()
            {
            return implementation == ClusterService.class ? "ClusterServiceBase" : implementation.getSimpleName();
            }
        }

    static List<Service> inspect()
            throws ReflectiveOperationException
        {
        // the cluster installs a specialization with its own static child map
        return List.of(inspect(new Cluster.ClusterService()),
                       inspect(new PartitionedCache()),
                       inspect(new ReplicatedCache()),
                       inspect(new Cluster.TransportService()),
                       inspect(new InvocationService()),
                       inspect(new ProxyService()),
                       inspect(new PagedTopic()),
                       inspect(new Optimistic()),
                       inspect(new SimpleCache()),
                       inspect(new ClusterService()));
        }

    static Service inspect(Grid grid)
            throws ReflectiveOperationException
        {
        var rejected = new TreeMap<Integer, Class<?>>();
        var byName = new TreeMap<String, Class<?>>();
        var byType = new TreeMap<Integer, Entry>();
        var names  = grid._enumChildNames();

        while (names.hasMoreElements())
            {
            String   name  = (String) names.nextElement();
            Class<?> child = grid._findChildClass(name);
            if (!Message.class.isAssignableFrom(child))
                {
                continue;
                }

            // use constructors to resolve constant and inherited IDs
            var    message = (Message) child.getConstructor().newInstance();
            int    type    = message.getMessageType();
            String key     = grid.getClass().getName() + " " + name + " (" + type + ")";

            assertTrue(key, type >= -Grid.MESSAGE_OFFSET && type <= Short.MAX_VALUE);
            // SimpleCache declares three IDs twice. Keep the losers out of the dispatch table.
            if (grid instanceof SimpleCache && grid.getMessageClass(name) == null)
                {
                assertEquals(key, child.getSimpleName(), name);
                assertTrue(key, grid.getMessageClass(type) != null && grid.getMessageClass(type) != child);
                assertNull(key, rejected.put(type, child));
                continue;
                }
            assertNull("Duplicate child " + key, byName.put(name, child));
            assertSame(key, child, grid.getMessageClass(name));
            assertSame(key, child, grid.getMessageClass(type));

            Message instance = grid.instantiateMessage(type);
            assertSame(key, child, instance.getClass());
            assertEquals(key, type, grid.instantiateMessage(name).getMessageType());

            // resolve the actual poll factory without starting the service or sending a message
            Class<?> poll = instance instanceof RequestMessage request
                    ? request.ensureRequestPoll().getClass() : null;
            var entry = new Entry(type, name, child,
                    child.getMethod("onReceived").getDeclaringClass(),
                    child.getMethod("read", ReadBuffer.BufferInput.class).getDeclaringClass(),
                    instance instanceof FilterRequest
                            ? child.getMethod("readBody", ReadBuffer.BufferInput.class).getDeclaringClass() : null,
                    child.getMethod("write", WriteBuffer.BufferOutput.class).getDeclaringClass(),
                    poll);
            assertNull("Duplicate message type " + key, byType.put(type, entry));
            }

        assertEquals(grid.getClass().getName(), byName, grid.getMessageClassMap());
        // a Grid message type occupies a signed short on the wire
        for (int type = -Grid.MESSAGE_OFFSET; type <= Short.MAX_VALUE; type++)
            {
            Class<?> registered = grid.getMessageClass(type);
            if (registered != null)
                {
                Entry entry = byType.get(type);
                assertSame("Unexpected registration " + grid.getClass().getName() + " " + type,
                        entry == null ? null : entry.implementation(), registered);
                }
            }
        if (grid instanceof SimpleCache)
            {
            assertEquals("Review changed SimpleCache collisions",
                    Map.of(1, SimpleCache.ResourceUpdate.class, 2, Grid.Response.class,
                           3, SimpleCache.ResourceRemoveAll.class), rejected);
            }
        return new Service(grid.getClass(), List.copyOf(byType.values()), rejected);
        }

    /**
     * Output paths are relative to prj/docs/internals/reference.
     * Class references use binary names, with the file recorded once per top-level class.
     */
    static Map<String, String> render(List<Service> services, Path reference)
        {
        return render(services, reference, reference.resolve("../../..").normalize());
        }

    static Map<String, String> render(List<Service> services, Path reference, Path project)
        {
        var sources = new TreeMap<String, String>();
        var tables  = new StringBuilder();
        var groups  = new ArrayList<String>();
        var links   = new ArrayList<String>();
        for (Service service : services)
            {
            var    rows = new ArrayList<String>();
            String name = service.label();
            links.add("[" + name + "](#" + name.toLowerCase(Locale.ROOT) + ")");
            tables.append("## ").append(name).append("\n\n")
                  .append("Registry for ").append(link(service.implementation(), sources))
                  .append(" (").append(service.messages().size()).append(" types).\n\n");
            if (service.implementation() == ClusterService.class)
                {
                tables.append("This standalone base is for comparison. The cluster installs [ClusterService](#clusterservice).\n\n");
                }
            var conflicts = new ArrayList<String>();
            for (var conflict : service.rejected().entrySet())
                {
                tables.append("Registration rejected for ").append(link(conflict.getValue(), sources))
                      .append(" at ID ").append(conflict.getKey()).append(". See the active mapping below.\n\n");
                conflicts.add("{\"type\":" + conflict.getKey() + ",\"class\":" + quote(conflict.getValue().getName()) + "}");
                }
            tables.append("| ID | Message class | onReceived owner | Request poll |\n")
                  .append("| ---: | --- | --- | --- |\n");

            for (Entry entry : service.messages())
                {
                Class<?> message = entry.implementation();
                Class<?> poll    = entry.poll();
                tables.append("| ").append(entry.type()).append(" | ").append(link(message, sources));
                if (!entry.name().equals(message.getSimpleName()))
                    {
                    tables.append(" (registered as `").append(entry.name()).append("`)");
                    }
                tables.append(" | ").append(entry.received() == message ? "Same class" : link(entry.received(), sources))
                      .append(" | ").append(poll == null ? "—" : link(poll, sources)).append(" |\n");
                source(entry.read(), sources);
                if (entry.readBody() != null)
                    {
                    source(entry.readBody(), sources);
                    }
                source(entry.write(), sources);
                rows.add("      {\"type\":" + entry.type() + ",\"name\":" + quote(entry.name())
                        + ",\"class\":" + quote(entry.implementation().getName())
                        + ",\"onReceived\":" + quote(entry.received().getName())
                        + ",\"read\":" + quote(entry.read().getName())
                        + (entry.readBody() == null ? "" : ",\"readBody\":" + quote(entry.readBody().getName()))
                        + ",\"write\":" + quote(entry.write().getName())
                        + ",\"poll\":" + (entry.poll() == null ? "null" : quote(entry.poll().getName())) + "}");
                }
            tables.append("\n");
            groups.add("    {\"service\":" + quote(name) + ",\"class\":" + quote(service.implementation().getName())
                    + (conflicts.isEmpty() ? "" : ",\"rejected\":[" + String.join(",", conflicts) + "]")
                    + ",\"messages\":[\n" + String.join(",\n", rows) + "\n    ]}");
            }

        var files = new ArrayList<String>();
        for (var source : sources.entrySet())
            {
            String path = reference.relativize(project.resolve(source.getValue())).toString().replace('\\', '/');
            assertTrue("Missing source " + path, Files.isRegularFile(reference.resolve(path)));
            tables.append("[").append(source.getKey()).append("]: ").append(path).append("\n");
            files.add("    " + quote(source.getKey()) + ": " + quote(path));
            }

        String json = "{\n  \"schemaVersion\": 1,\n  \"sources\": {\n" + String.join(",\n", files)
                + "\n  },\n  \"services\": [\n" + String.join(",\n", groups) + "\n  ]\n}\n";
        String guide = reference.relativize(project.resolve("docs/internals/reference")).toString().replace('\\', '/');
        String prefix = guide.isEmpty() ? "" : guide + "/";
        String header = HEADER.replace("{guide}", prefix).replace("{links}", String.join(" · ", links));
        return Map.of("grid-messages.json", json, "grid-messages.md", header + tables);
        }

    private static String source(Class<?> type, Map<String, String> sources)
        {
        String outer = type.getNestHost().getName();
        sources.putIfAbsent(outer, "coherence-core-components/src/main/java/"
                + outer.replace('.', '/') + ".java");
        return outer;
        }

    private static String link(Class<?> type, Map<String, String> sources)
        {
        String name = type.getName();
        return "[`" + name.substring(name.lastIndexOf('.') + 1).replace('$', '.') + "`]["
                + source(type, sources) + "]";
        }

    // restrict JSON strings to component identifiers and relative Java source paths
    private static String quote(String value)
        {
        if (!value.matches("[a-zA-Z0-9_$./-]+"))
            {
            throw new IllegalArgumentException("Unexpected identifier or path " + value);
            }
        return "\"" + value + "\"";
        }

    private static final String HEADER = """
            <!--
              Copyright (c) 2000, 2026, Oracle and/or its affiliates.

              Licensed under the Universal Permissive License v 1.0 as shown at
              https://oss.oracle.com/licenses/upl.
              -->

            # Grid message catalog

            These tables come from initialized service registries. [Check or regenerate the catalog]({guide}catalog.md).

            {links} · [JSON](grid-messages.json)

            Choose the dispatching service first. Each class links to its outer Java file.
            Search that file for the nested class. The last part of the message class
            name is its registered name unless the row lists an alias. If the class
            inherits `onReceived()`, follow the link to the class that declares it.
            A dash means the message does not extend `RequestMessage`. The default
            `Message.onReceived()` does nothing. For a reply, follow the originating poll.
            Compare [type 42 across services]({guide}behavior.md#service-join-request),
            [shutdown handlers]({guide}behavior.md#grid-shutdown) and
            [filter requests]({guide}behavior.md#filter-requests).
            For filter requests, the JSON links the inherited reader and the
            [body decoder]({guide}catalog.md#find-the-filter-decoder) separately.
            See [join message semantics]({guide}message-types.md) and [reply correlation]({guide}../concepts/messaging.md#how-a-reply-finds-its-request).

            """;
    }
