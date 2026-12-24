/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;

import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Forked checks for serialization settings read by {@link ExternalizableHelper}.
 */
public class ExternalizableHelperConfigTest
    {
    @Test
    public void badBufferSizeKeepsPofAndLambdaSettings()
            throws Exception
        {
        String sOutput = runProbe("1.M", "true", "dynamic");

        assertTrue(sOutput, sOutput.contains("pof=true"));
        assertTrue(sOutput, sOutput.contains("lambda=dynamic"));
        assertTrue(sOutput, sOutput.contains("Unable to parse serialization-maxbuffer"));
        }

    @Test
    public void validBufferSizeAppliesPofAndLambdaSettings()
            throws Exception
        {
        String sOutput = runProbe("1k", "true", "static");

        assertTrue(sOutput, sOutput.contains("pof=true"));
        assertTrue(sOutput, sOutput.contains("lambda=static"));
        assertTrue(sOutput, !sOutput.contains("Unable to parse serialization-maxbuffer"));
        }

    private static String runProbe(String sMaxBuffer, String sPof, String sLambda)
            throws Exception
        {
        List<String> listCommand = new ArrayList<>();

        listCommand.add(new File(System.getProperty("java.home"), "bin/java").getAbsolutePath());
        listCommand.add("-cp");
        listCommand.add(System.getProperty("java.class.path"));
        listCommand.add("-Dcoherence.mode=dev");
        listCommand.add("-Dcoherence.io.maxbuffer=" + sMaxBuffer);
        listCommand.add("-Dcoherence.pof.enabled=" + sPof);
        listCommand.add("-Dcoherence.lambdas=" + sLambda);
        listCommand.add(Probe.class.getName());

        Process process = new ProcessBuilder(listCommand)
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try (InputStream in = process.getInputStream())
            {
            in.transferTo(out);
            }

        boolean fDone = process.waitFor(60, TimeUnit.SECONDS);

        if (!fDone)
            {
            process.destroyForcibly();
            }

        String sOutput = out.toString(StandardCharsets.UTF_8);

        assertTrue(sOutput, fDone);
        assertEquals(sOutput, 0, process.exitValue());
        return sOutput;
        }

    /**
     * Prints the serialization settings after static initialization.
     */
    public static class Probe
        {
        public static void main(String[] asArg)
            {
            System.out.println("pof=" + ExternalizableHelper.USE_POF_STREAMS);
            System.out.println("lambda=" + ExternalizableHelper.LAMBDA_SERIALIZATION);
            }
        }
    }
