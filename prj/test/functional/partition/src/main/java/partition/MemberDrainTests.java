/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import com.tangosol.net.CacheFactory;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * Process-isolated production-path drain qualification with an independent ledger.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
@RunWith(Parameterized.class)
public class MemberDrainTests
    {
    @Parameterized.Parameters(name = "{0}, backups={1}")
    public static List<Object[]> scenarios()
        {
        List<Object[]> cases = new ArrayList<>();
        for (String scenario : List.of("drain-complete", "blocked-resume", "timeout-resume", "cancel", "conflict", "future-cancel",
                "primary-inflight-kill-source", "primary-inflight-kill-destination", "backup-inflight-kill-destination",
                "backup-inflight-kill-primary", "backup-inflight-kill-old-backup",
                "jmx-drain-complete", "jmx-timeout-resume", "jmx-cancel", "event-traffic", "restart-fence", "same-machine-drain-complete", "same-machine-primary-inflight-kill-destination", "suspended", "quorum", "unsupported-zero", "unsupported-async", "unsupported-strategy", "topic-service", "persistence", "large-snapshot", "coordinator-failover",
                "cancel-inflight", "timeout-inflight", "cancel-immediately", "sequential"))
            {
            cases.add(new Object[] {scenario, 1});
            }
        cases.add(new Object[] {"drain-complete", 2});
        if (System.getProperty("memberdrain.legacy.jar") != null)
            {
            for (String scenario : List.of("mixed-version", "legacy-senior", "incompatible-join", "downgrade-after-cancel")) cases.add(new Object[] {scenario, 1});
            }
        String selected = System.getProperty("memberdrain.scenarios");
        if (selected != null)
            {
            var names = java.util.Set.of(selected.split(","));
            cases.removeIf(entry -> !names.contains((String) entry[0]));
            }
        return cases;
        }

    public MemberDrainTests(String scenario, int backups)
        {
        f_scenario = scenario;
        f_backups = backups;
        }

    @Test
    public void shouldRetainAcknowledgedRecords() throws Exception
        {
        Path output = Path.of("target", "test-output", "MemberDrainTests").toAbsolutePath();
        Files.createDirectories(output);
        Path result = Files.createTempDirectory(output, f_scenario + "-backups-" + f_backups + "-");
        String classpath = Path.of(MemberDrainProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + File.pathSeparator + Path.of(CacheFactory.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xms32m", "-Xmx192m", "-cp", classpath, "-Dprototype.dir=" + result,
                "-Ddrain.backups=" + f_backups, "-Dcoherence.cluster=MemberDrainTests-" + UUID.randomUUID(),
                "-Dcoherence.cacheconfig=member-drain-cache-config.xml", "-Dcoherence.wka=127.0.0.1",
                "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.ttl=0", "-Dcoherence.management=all",
                "-Dcoherence.distributed.localstorage=false", "-Dcoherence.member=driver", "-Dcoherence.log.level=3",
                "-Dcoherence.guard.timeout=180000", "-Djava.net.preferIPv4Stack=true", MemberDrainProcess.class.getName(), f_scenario));
        String legacy = System.getProperty("memberdrain.legacy.jar");
        if (legacy != null) command.add(command.size() - 2, "-Ddrain.legacy.jar=" + legacy);
        Process driver = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(result.resolve("driver.log").toFile()).start();
        try
            {
            assertTrue("Driver timed out; logs: " + result, driver.waitFor(180, TimeUnit.SECONDS));
            assertEquals("Scenario failed; logs: " + result + "\n" + (Files.exists(result.resolve("result.properties"))
                    ? Files.readString(result.resolve("result.properties")) : "No result.properties produced"), 0, driver.exitValue());
            }
        finally
            {
            // only descendants of this test's process may be terminated
            if (driver.isAlive())
                {
                driver.descendants().forEach(ProcessHandle::destroyForcibly);
                driver.destroyForcibly();
                driver.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }

    private final String f_scenario;
    private final int f_backups;
    }
