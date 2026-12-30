/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net.cache;

import java.util.concurrent.atomic.LongAdder;

/**
 * Per-cache codec work counters. Reading or resetting these counters never
 * inspects stored values. Byte totals measure completed compression attempts,
 * including rejected attempts; they are not resident-memory gauges.
 *
 * @since 27.01
 */
public final class CompressionStatistics
    {
    public enum Counter
        {
        CompressionCount, CompressionAcceptedCount, CompressionRejectedCount,
        CompressionSkippedCount, CompressionDeferredCount, CompressionInputBytes,
        CompressionOutputBytes, CompressionReceivedCount, DecompressionCount,
        DecompressionBlockCount, CompressionFailureCount, DecompressionFailureCount,
        CompressionValidationFailureCount
        }

    public long get(Counter counter)
        {
        return m_counts[counter.ordinal()].sum();
        }

    public long[] snapshot()
        {
        LongAdder[] counters = m_counts;
        long[] values = new long[counters.length];
        for (int i = 0; i < values.length; i++) values[i] = counters[i].sum();
        return values;
        }

    public void increment(Counter counter)
        {
        m_counts[counter.ordinal()].increment();
        }

    void compressed(int input, int output, boolean accepted)
        {
        LongAdder[] counts = m_counts;
        counts[Counter.CompressionCount.ordinal()].increment();
        counts[(accepted ? Counter.CompressionAcceptedCount : Counter.CompressionRejectedCount).ordinal()].increment();
        counts[Counter.CompressionInputBytes.ordinal()].add(input);
        counts[Counter.CompressionOutputBytes.ordinal()].add(output);
        }

    void failedCompression()
        {
        LongAdder[] counts = m_counts;
        counts[Counter.CompressionCount.ordinal()].increment();
        counts[Counter.CompressionFailureCount.ordinal()].increment();
        }

    /** New work uses a new epoch; references held by old values remain valid. */
    public void reset()
        {
        m_counts = counters();
        }

    private static LongAdder[] counters()
        {
        LongAdder[] values = new LongAdder[Counter.values().length];
        for (int i = 0; i < values.length; i++) values[i] = new LongAdder();
        return values;
        }

    /** First release train with these management snapshot fields. */
    public static boolean isVersionCompatible(int version)
        {
        boolean calendar = ((version >>> 24) & 0x3f) == 15
                && ((version >>> 18) & 0x3f) == 1 && ((version >>> 12) & 0x3f) == 1
                && ((version >>> 6) & 0x3f) >= 20;
        return com.tangosol.internal.util.VersionHelper.isVersionCompatible(calendar
                ? com.tangosol.internal.util.VersionHelper.encodeVersion(27, 1, 0)
                : com.tangosol.internal.util.VersionHelper.encodeVersion(27, 1, 0, 0, 0), version);
        }

    private volatile LongAdder[] m_counts = counters();
    }
