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
import java.io.IOException;

import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.concurrent.ThreadLocalRandom;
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
        String sOutput = runProbe("close");

        assertTrue(sOutput, sOutput.contains("registry=null"));
        assertTrue(sOutput, sOutput.contains("closed=true"));
        assertFalse(sOutput, sOutput.contains("NullPointerException"));
        }

    @Test
    public void disabledManagementAllowsStartAndClose()
            throws Exception
        {
        String sOutput = runProbe("start");

        assertTrue(sOutput, sOutput.contains("registry=null"));
        assertTrue(sOutput, sOutput.contains("started=true"));
        assertTrue(sOutput, sOutput.contains("closed=true"));
        }

    /**
     * Start a fresh VM. The management gateway is chosen when the cluster is first created.
     */
    private static String runProbe(String sAction)
            throws Exception
        {
        Path    pathLog = Files.createTempFile("CoherenceManagementTest", ".log");
        Process process = null;
        try
            {
            // use just the two probe locations to keep the Windows command line short
            String sClassPath = new File(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    + File.pathSeparator + new File(Coherence.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            process = new ProcessBuilder(
                    new File(System.getProperty("java.home"), "bin/java").getAbsolutePath(),
                    "-cp", sClassPath,
                    "-Dcoherence.cluster=" + pathLog.getFileName(),
                    "-Dcoherence.clusterport=" + clusterPort(),
                    "-Djava.net.preferIPv4Stack=true",
                    "-Dcoherence.mode=dev",
                    "-Dcoherence.wka=127.0.0.1",
                    "-Dcoherence.localhost=127.0.0.1",
                    "-Dcoherence.ttl=0",
                    "-Dcoherence.management=none",
                    "-Dcoherence.management.remote=false",
                    Probe.class.getName(), sAction)
                    .redirectErrorStream(true)
                    .redirectOutput(pathLog.toFile())
                    .start();

            boolean fExited = process.waitFor(120, TimeUnit.SECONDS);
            String  sOutput = Files.readString(pathLog, StandardCharsets.UTF_8);
            assertTrue("Management probe timed out: " + sOutput, fExited);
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
     * Pick a loopback port available for both TCP and UDP outside the usual ephemeral range.
     */
    private static int clusterPort()
            throws IOException
        {
        InetAddress address = InetAddress.getByName("127.0.0.1");
        for (int i = 0; i < 20; ++i)
            {
            int nPort = ThreadLocalRandom.current().nextInt(10000, 30000);
            try (ServerSocket   tcp = new ServerSocket(nPort, 1, address);
                 DatagramSocket udp = new DatagramSocket(nPort, address))
                {
                return nPort;
                }
            catch (BindException ignored)
                {
                // try another port
                }
            }
        throw new BindException("No available loopback cluster port");
        }

    /**
     * Report the registry, then exercise the requested member lifecycle.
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
                try (coherence)
                    {
                    if ("start".equals(asArg[0]))
                        {
                        coherence.start().get(60, TimeUnit.SECONDS);
                        System.out.println("started=" + coherence.isStarted());
                        }
                    }
                coherence.whenClosed().get(30, TimeUnit.SECONDS);
                System.out.println("closed=" + coherence.isClosed());
                }
            catch (Throwable t)
                {
                t.printStackTrace(System.out);
                System.exit(1);
                }
            }
        }
    }
