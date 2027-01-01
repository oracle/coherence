/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.net;

import com.tangosol.internal.util.SimpleBinaryEntry;

import com.tangosol.io.ExternalizableLite;
import com.tangosol.io.Serializer;
import com.tangosol.io.SerializerAware;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;

import com.tangosol.util.Binary;
import com.tangosol.util.BinaryEntry;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.comparator.QueryMapComparator;
import com.tangosol.util.comparator.SafeComparator;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Internal bounded selection for ordered, forward-only query pages.
 * The result is a two-element array containing a sorted list of binary
 * key/value pairs and a flag indicating that candidates were discarded.
 * Binary identity and anchor comparison data never pass through the client's
 * serializer. Each owner and the combiner retain a bounded prefix, rather than
 * materializing the complete matching result.
 *
 * @author Aleks Seovic  2026.12.31
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class QueryPageAggregator
        implements InvocableMap.StreamingAggregator<Object, Object, Object[], Object[]>,
                   ExternalizableLite, PortableObject, SerializerAware
    {
    public QueryPageAggregator()
        {
        }

    public QueryPageAggregator(Comparator comparator, int nTarget, boolean fDescending,
            int cLimit, Binary[] anchor, Serializer serializer)
        {
        m_comparator = comparator;
        m_nTarget = nTarget;
        m_fDescending = fDescending;
        m_cLimit = cLimit;
        m_anchor = anchor;
        m_serializer = serializer;
        validate();
        }

    @Override
    public QueryPageAggregator supply()
        {
        return new QueryPageAggregator(m_comparator, m_nTarget, m_fDescending,
                m_cLimit, m_anchor, m_serializer);
        }

    @Override
    public boolean accumulate(InvocableMap.Entry<?, ?> entry)
        {
        if (!entry.isPresent())
            {
            return true;
            }
        Binary binKey;
        Binary binValue;
        if (entry instanceof BinaryEntry)
            {
            BinaryEntry binary = (BinaryEntry) entry;
            setContextSerializer(binary.getSerializer());
            binKey = keyIdentity(binary.getBinaryKey());
            binValue = ExternalizableHelper.getUndecorated(binary.getBinaryValue());
            }
        else
            {
            binKey = ExternalizableHelper.toBinary(entry.getKey(), m_serializer);
            binValue = ExternalizableHelper.toBinary(entry.getValue(), m_serializer);
            }
        offer(new Binary[] {binKey, binValue});
        return true;
        }

    @Override
    public boolean combine(Object[] partial)
        {
        validate();
        if (partial == null || partial.length != 2 || !(partial[0] instanceof List)
                || !(partial[1] instanceof Boolean))
            {
            throw new IllegalArgumentException("Invalid ordered query partial result");
            }
        List<?> rows = (List<?>) partial[0];
        if (rows.size() > m_cLimit)
            {
            throw new IllegalArgumentException("Ordered query partial exceeds row limit");
            }
        m_fMore |= (Boolean) partial[1];
        for (Object row : rows)
            {
            offer(binaryPair(row));
            }
        return true;
        }

    @Override
    public Object[] getPartialResult()
        {
        List<Binary[]> rows = new ArrayList<>();
        if (m_rows != null)
            {
            for (Row row : m_rows)
                {
                rows.add(row.m_pair.clone());
                }
            }
        return new Object[] {rows, m_fMore};
        }

    @Override
    public Object[] finalizeResult()
        {
        return getPartialResult();
        }

    @Override
    public int characteristics()
        {
        return PARALLEL | PRESENT_ONLY;
        }

    /** Return the comparator for normal nested executable validation. */
    public Comparator getComparator()
        {
        return m_comparator;
        }

    /**
     * Normalize the binary pair after serialization. POF intentionally reads
     * generic object arrays without retaining their Java component type.
     */
    public static Binary[] binaryPair(Object value)
        {
        if (!(value instanceof Object[]))
            {
            throw new IllegalArgumentException("Invalid ordered query row");
            }
        Object[] pair = (Object[]) value;
        if (pair.length != 2 || !(pair[0] instanceof Binary)
                || pair[1] != null && !(pair[1] instanceof Binary))
            {
            throw new IllegalArgumentException("Invalid ordered query key/value pair");
            }
        return new Binary[] {(Binary) pair[0], (Binary) pair[1]};
        }

    /** Return stored key identity without routing or value decorations. */
    public static Binary keyIdentity(Binary key)
        {
        Binary identity = ExternalizableHelper.getUndecorated(key);
        return ExternalizableHelper.isIntDecorated(identity)
                ? ExternalizableHelper.removeIntDecoration(identity) : identity;
        }

    private void offer(Binary[] pair)
        {
        validate();
        Row row = row(pair);
        if (m_rows == null)
            {
            m_rows = new TreeSet<>(this::compare);
            m_byKey = new HashMap<>();
            m_anchorRow = m_anchor == null ? null : row(m_anchor);
            }
        if (m_anchorRow != null && compare(row, m_anchorRow) <= 0)
            {
            return;
            }

        // Ownership movement can redeliver a key. Retain one deterministic
        // version within this page, without retaining all previously seen keys.
        Row old = m_byKey.get(pair[0]);
        if (old != null)
            {
            int n = compare(old, row);
            if (n < 0 || n == 0 && compareBinary(old.m_pair[1], pair[1]) <= 0)
                {
                return;
                }
            remove(old);
            }
        m_rows.add(row);
        m_byKey.put(pair[0], row);
        m_cbRetained += row.m_cb;
        while (m_rows.size() > m_cLimit || m_cbRetained > MAX_RETAINED_BYTES)
            {
            remove(m_rows.last());
            m_fMore = true;
            }
        }

    private void remove(Row row)
        {
        m_rows.remove(row);
        m_byKey.remove(row.m_pair[0]);
        m_cbRetained -= row.m_cb;
        }

    private Row row(Binary[] pair)
        {
        if (pair == null || pair.length != 2 || pair[0] == null)
            {
            throw new IllegalArgumentException("Invalid ordered query key/value pair");
            }
        long cb = (long) pair[0].length() + (pair[1] == null ? 0 : pair[1].length());
        if (cb > MAX_ROW_BYTES)
            {
            throw new IllegalArgumentException("Ordered query row exceeds stored binary byte limit");
            }
        if (m_serializer == null)
            {
            throw new IllegalStateException("Ordered query requires the storage serializer");
            }
        return new Row(pair.clone(), (int) cb, m_serializer);
        }

    private int compare(Row left, Row right)
        {
        int n;
        if (m_nTarget == ENTRY)
            {
            n = m_comparator instanceof QueryMapComparator
                    ? ((QueryMapComparator) m_comparator).compareEntries(left.m_entry, right.m_entry)
                    : m_comparator.compare(left.m_entry, right.m_entry);
            }
        else
            {
            Object a = m_nTarget == KEY ? left.m_entry.getKey() : left.m_entry.getValue();
            Object b = m_nTarget == KEY ? right.m_entry.getKey() : right.m_entry.getValue();
            n = m_comparator == null ? SafeComparator.INSTANCE.compare(a, b) : m_comparator.compare(a, b);
            }
        if (n != 0)
            {
            // Do not negate a comparator's Integer.MIN_VALUE result.
            return m_fDescending ? (n < 0 ? 1 : -1) : (n < 0 ? -1 : 1);
            }
        return left.m_pair[0].compareTo(right.m_pair[0]);
        }

    private static int compareBinary(Binary a, Binary b)
        {
        return a == null ? (b == null ? 0 : -1) : b == null ? 1 : a.compareTo(b);
        }

    private void validate()
        {
        if (m_cLimit <= 0 || m_cLimit > MAX_ROWS || m_nTarget < KEY || m_nTarget > ENTRY
                || m_nTarget == ENTRY && m_comparator == null)
            {
            throw new IllegalArgumentException("Invalid ordered query selection limits or ordering");
            }
        }

    @Override
    public Serializer getContextSerializer()
        {
        return m_serializer;
        }

    @Override
    public void setContextSerializer(Serializer serializer)
        {
        m_serializer = serializer;
        }

    @Override
    public void readExternal(DataInput in) throws IOException
        {
        m_comparator = ExternalizableHelper.readObject(in);
        m_nTarget = in.readInt();
        m_fDescending = in.readBoolean();
        m_cLimit = in.readInt();
        m_anchor = ExternalizableHelper.readObject(in);
        validate();
        }

    @Override
    public void writeExternal(DataOutput out) throws IOException
        {
        ExternalizableHelper.writeObject(out, m_comparator);
        out.writeInt(m_nTarget);
        out.writeBoolean(m_fDescending);
        out.writeInt(m_cLimit);
        ExternalizableHelper.writeObject(out, m_anchor);
        }

    @Override
    public void readExternal(PofReader in) throws IOException
        {
        m_comparator = in.readObject(0);
        m_nTarget = in.readInt(1);
        m_fDescending = in.readBoolean(2);
        m_cLimit = in.readInt(3);
        m_anchor = in.readArray(4, Binary[]::new);
        validate();
        }

    @Override
    public void writeExternal(PofWriter out) throws IOException
        {
        out.writeObject(0, m_comparator);
        out.writeInt(1, m_nTarget);
        out.writeBoolean(2, m_fDescending);
        out.writeInt(3, m_cLimit);
        out.writeObjectArray(4, m_anchor);
        }

    private static class Row
        {
        Row(Binary[] pair, int cb, Serializer serializer)
            {
            m_pair = pair;
            m_cb = cb;
            m_entry = new SimpleBinaryEntry(pair[0], pair[1]);
            m_entry.setContextSerializer(serializer);
            }

        final Binary[] m_pair;
        final int m_cb;
        final SimpleBinaryEntry m_entry;
        }

    public static final int KEY = 1;
    public static final int VALUE = 2;
    public static final int ENTRY = 3;
    public static final int MAX_ROWS = 1001;
    public static final int MAX_ROW_BYTES = 1024 * 1024;
    public static final int MAX_RETAINED_BYTES = 4 * 1024 * 1024;

    private Comparator m_comparator;
    private int m_nTarget;
    private boolean m_fDescending;
    private int m_cLimit;
    private Binary[] m_anchor;
    private transient Serializer m_serializer;
    private transient Row m_anchorRow;
    private transient TreeSet<Row> m_rows;
    private transient Map<Binary, Row> m_byKey;
    private transient long m_cbRetained;
    private transient boolean m_fMore;
    }
