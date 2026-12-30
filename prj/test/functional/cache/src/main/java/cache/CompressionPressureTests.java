/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.net.CacheFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Equal constrained heaps with indexes, deferred events and coalesced write-behind.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class CompressionPressureTests
    {
    @Test public void compressed() throws Exception {run("half", true);}
    @Test public void uncompressed() throws Exception {run("half", false);}
    @Test public void randomCompressed() throws Exception {run("random", true);}
    @Test public void randomUncompressed() throws Exception {run("random", false);}
    @Test public void smallCompressed() throws Exception {run("small", true);}
    @Test public void smallUncompressed() throws Exception {run("small", false);}

    @Test public void largeCompressed() throws Exception {run("large", true);}
    @Test public void largeUncompressed() throws Exception {run("large", false);}

    static void run(String shape, boolean enabled) throws Exception
        {
        Path parent = Path.of(System.getProperty("pressure.output", "target/compression-pressure"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, shape + "-" + enabled + "-").toAbsolutePath();
        String classpath = Path.of(CompressionPressureMember.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String cluster = "CompressionPressure-" + UUID.randomUUID();
        List<Process> children = new ArrayList<>();
        System.out.println("COMPRESSION_PRESSURE_EVIDENCE " + output);
        try
            {
            for (int member = 0; member < 3; member++)
                {
                List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-Xms128m", "-Xmx128m", "-XX:+UseG1GC", "-XX:ActiveProcessorCount=4", "-XX:+ExitOnOutOfMemoryError",
                        "-cp", classpath, "-Dcoherence.cluster=" + cluster,
                        "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                        "-Dcoherence.clusterport=" + (18000 + Math.floorMod(cluster.hashCode(), 30000)),
                        "-Dcoherence.distributed.localstorage=true", "-Dcoherence.management=none", "-Dcoherence.log.level=3",
                        "-Dcoherence.cacheconfig=compression-pressure-cache-config.xml", "-Djava.net.preferIPv4Stack=true",
                        "-Dpressure.enabled=" + enabled, "-Dpressure.shape=" + shape,
                        "-Dpressure.count=" + Integer.getInteger("pressure.count", shape.equals("small") ? 8192 : shape.equals("large") ? 64 : 1024),
                        "-Dpressure.ballast.mb=" + Integer.getInteger("pressure.ballast.mb", 24),
                        "-Dpressure.trace=" + System.getProperty("pressure.trace", "true"),
                        CompressionPressureMember.class.getName(), output.toString(), Integer.toString(member)));
                Files.write(output.resolve(member + ".command.txt"), command);
                children.add(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.resolve(member + ".log").toFile()).start());
                }
            long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(8);
            for (int member = 0; member < 3; member++)
                {
                Process child = children.get(member);
                assertTrue("timeout " + output, child.waitFor(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS));
                assertEquals("child " + member + " failed: " + output, 0, child.exitValue());
                assertTrue(Files.readString(output.resolve(member + ".log")).contains("PRESSURE PASS"));
                assertTrue(Files.size(output.resolve(member + ".jfr")) > 0);
                }
            Files.writeString(output.resolve("passed.txt"), "shape=" + shape + "\nenabled=" + enabled + "\n");
            }
        finally
            {
            List<String> exits = new ArrayList<>();
            for (int member = 0; member < children.size(); member++)
                {
                Process child = children.get(member);
                if (child.isAlive()) {child.destroy(); if (!child.waitFor(10, TimeUnit.SECONDS)) {child.destroyForcibly(); child.waitFor(10, TimeUnit.SECONDS);}}
                exits.add(member + " " + child.pid() + " " + (child.isAlive() ? "alive" : child.exitValue()));
                }
            Files.write(output.resolve("exits.txt"), exits);
            }
        }
    }
