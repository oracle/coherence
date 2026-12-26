/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.security;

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
 * Tests keystore settings read during {@link DefaultController} initialization.
 *
 * @author Sebastien Tardif  2026.12.26
 * @since 27.01
 */
public class DefaultControllerConfigTest
    {
    @Test
    public void brokenDefaultResourceKeepsKeystoreDefaults()
            throws Exception
        {
        Path dirOverlay = Files.createTempDirectory("DefaultControllerConfigTest");
        Path pathXml    = dirOverlay.resolve("com/tangosol/net/security/DefaultController.xml");
        try
            {
            Files.createDirectories(pathXml.getParent());
            Files.write(pathXml, "not-xml".getBytes(StandardCharsets.UTF_8));

            String sOutput = runProbe(dirOverlay);

            assertTrue(sOutput, sOutput.contains("keystore=JKS, algorithm=SHA256withRSA"));
            assertTrue(sOutput, sOutput.contains("Unable to load DefaultController configuration;"));
            assertTrue(sOutput, sOutput.contains("Using default configuration."));
            }
        finally
            {
            deleteOverlay(dirOverlay, pathXml);
            }
        }

    @Test
    public void builtinConfigurationDoesNotLogALoadFailure()
            throws Exception
        {
        String sOutput = runProbe(null);

        assertTrue(sOutput, sOutput.contains("keystore=JKS, algorithm=SHA256withRSA"));
        assertFalse(sOutput, sOutput.contains("Unable to load DefaultController configuration;"));
        }

    /**
     * Start a fresh VM because the keystore type and signature algorithm are static finals.
     */
    private static String runProbe(Path dirOverlay)
            throws Exception
        {
        Path    pathLog = Files.createTempFile("DefaultControllerConfigTest", ".log");
        Process process = null;
        try
            {
            String sClasspath = System.getProperty("surefire.test.class.path",
                    System.getProperty("java.class.path"));
            if (dirOverlay != null)
                {
                sClasspath = dirOverlay.toAbsolutePath() + File.pathSeparator + sClasspath;
                }

            process = new ProcessBuilder(
                    new File(System.getProperty("java.home"), "bin/java").getAbsolutePath(),
                    "-cp", sClasspath,
                    "-Dcoherence.cluster=" + pathLog.getFileName(),
                    "-Dcoherence.mode=dev",
                    "-Dcoherence.security.mode=hardened",
                    Probe.class.getName())
                    .redirectErrorStream(true)
                    .redirectOutput(pathLog.toFile())
                    .start();

            assertTrue("DefaultController probe timed out", process.waitFor(60, TimeUnit.SECONDS));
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

    private static void deleteOverlay(Path dirOverlay, Path pathXml)
            throws Exception
        {
        Files.deleteIfExists(pathXml);
        Path path = pathXml.getParent();
        while (path != null && path.startsWith(dirOverlay))
            {
            Files.deleteIfExists(path);
            if (path.equals(dirOverlay))
                {
                break;
                }
            path = path.getParent();
            }
        }

    /**
     * Print the keystore settings chosen during class initialization.
     */
    public static class Probe
        {
        public static void main(String[] asArg)
            {
            System.out.println("keystore=" + DefaultController.KEYSTORE_TYPE
                    + ", algorithm=" + DefaultController.SIGNATURE_ALGORITHM);
            }
        }
    }
