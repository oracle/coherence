/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package cache;

import com.tangosol.net.CacheFactory;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import static org.junit.Assert.*;

/** Local and remote management collection on shared, split and journal caches. */
public class CompressionMetricsTests
    {
    @Test public void sharedHeap() throws Exception {run("heap", false);}
    @Test public void partitionedHeap() throws Exception {run("heap", true);}
    @Test public void directJournal() throws Exception {run("journal", true);}

    private void run(String prefix, boolean partitioned) throws Exception
        {
        Path parent = Path.of(System.getProperty("metrics.output", "target/compression-metrics"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, prefix + "-" + partitioned + "-").toAbsolutePath();
        String classpath = Path.of(CompressionMetricsMember.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String cluster = "CompressionMetrics-" + UUID.randomUUID();
        List<Node> nodes = new ArrayList<>();
        System.out.println("COMPRESSION_METRICS_EVIDENCE " + output);
        try
            {
            for (int i = 0; i < 3; i++)
                {
                List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-Xms64m", "-Xmx256m", "-XX:ActiveProcessorCount=4", "-cp", classpath,
                        "-Dcoherence.cluster=" + cluster, "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                        "-Dcoherence.clusterport=" + (18000 + Math.floorMod(cluster.hashCode(), 30000)),
                        "-Dcoherence.distributed.localstorage=true", "-Dcoherence.management=all",
                        "-Dcoherence.management.remote=true", "-Dcoherence.management.refresh.policy=refresh-expired",
                        "-Dcoherence.management.refresh.expiry=10ms", "-Dcoherence.log.level=3",
                        "-Dcoherence.cacheconfig=compression-metrics-cache-config.xml", "-Dcoherence.override=compression-fault-override.xml",
                        "-Dcoherence.member=metrics-" + i, "-Djava.net.preferIPv4Stack=true",
                        "-Dmetrics.prefix=" + prefix, "-Dmetrics.partitioned=" + partitioned,
                        "-Dmetrics.jfr=" + output.resolve(i + ".jfr"),
                        "-Dfault.active=" + output.resolve(i + "/active"), "-Dfault.backup=" + output.resolve(i + "/backup"),
                        "-Dfault.snapshot=" + output.resolve(i + "/snapshot"), "-Dfault.trash=" + output.resolve(i + "/trash"),
                        CompressionMetricsMember.class.getName()));
                Files.write(output.resolve(i + ".command.txt"), command);
                Node node = new Node(command, output.resolve(i + ".log")); nodes.add(node); assertEquals("ready", node.receive());
                }
            await(() -> nodes.stream().allMatch(n -> n.command("state").equals("3 0")), "ownership");
            await(() -> nodes.stream().allMatch(n -> n.command("active").equals("true")), "activation");
            phase(nodes, "seed"); nodes.get(0).expect("seed", "ok");
            await(() -> nodes.stream().allMatch(n -> n.command("settled").equals("true")), "backup completion");
            phase(nodes, "collect"); for (Node node : nodes) node.expect("collect 1 0 0", "ok");
            phase(nodes, "reads"); nodes.get(0).expect("read", "ok");
            phase(nodes, "collect-read"); for (Node node : nodes) node.expect("collect 1 0 1", "ok");
            phase(nodes, "project"); for (Node node : nodes) node.expect("project", "ok");
            phase(nodes, "collect-project"); for (Node node : nodes) node.expect("collect 1 1 2", "ok");
            phase(nodes, "reset"); nodes.get(0).expect("reset", "ok");
            for (Node node : nodes) node.expect("collect 0 0 0", "ok");
            phase(nodes, "reads-reset"); nodes.get(0).expect("read", "ok");
            phase(nodes, "project-reset"); for (Node node : nodes) node.expect("project", "ok");
            phase(nodes, "collect-reset"); for (Node node : nodes) node.expect("collect 0 1 2", "ok");
            phase(nodes, "done"); Files.writeString(output.resolve("passed.txt"), "management passed\n");
            }
        finally
            {
            List<String> exits = new ArrayList<>();
            for (int i = nodes.size() - 1; i >= 0; i--)
                {Node node = nodes.get(i); node.close(); exits.add(i + " " + node.process.pid() + " " + node.process.exitValue());}
            Files.write(output.resolve("exits.txt"), exits);
            }
        for (Node node : nodes) assertEquals("child failure; " + output, 0, node.process.exitValue());
        if (Boolean.getBoolean("compression.metrics.trace")) CompressionMetricsTrace.verify(output);
        }

    private static void phase(List<Node> nodes, String name) {for (Node node : nodes) node.expect("phase " + name, "ok");}
    private static void await(BooleanSupplier condition, String label) throws Exception
        {
        long end = System.nanoTime() + Duration.ofSeconds(75).toNanos();
        do {if (condition.getAsBoolean()) return; Thread.sleep(100);} while (System.nanoTime() < end);
        throw new AssertionError(label);
        }

    private static class Node implements AutoCloseable
        {
        Node(List<String> command, Path log) throws Exception
            {
            this.log = log; process = new ProcessBuilder(command).redirectErrorStream(true).start();
            input = new PrintWriter(process.getOutputStream(), true);
            reader = new Thread(() ->
                {
                try (var lines = new BufferedReader(new InputStreamReader(process.getInputStream())); var output = Files.newBufferedWriter(log))
                    {
                    for (String line; (line = lines.readLine()) != null; )
                        {output.write(line); output.newLine(); output.flush(); if (line.startsWith("METRICS ")) replies.add(line.substring(8));}
                    }
                catch (Exception e) {replies.add("ERROR " + e);}
                finally {replies.add("EOF");}
                }, "metrics-output");
            reader.start();
            }
        void send(String value) {input.println(value); if (input.checkError()) throw new AssertionError("closed child " + log);}
        String receive()
            {
            try
                {
                String value = replies.poll(90, TimeUnit.SECONDS);
                if (value == null || value.equals("EOF") || value.startsWith("ERROR")) throw new AssertionError("child unavailable " + log + " " + value);
                return value;
                }
            catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new AssertionError(e);}
            }
        String command(String command) {send(command); return receive();}
        void expect(String command, String expected) {assertEquals(command + " " + log, expected, command(command));}
        public void close() throws Exception
            {
            if (process.isAlive())
                {
                input.println("quit");
                if (!process.waitFor(15, TimeUnit.SECONDS)) {process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS);}
                }
            input.close(); reader.join(5000);
            }
        final Process process; final Path log; final PrintWriter input; final Thread reader;
        final LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
        }
    }
