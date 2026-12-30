/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import com.oracle.coherence.persistence.PersistentStore.Visitor;

import com.tangosol.internal.util.Materializations;
import com.tangosol.io.ReadBuffer;
import com.tangosol.util.Binary;
import com.tangosol.util.BinaryRadixTree;

import java.util.ArrayList;
import java.util.List;

/**
 * A single-extent request passed through the normal store visitor path so
 * safe wrappers and store lifecycle locks still apply. Journal stores answer
 * directly from the key index. Other stores can use the ordinary visitor.
 *
 * @author Aleks Seovic  2026.12.19
 * @since 27.01
 */
final class JournalKeyMetadata
        implements Visitor<ReadBuffer>
    {
    enum Operation {SIZE, EMPTY, CONTAINS, KEYS, OBSERVE}

    Materializations observer;
    boolean          attached;

    JournalKeyMetadata(long lExtentId, Operation operation)
        {
        this(lExtentId, operation, null);
        }

    JournalKeyMetadata(long lExtentId, Operation operation, Binary binKey)
        {
        f_lExtentId = lExtentId;
        f_operation = operation;
        f_binKey    = binKey;
        }

    /**
     * Read the index under the extent read lock. Nothing backed by the
     * live tree may escape this call.
     *
     * @param tree  the extent's key index
     */
    void read(BinaryRadixTree tree)
        {
        switch (f_operation)
            {
            case SIZE:
            case EMPTY:
                m_cKeys = tree.size();
                break;
            case CONTAINS:
                m_cKeys = tree.get(f_binKey) == 0L ? 0 : 1;
                break;
            case KEYS:
                // Storage can replace the keys with entries in the result array
                Object[] aoKeys = new Object[tree.size()];
                tree.visitAll(entry -> aoKeys[m_cKeys++] = entry.getKey());
                m_aoKeys = aoKeys;
                break;
            }
        }

    @Override
    public boolean visitExtent(long lExtentId)
        {
        return lExtentId == f_lExtentId;
        }

    @Override
    public boolean visit(long lExtentId, ReadBuffer key, ReadBuffer value)
        {
        if (visitExtent(lExtentId))
            {
            if (f_operation == Operation.KEYS)
                {
                if (m_listKeys == null)
                    {
                    m_listKeys = new ArrayList<>();
                    }
                m_listKeys.add(key.toBinary());
                }
            else if (f_operation == Operation.CONTAINS && !f_binKey.equals(key))
                {
                return true;
                }
            m_cKeys++;
            return f_operation != Operation.EMPTY && f_operation != Operation.CONTAINS;
            }
        return true;
        }

    Object[] keys()
        {
        return m_listKeys == null ? m_aoKeys : m_listKeys.toArray();
        }

    final long f_lExtentId;
    int        m_cKeys;

    private final Operation f_operation;
    private final Binary    f_binKey;

    private Object[]     m_aoKeys = EMPTY_KEYS;
    private List<Binary> m_listKeys;

    static final Object[] EMPTY_KEYS = new Object[0];
    }
