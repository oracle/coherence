/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.internal.net.cache.ValueCompression.StoredValue;

import com.tangosol.io.ReadBuffer;
import com.tangosol.io.WriteBuffer;

import com.tangosol.net.cache.CacheMap;

import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.IOException;

/**
 * A physical copy is distinct from an ordinary delta, a deletion and a
 * no-change request. Only negotiated storage messages may send one. The
 * kind is a separate typed field, never a prefix of an application binary.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public final class StoredValueTransfer
    {
    private StoredValueTransfer()
        {
        }

    /**
     * An absolute cluster deadline for an existing, version-ordered backup.
     * A previous owner may have sent the base as an ordinary logical binary.
     */
    public record ExpiryDelta(long expiry)
        {
        public ExpiryDelta
            {
            if (expiry <= 0 && expiry != CacheMap.EXPIRY_NEVER)
                {
                throw new IllegalArgumentException("Invalid cluster deadline");
                }
            }

        /** Return null if the ordered base is missing and must be recovered. */
        public Object applyExpiry(Object base)
            {
            return base instanceof StoredValue stored ? stored.withExpiry(expiry)
                    : base instanceof Binary bin ? ExternalizableHelper.encodeExpiry(bin, expiry).toBinary()
                    : null;
            }
        }

    /** Write the original field verbatim for ordinary entries and peers. */
    public static void write(WriteBuffer.BufferOutput out, Object value)
            throws IOException
        {
        if (value instanceof ExpiryDelta delta)
            {
            ExternalizableHelper.writeObject(out, EXPIRY_V1);
            out.writeLong(delta.expiry());
            return;
            }
        if (value instanceof StoredValue stored)
            {
            ExternalizableHelper.writeObject(out, stored.isCompressed() ? FRAME_V1 : RAW_V1);
            value = stored.binary();
            }
        ExternalizableHelper.writeObject(out, value);
        }

    /** Validate the entire frame before handing it to the receiving service. */
    public static Object read(ReadBuffer.BufferInput in, boolean fNullable)
            throws IOException
        {
        Object value = ExternalizableHelper.readObject(in);
        if (value instanceof Binary || fNullable && value == null)
            {
            return value;
            }
        // Only backup messages have a base. Transfers must be self-contained.
        if (fNullable && Integer.valueOf(EXPIRY_V1).equals(value))
            {
            try
                {
                return new ExpiryDelta(in.readLong());
                }
            catch (IllegalArgumentException e)
                {
                throw new IOException("Invalid backup expiry", e);
                }
            }
        if (!(value instanceof Integer kind) || kind != RAW_V1 && kind != FRAME_V1)
            {
            throw new IOException("Unexpected storage value kind");
            }
        if (!(ExternalizableHelper.readObject(in) instanceof Binary bin))
            {
            throw new IOException("Missing storage payload");
            }
        try
            {
            return kind == RAW_V1 ? StoredValue.raw(bin) : ValueCompression.ENABLED.readCompressed(bin);
            }
        catch (IllegalArgumentException e)
            {
            throw new IOException("Invalid stored value", e);
            }
        }

    /** Estimate bytes in the value field, including the extra kind if present. */
    public static int size(Object value)
        {
        if (value instanceof ExpiryDelta)
            {
            return 1 + ExternalizableHelper.PACKED_INT_SIZE + Long.BYTES;
            }
        return value == null ? 1 : ExternalizableHelper.BINARY_SIZE +
                (value instanceof StoredValue stored
                    ? 1 + ExternalizableHelper.PACKED_INT_SIZE + stored.binary().length()
                    : ((ReadBuffer) value).length());
        }

    /** Resolve a value only for a logical consumer. */
    public static Binary logical(Object value)
        {
        return value instanceof StoredValue stored ? stored.logical()
                : ExternalizableHelper.asBinary((ReadBuffer) value);
        }

    private static final int RAW_V1    = 1;
    private static final int FRAME_V1  = 2;
    private static final int EXPIRY_V1 = 3;
    }
