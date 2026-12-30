/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util.processor;

import com.tangosol.util.InvocableMap;
import com.tangosol.util.SimpleMapEntry;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/**
 * Error completion and partial-result controls for streaming processors.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class StreamingAsynchronousProcessorTest
    {
    @Test
    public void shouldCompleteHealthyStream()
        {
        List<Integer> results = new ArrayList<>();
        StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(false, e -> results.add(e.getValue()));
        agent.onResult(new SimpleMapEntry<>("a", 1));
        agent.onResult(new SimpleMapEntry<>("b", 2));
        agent.onComplete();
        assertNull(agent.getCompletableFuture().join());
        assertEquals(java.util.Arrays.asList(1, 2), results);
        }

    @Test
    public void shouldFailBeforeFirstResult()
        {
        assertProcessorFailure(false, false);
        }

    @Test
    public void shouldFailAfterPartialResult()
        {
        assertProcessorFailure(false, true);
        }

    @Test
    public void shouldPreserveReadOnlyFailure()
        {
        assertProcessorFailure(true, true);
        }

    private void assertProcessorFailure(boolean readOnly, boolean partial)
        {
        List<Integer> results = new ArrayList<>();
        StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(readOnly, e -> results.add(e.getValue()));
        if (partial)
            {
            agent.onResult(new SimpleMapEntry<>("a", 1));
            }
        RuntimeException failure = new IllegalArgumentException("processor failure");
        agent.onException(failure);
        assertFalse(agent.getCompletableFuture().isDone());
        agent.onComplete();
        assertSame(failure, assertThrows(CompletionException.class, () -> agent.getCompletableFuture().join()).getCause());
        assertEquals(partial ? 1 : 0, results.size());
        }

    @Test
    public void shouldRetainLaterMutatingResultsBeforeTerminal()
        {
        List<Integer> results = new ArrayList<>();
        StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(false, e -> results.add(e.getValue()));
        agent.onException(new IllegalStateException("first partition"));
        agent.onResult(new SimpleMapEntry<>("other", 2));
        agent.onComplete();
        assertThrows(CompletionException.class, () -> agent.getCompletableFuture().join());
        assertEquals(java.util.Collections.singletonList(2), results);
        }

    @Test
    public void shouldFailOnMutatingCallbackException()
        {
        assertCallbackFailure(false);
        }

    @Test
    public void shouldPreserveReadOnlyCallbackException()
        {
        assertCallbackFailure(true);
        }

    private void assertCallbackFailure(boolean readOnly)
        {
        RuntimeException failure = new IllegalArgumentException("callback failure");
        StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(readOnly, e -> {throw failure;});
        agent.onResult(new SimpleMapEntry<>("a", 1));
        agent.onComplete();
        assertSame(failure, assertThrows(CompletionException.class, () -> agent.getCompletableFuture().join()).getCause());
        }

    @Test
    public void shouldCompleteExceptionallyOnlyOnce()
        {
        StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(false, e -> {});
        AtomicInteger terminals = new AtomicInteger();
        agent.getCompletableFuture().whenComplete((r, e) -> terminals.incrementAndGet());
        agent.onException(new IllegalArgumentException("one"));
        agent.onException(new IllegalStateException("two"));
        agent.onComplete();
        agent.onComplete();
        assertThrows(CompletionException.class, () -> agent.getCompletableFuture().join());
        assertEquals(1, terminals.get());
        }

    @Test
    public void shouldPreserveCancellation()
        {
        for (boolean readOnly : new boolean[]{false, true})
            {
            AtomicInteger callbacks = new AtomicInteger();
            StreamingAsynchronousProcessor<String, Integer, Integer> agent = agent(readOnly, e -> callbacks.incrementAndGet());
            agent.getCompletableFuture().cancel(false);
            agent.onResult(new SimpleMapEntry<>("a", 1));
            agent.onException(new IllegalArgumentException("late"));
            agent.onComplete();
            assertTrue(agent.getCompletableFuture().isCancelled());
            assertEquals(readOnly ? 0 : 1, callbacks.get());
            }
        }

    private StreamingAsynchronousProcessor<String, Integer, Integer> agent(boolean readOnly,
            java.util.function.Consumer<java.util.Map.Entry<? extends String, ? extends Integer>> callback)
        {
        InvocableMap.EntryProcessor<String, Integer, Integer> processor = readOnly
                ? (InvocableMap.ReadOnlyEntryProcessor<String, Integer, Integer>) entry -> entry.getValue()
                : entry -> entry.getValue();
        return new StreamingAsynchronousProcessor<>(processor, callback, Runnable::run);
        }
    }
