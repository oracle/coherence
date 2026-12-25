/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

import org.junit.Test;

import java.io.File;

import java.nio.BufferOverflowException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests the serialization options read during {@link ExternalizableHelper} initialization.
 *
 * @author Sebastien Tardif  2026.12.24
 * @since 27.01
 */
public class ExternalizableHelperConfigTest
    {
    @Test
    public void badBufferSizeKeepsPofAndLambdaSettings()
            throws Exception
        {
        String sOutput = runProbe("1.M", "dynamic");

        assertTrue(sOutput, sOutput.contains("pof=true, lambda=dynamic, overflow=false"));
        assertTrue(sOutput, sOutput.contains("Unable to parse serialization-maxbuffer \"1.M\""));
        }

    @Test
    public void validBufferSizeAppliesPofAndLambdaSettings()
            throws Exception
        {
        String sOutput = runProbe("1k", "static");

        assertTrue(sOutput, sOutput.contains("pof=true, lambda=static, overflow=true"));
        assertFalse(sOutput, sOutput.contains("Unable to parse serialization-maxbuffer"));
        }

    /**
     * Start a fresh VM for each configuration because the settings are static finals.
     */
    private static String runProbe(String sMaxBuffer, String sLambda)
            throws Exception
        {
        Path    path    = Files.createTempFile("ExternalizableHelperConfigTest", ".log");
        Process process = null;
        try
            {
            process = new ProcessBuilder(
                    new File(System.getProperty("java.home"), "bin/java").getAbsolutePath(),
                    "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    "-Dcoherence.cluster=" + path.getFileName(),
                    "-Dcoherence.mode=dev",
                    "-Dcoherence.io.maxbuffer=" + sMaxBuffer,
                    "-Dcoherence.pof.enabled=true",
                    "-Dcoherence.lambdas=" + sLambda,
                    Probe.class.getName())
                    .redirectErrorStream(true)
                    .redirectOutput(path.toFile())
                    .start();

            assertTrue("Serialization probe timed out", process.waitFor(60, TimeUnit.SECONDS));
            String sOutput = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            assertEquals(sOutput, 0, process.exitValue());
            return sOutput;
            }
        finally
            {
            if (process != null && process.isAlive())
                {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                }
            Files.deleteIfExists(path);
            }
        }

    /**
     * Check both sides of the 1 KiB boundary and report the remaining settings.
     */
    public static class Probe
        {
        public static void main(String[] asArg)
            {
            ExternalizableHelper.validateBufferSize(1024);
            boolean fOverflow = false;
            try
                {
                ExternalizableHelper.validateBufferSize(1025);
                }
            catch (BufferOverflowException e)
                {
                fOverflow = true;
                }

            System.out.println("pof=" + ExternalizableHelper.USE_POF_STREAMS
                    + ", lambda=" + ExternalizableHelper.LAMBDA_SERIALIZATION
                    + ", overflow=" + fOverflow);
            }
        }
    }
