/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.tangosol.net.Coherence;
import com.tangosol.net.DrainStatus;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Verify the automatic JVM hook in a separate process with one backup.
 */
public class ManagedShutdownTests
    {
    @Test
    public void shouldFinishJvmShutdownAfterAdministrativeResume() throws Exception
        {
        Path dir = Files.createTempDirectory("managed-shutdown-");
        String cluster = "ManagedShutdown-" + UUID.randomUUID();
        List<Process> children = new ArrayList<>();
        try
            {
            Process first = start(dir, cluster, "first", children);
            awaitFile(dir, "first", first);
            Process target = start(dir, cluster, "target", children);
            awaitFile(dir, "timeout", target);
            assertTrue(target.isAlive());

            start(dir, cluster, "second", children);
            assertTrue("JVM shutdown did not finish: " + dir, target.waitFor(90, TimeUnit.SECONDS));
            assertEquals("Target failed: " + dir, 0, target.exitValue());
            assertTrue("Target closed without a successful resume: " + dir, Files.exists(dir.resolve("resumed")));
            Files.createFile(dir.resolve("check"));
            awaitFile(dir, "verified", first);
            }
        finally
            {
            children.stream().filter(Process::isAlive).forEach(Process::destroyForcibly);
            for (Process child : children)
                {
                child.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }

    private Process start(Path dir, String cluster, String role, List<Process> children) throws Exception
        {
        String cp = Path.of(Member.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + File.pathSeparator + Path.of(Coherence.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xms32m", "-Xmx192m", "-cp", cp, "-Dprototype.dir=" + dir, "-Dcoherence.cluster=" + cluster,
                "-Dcoherence.member=" + role, "-Dcoherence.cacheconfig=member-drain-cache-config.xml",
                "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.wka=127.0.0.1", "-Dcoherence.ttl=0",
                "-Djava.net.preferIPv4Stack=true", Member.class.getName(), role, dir.toString());
        builder.environment().remove("COHERENCE_SERVER_DRAIN_TIMEOUT");
        if (role.equals("target"))
            {
            builder.environment().put("COHERENCE_SERVER_DRAIN_TIMEOUT", "3s");
            }
        Process child = builder.redirectErrorStream(true).redirectOutput(dir.resolve(role + ".log").toFile()).start();
        children.add(child);
        return child;
        }

    private void awaitFile(Path dir, String name, Process child) throws Exception
        {
        Path file = dir.resolve(name);
        Member.await(() -> Files.exists(file) || !child.isAlive(), dir);
        assertTrue("Child exited before " + file, Files.exists(file));
        }

    /** Only the target receives the deployment property. The test administrator explicitly resumes its drain. */
    public static class Member
        {
        public static void main(String[] args) throws Exception
            {
            Path dir = Path.of(args[1]);
            var server = Coherence.clusterMember().start().join();
            var map = server.getSession().<Integer, String>getMap("drain-probe");
            var cluster = server.getCluster();
            switch (args[0])
                {
                case "first" ->
                    {
                    Files.createFile(dir.resolve("first"));
                    await(() -> Files.exists(dir.resolve("check")), dir);
                    await(() -> cluster.getMemberSet().size() == 2, dir);
                    for (int i = 0; i < 101; i++)
                        {
                        if (!("value-" + i).equals(map.get(i))) throw new AssertionError("Lost entry " + i);
                        }
                    Files.createFile(dir.resolve("verified"));
                    }
                case "target" ->
                    {
                    if (!server.getConfiguration().getDrainTimeout().orElseThrow().equals(Duration.ofSeconds(3)))
                        throw new AssertionError("Environment variable ignored");
                    await(() -> cluster.getMemberSet().size() == 2, dir);
                    for (int i = 0; i < 101; i++) map.put(i, "value-" + i);
                    // Verify actual closure before allowing the test administrator to leave the JVM.
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> recover(server, dir), "TestAdministrator"));
                    System.exit(0);
                    }
                case "second" -> server.whenClosed().join();
                }
            }

        private static void recover(Coherence server, Path dir)
            {
            try
                {
                var cluster = server.getCluster();
                var member = cluster.getLocalMember();
                var map = server.getSession().<Integer, String>getMap("drain-probe");
                await(() -> member.getCurrentDrain().map(d -> d.getStatus().canResume()).orElse(false), dir);
                var drain = member.getCurrentDrain().orElseThrow();
                if (drain.getStatus().getState() != DrainStatus.State.TIMED_OUT || server.isClosed()
                        || !"value-0".equals(map.get(0))) throw new AssertionError("Storage was not retained");
                Files.createFile(dir.resolve("timeout"));
                await(() -> cluster.getMemberSet().size() == 3, dir);
                if (drain.getStatus().getAttempt() != 1) throw new AssertionError("Unexpected automatic retry");
                var status = drain.resume(Duration.ofSeconds(45)).toCompletableFuture().get(50, TimeUnit.SECONDS);
                if (status.getAttempt() != 2 || !status.isReadyToStop()) throw new AssertionError(status);
                server.whenClosed().get(15, TimeUnit.SECONDS);
                Files.createFile(dir.resolve("resumed"));
                }
            catch (Exception error)
                {
                throw new AssertionError(error);
                }
            }

        static void await(BooleanSupplier condition, Path dir) throws Exception
            {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
            while (!condition.getAsBoolean())
                {
                if (System.nanoTime() >= deadline) throw new AssertionError("Timed out, see " + dir);
                Thread.sleep(50);
                }
            }
        }
    }
