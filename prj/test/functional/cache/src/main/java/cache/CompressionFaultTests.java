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

/** Custom delta fallback and actual TCMP outage/rejoin on three isolated JVMs. */
public class CompressionFaultTests
    {
    @Test public void customSharedHeap() throws Exception {run("custom", false, true, false);}
    @Test public void customPartitionedHeap() throws Exception {run("custom", true, true, false);}
    @Test public void disabledCompressionControl() throws Exception {run("custom", true, false, false);}
    @Test public void partitionAndRejoinStoredCopies() throws Exception {run("default", true, true, true);}
    @Test public void partitionAndRejoinCustomDeltas() throws Exception {run("custom", true, true, true);}

    @Test public void journalPartitionAndRejoinStoredCopies() throws Exception {run("journal-default", true, true, true);}
    @Test public void journalPartitionAndRejoinCustomDeltas() throws Exception {run("journal-custom", true, true, true);}

    @Test
    public void shouldKeepDiagnosticsOutOfControlReplies() throws Exception
        {
        Path parent = Path.of(System.getProperty("fault.output", "target/compression-fault"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, "control-output-").toAbsolutePath();
        String classpath = Path.of(CompressionFaultMember.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> command = List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp", classpath, ControlOutputProbe.class.getName());
        try (Node node = new Node(command, output.resolve("probe.log")))
            {
            assertEquals("diagnostics must not hide the control reply", "ready",
                    node.replies.poll(10, TimeUnit.SECONDS));
            assertTrue(Files.readString(node.errorLog).contains("diagnostic without newline "));
            assertFalse(Files.readString(node.log).contains("diagnostic without newline "));
            }
        }

    /**
     * Child process used to exercise stdout and stderr separation.
     *
     * @author Aleks Seovic  2026.12.30
     * @since 27.01
     */
    public static class ControlOutputProbe
        {
        public static void main(String[] args) throws Exception
            {
            System.err.print("diagnostic without newline ");
            System.err.flush();
            System.out.println("FAULT ready");
            System.out.flush();
            try (var input = new BufferedReader(new InputStreamReader(System.in)))
                {
                for (String line; (line = input.readLine()) != null; )
                    {
                    if (line.equals("quit")) return;
                    }
                }
            }
        }

    private void run(String cache, boolean partitioned, boolean compressed, boolean network) throws Exception
        {
        boolean journal = cache.startsWith("journal-");
        String scenario = cache + "-" + partitioned + "-" + compressed + "-" + network;
        Path parent = Path.of(System.getProperty("fault.output", "target/compression-fault"));
        Files.createDirectories(parent);
        Path output = Files.createTempDirectory(parent, scenario + "-").toAbsolutePath();
        String classpath = Path.of(CompressionFaultMember.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String cluster = "CompressionFault-" + UUID.randomUUID();
        List<Node> nodes = new ArrayList<>();
        System.out.println("COMPRESSION_FAULT_EVIDENCE " + output);
        try
            {
            for (int i = 0; i < 3; i++)
                {
                List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                        "-Xms64m", "-Xmx256m", "-XX:ActiveProcessorCount=4", "-cp", classpath,
                        "-Dcoherence.cluster=" + cluster, "-Dcoherence.wka=127.0.0.1", "-Dcoherence.localhost=127.0.0.1",
                        "-Dcoherence.clusterport=" + (18000 + Math.floorMod(cluster.hashCode(), 30000)),
                        "-Dcoherence.distributed.localstorage=true", "-Dcoherence.management=none", "-Dcoherence.log.level=3",
                        "-Dcoherence.transport.reliable=datagram", "-Dcoherence.guard.timeout=60000",
                        "-Dcoherence.cacheconfig=compression-fault-cache-config.xml", "-Dcoherence.override=compression-fault-override.xml",
                        "-Dcoherence.member=fault-" + i, "-Djava.net.preferIPv4Stack=true",
                        "-Dfault.cache=" + cache, "-Dfault.partitioned=" + partitioned, "-Dfault.compressed=" + compressed,
                        "-Dfault.jfr=" + output.resolve(i + ".jfr"),
                        "-Dfault.active=" + output.resolve(i + "/active"), "-Dfault.backup=" + output.resolve(i + "/backup"),
                        "-Dfault.snapshot=" + output.resolve(i + "/snapshot"), "-Dfault.trash=" + output.resolve(i + "/trash"),
                        CompressionFaultMember.class.getName()));
                Files.write(output.resolve(i + ".command.txt"), command);
                Node node = new Node(command, output.resolve(i + ".log")); nodes.add(node);
                assertTrue(node.receive().startsWith("cluster-ready "));
                }
            await(() ->
                {
                boolean ready = true;
                for (Node node : nodes)
                    {
                    String[] state = node.command("bootstrap").split(" ");
                    assertEquals("storage must wait for the complete cluster", "false", state[1]);
                    ready &= Integer.parseInt(state[0]) == nodes.size();
                    }
                return ready;
                }, "cluster bootstrap incomplete");
            for (Node node : nodes) node.send("start");
            for (Node node : nodes) assertTrue(node.receive().startsWith("ready "));
            Node a = nodes.get(0), c = nodes.get(2);
            balanced(nodes, 3);
            if (journal) await(() -> nodes.stream().allMatch(n -> n.command("activated").equals("true")), "compression activation");
            String initial = c.command("state");
            assertTrue("isolated member must own populated keys", Integer.parseInt(initial.split(" ")[2]) > 0);
            phase(nodes, "seed"); a.expect("seed", "ok"); copies(nodes, 0, false);
            if (journal) {phase(nodes, "default-expiry"); a.expect("same-default 0", "ok"); copies(nodes, 0, false);}
            phase(nodes, "replacement"); a.expect("update 1", "ok"); copies(nodes, 1, false);
            phase(nodes, "raw-transition"); a.expect("update 2", "ok"); copies(nodes, 2, false);
            if (!journal) {phase(nodes, "expiry"); a.expect("touch", "ok"); copies(nodes, 2, false, true);}
            phase(nodes, "reads"); a.expect("get 2 false", "ok");
            if (network)
                {
                phase(nodes, "transient"); c.expect("block", "ok");
                a.send("put 1 2");
                assertNull("update should wait for the isolated primary/backup", a.replies.poll(350, TimeUnit.MILLISECONDS));
                c.expect("heal", "ok"); assertEquals("ok", a.receive());
                balanced(nodes, 3); copies(nodes, 1, false);
                assertEquals("transient outage unexpectedly replaced the member", initial.split(" ")[3], c.command("state").split(" ")[3]);

                phase(nodes, "partition"); c.expect("block", "ok");
                balanced(nodes.subList(0, 2), 2);
                await(() -> c.command("fenced").equals("true"), "minority was not fenced");
                copies(nodes.subList(0, 2), 1, false);
                phase(nodes, "majority-update"); a.expect("update 3", "ok"); a.expect("erase", "ok");
                copies(nodes.subList(0, 2), 3, true);
                phase(nodes, "rejoin"); c.expect("heal", "ok");
                assertTrue(c.command("rejoin").startsWith("ready "));
                balanced(nodes, 3); copies(nodes, 3, true);
                if (!journal) {phase(nodes, "resumed-expiry"); a.expect("touch", "ok"); copies(nodes, 3, true, true);}
                phase(nodes, "final-reads"); a.expect("get 3 true", "ok");
                }
            else
                {
                phase(nodes, "restore-compressed"); a.expect("update 3", "ok"); copies(nodes, 3, false);
                phase(nodes, "unchanged"); a.expect("update 3", "ok"); copies(nodes, 3, false);
                phase(nodes, "erase"); a.expect("erase", "ok"); copies(nodes, 3, true);
                phase(nodes, "final-reads"); a.expect("get 3 true", "ok");
                }
            int extracted = 0, applied = 0;
            for (Node node : nodes)
                {
                String[] counts = node.command("counts").split(" ");
                extracted += Integer.parseInt(counts[0]); applied += Integer.parseInt(counts[1]);
                assertEquals("custom codec failures", 0, Integer.parseInt(counts[2]));
                }
            if (cache.endsWith("custom")) {assertTrue(extracted > 0); assertTrue(applied > 0);}
            else {assertEquals(0, extracted); assertEquals(0, applied);}
            phase(nodes, "done");
            Files.writeString(output.resolve("passed.txt"), "scenario=" + scenario + "\nextract=" + extracted + "\napply=" + applied + "\n");
            }
        finally
            {
            List<String> exits = new ArrayList<>();
            for (int i = nodes.size() - 1; i >= 0; i--)
                {Node node = nodes.get(i); node.close(); exits.add(i + " " + node.process.pid() + " " + node.process.exitValue());}
            Files.write(output.resolve("exits.txt"), exits);
            }
        for (Node node : nodes) assertEquals("child failure; " + output, 0, node.process.exitValue());
        }

    private static void phase(List<Node> nodes, String phase)
        {for (Node node : nodes) node.expect("phase " + phase, "ok");}
    private static void copies(List<Node> nodes, int generation, boolean erased)
        {copies(nodes, generation, erased, false);}
    private static void copies(List<Node> nodes, int generation, boolean erased, boolean expiring)
        {for (Node node : nodes) await(() -> node.command("copies " + generation + " " + erased + " " + expiring).startsWith("verified "), "copies diverged: " + node.log);}
    private static void balanced(List<Node> nodes, int count)
        {
        await(() ->
            {
            var states = nodes.stream().map(n -> n.command("state").split(" ")).toList();
            // two survivors can own all keys but cannot provide two backups
            return states.stream().allMatch(s -> Integer.parseInt(s[0]) == count
                        && (count != 3 || Integer.parseInt(s[1]) == 0))
                    && states.stream().mapToInt(s -> Integer.parseInt(s[2])).sum() == CompressionFaultMember.COUNT;
            }, "ownership not balanced");
        }
    private static void await(BooleanSupplier check, String message)
        {
        long end = System.nanoTime() + Duration.ofSeconds(75).toNanos();
        do
            {
            if (check.getAsBoolean()) return;
            try {Thread.sleep(100);} catch (InterruptedException e) {Thread.currentThread().interrupt(); throw new AssertionError(e);}
            }
        while (System.nanoTime() < end);
        throw new AssertionError(message);
        }

    private static class Node implements AutoCloseable
        {
        Node(List<String> command, Path log) throws Exception
            {
            this.log = log;
            errorLog = log.resolveSibling(log.getFileName() + ".stderr.log");
            process = new ProcessBuilder(command).redirectError(errorLog.toFile()).start();
            input = new PrintWriter(process.getOutputStream(), true);
            reader = new Thread(() ->
                {
                try (var lines = new BufferedReader(new InputStreamReader(process.getInputStream())); var output = Files.newBufferedWriter(log))
                    {
                    for (String line; (line = lines.readLine()) != null; )
                        {output.write(line); output.newLine(); output.flush(); if (line.startsWith("FAULT ")) replies.add(line.substring(6));}
                    }
                catch (Exception e) {replies.add("ERROR " + e);}
                finally {replies.add("EOF");}
                }, "fault-output");
            reader.start();
            }
        void send(String value) {input.println(value); if (input.checkError()) throw new AssertionError("closed child " + log);}
        String receive()
            {
            try
                {
                String value = replies.poll(90, TimeUnit.SECONDS);
                if (value == null || value.equals("EOF") || value.startsWith("ERROR")) throw new AssertionError("child unavailable " + log + " stderr=" + errorLog + " " + value);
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
                input.println("heal"); input.println("quit");
                if (!process.waitFor(15, TimeUnit.SECONDS)) {process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS);}
                }
            input.close(); reader.join(5000);
            }
        final Process process; final Path log; final Path errorLog; final PrintWriter input; final Thread reader;
        final LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
        }
    }
