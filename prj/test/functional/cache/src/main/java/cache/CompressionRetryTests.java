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
 * Lost replies preserve exact old results through primary loss and orderly transfer.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class CompressionRetryTests
    {
    @Test public void presentCrash() throws Exception {run("crash", true, true);}
    @Test public void absentCrash() throws Exception {run("crash", false, true);}
    @Test public void presentTransfer() throws Exception {run("transfer", true, true);}
    @Test public void absentTransfer() throws Exception {run("transfer", false, true);}

    @Test public void explicitCrash() throws Exception {run("crash", true, false);}
    @Test public void explicitTransfer() throws Exception {run("transfer", true, false);}

    @Test public void delayedAbsentCrash() throws Exception {run("crash", false, true, true);}
    @Test public void delayedPresentCrash() throws Exception {run("crash", true, true, true);}

    static void run(String shape, boolean enabled, boolean indexed) throws Exception
        {
        run(shape, enabled, indexed, false);
        }

    static void run(String shape, boolean enabled, boolean indexed, boolean delayed) throws Exception
        {
        Path parent = Path.of(System.getProperty("retry.output", "target/test-output/compression-retry"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, shape + "-" + enabled + "-" + indexed + "-").toAbsolutePath();
        String classpath = Path.of(CompressionRetryMember.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String cluster = "CompressionRetry-" + UUID.randomUUID();
        List<Process> children = new ArrayList<>();
        System.out.println("COMPRESSION_RETRY_EVIDENCE " + output);
        try
            {
            for (int member = 0; member < 4; member++)
                {
                List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-Xms128m", "-Xmx128m", "-XX:+UseG1GC", "-XX:ActiveProcessorCount=4", "-XX:+ExitOnOutOfMemoryError",
                        "-cp", classpath, "-Dcoherence.cluster=" + cluster,
                        "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                        "-Dcoherence.clusterport=" + (18000 + Math.floorMod(cluster.hashCode(), 30000)),
                        "-Dcoherence.distributed.localstorage=" + (member != 0), "-Dcoherence.management=none", "-Dcoherence.log.level=3",
                        "-Dcoherence.cacheconfig=compression-retry-cache-config.xml", "-Djava.net.preferIPv4Stack=true",
                        "-Dpressure.enabled=true", "-Dretry.mode=" + shape, "-Dretry.present=" + enabled, "-Dretry.indexed=" + indexed,
                        "-Dretry.delay.backup=" + delayed,
                        CompressionRetryMember.class.getName(), output.toString(), Integer.toString(member)));
                Files.write(output.resolve(member + ".command.txt"), command);
                children.add(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.resolve(member + ".log").toFile()).start());
                }
            long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(8);
            for (int member = 0; member < 4; member++)
                {
                Process child = children.get(member);
                assertTrue("timeout " + output, child.waitFor(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS));
                assertEquals("child " + member + " failed: " + output
                        + (child.exitValue() == 0 ? "" : childLogs(output)), 0, child.exitValue());
                assertTrue(Files.readString(output.resolve(member + ".log")).contains("RETRY PASS"));
                assertTrue(Files.size(output.resolve(member + ".jfr")) > 0);
                }
            if (delayed)
                {
                int held = 0;
                for (int member = 2; member < 4; member++)
                    {
                    if (Files.exists(output.resolve("held-" + member)))
                        {
                        held++;
                        assertTrue("missing saved result was not observed", Files.exists(output.resolve("checked-" + member)));
                        }
                    }
                assertEquals("hold the last backup after its acknowledgement", 1, held);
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

    private static String childLogs(Path output)
        {
        StringBuilder text = new StringBuilder();
        for (int member = 0; member < 4; member++)
            {
            Path log = output.resolve(member + ".log");
            text.append("\n--- ").append(log).append(" ---\n");
            try (var file = new java.io.RandomAccessFile(log.toFile(), "r"))
                {
                byte[] tail = new byte[(int) Math.min(file.length(), 8192)];
                file.seek(file.length() - tail.length);
                file.readFully(tail);
                text.append(new String(tail, java.nio.charset.StandardCharsets.UTF_8));
                }
            catch (java.io.IOException e)
                {
                text.append(e);
                }
            }
        return text.toString();
        }
    }
