/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io;

import com.oracle.coherence.testing.util.CoherenceModeHelper;

import com.tangosol.io.internal.DefaultObjectInputFilter;
import com.tangosol.io.nio.ByteBufferReadBuffer;
import com.tangosol.util.ExternalizableHelper;

import org.junit.Test;

import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BinaryOperator;

import static org.junit.Assume.assumeTrue;

import static org.junit.Assert.*;

/**
 * Tests one-time filter setup independently of repeated deserialization checks.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class BufferInputFilterSetupTest
    {
    @Test
    public void shouldInstallOnceAndValidateEveryArray() throws Exception
        {
        try (var ignored = CoherenceModeHelper.securityHardened())
            {
            for (ReadBuffer.BufferInput original : inputs())
                {
                CountingInput in = new CountingInput(original);
                assertFalse(in.isObjectInputFilterSet());
                for (int i = 0; i < 10; i++)
                    {
                    ExternalizableHelper.validateLoadArray(byte[].class, i, in);
                    }
                assertEquals(1, in.m_cSets);
                assertTrue(in.isObjectInputFilterSet());
                Object filter = in.getObjectInputFilter();

                try (var bridge = DefaultObjectInputFilter.bridge(info -> info.arrayLength() > 2
                        ? ObjectInputFilter.Status.REJECTED : ObjectInputFilter.Status.UNDECIDED))
                    {
                    ExternalizableHelper.validateLoadArray(byte[].class, 2, in);
                    assertThrows(InvalidClassException.class,
                            () -> ExternalizableHelper.validateLoadArray(byte[].class, 3, in));
                    }
                ExternalizableHelper.validateLoadArray(byte[].class, 3, in);
                assertEquals(1, in.m_cSets);
                assertSame(filter, in.getObjectInputFilter());
                assertThrows(IllegalStateException.class, () -> in.setObjectInputFilter(filter));
                }
            }
        }

    @Test
    public void shouldRetainExplicitFilterAndItsChecks() throws Exception
        {
        try (var ignored = CoherenceModeHelper.securityHardened())
            {
            AtomicInteger cChecks = new AtomicInteger();
            for (ReadBuffer.BufferInput original : inputs())
                {
                original.setObjectInputFilter((ObjectInputFilter) info ->
                    {
                    cChecks.incrementAndGet();
                    return info.arrayLength() > 2
                            ? ObjectInputFilter.Status.REJECTED : ObjectInputFilter.Status.UNDECIDED;
                    });
                CountingInput in = new CountingInput(original);
                Object filter = in.getObjectInputFilter();
                int before = cChecks.get();
                ExternalizableHelper.validateLoadArray(byte[].class, 2, in);
                assertThrows(InvalidClassException.class,
                        () -> ExternalizableHelper.validateLoadArray(byte[].class, 3, in));
                assertEquals(before + 2, cChecks.get());
                assertEquals(0, in.m_cSets);
                assertSame(filter, in.getObjectInputFilter());
                }
            }
        }

    @Test
    public void shouldKeepFallbackForInputsWithoutSetState() throws Exception
        {
        try (var ignored = CoherenceModeHelper.securityHardened())
            {
            CountingInput in = new CountingInput(new ByteArrayReadBuffer(new byte[0]).getBufferInput())
                {
                @Override
                public boolean isObjectInputFilterSet()
                    {
                    return false;
                    }
                };
            for (int i = 0; i < 3; i++)
                {
                ExternalizableHelper.validateLoadArray(byte[].class, 1, in);
                }
            assertEquals(3, in.m_cSets);
            assertNotNull(in.getObjectInputFilter());
            }
        }

    @Test
    public void shouldNotInstallInCompatibilityMode() throws Exception
        {
        try (var ignored = CoherenceModeHelper.securityCompatibility())
            {
            CountingInput in = new CountingInput(new ByteArrayReadBuffer(new byte[0]).getBufferInput());
            ExternalizableHelper.validateLoadArray(byte[].class, 1, in);
            assertEquals(0, in.m_cSets);
            assertFalse(in.isObjectInputFilterSet());
            }
        }

    @Test
    public void shouldComposeWithInitialJvmFilter() throws Exception
        {
        runProbe("compose");
        }

    @Test
    public void shouldRetryAfterFactoryFailure() throws Exception
        {
        runProbe("throw-once");
        }

    @Test
    public void shouldRetryAfterRejectedNullReplacement() throws Exception
        {
        runProbe("null-once");
        }

    @Test
    public void shouldRetainExplicitNullAssignment() throws Exception
        {
        runProbe("explicit-null");
        }

    private static List<ReadBuffer.BufferInput> inputs()
        {
        ReadBuffer[] parts = {new ByteArrayReadBuffer(new byte[1]), new ByteArrayReadBuffer(new byte[1])};
        return List.of(new ByteArrayReadBuffer(new byte[2]).getBufferInput(),
                new ByteBufferReadBuffer(ByteBuffer.allocate(2)).getBufferInput(),
                new MultiBufferReadBuffer(parts).getBufferInput(),
                new WrapperBufferInput(new WrapperBufferInput(new ByteArrayReadBuffer(new byte[2]).getBufferInput())));
        }

    private static void runProbe(String scenario) throws Exception
        {
        if (!scenario.equals("explicit-null"))
            {
            // JEP 415 filter factories are available starting with Java 17.
            boolean available;
            try
                {
                ObjectInputFilter.Config.class.getMethod("setSerialFilterFactory", BinaryOperator.class);
                available = true;
                }
            catch (NoSuchMethodException e)
                {
                available = false;
                }
            assumeTrue("filter factory requires Java 17", available);
            }
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dcoherence.security.mode=hardened", "-Dcoherence.cluster=filter-setup-" + System.nanoTime(),
                "-cp", cp, Probe.class.getName(), scenario).redirectErrorStream(true).start();
        try
            {
            assertTrue("filter probe timed out", process.waitFor(30, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(output, 0, process.exitValue());
            }
        finally
            {
            if (process.isAlive())
                {
                process.destroyForcibly();
                }
            }
        }

    public static class Probe
        {
        public static void main(String[] args) throws Exception
            {
            String scenario = args[0];
            if (scenario.equals("explicit-null"))
                {
                ReadBuffer.BufferInput in = new ByteArrayReadBuffer(new byte[0]).getBufferInput();
                assertFalse(in.isObjectInputFilterSet());
                in.setObjectInputFilter(null);
                assertTrue(in.isObjectInputFilterSet());
                assertNull(in.getObjectInputFilter());
                assertThrows(InvalidClassException.class,
                        () -> ExternalizableHelper.validateLoadArray(byte[].class, 1, in));
                assertNull(in.getObjectInputFilter());
                assertThrows(IllegalStateException.class,
                        () -> in.setObjectInputFilter(DefaultObjectInputFilter.create()));
                return;
                }

            AtomicInteger cFactory = new AtomicInteger();
            ObjectInputFilter global = info -> info.arrayLength() > 4
                    ? ObjectInputFilter.Status.REJECTED : ObjectInputFilter.Status.UNDECIDED;
            ObjectInputFilter.Config.setSerialFilter(global);
            ObjectInputFilter.Config.class.getMethod("setSerialFilterFactory", BinaryOperator.class)
                    .invoke(null, (BinaryOperator<ObjectInputFilter>) (current, requested) ->
                {
                int call = cFactory.incrementAndGet();
                if (call == 2 && scenario.equals("throw-once"))
                    {
                    throw new IllegalStateException("first stream setup failed");
                    }
                if (call == 2 && scenario.equals("null-once"))
                    {
                    return null;
                    }
                return current == null ? requested : requested == null ? current
                        : mergeFilters(current, requested);
                });
            ReadBuffer.BufferInput in = new ByteArrayReadBuffer(new byte[0]).getBufferInput();
            assertSame(global, in.getObjectInputFilter());
            assertFalse(in.isObjectInputFilterSet());
            assertEquals(1, cFactory.get());
            ExternalizableHelper.validateLoadArray(byte[].class, 2, in);
            if (!scenario.equals("compose"))
                {
                assertFalse(in.isObjectInputFilterSet());
                ExternalizableHelper.validateLoadArray(byte[].class, 2, in);
                }
            assertTrue(in.isObjectInputFilterSet());
            int cInstalled = cFactory.get();
            Object filter = in.getObjectInputFilter();
            for (int i = 0; i < 5; i++)
                {
                ExternalizableHelper.validateLoadArray(byte[].class, 4, in);
                assertThrows(InvalidClassException.class,
                        () -> ExternalizableHelper.validateLoadArray(byte[].class, 5, in));
                }
            assertEquals(cInstalled, cFactory.get());
            assertSame(filter, in.getObjectInputFilter());
            assertThrows(IllegalStateException.class, () -> in.setObjectInputFilter(filter));
            }
        }

    private static ObjectInputFilter mergeFilters(ObjectInputFilter current, ObjectInputFilter requested)
        {
        try
            {
            return (ObjectInputFilter) ObjectInputFilter.class
                    .getMethod("merge", ObjectInputFilter.class, ObjectInputFilter.class)
                    .invoke(null, current, requested);
            }
        catch (ReflectiveOperationException e)
            {
            throw new IllegalStateException(e);
            }
        }

    private static class CountingInput extends WrapperBufferInput
        {
        CountingInput(ReadBuffer.BufferInput in)
            {
            super(in);
            }

        @Override
        public void setObjectInputFilter(Object filter)
            {
            m_cSets++;
            super.setObjectInputFilter(filter);
            }

        private int m_cSets;
        }
    }
