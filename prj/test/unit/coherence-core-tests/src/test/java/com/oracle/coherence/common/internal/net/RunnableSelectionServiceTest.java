/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.common.internal.net;

import org.junit.Test;

import java.io.IOException;

import java.nio.channels.Pipe;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

/**
 * Unit tests for {@link RunnableSelectionService}.
 *
 * @author Aleks Seovic  2026.08.13
 * @since 26.07
 */
public class RunnableSelectionServiceTest
    {
    @Test
    public void shouldPublishWakeupForEveryImmediateTask()
            throws IOException
        {
        Pipe                      pipe    = Pipe.open();
        CountingSelectionService service = new CountingSelectionService();

        try
            {
            pipe.source().configureBlocking(false);

            service.invoke(pipe.source(), () -> {}, 0);
            service.invoke(pipe.source(), () -> {}, 0);

            assertThat(service.m_cWakeups, is(2));
            }
        finally
            {
            service.shutdown();
            pipe.source().close();
            pipe.sink().close();
            }
        }

    @Test
    public void shouldReportTaskFailureAndContinue()
            throws IOException
        {
        Pipe                       pipe    = Pipe.open();
        RecordingSelectionService  service = new RecordingSelectionService();
        AtomicInteger              cRan    = new AtomicInteger();

        try
            {
            pipe.source().configureBlocking(false);

            service.invoke(pipe.source(), () ->
                {
                throw new IllegalStateException("task failed");
                }, 0);
            service.invoke(pipe.source(), cRan::incrementAndGet, 0);
            service.drainTasks();

            assertThat(service.m_cReported, is(1));
            assertThat(service.m_failure instanceof IllegalStateException, is(true));
            assertThat(cRan.get(), is(1));
            }
        finally
            {
            service.shutdown();
            pipe.source().close();
            pipe.sink().close();
            }
        }

    @Test
    public void shouldContinueWhenFailureReportThrows()
            throws IOException
        {
        Pipe                       pipe    = Pipe.open();
        RecordingSelectionService  service = new RecordingSelectionService();
        AtomicInteger              cRan    = new AtomicInteger();

        service.m_fReportThrows = true;

        try
            {
            pipe.source().configureBlocking(false);

            service.invoke(pipe.source(), () ->
                {
                throw new IllegalStateException("task failed");
                }, 0);
            service.invoke(pipe.source(), cRan::incrementAndGet, 0);
            service.drainTasks();

            assertThat(cRan.get(), is(1));
            }
        finally
            {
            service.shutdown();
            pipe.source().close();
            pipe.sink().close();
            }
        }

    /**
     * Selection service that counts published wakeups.
     */
    private static class CountingSelectionService
            extends RunnableSelectionService
        {
        @Override
        protected void wakeup()
            {
            ++m_cWakeups;
            }

        private int m_cWakeups;
        }

    /**
     * Selection service that records reported task failures.
     */
    private static class RecordingSelectionService
            extends RunnableSelectionService
        {
        void drainTasks()
            {
            processRunnables();
            }

        @Override
        protected void onTaskFailed(Throwable thr)
            {
            ++m_cReported;
            m_failure = thr;
            if (m_fReportThrows)
                {
                throw new IllegalStateException("report failed");
                }
            }

        private int       m_cReported;
        private Throwable m_failure;
        private boolean   m_fReportThrows;
        }
    }
