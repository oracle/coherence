/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.performance.benchmarks.cluster;

import java.util.ArrayList;
import java.util.List;

/**
 * Compact latency histogram with microsecond resolution through one
 * millisecond and logarithmic buckets above it.
 *
 * @author Aleks Seovic  2026.08.12
 * @since 27.01
 */
public class LatencyHistogram
    {
    /**
     * Record a latency sample.
     *
     * @param cNanos  the latency in nanoseconds
     */
    public void record(long cNanos)
        {
        long cMicros = Math.max(1L, (cNanos + 999L) / 1_000L);
        int  nBucket = bucketFor(cMicros);

        m_alCounts[nBucket]++;
        m_cSamples++;
        m_cTotalNanos += Math.max(0L, cNanos);
        m_cMaxNanos = Math.max(m_cMaxNanos, cNanos);
        }

    /**
     * Merge another histogram into this one.
     *
     * @param histogram  the histogram to merge
     */
    public void add(LatencyHistogram histogram)
        {
        for (int i = 0; i < m_alCounts.length; i++)
            {
            m_alCounts[i] += histogram.m_alCounts[i];
            }
        m_cSamples += histogram.m_cSamples;
        m_cTotalNanos += histogram.m_cTotalNanos;
        m_cMaxNanos = Math.max(m_cMaxNanos, histogram.m_cMaxNanos);
        }

    /**
     * Return the requested percentile in microseconds.
     *
     * @param dPercentile  percentile in the range {@code [0, 100]}
     *
     * @return the approximate upper-bound latency in microseconds
     */
    public long percentile(double dPercentile)
        {
        if (m_cSamples == 0L)
            {
            return 0L;
            }

        long cTarget = Math.max(1L, (long) Math.ceil(m_cSamples * dPercentile / 100.0D));
        long cSeen   = 0L;
        for (int i = 0; i < m_alCounts.length; i++)
            {
            cSeen += m_alCounts[i];
            if (cSeen >= cTarget)
                {
                return upperBoundMicros(i);
                }
            }
        return Math.max(1L, m_cMaxNanos / 1_000L);
        }

    public long getSampleCount()
        {
        return m_cSamples;
        }

    public double getMeanMicros()
        {
        return m_cSamples == 0L ? 0.0D : (double) m_cTotalNanos / m_cSamples / 1_000.0D;
        }

    public long getMaxMicros()
        {
        return (m_cMaxNanos + 999L) / 1_000L;
        }

    /**
     * Return compact non-zero bucket pairs for result serialization.
     *
     * @return pairs of bucket index and sample count
     */
    public List<long[]> getNonZeroBuckets()
        {
        List<long[]> list = new ArrayList<>();
        for (int i = 0; i < m_alCounts.length; i++)
            {
            long c = m_alCounts[i];
            if (c != 0L)
                {
                list.add(new long[] {i, c});
                }
            }
        return list;
        }

    public static long upperBoundMicros(int nBucket)
        {
        if (nBucket < LINEAR_BUCKETS)
            {
            return nBucket + 1L;
            }

        int  nOffset   = nBucket - LINEAR_BUCKETS;
        int  nExponent = LINEAR_EXPONENT + nOffset / SUB_BUCKETS;
        int  nSub      = nOffset % SUB_BUCKETS;
        long nBase     = 1L << Math.min(nExponent, 62);
        long nWidth    = Math.max(1L, nBase / SUB_BUCKETS);
        return nBase + (nSub + 1L) * nWidth;
        }

    private static int bucketFor(long cMicros)
        {
        if (cMicros <= LINEAR_BUCKETS)
            {
            return (int) cMicros - 1;
            }

        int  nExponent = 63 - Long.numberOfLeadingZeros(cMicros);
        long nBase     = 1L << nExponent;
        int  nSub      = (int) Math.min(SUB_BUCKETS - 1L,
                (cMicros - nBase) * SUB_BUCKETS / nBase);
        int  nBucket   = LINEAR_BUCKETS
                + (nExponent - LINEAR_EXPONENT) * SUB_BUCKETS + nSub;
        return Math.min(nBucket, BUCKET_COUNT - 1);
        }

    private long[] m_alCounts = new long[BUCKET_COUNT];
    private long   m_cSamples;
    private long   m_cTotalNanos;
    private long   m_cMaxNanos;

    private static final int LINEAR_BUCKETS  = 1_024;
    private static final int LINEAR_EXPONENT = 10;
    private static final int SUB_BUCKETS     = 64;
    private static final int BUCKET_COUNT    = LINEAR_BUCKETS + (63 - LINEAR_EXPONENT) * SUB_BUCKETS;
    }
