/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package persistence;

import com.tangosol.io.FileHelper;
import com.tangosol.net.CacheFactory;
import com.tangosol.net.NamedCache;
import com.tangosol.net.PartitionedService;

import java.io.File;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Empty ownership stores must fit without a full append block per partition.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
public class JournalIdleStoreTests
    {
    @Test
    public void shouldStartEmptyJournalServiceWithSmallHeap() throws Exception
        {
        Path output = Path.of("target", "test-output", "journal-idle").toAbsolutePath();
        Files.createDirectories(output);
        Path root = Files.createTempDirectory(output, "idle-");
        Path data = root.resolve("data");
        Path log = root.resolve("member.log");
        String cp = System.getProperty("java.class.path") + File.pathSeparator
                + System.getProperty("jdk.module.path", "");
        int port;
        try (ServerSocket tcp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             DatagramSocket udp = new DatagramSocket(tcp.getLocalPort(), InetAddress.getLoopbackAddress()))
            {
            port = tcp.getLocalPort();
            }
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-XX:+ExitOnOutOfMemoryError", "-XX:ActiveProcessorCount=2",
                "-Djava.net.preferIPv4Stack=true", "-cp", cp,
                "-Dcoherence.cluster=journal-idle-" + UUID.randomUUID(), "-Dcoherence.clusterport=" + port,
                "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.ttl=0",
                "-Dcoherence.management=none", "-Dcoherence.log.level=3", "-Dcoherence.distribution.2server=false",
                "-Dcoherence.override=journal-idle-override.xml", "-Dcoherence.cacheconfig=journal-idle-cache-config.xml",
                "-Dtest.idle.active=" + data.resolve("active"), "-Dtest.idle.backup=" + data.resolve("backup"),
                "-Dtest.idle.snapshot=" + data.resolve("snapshot"), "-Dtest.idle.trash=" + data.resolve("trash"),
                JournalIdleStoreTests.class.getName())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try
            {
            assertTrue("idle member timed out; see " + log, child.waitFor(180, TimeUnit.SECONDS));
            assertEquals("idle member failed; see " + log, 0, child.exitValue());
            assertTrue("idle member did not verify ownership; see " + log,
                    Files.readString(log).contains("IDLE_OWNERSHIP_VERIFIED partitions=1031"));
            FileHelper.deleteDirSilent(data.toFile());
            }
        catch (Throwable failure)
            {
            System.err.println("Idle journal evidence: " + root);
            try
                {
                System.err.println(Files.readString(log));
                }
            catch (Throwable diagnostics)
                {
                failure.addSuppressed(diagnostics);
                }
            throw failure;
            }
        finally
            {
            if (child.isAlive())
                {
                child.destroyForcibly().waitFor(20, TimeUnit.SECONDS);
                }
            }
        }

    public static void main(String[] args) throws Exception
        {
        try
            {
            NamedCache<?, ?> cache = CacheFactory.getCache("empty");
            PartitionedService service = (PartitionedService) cache.getCacheService();
            assertEquals(1031, service.getPartitionCount());
            assertEquals(1, service.getBackupCount());
            assertEquals("active-backup", service.getPersistenceMode());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (service.getOwnedPartitions(CacheFactory.getCluster().getLocalMember()).cardinality() != 1031)
                {
                assertTrue("ownership did not complete", System.nanoTime() < deadline);
                Thread.sleep(100);
                }
            assertTrue("probe must not write application data", cache.isEmpty());
            assertTrue("test must use the constrained heap", Runtime.getRuntime().maxMemory() <= 256L * 1024 * 1024);
            System.out.println("IDLE_OWNERSHIP_VERIFIED partitions=1031");
            }
        finally
            {
            CacheFactory.shutdown();
            }
        }
    }
