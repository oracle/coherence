/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.performance.benchmarks.cluster;

import com.oracle.coherence.ai.Float32Vector;
import com.oracle.coherence.ai.Vector;

import com.tangosol.io.ExternalizableLite;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.io.Serializable;

import java.util.concurrent.atomic.LongAdder;

/**
 * Value used by the scheduled cluster workload suite.
 *
 * @author Aleks Seovic  2026.08.12
 * @since 27.01
 */
public class ClusterWorkloadValue
        implements ExternalizableLite, Serializable
    {
    public ClusterWorkloadValue()
        {
        }

    public ClusterWorkloadValue(int nBucket, long lCounter, byte[] abPayload)
        {
        m_nBucket  = nBucket;
        m_lCounter = lCounter;
        m_abPayload = abPayload;
        }

    public int getBucket()
        {
        return m_nBucket;
        }

    /**
     * Return the query bucket through an extractor that is intentionally not
     * indexed by the cluster workload preparation phase.
     *
     * @return the query bucket
     */
    public int getUnindexedBucket()
        {
        return m_nBucket;
        }

    public long getCounter()
        {
        return m_lCounter;
        }

    public void setCounter(long lCounter)
        {
        m_lCounter = lCounter;
        }

    public byte[] getPayload()
        {
        return m_abPayload;
        }

    /**
     * Return a deterministic vector derived from this value for similarity
     * aggregation workloads.
     *
     * @return the derived vector
     */
    public Vector<float[]> getVector()
        {
        byte[]  abPayload = m_abPayload;
        int     cbPayload = abPayload == null ? 0 : abPayload.length;
        float[] afVector  = new float[VECTOR_DIMENSIONS];

        for (int i = 0; i < afVector.length; i++)
            {
            int nPayload = cbPayload == 0 ? 0 : abPayload[i % cbPayload] & 0xFF;
            int nCounter = (int) (m_lCounter >>> ((i & 7) * 8)) & 0xFF;
            afVector[i] = (nPayload + nCounter + 1.0F) / 511.0F;
            }
        return new Float32Vector(afVector);
        }

    @Override
    public void readExternal(DataInput in)
            throws IOException
        {
        if (CONVERSIONS != null)
            {
            CONVERSIONS.increment();
            }
        m_nBucket  = in.readInt();
        m_lCounter = in.readLong();

        int cb = in.readInt();
        if (cb < 0 || cb > MAX_PAYLOAD_BYTES)
            {
            throw new IOException("Invalid cluster workload payload size: " + cb);
            }
        m_abPayload = new byte[cb];
        in.readFully(m_abPayload);
        }

    @Override
    public void writeExternal(DataOutput out)
            throws IOException
        {
        byte[] ab = m_abPayload == null ? EMPTY_BYTES : m_abPayload;
        out.writeInt(m_nBucket);
        out.writeLong(m_lCounter);
        out.writeInt(ab.length);
        out.write(ab);
        }

    private int    m_nBucket;
    private long   m_lCounter;
    private byte[] m_abPayload;

    // Enabled only in the single-member journal diagnostics JVM, never for timing.
    static final LongAdder CONVERSIONS = Boolean.getBoolean("jbm.count.conversions") ? new LongAdder() : null;

    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final int MAX_PAYLOAD_BYTES = 64 * 1024 * 1024;
    private static final int VECTOR_DIMENSIONS = 16;
    }
