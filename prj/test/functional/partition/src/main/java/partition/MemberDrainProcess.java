/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package partition;

import com.tangosol.coherence.component.util.SafeService;
import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService;

import com.tangosol.net.CacheFactory;
import com.tangosol.net.Member;
import com.tangosol.net.NamedCache;

import com.tangosol.net.partition.Ownership;
import com.tangosol.net.partition.PartitionEvent;
import com.tangosol.net.partition.PartitionListener;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.net.partition.SimpleAssignmentStrategy;
import com.tangosol.net.partition.SimplePartitionKey;

import com.tangosol.util.CompositeKey;
import com.tangosol.util.SafeHashMap;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Real-process qualification of the public drain API and stock assignment strategy.
 * The parent owns the acknowledged ledger and every child it may terminate.
 * Test-only gates hold real transfer boundaries; no strategy rewrites ownership.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainProcess
    {
    public static void main(String[] args) throws Exception
        {
        Files.createDirectories(DIR);
        if (args[0].equals("worker"))
            {
            worker();
            return;
            }

        MemberDrainProcess probe = new MemberDrainProcess();
        int               exit  = 0;
        Properties        result = properties("scenario", args[0], "started", Instant.now());
        try
            {
            probe.run(args[0]);
            probe.running.set(false);
            probe.writer.join(15_000L);
            require(!probe.writer.isAlive(), "writer did not stop before final verification");
            probe.verify(args[0].equals("legacy-gap"));
            if (probe.topicSubscriber != null)
                {
                java.util.Set<String> received = new java.util.HashSet<>();
                received.add(probe.topicFirst.get(10, TimeUnit.SECONDS).getValue());
                for (int i = 1; i < 100; i++) received.add(probe.topicSubscriber.receive().get(10, TimeUnit.SECONDS).getValue());
                for (int i = 0; i < 100; i++) require(received.contains("topic-" + i), "missing acknowledged topic element " + i);
                }
            for (String member : probe.children.keySet())
                {
                List<String> lines = Files.readAllLines(DIR.resolve(member + ".log"));
                for (int index = 0; index < lines.size(); index++)
                    {
                    String line = lines.get(index);
                    boolean expectedDenial = args[0].equals("restart-fence") && member.equals("A")
                            && line.contains("thread=DistributedCache:DrainOther") && index + 1 < lines.size()
                            && lines.get(index + 1).contains("Member is draining; cannot start storage service DrainOther");
                    require(!line.contains("due to unhandled exception") || expectedDenial,
                            "service failed unexpectedly on " + member + ": " + line);
                    }
                }
            require(!Files.readString(DIR.resolve("driver.log")).contains("due to unhandled exception"),
                    "driver service failed unexpectedly");
            result.setProperty("outcome", "PASS");
            }
        catch (Throwable error)
            {
            error.printStackTrace();
            result.setProperty("outcome", "FAIL");
            result.setProperty("error", error.toString());
            exit = 1;
            }
        finally
            {
            result.setProperty("acknowledged", String.valueOf(probe.acknowledged.get()));
            result.setProperty("writeExceptions", String.valueOf(probe.writeExceptions.get()));
            result.setProperty("missing", String.valueOf(probe.missing));
            result.setProperty("verifiedAcknowledged", String.valueOf(probe.verifiedAcknowledged));
            result.setProperty("recordLimit", String.valueOf(RECORD_LIMIT));
            result.setProperty("probeAcknowledgedKeys", String.valueOf(probe.probeLedger.size()));
            result.setProperty("otherAcknowledgedKeys", String.valueOf(probe.otherLedger.size()));
            result.setProperty("finished", Instant.now().toString());
            save("result.properties", result);
            probe.close();
            }
        System.out.println("PROBE_RESULT " + result);
        System.exit(exit);
        }

    private void run(String scenario) throws Exception
        {
        if (scenario.startsWith("same-machine-"))
            {
            System.setProperty("drain.same.machine", "true");
            scenario = scenario.substring("same-machine-".length());
            }
        if (scenario.equals("unsupported-zero")) System.setProperty("drain.backups", "0");
        if (scenario.equals("unsupported-async")) System.setProperty("drain.async", "true");
        if (scenario.equals("unsupported-strategy")) System.setProperty("drain.strategy", UnqualifiedStrategy.class.getName());
        if (scenario.equals("topic-service")) System.setProperty("drain.topic", "true");
        if (scenario.equals("persistence")) System.setProperty("drain.persistence", "true");
        if (scenario.equals("event-traffic")) System.setProperty("drain.events", "true");
        if (scenario.equals("large-snapshot")) System.setProperty("drain.payload.kb", "32");
        boolean management = scenario.startsWith("jmx-");
        if (management)
            {
            scenario = scenario.substring(4);
            }
        boolean blocked = scenario.equals("blocked-resume") || scenario.equals("timeout-resume")
                || scenario.equals("cancel") || scenario.equals("conflict")
                || scenario.equals("incompatible-join") || scenario.equals("downgrade-after-cancel");
        if (scenario.equals("legacy-senior"))
            {
            startLegacy(false);
            }
        if (scenario.equals("coordinator-failover"))
            {
            start("S");
            }
        start("A");
        start("B");
        if (!blocked)
            {
            start("C");
            }
        if (Integer.getInteger("drain.backups", 1) > 1 || scenario.equals("sequential"))
            {
            start("D");
            }
        cache = CacheFactory.getCache("drain-probe");
        other = CacheFactory.getCache("drain-other");
        if (scenario.equals("unsupported-zero"))
            {
            await("initial primary placement", () -> liveMembers().stream().allMatch(member ->
                    !read("state-" + member + ".properties").getProperty("global.primary", "").isEmpty()));
            }
        else
            {
            await("initial healthy distribution", this::healthy);
            }
        if (Boolean.getBoolean("drain.topic"))
            {
            var topic = CacheFactory.getConfigurableCacheFactory().<String>ensureTopic("drain-topic", MemberDrainProcess.class.getClassLoader());
            topicSubscriber = topic.createSubscriber(com.tangosol.net.topic.Subscriber.inGroup("drain-ledger"));
            topicFirst = topicSubscriber.receive();
            topicPublisher = topic.createPublisher();
            for (int i = 0; i < 100; i++) topicPublisher.publish("topic-" + i).join();
            }
        startWriter();
        awaitWrites(scenario.equals("large-snapshot") ? RECORD_LIMIT : PARTITIONS * 2);
        verify(false);
        event("seeded", "acknowledged=" + acknowledged.get());
        if (scenario.equals("suspended") || scenario.equals("quorum"))
            {
            pauseWriter();
            if (scenario.equals("suspended")) CacheFactory.getCluster().suspendService("DrainProbe");
            else save("deny-distribution", properties("denied", true));
            }
        if (scenario.equals("mixed-version"))
            {
            startLegacy(false);
            }
        String gate = scenario.startsWith("primary-inflight") || scenario.equals("coordinator-failover")
                || scenario.equals("cancel-inflight") || scenario.equals("timeout-inflight") ? "primary"
                : scenario.startsWith("backup-inflight") ? "backup" : "";
        plan("DRAIN", "", "", gate, gate.equals("primary") ? "A" : "B");
        save("drain-A", properties("timeout", scenario.equals("timeout-inflight") ? 6000 : scenario.equals("timeout-resume") ? 1500 : 60000,
                "cancelFuture", scenario.equals("future-cancel"), "management", management, "cancelImmediately", scenario.equals("cancel-immediately")));
        if (scenario.startsWith("unsupported-"))
            {
            await("unsupported storage semantics rejected", () -> state("A").equals("FAILED"));
            Properties rejected = read("drain-state-A.properties");
            require(rejected.getProperty("blockers", "").contains("UNSUPPORTED_SERVICE"), "missing unsupported-service reason");
            require(rejected.getProperty("draining").equals("false"), "unsupported request installed intent");
            verify(false);
            return;
            }
        if (scenario.equals("suspended") || scenario.equals("quorum"))
            {
            await("distribution policy blocks drain", () -> state("A").equals("BLOCKED"));
            require(read("drain-state-A.properties").getProperty("blockers", "").contains("DISTRIBUTION_DISALLOWED"), "missing policy blocker");
            require(children.get("A").isAlive(), "blocked drain stopped member");
            if (scenario.equals("suspended")) CacheFactory.getCluster().resumeService("DrainProbe");
            else Files.delete(DIR.resolve("deny-distribution"));
            resumeWriter();
            }
        if (scenario.equals("mixed-version") || scenario.equals("legacy-senior"))
            {
            await("older storage-disabled member blocks admission", () -> state("A").equals("FAILED"));
            Properties rejected = read("drain-state-A.properties");
            require(rejected.getProperty("blockers", "").contains("UNSUPPORTED_MEMBER"), "missing compatibility rejection");
            require(rejected.getProperty("draining").equals("false"), "unsupported admission installed intent");
            if (scenario.equals("legacy-senior"))
                {
                require("L".equals(CacheFactory.getCluster().getOldestMember().getMemberName()),
                        "Drain displaced the legacy senior");
                }
            verify(false);
            return;
            }
        if (blocked)
            {
            await("blocked operation", () -> state("A").equals("BLOCKED") || state("A").equals("TIMED_OUT"));
            require(children.get("A").isAlive(), "blocked drain terminated its target");
            require(read("drain-state-A.properties").getProperty("live").equals("true"), "drain changed liveness");
            require(read("drain-state-A.properties").getProperty("readiness").equals("false"), "drain did not remove readiness");
            require(!drained(), "blocked drain completed without enough survivors");
            if (scenario.equals("conflict"))
                {
                save("drain-B", properties("timeout", 30000));
                await("cluster-wide admission conflict", () -> state("B").equals("FAILED"));
                require(read("drain-state-B.properties").getProperty("blockers", "").contains("CONFLICT"), "missing conflict reason");
                }
            if (scenario.equals("incompatible-join"))
                {
                startLegacy(true);
                save("cancel-A", properties("requested", true));
                await("withdraw retained intent", () -> state("A").equals("CANCELLED"));
                verify(false);
                return;
                }
            if (scenario.equals("cancel") || scenario.equals("conflict") || scenario.equals("downgrade-after-cancel"))
                {
                save("cancel-A", properties("requested", true));
                await("acknowledged cancellation", () -> state("A").equals("CANCELLED"));
                require(!read("drain-state-A.properties").getProperty("draining").equals("true"), "cancelled member is still excluded");
                if (scenario.equals("conflict"))
                    {
                    Thread.sleep(2000);
                    require(state("B").equals("FAILED") && read("drain-state-B.properties").getProperty("draining").equals("false"),
                            "rejected competing admission started later without a new request");
                    }
                if (scenario.equals("downgrade-after-cancel"))
                    {
                    startLegacy(false);
                    }
                verify(false);
                return;
                }
            if (scenario.equals("timeout-resume"))
                {
                await("attempt timeout", () -> state("A").equals("TIMED_OUT"));
                require(read("drain-state-A.properties").getProperty("draining").equals("true"), "timeout withdrew intent");
                }
            start("C");
            if (scenario.equals("timeout-resume"))
                {
                save("resume-A", properties("requested", true));
                }
            }
        if (scenario.equals("cancel-immediately"))
            {
            await("immediate cancellation acknowledged", () -> state("A").equals("CANCELLED"));
            require(!read("drain-state-A.properties").getProperty("draining").equals("true"), "immediate cancellation retained exclusion");
            verify(false);
            return;
            }
        if (scenario.equals("coordinator-failover") || scenario.equals("cancel-inflight") || scenario.equals("timeout-inflight"))
            {
            awaitGate("primary");
            require(!drained(), "in-flight transfer was certified");
            if (scenario.equals("coordinator-failover"))
                {
                kill("S");
                }
            else if (scenario.equals("cancel-inflight"))
                {
                save("cancel-A", properties("requested", true));
                Thread.sleep(250);
                require(!state("A").equals("CANCELLED"), "cancellation completed before the held transfer reconciled");
                }
            else
                {
                await("in-flight timeout", () -> state("A").equals("TIMED_OUT"));
                require(children.get("A").isAlive(), "timeout stopped the target");
                }
            save("gate-release", properties("released", true));
            if (scenario.equals("cancel-inflight"))
                {
                await("in-flight cancellation acknowledged", () -> state("A").equals("CANCELLED"));
                verify(false);
                return;
                }
            if (scenario.equals("timeout-inflight"))
                {
                save("resume-A", properties("requested", true));
                }
            gate = "";
            }
        if (!gate.isEmpty())
            {
            awaitGate(gate);
            Properties boundary = read("gate-hit.properties");
            require(!drained(), "drain completed while a transfer was held");
            String victim = scenario.endsWith("source") || scenario.endsWith("old-backup") ? "A"
                    : scenario.endsWith("destination") ? boundary.getProperty("member")
                    : boundary.getProperty("primary");
            if (gate.equals("primary") && scenario.endsWith("destination"))
                {
                victim = boundary.getProperty("destination");
                }
            require(victim != null && !victim.isEmpty(), "failure boundary did not identify its victim");
            kill(victim);
            save("gate-release", properties("released", true));
            if (!victim.equals("A"))
                {
                await("drain blocked after independent failure", () -> state("A").equals("BLOCKED"));
                require(!drained(), "independent failure allowed unsafe completion");
                start(children.containsKey("D") ? "E" : "D");
                }
            else
                {
                await("surviving replicas recover", this::healthy);
                verify(false);
                return;
                }
            }
        await("public drain certificate", this::drained);
        require(read("state-A.properties").getProperty("owned.primary").equals("0")
                && read("state-A.properties").getProperty("owned.backup").equals("0"), "certificate retained target ownership");
        long eventsBefore = Long.parseLong(read("drain-state-A.properties").getProperty("events", "0"));
        awaitWrites(Math.max(acknowledged.get() + 20,
                scenario.equals("large-snapshot") ? RECORD_LIMIT * 3 : 0));
        if (scenario.equals("event-traffic"))
            {
            await("event traffic continues after certification", () ->
                    Long.parseLong(read("drain-state-A.properties").getProperty("events", "0")) > eventsBefore);
            require(drained(), "event traffic invalidated a completed evacuation");
            }
        verify(false);
        if (scenario.equals("timeout-resume") || scenario.equals("timeout-inflight"))
            {
            Properties state = read("drain-state-A.properties");
            require(state.getProperty("attempt").equals("2"), "resume did not create attempt two");
            require(state.getProperty("firstOutcome").equals("TIMED_OUT"), "resume changed the old completion stage");
            }
        if (scenario.equals("topic-service"))
            {
            require(read("drain-state-A.properties").getProperty("services", "").contains("DrainTopic"),
                    "topic storage service was omitted from the certificate");
            }
        if (scenario.equals("persistence"))
            {
            require(read("state-B.properties").getProperty("persistenceMode", "").equals("active-backup"),
                    "persistence scenario did not enable active-backup storage");
            }
        if (scenario.equals("restart-fence"))
            {
            save("test-restart-fence", properties("requested", true));
            await("cached storage service restart denied", () -> read("restart-fence.properties").getProperty("denied", "").equals("true"));
            save("cancel-A", properties("requested", true));
            await("cached service starts after cancellation", () -> read("restart-fence.properties").getProperty("restarted", "").equals("true"));
            verify(false);
            return;
            }
        if (scenario.equals("sequential"))
            {
            save("drain-B", properties("timeout", 60000));
            await("second drain with first target still excluded", () -> state("B").equals("DRAINED"));
            require(read("state-A.properties").getProperty("owned.primary").equals("0")
                    && read("state-A.properties").getProperty("owned.backup").equals("0"), "first drained target was reassigned ownership");
            kill("B");
            }
        kill("A");
        await("survivors remain healthy after target removal", this::healthy);
        verify(false);
        }

    private String state(String member)
        {
        return read("drain-state-" + member + ".properties").getProperty("state", "");
        }

    private boolean healthy()
        {
        return !liveMembers().isEmpty() && liveMembers().stream().filter(member -> !member.equals("L")).allMatch(member ->
                read("state-" + member + ".properties").getProperty("safe", "false").equals("true"));
        }

    private void startLegacy(boolean rejected) throws Exception
        {
        String jar = System.getProperty("drain.legacy.jar");
        require(jar != null, "drain.legacy.jar is required for compatibility tests");
        String classes = Path.of(LegacyDrainMember.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xms32m", "-Xmx128m", "-cp", classes + java.io.File.pathSeparator + jar));
        for (String property : List.of("coherence.cluster", "coherence.wka", "coherence.localhost", "coherence.ttl", "prototype.dir"))
            {
            command.add("-D" + property + "=" + System.getProperty(property));
            }
        command.addAll(List.of("-Dcoherence.distributed.localstorage=false", "-Dcoherence.member=L",
                "-Dcoherence.log.level=3", "-Djava.net.preferIPv4Stack=true", LegacyDrainMember.class.getName()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(DIR.resolve("L.log").toFile()).start();
        children.put("L", process);
        if (rejected)
            {
            await("incompatible join is rejected", () -> !process.isAlive());
            require(!Files.exists(DIR.resolve("ready-L")), "older member joined while intent was retained");
            require(Files.readString(DIR.resolve("L.log")).contains("version"), "join failure did not explain compatibility");
            }
        else
            {
            await("older storage-disabled member joins", () ->
                {
                require(process.isAlive(), "older member failed to join");
                return Files.exists(DIR.resolve("ready-L"));
                });
            }
        }

    private void start(String member) throws Exception
        {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of("-Xms32m", "-Xmx192m", "-cp", System.getProperty("java.class.path")));
        for (String key : List.of("coherence.cluster", "coherence.cacheconfig", "coherence.wka",
                "coherence.localhost", "coherence.ttl", "coherence.log.level", "coherence.management",
                "coherence.guard.timeout", "coherence.socketprovider", "prototype.dir", "drain.backups", "drain.partitions", "drain.async", "drain.strategy", "drain.topic", "drain.persistence", "drain.payload.kb", "drain.same.machine", "drain.events"))
            {
            String value = System.getProperty(key);
            if (value != null)
                {
                command.add("-D" + key + "=" + value);
                }
            }
        if (Boolean.getBoolean("drain.persistence"))
            {
            command.add("-Dcoherence.distributed.persistence.mode=active-backup");
            for (String kind : List.of("active", "backup", "snapshot", "trash"))
                {
                command.add("-Dcoherence.distributed.persistence." + kind + ".dir=" + DIR.resolve("persistence-" + member).resolve(kind));
                }
            }
        command.addAll(List.of("-Dcoherence.distributed.localstorage=true", "-Dcoherence.member=" + member,
                "-Dcoherence.machine=" + (Boolean.getBoolean("drain.same.machine") ? "shared" : member),
                "-Dcoherence.rack=rack-" + (Boolean.getBoolean("drain.same.machine") ? "shared" : member),
                "-Djava.net.preferIPv4Stack=true", MemberDrainProcess.class.getName(), "worker"));
        Process process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(DIR.resolve(member + ".log").toFile()).start();
        children.put(member, process);
        await("member " + member + " startup", () ->
            {
            require(process.isAlive(), member + " exited; see " + DIR.resolve(member + ".log"));
            return Files.exists(DIR.resolve("ready-" + member));
            });
        event("member-started", member);
        }

    private void kill(String member) throws Exception
        {
        Process process = children.get(member);
        require(process != null, "unknown child " + member);
        event("kill", member + " pid=" + process.pid() + " acknowledged=" + acknowledged.get());
        process.destroyForcibly();
        require(process.waitFor(10, TimeUnit.SECONDS), "child did not exit: " + member);
        }

    private List<String> liveMembers()
        {
        return children.entrySet().stream().filter(entry -> entry.getValue().isAlive())
                .map(Map.Entry::getKey).toList();
        }

    private boolean placed(String primary, String backup)
        {
        List<String> members = liveMembers();
        if (members.isEmpty())
            {
            return false;
            }
        for (String member : members)
            {
            Properties state = read("state-" + member + ".properties");
            if (!primary.equals(state.getProperty("all.primary"))
                    || !backup.equals(state.getProperty("all.backup"))
                    || !state.getProperty("settled", "false").equals("true"))
                {
                return false;
                }
            }
        return true;
        }

    private boolean drained()
        {
        Properties state = read("drain-state-A.properties");
        require(!state.getProperty("state", "").equals("FAILED"), "drain failed: " + state);
        return state.getProperty("state", "").equals("DRAINED") && state.getProperty("ready", "false").equals("true");
        }

    private void startWriter()
        {
        running.set(true);
        writer = new Thread(() ->
            {
            while (running.get())
                {
                if (paused.get())
                    {
                    sleep(10);
                    continue;
                    }
                synchronized (writeLock)
                    {
                    if (running.get() && !paused.get())
                        {
                        int sequence = acknowledged.get();
                        try
                            {
                            write(cache, probeLedger, sequence);
                            write(other, otherLedger, sequence);
                            acknowledged.incrementAndGet();
                            }
                        catch (RuntimeException failure)
                            {
                            if (writeExceptions.getAndIncrement() == 0)
                                {
                                failure.printStackTrace();
                                }
                            sleep(25);
                            }
                        }
                    }
                sleep(5);
                }
            }, "acknowledged-writer");
        writer.setDaemon(true);
        writer.start();
        }

    private void write(NamedCache<CompositeKey<?, ?>, String> target, MemberDrainLedger ledger, int sequence)
        {
        ledger.attempt(sequence);
        target.put(key(sequence % RECORD_LIMIT), value(sequence));
        // only successful put responses advance this cache's acknowledgment ledger
        ledger.acknowledge(sequence);
        }

    private void pauseWriter() throws Exception
        {
        synchronized (writeLock)
            {
            paused.set(true);
            }
        }

    private void resumeWriter()
        {
        paused.set(false);
        }

    private void awaitWrites(int count) throws Exception
        {
        resumeWriter();
        await("acknowledged writes >= " + count, () -> acknowledged.get() >= count);
        }

    private void verify(boolean expectLoss) throws Exception
        {
        pauseWriter();
        int count = acknowledged.get();
        int lost  = 0;
        require(cache.size() <= RECORD_LIMIT && other.size() <= RECORD_LIMIT, "live dataset exceeded record limit");
        for (int i = 0; i < RECORD_LIMIT; i++)
            {
            if (!probeLedger.matches(i, cache.get(key(i)), MemberDrainProcess::value)
                    || !otherLedger.matches(i, other.get(key(i)), MemberDrainProcess::value))
                {
                lost++;
                }
            }
        missing = lost;
        verifiedAcknowledged = count;
        event("verify", "acknowledged=" + count + " probeKeys=" + probeLedger.size()
                + " otherKeys=" + otherLedger.size() + " missing=" + lost + " expectedLoss=" + expectLoss);
        require(expectLoss ? lost > 0 : lost == 0,
                "acknowledged-write verification: expectedLoss=" + expectLoss + " missing=" + lost);
        if (!expectLoss)
            {
            resumeWriter();
            }
        }

    private void close()
        {
        running.set(false);
        for (Process child : children.values())
            {
            if (child.isAlive())
                {
                child.destroyForcibly();
                }
            }
        for (Process child : children.values())
            {
            try
                {
                child.waitFor(10, TimeUnit.SECONDS);
                }
            catch (InterruptedException interrupted)
                {
                Thread.currentThread().interrupt();
                }
            }
        if (topicPublisher != null) topicPublisher.close();
        if (topicSubscriber != null) topicSubscriber.close();
        CacheFactory.shutdown();
        }

    private static void worker() throws Exception
        {
        NamedCache<?, ?> cache = CacheFactory.getCache("drain-probe");
        PartitionedService service = (PartitionedService) ((SafeService) cache.getCacheService()).getService();
        String member = System.getProperty("coherence.member");
        save("ready-" + member, properties("pid", ProcessHandle.current().pid()));
        var otherCache = CacheFactory.getCache("drain-other");
        var cachedOtherService = otherCache.getCacheService();
        if (Boolean.getBoolean("drain.events"))
            {
            cache.addMapListener(new com.tangosol.util.listener.SimpleMapListener().addEventHandler(event -> EVENTS.incrementAndGet()));
            otherCache.addMapListener(new com.tangosol.util.listener.SimpleMapListener().addEventHandler(event -> EVENTS.incrementAndGet()));
            }
        SERVICE = service;
        if (Boolean.getBoolean("drain.topic"))
            {
            CacheFactory.getConfigurableCacheFactory().ensureTopic("drain-topic", MemberDrainProcess.class.getClassLoader());
            }
        CacheFactory.getCluster().getManagement().register(new com.tangosol.util.HealthCheck()
            {
            public String getName() { return "member-drain-test"; }
            public boolean isReady() { return true; }
            public boolean isLive() { return true; }
            public boolean isStarted() { return true; }
            public boolean isSafe() { return true; }
            });
        com.tangosol.net.MemberDrain drain = null;
        java.util.concurrent.CompletionStage<com.tangosol.net.DrainStatus> first = null;
        boolean management = false;
        String nodeName = CacheFactory.getCluster().getManagement().ensureGlobalName(com.tangosol.net.management.Registry.NODE_TYPE);
        com.tangosol.net.management.MBeanServerProxy proxy = CacheFactory.getCluster().getManagement().getMBeanServerProxy();
        boolean cancelled = false;
        boolean resumed = false;
        boolean restartDenied = false;
        boolean restarted = false;
        while (true)
            {
            save("state-" + member + ".properties", snapshot(service));
            if (drain == null && Files.exists(DIR.resolve("drain-" + member)))
                {
                Properties request = read("drain-" + member);
                var local   = CacheFactory.getCluster().getLocalMember();
                var timeout = Duration.ofMillis(Long.parseLong(request.getProperty("timeout")));
                for (var identity : CacheFactory.getCluster().getMemberSet())
                    {
                    require((identity instanceof com.tangosol.net.LocalMember) == (identity == local),
                            "drain control must belong only to the local member");
                    }
                management = Boolean.parseBoolean(request.getProperty("management", "false"));
                if (management)
                    {
                    Object[] params = {timeout.toMillis(), java.util.UUID.randomUUID().toString()};
                    String[] types  = {"long", "java.lang.String"};
                    Map<?, ?> accepted = (Map<?, ?>) proxy.invoke(nodeName, "startDrain", params, types);
                    Map<?, ?> retry    = (Map<?, ?>) proxy.invoke(nodeName, "startDrain", params, types);
                    require(accepted.get("id").equals(retry.get("id")), "retry created another operation");
                    drain = local.getCurrentDrain().orElseThrow();
                    require(drain.getId().toString().equals(accepted.get("id")), "management and local handles disagree");
                    }
                else
                    {
                    drain = local.drain(timeout);
                    }
                require(drain.getStatus().getTargetUuid().equals(local.getUuid()), "incorrect drain incarnation");
                first = drain.whenDrained();
                if (Boolean.parseBoolean(request.getProperty("cancelImmediately", "false")))
                    {
                    drain.cancel();
                    cancelled = true;
                    }
                if (request.getProperty("cancelFuture", "false").equals("true"))
                    {
                    first.toCompletableFuture().cancel(true);
                    }
                }
            if (drain != null)
                {
                if (!cancelled && Files.exists(DIR.resolve("cancel-" + member)))
                    {
                    cancelled = true;
                    if (management)
                        {
                        proxy.invoke(nodeName, "cancelDrain", new Object[] {drain.getId().toString()}, new String[] {"java.lang.String"});
                        }
                    else
                        {
                        drain.cancel();
                        }
                    }
                if (!resumed && Files.exists(DIR.resolve("resume-" + member)))
                    {
                    resumed = true;
                    if (management)
                        {
                        proxy.invoke(nodeName, "resumeDrain", new Object[] {drain.getId().toString(), 60000L},
                                new String[] {"java.lang.String", "long"});
                        }
                    else
                        {
                        drain.resume(Duration.ofSeconds(60));
                        }
                    }
                com.tangosol.net.DrainStatus status = drain.getStatus();
                if (!restartDenied && Files.exists(DIR.resolve("test-restart-fence")))
                    {
                    // stop the implementation to exercise automatic restart through the cached safe reference
                    ((SafeService) cachedOtherService).getService().shutdown();
                    try
                        {
                        cachedOtherService.start();
                        throw new AssertionError("cached storage-service reference bypassed the drain fence");
                        }
                    catch (RuntimeException expected)
                        {
                        require(expected.toString().contains("draining") || String.valueOf(expected.getCause()).contains("draining"),
                                "storage restart failed for an unrelated reason: " + expected);
                        }
                    restartDenied = true;
                    require(!drain.getStatus().isReadyToStop(), "service stop did not invalidate current readiness");
                    save("restart-fence.properties", properties("denied", true, "invalidated", true));
                    }
                if (restartDenied && !restarted && status.getState() == com.tangosol.net.DrainStatus.State.CANCELLED)
                    {
                    cachedOtherService.start();
                    restarted = true;
                    save("restart-fence.properties", properties("denied", true, "invalidated", true, "restarted", true));
                    }
                if (management)
                    {
                    Map<?, ?> observed = (Map<?, ?>) proxy.invoke(nodeName, "getDrainStatus",
                            new Object[] {drain.getId().toString()}, new String[] {"java.lang.String"});
                    require(observed.get("id").equals(status.getId().toString()), "JMX lookup returned a different operation");
                    Map<?, ?> serviceStatus = (Map<?, ?>) proxy.invoke(
                            CacheFactory.getCluster().getManagement().ensureGlobalName("type=Service,name=DrainProbe"),
                            "getDrainStatus", null, null);
                    if (CacheFactory.getCluster().getLocalMember().isDraining())
                        {
                        require(serviceStatus.get("id").equals(status.getId().toString()), "service JMX progress lost operation identity");
                        }
                    }
                save("drain-state-" + member + ".properties", properties("state", status.getState(),
                        "ready", status.isReadyToStop(), "attempt", status.getAttempt(),
                        "id", status.getId(), "draining", CacheFactory.getCluster().getLocalMember().isDraining(),
                        "live", CacheFactory.getCluster().getManagement().allHealthChecksLive(),
                        "readiness", CacheFactory.getCluster().getManagement().allHealthChecksReady(),
                        "services", status.getServiceProgress(), "events", EVENTS.get(),
                        "firstOutcome", first.handle((value, error) -> error == null ? value.getState().name() : drainFailureState(error)).toCompletableFuture().getNow("pending"),
                        "blockers", status.getBlockers()));
                }
            Thread.sleep(25);
            }
        }

    private static String drainFailureState(Throwable error)
        {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null)
            error = error.getCause();
        return ((com.tangosol.net.DrainException) error).getStatus().getState().name();
        }

    private static Properties snapshot(PartitionedService service)
        {
        Ownership global = service.getPartitionConfig(0);
        String allPrimary = null;
        String allBackup = null;
        boolean safe = true;
        for (int i = 0; i < service.getPartitionCount(); i++)
            {
            Ownership owners = service.getPartitionConfig(i);
            String primary = name(service, owners.getPrimaryOwner());
            String backup  = service.getBackupCount() > 0 ? name(service, owners.getOwner(1)) : "";
            allPrimary = allPrimary == null ? primary : allPrimary.equals(primary) ? allPrimary : "mixed";
            allBackup  = allBackup == null ? backup : allBackup.equals(backup) ? allBackup : "mixed";
            Member primaryMember = service.getServiceMemberSet().getMember(owners.getPrimaryOwner());
            Member backupMember  = service.getServiceMemberSet().getMember(service.getBackupCount() > 0 ? owners.getOwner(1) : 0);
            safe &= service.getBackupStrength(owners.getOwners()) >= PartitionedService.BACKUP_STRENGTH_NODE;
            }
        boolean settled = !service.isTransferInProgress() && !service.isDistributionInProgress()
                && !service.isOwnershipChangeInProgress();
        return properties("time", Instant.now(), "global.primary", name(service, global.getPrimaryOwner()),
                "global.backup", service.getBackupCount() > 0 ? name(service, global.getOwner(1)) : "", "all.primary", allPrimary,
                "all.backup", allBackup, "owned.primary", service.calculateThisOwnership(true),
                "owned.backup", service.calculateThisOwnership(false), "settled", settled,
                "safe", safe && settled, "persistenceMode", service.getPersistenceMode());
        }

    private static String name(PartitionedService service, int id)
        {
        Member member = service.getServiceMemberSet().getMember(id);
        return member == null ? "" : member.getMemberName();
        }

    /** Explicitly unsupported custom strategy used to test compatibility defaults. */
    public static class UnqualifiedStrategy extends SimpleAssignmentStrategy {}

    /** Test policy that temporarily refuses distribution without refusing recovery. */
    public static class DrainQuorumPolicy implements com.tangosol.net.ActionPolicy
        {
        public void init(com.tangosol.net.Service service) {}
        public boolean isAllowed(com.tangosol.net.Service service, com.tangosol.net.Action action)
            {
            return action != com.tangosol.net.PartitionedService.PartitionedAction.DISTRIBUTE
                    || !Files.exists(DIR.resolve("deny-distribution"));
            }
        }

    /** Test-only gate immediately before the primary sender transmits data. */
    public static class TransferGate implements PartitionListener
        {
        @Override
        public void onPartitionEvent(PartitionEvent event)
            {
            if (event.getPartitionSet() != null && event.getService().getInfo().getServiceName().equals("DrainProbe"))
                {
                event("partition-event-" + System.getProperty("coherence.member"),
                        PartitionEvent.getDescription(event.getId()));
                if (event.getId() == PartitionEvent.PARTITION_TRANSMIT_BEGIN)
                    {
                    gate("primary", properties("destination", event.getToMember().getMemberName()));
                    }
                }
            }
        }

    /** Test-only gate before the new backup map accepts its first entry. */
    public static class GatedBackupMap extends SafeHashMap<Object, Object>
        {
        @Override
        public Object put(Object key, Object value)
            {
            gateBackup(key);
            return super.put(key, value);
            }

        @Override
        public void putAll(Map<?, ?> entries)
            {
            if (!entries.isEmpty())
                {
                gateBackup(entries.keySet().iterator().next());
                }
            super.putAll(entries);
            }
        }

    private static void gateBackup(Object key)
        {
        PartitionedService service = SERVICE;
        if (service == null)
            {
            return;
            }
        com.tangosol.net.BackingMapManagerContext context = ((com.tangosol.net.CacheService) service).getBackingMapManager().getContext();
        int partition = context.getKeyPartition(key);
        Ownership owners = service.getPartitionConfig(partition);
        if (name(service, owners.getOwner(1)).equals("A")
                && owners.getPrimaryOwner() != service.getThisMember().getId()
                && owners.getOwner(1) != service.getThisMember().getId())
            {
            gate("backup", properties("partition", partition,
                    "primary", name(service, owners.getPrimaryOwner()), "backup", "A"));
            }
        }

    private static void gate(String kind, Properties boundary)
        {
        Properties plan = read("plan.properties");
        if (!kind.equals(plan.getProperty("gate"))
                || !System.getProperty("coherence.member", "").equals(plan.getProperty("gate.member"))
                || !GATED.compareAndSet(false, true))
            {
            return;
            }
        save("gate-hit.properties", properties("kind", kind, "member", System.getProperty("coherence.member"),
                "time", Instant.now(), "primary", boundary.getProperty("primary", ""), "destination", boundary.getProperty("destination", ""),
                "partition", boundary.getProperty("partition", "")));
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!Files.exists(DIR.resolve("gate-release")))
            {
            require(System.nanoTime() < deadline, "test gate timed out: " + kind);
            sleep(10);
            }
        }

    private static void awaitGate(String kind) throws Exception
        {
        await("gate " + kind, () -> kind.equals(read("gate-hit.properties").getProperty("kind")));
        event("gate-observed", kind);
        }

    private static CompositeKey<?, ?> key(int sequence)
        {
        return new CompositeKey<>(SimplePartitionKey.getPartitionKey(sequence % PARTITIONS), sequence);
        }

    private static String value(int sequence)
        {
        return "ack-" + sequence + ":" + "x".repeat(1024 * Integer.getInteger("drain.payload.kb", 1));
        }

    private static void plan(String mode, String primary, String backup, String gate, String member)
        {
        save("plan.properties", properties("mode", mode, "primary", primary, "backup", backup,
                "gate", gate, "gate.member", member));
        event("plan", mode + " " + primary + "/" + backup + " gate=" + gate + "@" + member);
        }

    private static void await(String description, BooleanSupplier condition) throws Exception
        {
        long deadline = System.nanoTime() + Duration.ofSeconds(75).toNanos();
        while (!condition.getAsBoolean())
            {
            require(System.nanoTime() < deadline, "timeout: " + description);
            Thread.sleep(25);
            }
        }

    private static void require(boolean condition, String message)
        {
        if (!condition)
            {
            throw new AssertionError(message);
            }
        }

    private static Properties properties(Object... pairs)
        {
        Properties properties = new Properties();
        for (int i = 0; i < pairs.length; i += 2)
            {
            properties.setProperty(pairs[i].toString(), String.valueOf(pairs[i + 1]));
            }
        return properties;
        }

    private static Properties read(String name)
        {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(DIR.resolve(name)))
            {
            properties.load(reader);
            }
        catch (IOException ignored)
            {
            // status can be absent during process startup
            }
        return properties;
        }

    private static void save(String name, Properties properties)
        {
        try
            {
            StringWriter text = new StringWriter();
            properties.store(text, null);
            Path temporary = DIR.resolve(name + ".tmp-" + ProcessHandle.current().pid());
            Files.writeString(temporary, text.toString());
            Files.move(temporary, DIR.resolve(name), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            }
        catch (IOException error)
            {
            throw new IllegalStateException(error);
            }
        }

    private static void event(String name, String detail)
        {
        try
            {
            String line = Instant.now() + " " + name + " " + detail + System.lineSeparator();
            Files.writeString(DIR.resolve("timeline-" + System.getProperty("coherence.member", "driver") + ".log"),
                    line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        catch (IOException error)
            {
            throw new IllegalStateException(error);
            }
        }

    private static void sleep(long millis)
        {
        try
            {
            Thread.sleep(millis);
            }
        catch (InterruptedException interrupted)
            {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
            }
        }

    private static final int PARTITIONS = Integer.getInteger("drain.partitions", 257);
    private static final java.util.concurrent.atomic.AtomicLong EVENTS = new java.util.concurrent.atomic.AtomicLong();
    private static volatile PartitionedService SERVICE;
    private static final Path DIR = Path.of(System.getProperty("prototype.dir"));
    private static final AtomicBoolean GATED = new AtomicBoolean();
    // four records per partition keep the large-value scenario within the existing survivor heaps
    private static final int RECORD_LIMIT = PARTITIONS * 4;
    private final Map<String, Process> children = new LinkedHashMap<>();
    private final AtomicInteger acknowledged = new AtomicInteger();
    private final MemberDrainLedger probeLedger = new MemberDrainLedger(RECORD_LIMIT);
    private final MemberDrainLedger otherLedger = new MemberDrainLedger(RECORD_LIMIT);
    private final AtomicInteger writeExceptions = new AtomicInteger();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean paused = new AtomicBoolean();
    private final Object writeLock = new Object();
    private NamedCache<CompositeKey<?, ?>, String> cache;
    private NamedCache<CompositeKey<?, ?>, String> other;
    private com.tangosol.net.topic.Subscriber<String> topicSubscriber;
    private com.tangosol.net.topic.Publisher<String> topicPublisher;
    private java.util.concurrent.CompletableFuture<com.tangosol.net.topic.Subscriber.Element<String>> topicFirst;
    private Thread writer;
    private int missing = -1;
    private int verifiedAcknowledged;
    }
