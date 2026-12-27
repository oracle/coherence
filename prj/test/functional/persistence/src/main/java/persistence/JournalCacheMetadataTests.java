/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache;
import com.tangosol.io.FileHelper;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.partition.SimplePartitionKey;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.util.MapTriggerListener;
import com.tangosol.util.extractor.IdentityExtractor;
import com.tangosol.util.filter.AlwaysFilter;
import com.tangosol.util.filter.FilterTrigger;
import com.tangosol.util.listener.SimpleMapListener;

import java.io.File;
import java.io.IOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Full-process recovery coverage for journal cache-name metadata (GH 229).
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
@RunWith(Parameterized.class)
@SuppressWarnings({"rawtypes", "unchecked"})
public class JournalCacheMetadataTests
    {
    @Parameterized.Parameters(name = "{0}")
    public static List<String> cases()
        {
        return List.of("index", "index-crash", "trigger", "listener", "lock",
                "destroy", "recreate", "mixed-index", "heap-index", "no-index");
        }

    public JournalCacheMetadataTests(String scenario)
        {
        m_sScenario = scenario;
        }

    @Test
    public void shouldPreserveCacheNamesAcrossRestart()
            throws Exception
        {
        Path dir = Files.createTempDirectory("journal-metadata-");
        String cluster = "journal-metadata-" + UUID.randomUUID();
        int port = availablePort();
        try
            {
            runMember(dir, cluster, port, "write");
            runMember(dir, cluster, port, "read");
            }
        finally
            {
            FileHelper.deleteDirSilent(dir.toFile());
            }
        }

    private static int availablePort()
            throws IOException
        {
        InetAddress address = InetAddress.getByName("127.0.0.1");
        for (int attempt = 0; attempt < 50; ++attempt)
            {
            try (ServerSocket socket = new ServerSocket(0, 0, address);
                 DatagramSocket datagram = new DatagramSocket(socket.getLocalPort(), address))
                {
                return socket.getLocalPort();
                }
            catch (BindException e)
                {
                // try another port when a TCP-free port is already in use by UDP
                }
            }
        throw new IOException("Unable to allocate a loopback TCP/UDP port");
        }

    private void runMember(Path dir, String cluster, int port, String phase)
            throws Exception
        {
        Path log = dir.resolve(phase + ".log");
        String classPath = System.getProperty("java.class.path") + File.pathSeparator
                + System.getProperty("jdk.module.path", "");
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Xmx512m", "-XX:ActiveProcessorCount=2", "-cp", classPath,
                "-Dcoherence.cluster=" + cluster, "-Dcoherence.localhost=127.0.0.1",
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.clusterport=" + port,
                "-Dcoherence.localport=" + port, "-Dcoherence.localport.adjust=false",
                "-Dcoherence.management=none", "-Dcoherence.distributed.localstorage=true",
                "-Dcoherence.override=journal-metadata-override.xml",
                "-Dcoherence.cacheconfig=journal-metadata-cache-config.xml",
                "-Dtest.metadata.active=" + dir.resolve("active"),
                "-Dtest.metadata.snapshot=" + dir.resolve("snapshot"),
                "-Dtest.metadata.trash=" + dir.resolve("trash"),
                MetadataMember.class.getName(), m_sScenario, phase)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean exited;
        try
            {
            exited = process.waitFor(60, TimeUnit.SECONDS);
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                assertTrue("metadata member did not stop", process.waitFor(30, TimeUnit.SECONDS));
                }
            }
        String output = Files.readString(log);
        assertTrue(output, exited);
        assertEquals(output, 0, process.exitValue());
        assertTrue(output, output.contains("JOURNAL_METADATA_PASSED"));
        assertFalse(output, output.contains("Unable to locate Storage instance"));
        assertFalse(output, output.contains("Failed to recover partition"));
        }

    /**
     * Isolated writer or reader; no cache handles survive between the processes.
     */
    public static class MetadataMember
        {
        public static void main(String[] args)
            {
            String scenario = args[0];
            boolean write = args[1].equals("write");
            String dataName = scenario.equals("heap-index") ? "heap-data" : "data";
            String otherName = scenario.startsWith("mixed") || scenario.equals("heap-index")
                    ? "heap-other" : "other";
            try
                {
                NamedCache<SimplePartitionKey, String> data = CacheFactory.getCache(dataName);
                if (write)
                    {
                    for (int i = 0; i < 17; ++i)
                        {
                        data.put(SimplePartitionKey.getPartitionKey(i), "v" + i);
                        }
                    NamedCache other = CacheFactory.getCache(otherName);
                    switch (scenario)
                        {
                        case "index":
                        case "index-crash":
                        case "mixed-index":
                        case "heap-index":
                            other.addIndex(IdentityExtractor.INSTANCE, false, null);
                            break;
                        case "trigger":
                            other.addMapListener(new MapTriggerListener(new FilterTrigger(AlwaysFilter.INSTANCE())));
                            break;
                        case "listener":
                            other.addMapListener(new SimpleMapListener<>(), SimplePartitionKey.getPartitionKey(0), false);
                            break;
                        case "lock":
                            assertTrue(other.lock(SimplePartitionKey.getPartitionKey(0)));
                            break;
                        case "destroy":
                        case "recreate":
                            other.put(SimplePartitionKey.getPartitionKey(0), "old");
                            other.destroy();
                            if (scenario.equals("recreate"))
                                {
                                other = CacheFactory.getCache(otherName);
                                other.addIndex(IdentityExtractor.INSTANCE, false, null);
                                other.put(SimplePartitionKey.getPartitionKey(0), "new");
                                }
                            break;
                        default:
                            break;
                        }
                    }

                assertEquals(17, data.size());
                for (int i = 0; i < 17; ++i)
                    {
                    assertEquals("partition " + i, "v" + i, data.get(SimplePartitionKey.getPartitionKey(i)));
                    }

                PartitionedCache service = (PartitionedCache) ((SafeService) data.getCacheService()).getRunningService();
                long dataId = service.getStorage(dataName).getCacheId();
                for (int i = 0; i < 17; ++i)
                    {
                    assertEquals("metadata partition " + i, dataName,
                            CachePersistenceHelper.getCacheNamesForActiveRecovery(
                                    service.getPartitionControl(i).getPersistentStore()).get(dataId));
                    }
                if (!write && scenario.contains("index") && !scenario.equals("no-index"))
                    {
                    CacheFactory.getCache(otherName);
                    assertTrue("index registration must survive recovery",
                            service.getStorage(otherName).getIndexMap().containsKey(IdentityExtractor.INSTANCE));
                    }
                if (!write && scenario.equals("recreate"))
                    {
                    assertEquals("new", CacheFactory.getCache(otherName).get(SimplePartitionKey.getPartitionKey(0)));
                    }
                System.out.println("JOURNAL_METADATA_PASSED " + scenario + " " + args[1]);
                if (write && scenario.equals("index-crash"))
                    {
                    System.out.flush();
                    Runtime.getRuntime().halt(0);
                    }
                }
            finally
                {
                CacheFactory.shutdown();
                }
            }
        }

    private final String m_sScenario;
    }
