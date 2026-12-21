/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.oracle.coherence.persistence;

import com.tangosol.io.ExternalizableLite;

import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * PersistentStoreInfo is a simple representation of a persistent directory.
 *
 * @since 24.09
 * @author mg 2024.14.18
 */
public class PersistentStoreInfo
        implements Comparable, PortableObject, ExternalizableLite
    {
    // ----- constructors ---------------------------------------------------

    /**
     * Construct an PersistentStoreInfo.
     */
    public PersistentStoreInfo()
        {
        }

    /**
     * Create a new PersistentStoreInfo with the given store identifier.
     *
     * @param sId     the identifiers of the PersistentStore
     * @param fEmpty  true if the store is empty
     */
    public PersistentStoreInfo(String sId, boolean fEmpty)
        {
        m_sId    = sId;
        m_fEmpty = fEmpty;
        }

    /**
     * Identify an empty store in the active manager's inventory. An empty
     * backup directory may survive redistribution and cannot provide the
     * same ownership evidence during journal recovery.
     *
     * @param sId  the store identifier
     *
     * @return an empty primary store descriptor
     *
     * @since 27.01
     */
    public static PersistentStoreInfo emptyPrimary(String sId)
        {
        PersistentStoreInfo info = new PersistentStoreInfo(sId, true);
        info.m_fEmptyPrimary = true;
        return info;
        }

    // ----- accessors -------------------------------------------------------

    /**
     * Return the name of the PersistentStore identifier.
     *
     * @return the name of the PersistentStore identifier
     */
    public String getId()
        {
        return m_sId;
        }

    /**
     * Return true if the store is empty.
     *
     * @return true if the store is empty
     */
    public boolean isEmpty()
        {
        return m_fEmpty;
        }


    /**
     * Return whether this empty store was reported by the active manager.
     *
     * @return true if the member identified this as an empty primary store
     *
     * @since 27.01
     */
    public boolean isEmptyPrimary()
        {
        return m_fEmptyPrimary;
        }

    // ----- ExternalizableLite interface -----------------------------------

    @Override
    public void readExternal(DataInput in)
            throws IOException
        {
        m_sId    = in.readUTF();
        int nState = in.readUnsignedByte();
        m_fEmpty        = nState != 0;
        m_fEmptyPrimary = nState == EMPTY_PRIMARY;
        }

    @Override
    public void writeExternal(DataOutput out)
            throws IOException
        {
        out.writeUTF(m_sId);
        // Earlier readers consume this byte with DataInput.readBoolean(),
        // which treats every nonzero value as an empty store.
        out.writeByte(m_fEmptyPrimary ? EMPTY_PRIMARY : m_fEmpty ? 1 : 0);
        }

    // ----- PofSerializer interface -----------------------------------

    @Override
    public void readExternal(PofReader in)
            throws IOException
        {
        m_sId    = in.readString(0);
        m_fEmpty        = in.readBoolean(1);
        m_fEmptyPrimary = m_fEmpty && in.readBoolean(2);
        }

    @Override
    public void writeExternal(PofWriter out)
            throws IOException
        {
        out.writeString(0, m_sId);
        out.writeBoolean(1, m_fEmpty);
        if (m_fEmptyPrimary)
            {
            out.writeBoolean(2, true);
            }
        }

    // ----- Comparable interface -------------------------------------------

    @Override
    public int compareTo(Object o)
        {
        PersistentStoreInfo info    = (PersistentStoreInfo) o;
        int                 nResult = getId().compareTo(info.getId());
        if (nResult == 0)
            {
            nResult = -(Boolean.valueOf(isEmpty()).compareTo(Boolean.valueOf(info.isEmpty())));
            }
        return nResult;
        }

    // ----- Object methods -------------------------------------------------

    public String toString()
        {
        return "PersistenceStoreInfo [id=" + m_sId + ", isEmpty=" + m_fEmpty + "]";
        }

    // ----- data members ---------------------------------------------------

    /**
     * The name of the PersistentStore identifier.
     */
    private String m_sId;

    /**
     * The flag indicating if the store is empty.
     */
    private boolean m_fEmpty;

    /** True if the empty store is known to come from the active manager. */
    private boolean m_fEmptyPrimary;

    /** ExternalizableLite state identifying an empty primary store. */
    private static final int EMPTY_PRIMARY = 2;
    }
