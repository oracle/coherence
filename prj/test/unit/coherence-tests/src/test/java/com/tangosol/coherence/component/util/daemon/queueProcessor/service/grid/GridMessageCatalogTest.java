/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.coherence.component.net.Cluster;
import com.tangosol.coherence.component.net.Message;
import com.tangosol.coherence.component.net.message.requestMessage.distributedCacheRequest.partialRequest.FilterRequest;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.Grid;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache.PagedTopic;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Keep the checked-in developer reference aligned with the component registries.
 * The ordinary test is read-only. Regeneration requires an explicit system property.
 */
public class GridMessageCatalogTest
    {
    @Test
    public void shouldMatchCheckedInCatalog()
            throws Exception
        {
        var shared   = GridMessageCatalog.inspect();
        var extra    = new ArrayList<GridMessageCatalog.Service>();
        var manifest = SUPPLEMENT.resolve("services.txt");
        if (Files.exists(manifest))
            {
            for (String name : Files.readAllLines(manifest))
                {
                if (!name.isBlank() && !name.startsWith("#"))
                    {
                    Class<? extends Grid> type = Class.forName(name).asSubclass(Grid.class);
                    extra.add(GridMessageCatalog.inspect(type.getConstructor().newInstance()));
                    }
                }
            }

        Set<Class<?>> covered = new HashSet<>();
        for (var group : List.of(shared, extra))
            {
            for (var service : group)
                {
                assertTrue("Duplicate registry " + service.implementation(), covered.add(service.implementation()));
                }
            }
        assertEquals("Classify each concrete Grid component before publishing", discoverServices(), covered);
        verify(REFERENCE, GridMessageCatalog.render(shared, REFERENCE));
        var names = new HashSet<String>();
        shared.forEach(service -> service.messages().forEach(entry -> names.add(entry.name())));
        MessageOperations.check(REFERENCE.resolve("grid-operations.md"), names);
        if (!extra.isEmpty())
            {
            verify(SUPPLEMENT, GridMessageCatalog.render(extra, SUPPLEMENT, PROJECT));
            }
        }

    // inspect the production grid package and the specializations installed by Cluster
    private static Set<Class<?>> discoverServices()
            throws IOException, ClassNotFoundException
        {
        var candidates = new HashSet<Class<?>>();
        var source     = PROJECT.resolve("coherence-core-components/src/main/java");
        var root       = source.resolve(ClusterService.class.getPackageName().replace('.', '/'));
        try (var paths = Files.walk(root))
            {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList())
                {
                String name = source.relativize(path).toString().replace(java.io.File.separatorChar, '.');
                if (!name.endsWith("package-info.java"))
                    {
                    candidates.add(Class.forName(name.substring(0, name.length() - 5), false, Grid.class.getClassLoader()));
                    }
                }
            }
        candidates.addAll(List.of(Cluster.class.getDeclaredClasses()));
        candidates.removeIf(type -> !Grid.class.isAssignableFrom(type) || Modifier.isAbstract(type.getModifiers()));
        return candidates;
        }

    private static void verify(Path directory, Map<String, String> outputs)
            throws IOException
        {
        for (var output : outputs.entrySet())
            {
            Path file = directory.resolve(output.getKey());
            if (Boolean.getBoolean("coherence.catalog.update"))
                {
                Files.writeString(file, output.getValue());
                }
            else
                {
                check(file, Files.readString(file), output.getValue());
                }
            }
        }

    @Test
    public void shouldResolveFilterDecoders()
            throws Exception
        {
        var decoders = Map.of(52, PartitionedCache.AggregateFilterRequest.class,
                              62, PartitionedCache.InvokeFilterRequest.class,
                              73, PartitionedCache.QueryRequest.class,
                              87, PartitionedCache.PartitionedQueryRequest.class);
        for (var service : List.of(GridMessageCatalog.inspect(new PartitionedCache()),
                                   GridMessageCatalog.inspect(new PagedTopic())))
            {
            decoders.forEach((id, decoder) ->
                {
                var request = entry(service, id);
                assertSame(FilterRequest.class, request.read());
                assertSame(decoder, request.readBody());
                });
            assertNull(entry(service, 72).readBody());
            }
        }

    @Test
    public void shouldResolveServiceSpecificAndInheritedTypes()
            throws Exception
        {
        var cluster     = GridMessageCatalog.inspect(new Cluster.ClusterService());
        var partitioned = GridMessageCatalog.inspect(new PartitionedCache());
        var replicated  = GridMessageCatalog.inspect(new ReplicatedCache());

        var join = entry(cluster, 42);
        assertSame(Cluster.ClusterService.ServiceJoinRequest.class, join.implementation());
        assertSame(ClusterService.ServiceJoinRequest.class, join.received());
        assertSame(Cluster.ClusterService.ServiceJoinRequest.Poll.class, join.poll());
        assertSame(PartitionedService.OwnershipResponse.class, entry(partitioned, 42).implementation());
        assertSame(Message.class, entry(partitioned, 42).received());
        assertSame(ReplicatedCache.LeaseUpdateRequest.class, entry(replicated, 42).implementation());
        assertSame(Grid.NotifyMemberJoined.class, entry(partitioned, -4).implementation());
        assertSame(PartitionedCache.StorageIdRequest.class, entry(partitioned, 78).implementation());
        assertSame(PartitionedCache.ContinuousAggregationRequest.class, entry(partitioned, 89).implementation());
        assertSame(ClusterService.DrainRequest.class, entry(cluster, 58).implementation());

        // exercise a named constant and a service-specific child map
        var topic = GridMessageCatalog.inspect(new PagedTopic());
        assertSame(PagedTopic.SetChannelCountRequest.class, entry(topic, 1000).implementation());
        assertTrue(topic.messages().stream().noneMatch(e -> e.type() == 89));
        }

    @Test
    public void shouldRejectMissingAndUnexpectedRegistrations()
        {
        var grid = new ReplicatedCache();
        grid.getMessageClassMap().remove("LeaseUpdateRequest");
        assertThrows(AssertionError.class, () -> GridMessageCatalog.inspect(grid));

        var extra = new ReplicatedCache();
        extra.registerMessageType("Unexpected", ClusterService.NewMemberAnnounce.class);
        assertSame(ClusterService.NewMemberAnnounce.class, extra.getMessageClass(7));
        assertThrows(AssertionError.class, () -> GridMessageCatalog.inspect(extra));
        }

    @Test
    public void shouldRejectRenumbering()
        {
        var grid = new ReplicatedCache()
            {
            void renumber()
                {
                setMessageClass(42, getMessageClass(41));
                }
            };
        grid.renumber();
        assertThrows(AssertionError.class, () -> GridMessageCatalog.inspect(grid));
        }

    @Test
    public void shouldRejectStaleCatalog()
            throws Exception
        {
        var partitioned = GridMessageCatalog.inspect(new PartitionedCache());
        var outputs = GridMessageCatalog.render(List.of(partitioned), REFERENCE);
        String current = outputs.get("grid-messages.json");
        String stale   = current.replace("\"type\":89,", "\"type\":88,");
        var failure = assertThrows(AssertionError.class,
                () -> check(REFERENCE.resolve("grid-messages.json"), stale, current));
        assertTrue(failure.getMessage().contains("grid-messages.json differs at line"));
        }

    @Test
    public void shouldMatchJoinWalkthrough()
            throws IOException
        {
        var cluster     = new Cluster.ClusterService();
        var partitioned = new PartitionedCache();
        var replicated  = new ReplicatedCache();
        var row         = Pattern.compile("^\\| (-?\\d+) \\| `(\\w+)` \\|.*");
        int clusterRows = 0;
        int gridRows    = 0;
        boolean grid    = false;
        for (String line : Files.readAllLines(REFERENCE.resolve("message-types.md")))
            {
            if (line.startsWith("## Grid messages"))
                {
                grid = true;
                }
            var match = row.matcher(line);
            if (match.matches())
                {
                int    type = Integer.parseInt(match.group(1));
                String name = match.group(2);
                if (grid)
                    {
                    assertEquals(name, type, partitioned.instantiateMessage(name).getMessageType());
                    assertEquals(name, type, replicated.instantiateMessage(name).getMessageType());
                    gridRows++;
                    }
                else
                    {
                    assertEquals(name, type, cluster.instantiateMessage(name).getMessageType());
                    clusterRows++;
                    }
                }
            }
        assertEquals("ClusterService rows in message-types.md", 20, clusterRows);
        assertEquals("Grid rows in message-types.md", 6, gridRows);
        }

    @Test
    public void shouldMatchPartitionedCacheWalkthroughs()
            throws IOException
        {
        var service = new PartitionedCache();
        var types   = new HashSet<Integer>();
        // match both table rows and inline references such as `TransferRequest` (34)
        var reference = Pattern.compile("(?m)^\\| (-?\\d+) \\| `(\\w+)` \\||`(\\w+)` \\((-?\\d+)\\)");
        for (String page : new String[] {"single-key-put.md", "ownership-change.md"})
            {
            var match = reference.matcher(Files.readString(REFERENCE.resolve("../protocols").resolve(page)));
            while (match.find())
                {
                boolean table = match.group(1) != null;
                int     type  = Integer.parseInt(match.group(table ? 1 : 4));
                String  name  = match.group(table ? 2 : 3);
                assertEquals(page + " " + name, type, service.instantiateMessage(name).getMessageType());
                types.add(type);
                }
            }
        assertTrue("Expected at least 12 distinct PartitionedCache types, found " + types, types.size() >= 12);
        }

    private static GridMessageCatalog.Entry entry(GridMessageCatalog.Service service, int type)
        {
        return service.messages().stream().filter(e -> e.type() == type).findFirst().orElseThrow();
        }

    private static void check(Path file, String actual, String expected)
        {
        actual = actual.replace("\r\n", "\n");
        if (!actual.equals(expected))
            {
            int pos = 0;
            while (pos < Math.min(actual.length(), expected.length()) && actual.charAt(pos) == expected.charAt(pos))
                {
                pos++;
                }
            long line = 1 + actual.substring(0, pos).chars().filter(ch -> ch == '\n').count();
            fail(file.getFileName() + " differs at line " + line
                    + ". Review the registration or handler change and regenerate with -Dcoherence.catalog.update=true.");
            }
        }

    private static final Path PROJECT = Path.of(System.getProperty("basedir", "."))
            .resolve("../../..").toAbsolutePath().normalize();
    private static final Path REFERENCE  = PROJECT.resolve("docs/internals/reference");
    private static final Path SUPPLEMENT = PROJECT.resolve("design/features/coherence-internals/reference");
    }
