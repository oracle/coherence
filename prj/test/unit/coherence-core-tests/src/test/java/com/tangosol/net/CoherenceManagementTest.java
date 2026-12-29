/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net;

import com.tangosol.net.management.Registry;

import org.junit.Test;

import java.io.File;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests {@link Coherence} startup and shutdown when the management registry is absent.
 *
 * @author Sebastien Tardif  2026.12.28
 * @since 27.01
 */
public class CoherenceManagementTest
    {
    @Test
    public void disabledManagementAllowsClose()
            throws Exception
        {
        String sOutput = runProbe();

        assertTrue(sOutput, sOutput.contains("registry=null"));
        assertTrue(sOutput, sOutput.contains("closed"));
        assertFalse(sOutput, sOutput.contains("NullPointerException"));
        }

    /**
     * Start a fresh VM. The management gateway is chosen when the cluster is first created.
     */
    private static String runProbe()
            throws Exception
        {
        Path    pathLog = Files.createTempFile("CoherenceManagementTest", ".log");
        Process process = null;
        try
            {
            process = new ProcessBuilder(
                    new File(System.getProperty("java.home"), "bin/java").getAbsolutePath(),
                    "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    "-Dcoherence.cluster=" + pathLog.getFileName(),
                    "-Dcoherence.mode=dev",
                    "-Dcoherence.localhost=127.0.0.1",
                    "-Dcoherence.ttl=0",
                    "-Dcoherence.management=none",
                    "-Dcoherence.management.remote=false",
                    Probe.class.getName())
                    .redirectErrorStream(true)
                    .redirectOutput(pathLog.toFile())
                    .start();

            assertTrue("Management probe timed out", process.waitFor(60, TimeUnit.SECONDS));
            String sOutput = new String(Files.readAllBytes(pathLog), StandardCharsets.UTF_8);
            assertEquals(sOutput, 0, process.exitValue());
            return sOutput;
            }
        finally
            {
            if (process != null && process.isAlive())
                {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                }
            Files.deleteIfExists(pathLog);
            }
        }

    /**
     * Report the registry, then close a member that was never started.
     */
    public static class Probe
        {
        public static void main(String[] asArg)
            {
            try
                {
                Registry registry = CacheFactory.getCluster().getManagement();
                System.out.println("registry=" + (registry == null ? "null" : registry.getClass().getName()));

                Coherence coherence = Coherence.clusterMember();
                coherence.close();
                System.out.println("closed");
                }
            catch (Throwable t)
                {
                t.printStackTrace(System.out);
                System.exit(1);
                }
            }
        }
    }
