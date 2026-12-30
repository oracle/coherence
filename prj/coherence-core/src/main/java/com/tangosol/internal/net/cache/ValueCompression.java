/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.internal.net.cache;

import com.tangosol.io.AbstractByteArrayReadBuffer;
import com.tangosol.io.AbstractReadBuffer;
import com.tangosol.io.AbstractWriteBuffer;
import com.tangosol.io.WriteBuffer;
import com.tangosol.io.Serializer;
import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.ReadBuffer;

import com.tangosol.util.Binary;
import com.tangosol.util.BinaryWriteBuffer;
import com.tangosol.util.ExternalizableHelper;

import java.io.DataOutput;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;

import java.util.Objects;
import java.util.zip.CRC32C;

import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Exception;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.lz4.LZ4SafeDecompressor;

/**
 * Immutable storage policy for serialized cache values. Only an explicit
 * stored-value kind can select the decoder. Arbitrary user binaries, including
 * those beginning with a valid frame, always enter through {@link #store}.
 *
 * @author Aleks Seovic  2026.12.25
 * @since 27.01
 */
public final class ValueCompression
    {
    /**
     * Create a policy. A basis point is one hundredth of one percent.
     *
     * @param fEnabled     whether to compress new writes
     * @param cbMinimum    smallest eligible payload in bytes
     * @param cbSaving     minimum absolute saving in bytes
     * @param cBasisPoints minimum relative saving in basis points
     * @param cbMaximum    maximum decoded payload in bytes
     */
    public ValueCompression(boolean fEnabled, int cbMinimum, int cbSaving, int cBasisPoints, int cbMaximum)
        {
        this(fEnabled, cbMinimum, cbSaving, cBasisPoints, cbMaximum, true);
        }

    /** Create a policy with an explicit producer streaming preference. */
    public ValueCompression(boolean fEnabled, int cbMinimum, int cbSaving, int cBasisPoints,
                            int cbMaximum, boolean fStreaming)
        {
        if (cbMinimum < 1 || cbMaximum < cbMinimum || cbMaximum > MAX_DECODED_SIZE
                || cbSaving < 0 || cBasisPoints < 0 || cBasisPoints > 10_000)
            {
            throw new IllegalArgumentException("Invalid value compression limits");
            }

        f_fStreaming   = fStreaming;
        f_fEnabled     = fEnabled;
        f_cbMinimum    = cbMinimum;
        f_cbSaving     = cbSaving;
        f_cBasisPoints = cBasisPoints;
        f_cbMaximum    = cbMaximum;
        }

    /**
     * Evaluate a logical value once, after mutation. Keep the original binary
     * by identity when compression is disabled, ineligible or unprofitable.
     *
     * @param bin  serialized value with any outer decorations
     *
     * @return the representation to install
     */
    public StoredValue store(Binary bin)
        {
        Objects.requireNonNull(bin);
        try
            {
            return storeValue(bin).withStatistics(f_statistics);
            }
        catch (RuntimeException | LinkageError failure)
            {
            f_statistics.failedCompression();
            throw failure;
            }
        }

    private StoredValue storeValue(Binary bin)
        {
        if (!f_fEnabled || bin.length() < f_cbMinimum)
            {
            f_statistics.increment(CompressionStatistics.Counter.CompressionSkippedCount);
            return StoredValue.raw(bin);
            }

        ReadBuffer buf = ExternalizableHelper.getUndecorated((ReadBuffer) bin);
        int        cb  = buf == null ? 0 : buf.length();
        if (cb < f_cbMinimum || cb > f_cbMaximum)
            {
            f_statistics.increment(CompressionStatistics.Counter.CompressionSkippedCount);
            return StoredValue.raw(bin);
            }

        int cbSaving = Math.max(f_cbSaving, (int) (((long) cb * f_cBasisPoints + 9_999) / 10_000));
        if (cbSaving >= cb)
            {
            f_statistics.increment(CompressionStatistics.Counter.CompressionSkippedCount);
            return StoredValue.raw(bin);
            }

        // a packed decoration length may shrink too, so compare the complete result
        Binary binFrame = encode(buf);
        if (binFrame != null)
            {
            Binary binStored = replacePayload(bin, binFrame);
            if (bin.length() - binStored.length() >= cbSaving)
                {
                f_statistics.compressed(cb, binFrame.length(), true);
                return new StoredValue(binStored, cb, f_statistics);
                }
            }
        f_statistics.compressed(cb, cb, false);
        return StoredValue.raw(bin);
        }

    /** Serialize directly into bounded blocks, preserving serializer buffer semantics. */
    public StoredValue serialize(Object value, Serializer serializer)
        {
        if (!f_fEnabled || !f_fStreaming || !(serializer instanceof com.tangosol.io.pof.PofContext)
                || value instanceof ExternalizableHelper.DecorationAware)
            {
            return store(ExternalizableHelper.toBinary(value, serializer));
            }
        StreamingBuffer buffer = new StreamingBuffer(this);
        WriteBuffer completed = ExternalizableHelper.toWriteBuffer(value, serializer, buffer);
        return completed == buffer ? buffer.finish() : store(completed.toBinary());
        }

    /** Stable per-cache policy identity for negotiated producer decisions. */
    public String writePolicy()
        {
        return f_fEnabled && f_fStreaming ? f_cbMinimum + ":" + f_cbSaving + ":" + f_cBasisPoints + ":" + f_cbMaximum : null;
        }

    /** Reconstruct only a policy advertised explicitly by a capable owner. */
    public static ValueCompression fromWritePolicy(String policy)
        {
        String[] fields = policy.split(":", -1);
        if (fields.length != 4)
            {
            throw new IllegalArgumentException("Invalid producer policy");
            }
        return new ValueCompression(true, Integer.parseInt(fields[0]), Integer.parseInt(fields[1]),
                Integer.parseInt(fields[2]), Integer.parseInt(fields[3]));
        }

    /** Validate a producer frame against the current storage limits and savings. */
    public StoredValue acceptWrite(Binary binary, boolean compressed)
        {
        try
            {
            StoredValue stored = acceptProducerWrite(binary, compressed);
            if (compressed) f_statistics.increment(CompressionStatistics.Counter.CompressionReceivedCount);
            return stored.withStatistics(f_statistics);
            }
        catch (IllegalArgumentException failure)
            {
            if (compressed) f_statistics.increment(CompressionStatistics.Counter.CompressionValidationFailureCount);
            throw failure;
            }
        }

    private StoredValue acceptProducerWrite(Binary binary, boolean compressed)
        {
        if (!compressed)
            {
            return StoredValue.raw(binary);
            }
        int size = validateFrame(binary, true);
        int saving = Math.max(f_cbSaving, (int) (((long) size * f_cBasisPoints + 9_999) / 10_000));
        require(size >= f_cbMinimum && size <= f_cbMaximum
                && size - binary.length() >= saving, "producer policy mismatch");
        StoredValue value = new StoredValue(binary, size, f_statistics);
        value.m_fReadValidated = true;
        return value;
        }

    /**
     * Accept bytes explicitly identified as compressed by a trusted physical
     * boundary. Disabling new compression does not disable existing readers.
     *
     * @param bin  stored binary, including any outer decorations
     *
     * @return a value whose envelope, checksum and block directory are valid
     */
    public StoredValue readCompressed(Binary bin)
        {
        return new StoredValue(bin, validateCompressed(bin), f_statistics);
        }

    /**
     * Accept a negotiated read response, validating its checksum and every
     * block before exposing a logical view. Do not guess framing from bytes.
     *
     * @param bin  bytes explicitly identified as compressed by the protocol
     * @return an immutable logical buffer
     */
    public ReadBuffer readCompressedBuffer(Binary bin)
        {
        StoredValue stored = new StoredValue(bin, validateJournalFrame(bin), f_statistics);
        stored.m_fReadValidated = true;
        return stored.readBuffer();
        }

    /**
     * Validate a borrowed frame while the caller owns its bytes. The buffer
     * is never retained, so a sequential scanner can immediately reuse it.
     *
     * @param frameBytes  a compressed value including any outer decorations
     * @return the decoded payload length
     */
    public int validateCompressed(ReadBuffer frameBytes)
        {
        return validateCompressed(frameBytes, false);
        }

    /**
     * Check the envelope and the LZ4 token stream before relying on stored bytes
     * for recovery agreement. Matching checksums alone cannot prove that a block
     * is decodable to the advertised length.
     *
     * @param frameBytes  the borrowed journal frame
     * @return the validated payload length
     */
    public int validateJournalFrame(ReadBuffer frameBytes)
        {
        return validateCompressed(frameBytes, true);
        }

    private int validateCompressed(ReadBuffer frameBytes, boolean checkBlocks)
        {
        try
            {
            return validateFrame(frameBytes, checkBlocks);
            }
        catch (IllegalArgumentException failure)
            {
            f_statistics.increment(CompressionStatistics.Counter.CompressionValidationFailureCount);
            throw failure;
            }
        }

    private int validateFrame(ReadBuffer frameBytes, boolean checkBlocks)
        {
        ReadBuffer buf = ExternalizableHelper.getUndecorated(frameBytes);
        require(buf != null && buf.length() >= HEADER, "missing frame header");

        ByteBuffer frame = buf.toByteBuffer().slice();
        require(frame.getInt() == FORMAT, "unsupported format, codec or flags");
        int cb = frame.getInt();
        require(cb > 0 && cb <= f_cbMaximum, "invalid decoded length");
        require(frame.getInt() == buf.length() - HEADER && buf.length() < cb, "invalid encoded length");
        // array-backed buffers expose bytes directly; NIO buffers keep their native or bounded CRC path
        require(frame.getInt() == (buf instanceof AbstractByteArrayReadBuffer ? checksum(buf) : checksum(frame)),
                "checksum mismatch");

        // validate every extent before allocating a decoded array
        for (int left = cb; left > 0; left -= BLOCK)
            {
            int cbBlock = Math.min(left, BLOCK);
            require(frame.remaining() >= Integer.BYTES, "missing block length");
            int n = frame.getInt();
            require(n == -cbBlock || n > 0 && n < cbBlock, "invalid block length");
            int cbBody = Math.abs(n);
            require(cbBody <= frame.remaining(), "truncated block");
            if (checkBlocks && n > 0)
                {
                validateBlock(frame.slice(frame.position(), n), cbBlock);
                }
            frame.position(frame.position() + cbBody);
            }
        require(!frame.hasRemaining(), "unexpected trailing bytes");
        return cb;
        }

    // Verify independent LZ4 sequences without copying literals or expanding matches.
    private static void validateBlock(ByteBuffer block, int expected)
        {
        int produced = 0;
        while (block.hasRemaining())
            {
            int token = block.get() & 0xff;
            int literals = sequenceLength(block, token >>> 4);
            require(literals <= block.remaining() && literals <= expected - produced, "invalid literals");
            produced += literals;
            block.position(block.position() + literals);
            if (!block.hasRemaining())
                {
                require(produced == expected, "wrong decoded block length");
                return;
                }
            require(block.remaining() >= 2, "missing match offset");
            int distance = (block.get() & 0xff) | ((block.get() & 0xff) << 8);
            require(distance > 0 && distance <= produced, "invalid match offset");
            int match = 4 + sequenceLength(block, token & 15);
            // A compressed block must end with at least five literal bytes.
            require(match <= expected - produced - 5, "invalid match length");
            produced += match;
            }
        throw new IllegalArgumentException("Invalid compressed value: missing final literals");
        }

    private static int sequenceLength(ByteBuffer block, int length)
        {
        if (length == 15)
            {
            int extra;
            do
                {
                require(block.hasRemaining(), "truncated length");
                extra = block.get() & 0xff;
                length += extra;
                require(length <= BLOCK, "oversized sequence");
                }
            while (extra == 255);
            }
        return length;
        }

    // ----- implementation ------------------------------------------------

    /** Exact agreement includes the write thresholds and the maximum reader size. */
    public String journalProfile()
        {
        if (f_cbMaximum != MAX_DECODED_SIZE)
            {
            throw new IllegalArgumentException("Journal readers must support a decoded size of " + MAX_DECODED_SIZE);
            }
        return f_fEnabled
                ? "lz4-v1/" + f_cbMaximum + "/" + f_cbMinimum + "/" + f_cbSaving + "/" + f_cBasisPoints : null;
        }

    /** Storage leaves receive a decision owned by their partitioned service. */
    public interface JournalTarget
        {
        ValueCompression getCompressionPolicy();
        void setJournalWriteGate(java.util.function.BooleanSupplier gate);
        default boolean isCompressionActive()
            {
            ValueCompression policy = getCompressionPolicy();
            return policy != null && policy.isEnabled();
            }
        }

    public boolean isEnabled()
        {
        return f_fEnabled;
        }

    public CompressionStatistics getStatistics()
        {
        return f_statistics;
        }

    /** A closed journal gate preserves the raw value without attempting a codec. */
    public StoredValue defer(Binary value)
        {
        f_statistics.increment(CompressionStatistics.Counter.CompressionDeferredCount);
        return StoredValue.raw(value);
        }

    int maximumDecodedSize()
        {
        return f_cbMaximum;
        }

    void checkReadable(StoredValue value)
        {
        require(value.f_cbDecoded <= f_cbMaximum, "snapshot exceeds decoded length limit");
        }

    private static Binary replacePayload(Binary bin, Binary binPayload)
        {
        return ExternalizableHelper.isDecorated(bin)
                ? ExternalizableHelper.decorate((ReadBuffer) bin, ExternalizableHelper.DECO_VALUE, binPayload).toBinary()
                : binPayload;
        }

    private static Binary encode(ReadBuffer buf)
        {
        int cb = buf.length();
        if (cb <= HEADER + Integer.BYTES)
            {
            return null;
            }

        ByteBuffer           src    = buf.toByteBuffer().slice();
        ByteBuffer           block  = ByteBuffer.allocate(Lz4.COMPRESSOR.maxCompressedLength(Math.min(cb, BLOCK)));
        ByteArrayWriteBuffer result = null;
        int                  of     = HEADER;

        for (int i = 0; i < cb; i += BLOCK)
            {
            int     cbBlock = Math.min(cb - i, BLOCK);
            int     cbOut   = Lz4.COMPRESSOR.compress(src, i, cbBlock, block, 0, block.capacity());
            boolean fRaw    = cbOut >= cbBlock;
            int     cbBody  = fRaw ? cbBlock : cbOut;
            if (of + Integer.BYTES + cbBody >= cb)
                {
                return null;
                }
            if (result == null)
                {
                // an unprofitable first block needs no output buffer; a single block needs no spare capacity
                result = new ByteArrayWriteBuffer(cb <= BLOCK ? of + Integer.BYTES + cbBody : BLOCK, cb);
                }
            if (fRaw)
                {
                result.write(of + Integer.BYTES, buf, i, cbBlock);
                }
            else
                {
                result.write(of + Integer.BYTES, block.array(), 0, cbBody);
                }
            ByteBuffer.wrap(result.getRawByteArray()).putInt(of, fRaw ? -cbBlock : cbBody);
            of += Integer.BYTES + cbBody;
            }

        ByteBuffer frame = ByteBuffer.wrap(result.getRawByteArray(), 0, of);
        frame.putInt(FORMAT).putInt(cb).putInt(of - HEADER);
        frame.putInt(checksum(frame));
        // a binary slice must not keep a large compression buffer alive
        return new Binary(frame.array(), 0, of);
        }

    private static Binary decode(Binary bin, int cb)
        {
        return decode(bin, cb, null);
        }

    private static Binary decode(Binary bin, int cb, CompressionStatistics statistics)
        {
        // decode each complete block straight into the final decorated allocation
        ReadBuffer payload = new BlockReadBuffer(bin, cb, statistics);
        ReadBuffer result  = ExternalizableHelper.isDecorated(bin)
                ? ExternalizableHelper.decorate((ReadBuffer) bin, ExternalizableHelper.DECO_VALUE, payload)
                : payload;
        return result.toBinary();
        }

    private static int checksum(ByteBuffer frame)
        {
        CRC32C crc = new CRC32C();
        crc.update(frame.slice(0, HEADER - Integer.BYTES));
        crc.update(frame.slice(HEADER, frame.limit() - HEADER));
        return (int) crc.getValue();
        }

    /** ReadBuffer can expose bytes to the checksum without copying a read-only heap buffer. */
    private static int checksum(ReadBuffer frame)
        {
        CRC32C crc = new CRC32C();
        try
            {
            OutputStream out = new java.util.zip.CheckedOutputStream(OutputStream.nullOutputStream(), crc);
            frame.writeTo(out, 0, HEADER - Integer.BYTES);
            frame.writeTo(out, HEADER, frame.length() - HEADER);
            }
        catch (IOException e)
            {
            throw new IllegalStateException("Cannot checksum compressed value", e);
            }
        return (int) crc.getValue();
        }

    private static void require(boolean fValid, String sReason)
        {
        if (!fValid)
            {
            throw new IllegalArgumentException("Invalid compressed value: " + sReason);
            }
        }

    // ----- inner class: StreamingBuffer ----------------------------------

    /**
     * Append-oriented serializer output. Any random access, exposed mutable
     * buffer or limit crossing switches permanently to ordinary output, using
     * the bytes already written. Never rerun application serialization.
     */
    private static final class StreamingBuffer extends AbstractWriteBuffer
        {
        StreamingBuffer(ValueCompression policy)
            {
            f_policy = policy;
            }

        public int length()
            {
            return m_raw == null ? m_size : m_raw.length();
            }

        public int getCapacity()
            {
            return m_raw == null ? Math.max(BLOCK, m_size) : m_raw.getCapacity();
            }

        public int getMaximumCapacity()
            {
            return Integer.MAX_VALUE;
            }

        public void write(int offset, byte value)
            {
            if (m_raw != null || offset != m_size || m_size == f_policy.f_cbMaximum)
                {
                raw().write(offset, value);
                return;
                }
            stage(m_pending + 1)[m_pending++] = value;
            ++m_size;
            if (m_pending == BLOCK)
                {
                flushBlock();
                }
            }

        public void write(int offset, byte[] bytes, int from, int count)
            {
            Objects.checkFromIndexSize(from, count, bytes.length);
            if (offset < 0 || count > Integer.MAX_VALUE - offset)
                {
                throw new IndexOutOfBoundsException();
                }
            if (m_raw != null || offset != m_size || count > f_policy.f_cbMaximum - m_size)
                {
                raw().write(offset, bytes, from, count);
                return;
                }
            while (count > 0)
                {
                int n = Math.min(count, BLOCK - m_pending);
                System.arraycopy(bytes, from, stage(m_pending + n), m_pending, n);
                m_pending += n;
                m_size += n;
                from += n;
                count -= n;
                if (m_pending == BLOCK)
                    {
                    flushBlock();
                    }
                }
            }

        public void write(int offset, ReadBuffer source, int from, int count)
            {
            Objects.checkFromIndexSize(from, count, source.length());
            if (offset < 0 || count > Integer.MAX_VALUE - offset)
                {
                throw new IndexOutOfBoundsException();
                }
            if (m_raw != null || offset != m_size || count > f_policy.f_cbMaximum - m_size)
                {
                raw().write(offset, source, from, count);
                return;
                }
            while (count > 0)
                {
                int n = Math.min(count, BLOCK - m_pending);
                source.copyBytes(from, from + n, stage(m_pending + n), m_pending);
                m_pending += n;
                m_size += n;
                from += n;
                count -= n;
                if (m_pending == BLOCK)
                    {
                    flushBlock();
                    }
                }
            }

        public void retain(int offset, int count)
            {
            raw().retain(offset, count);
            }

        public ReadBuffer getUnsafeReadBuffer()
            {
            return raw().getUnsafeReadBuffer();
            }

        public Binary toBinary()
            {
            return raw().toBinary();
            }

        public BufferOutput getBufferOutput(int offset)
            {
            return new AbstractBufferOutput(offset)
                {
                public ByteBuffer getByteBuffer(int count)
                    {
                    ByteBuffer result = raw().getBufferOutput(getOffset()).getByteBuffer(count);
                    setOffset(getOffset() + count);
                    return result;
                    }
                };
            }

        private byte[] stage(int needed)
            {
            if (m_stage == null || m_stage.length < needed)
                {
                int size = Math.min(BLOCK, Math.max(256, Integer.highestOneBit(needed - 1) << 1));
                m_stage = m_stage == null ? new byte[size] : java.util.Arrays.copyOf(m_stage, size);
                }
            return m_stage;
            }

        private void flushBlock()
            {
            if (m_pending == 0)
                {
                return;
                }
            if (m_frame == null)
                {
                m_frame = new ByteArrayWriteBuffer(Math.min(m_size, BLOCK));
                m_frame.write(HEADER - 1, (byte) 0);
                }
            int bound = Lz4.COMPRESSOR.maxCompressedLength(m_pending);
            if (m_encoded == null || m_encoded.length < bound)
                {
                m_encoded = new byte[bound];
                }
            int size = Lz4.COMPRESSOR.compress(m_stage, 0, m_pending, m_encoded, 0, m_encoded.length);
            WriteBuffer.BufferOutput out = m_frame.getAppendingBufferOutput();
            try
                {
                out.writeInt(size < m_pending ? size : -m_pending);
                out.write(size < m_pending ? m_encoded : m_stage, 0, Math.min(size, m_pending));
                }
            catch (IOException e)
                {
                throw new IllegalStateException(e);
                }
            m_pending = 0;
            }

        private Binary frame()
            {
            flushBlock();
            ByteBuffer bytes = ByteBuffer.wrap(m_frame.getRawByteArray(), 0, m_frame.length());
            bytes.putInt(FORMAT).putInt(m_size).putInt(bytes.limit() - HEADER);
            bytes.putInt(checksum(bytes));
            return new Binary(bytes.array(), 0, bytes.limit());
            }

        private BinaryWriteBuffer raw()
            {
            if (m_raw == null)
                {
                BinaryWriteBuffer raw = new BinaryWriteBuffer(Math.max(64, m_size));
                if (m_frame == null)
                    {
                    if (m_pending != 0)
                        {
                        raw.write(0, m_stage, 0, m_pending);
                        }
                    }
                else
                    {
                    raw.write(0, decode(frame(), m_size));
                    }
                m_raw = raw;
                m_frame = null;
                m_stage = null;
                m_encoded = null;
                }
            return m_raw;
            }

        StoredValue finish()
            {
            if (m_raw != null)
                {
                return f_policy.store(m_raw.toBinary());
                }
            if (m_size < f_policy.f_cbMinimum || m_size <= HEADER + Integer.BYTES)
                {
                f_policy.f_statistics.increment(CompressionStatistics.Counter.CompressionSkippedCount);
                return StoredValue.raw(raw().toBinary());
                }
            Binary binary = frame();
            int saving = Math.max(f_policy.f_cbSaving,
                    (int) (((long) m_size * f_policy.f_cBasisPoints + 9_999) / 10_000));
            if (m_size - binary.length() < saving)
                {
                f_policy.f_statistics.compressed(m_size, m_size, false);
                return StoredValue.raw(decode(binary, m_size));
                }
            f_policy.f_statistics.compressed(m_size, binary.length(), true);
            StoredValue stored = new StoredValue(binary, m_size, f_policy.f_statistics);
            stored.m_fReadValidated = true;
            return stored;
            }

        private final ValueCompression f_policy;
        private byte[] m_stage;
        private byte[] m_encoded;
        private ByteArrayWriteBuffer m_frame;
        private BinaryWriteBuffer m_raw;
        private int m_size;
        private int m_pending;
        }

    // ----- inner class: StoredValue --------------------------------------

    /**
     * An immutable snapshot of one version. Raw entries retain just their
     * Binary on the heap. A compressed entry retains only the frame and its
     * validated decoded length, never the source or a cached decoded copy.
     */
    public static final class StoredValue
        {
        private StoredValue(Binary bin, int cbDecoded)
            {
            this(bin, cbDecoded, null);
            }

        private StoredValue(Binary bin, int cbDecoded, CompressionStatistics statistics)
            {
            f_bin        = bin;
            f_cbDecoded  = cbDecoded;
            f_statistics = statistics;
            }

        /** Associate local observations without retaining a cache or changing bytes. */
        public StoredValue withStatistics(CompressionStatistics statistics)
            {
            if (!isCompressed() || f_statistics == statistics) return this;
            StoredValue copy = new StoredValue(f_bin, f_cbDecoded, statistics);
            copy.m_fReadValidated = m_fReadValidated;
            return copy;
            }

        /**
         * Return a raw snapshot without inspecting its contents.
         */
        public static StoredValue raw(Binary bin)
            {
            return new StoredValue(Objects.requireNonNull(bin), 0);
            }

        public boolean isCompressed()
            {
            return f_cbDecoded != 0;
            }

        public Binary binary()
            {
            return f_bin;
            }

        /** Change only service metadata, preserving the validated payload. */
        public StoredValue withExpiry(long lExpiry)
            {
            return new StoredValue(ExternalizableHelper.encodeExpiry(f_bin, lExpiry).toBinary(), f_cbDecoded, f_statistics);
            }

        /** Remove one service decoration without changing the validated payload. */
        public StoredValue withoutDecoration(int nId)
            {
            Binary bin = ExternalizableHelper.undecorate(f_bin, nId);
            return bin == f_bin ? this : new StoredValue(bin, f_cbDecoded, f_statistics);
            }

        public StoredValue withPendingBackup()
            {
            return new StoredValue(ExternalizableHelper.decorate(f_bin, ExternalizableHelper.DECO_BACKUP, Binary.TRUE),
                    f_cbDecoded, f_statistics);
            }

        public StoredValue withoutTransferMetadata(boolean fScheduled)
            {
            Binary bin = fScheduled ? ExternalizableHelper.undecorate(f_bin, ExternalizableHelper.DECO_BACKUP) : f_bin;
            bin = ExternalizableHelper.undecorate(bin, ExternalizableHelper.DECO_EXPIRY);
            return bin == f_bin ? this : new StoredValue(bin, f_cbDecoded, f_statistics);
            }

        public Binary logical()
            {
            if (!isCompressed()) return f_bin;
            if (f_statistics != null) f_statistics.increment(CompressionStatistics.Counter.DecompressionCount);
            return decode(f_bin, f_cbDecoded, f_statistics);
            }

        /**
         * Return an immutable logical view. Slices retain the frame, never a
         * borrowed decoded page; materializing APIs still return stable copies.
         */
        public ReadBuffer readBuffer()
            {
            if (!isCompressed())
                {
                return f_bin;
                }
            if (!m_fReadValidated)
                {
                // the immutable snapshot may safely reuse this result, never decoded bytes
                try
                    {
                    ENABLED.validateFrame(f_bin, true);
                    m_fReadValidated = true;
                    }
                catch (IllegalArgumentException failure)
                    {
                    if (f_statistics != null) f_statistics.increment(CompressionStatistics.Counter.CompressionValidationFailureCount);
                    throw failure;
                    }
                }
            ReadBuffer payload = new BlockReadBuffer(f_bin, f_cbDecoded, f_statistics);
            return ExternalizableHelper.isDecorated(f_bin)
                    ? ExternalizableHelper.decorate((ReadBuffer) f_bin, ExternalizableHelper.DECO_VALUE, payload)
                    : payload;
            }

        private final Binary f_bin;
        private final int    f_cbDecoded;
        private final CompressionStatistics f_statistics;
        private volatile boolean m_fReadValidated;
        }

    // ----- inner class: EventValue ---------------------------------------

    /**
     * An event owns its immutable version, but may outlive every consumer of
     * the logical binary. Keep the projection local to the event and its relays.
     * Never attach a listener's cache to a resident entry.
     */
    public static final class EventValue
        {
        public EventValue(StoredValue stored)
            {
            this(stored, null);
            }

        EventValue(StoredValue stored, Binary original)
            {
            f_stored = Objects.requireNonNull(stored);
            if (original != null)
                {
                m_ref = new WeakReference<>(original);
                }
            }

        public StoredValue stored()
            {
            return f_stored;
            }

        /** Share a live projection, or reconstruct it from this exact version. */
        public synchronized Binary logical()
            {
            Binary value = m_ref == null ? null : m_ref.get();
            if (value == null)
                {
                value = f_stored.logical();
                m_ref = new WeakReference<>(value);
                }
            return value;
            }

        private final StoredValue f_stored;
        private WeakReference<Binary> m_ref;
        }

    /** Fail before admitting a store that requires an unavailable optional codec. */
    public static void requireDecoder()
        {
        try
            {
            Objects.requireNonNull(Lz4.DECOMPRESSOR);
            }
        catch (LinkageError e)
            {
            throw new IllegalStateException("LZ4 is required to read compressed cache values", e);
            }
        }

    // ----- inner class: Lz4 ----------------------------------------------

    /** Load the optional codec only when a cache actually uses it. */
    private static final class Lz4
        {
        static void decodeBlock(ByteBuffer frame, int n, ByteBuffer dst, int of, int cbBlock)
            {
            try
                {
                int cbOut = DECOMPRESSOR.decompress(frame, frame.position(), n, dst, of, cbBlock);
                require(cbOut == cbBlock, "wrong decoded block length");
                }
            catch (LZ4Exception e)
                {
                throw new IllegalArgumentException("Invalid compressed value block", e);
                }
            }

        static final LZ4Compressor      COMPRESSOR   = LZ4Factory.safeInstance().fastCompressor();
        static final LZ4SafeDecompressor DECOMPRESSOR = LZ4Factory.safeInstance().safeDecompressor();
        }

    /** An immutable, seekable logical payload with bounded per-thread scratch. */
    private static final class BlockReadBuffer extends AbstractReadBuffer
        {
        BlockReadBuffer(Binary binary, int length, CompressionStatistics statistics)
            {
            f_frame  = new Frame(binary, length, statistics);
            f_offset = 0;
            f_length = f_frame.length;
            }

        private BlockReadBuffer(Frame frame, int offset, int length)
            {
            f_frame  = frame;
            f_offset = offset;
            f_length = length;
            }

        public int length()
            {
            return f_length;
            }

        public byte byteAt(int offset)
            {
            int at = f_offset + Objects.checkIndex(offset, f_length);
            return f_frame.page(at / BLOCK)[at % BLOCK];
            }

        public void copyBytes(int begin, int end, byte[] target, int offset)
            {
            Objects.checkFromToIndex(begin, end, f_length);
            Objects.checkFromIndexSize(offset, end - begin, target.length);
            while (begin < end)
                {
                int at   = f_offset + begin;
                int page = at / BLOCK;
                int skip = at % BLOCK;
                int size = f_frame.size(page);
                int n    = Math.min(end - begin, size - skip);
                if (n == size && !f_frame.cached(page))
                    {
                    f_frame.decode(page, target, offset);
                    }
                else
                    {
                    System.arraycopy(f_frame.page(page), skip, target, offset, n);
                    }
                begin  += n;
                offset += n;
                }
            }

        protected ReadBuffer instantiateReadBuffer(int offset, int length)
            {
            return new BlockReadBuffer(f_frame, f_offset + offset, length);
            }

        protected BufferInput instantiateBufferInput()
            {
            return new AbstractBufferInput();
            }

        public ByteBuffer toByteBuffer()
            {
            return toByteBuffer(0, f_length);
            }

        public ByteBuffer toByteBuffer(int offset, int length)
            {
            return ByteBuffer.wrap(toByteArray(offset, length)).asReadOnlyBuffer();
            }

        public void writeTo(ByteBuffer target)
            {
            writeTo(target, 0, f_length);
            }

        public void writeTo(ByteBuffer target, int offset, int length)
            {
            target.put(toByteBuffer(offset, length));
            }

        public void writeTo(DataOutput target) throws IOException
            {
            writeTo(target, 0, f_length);
            }

        public void writeTo(DataOutput target, int offset, int length) throws IOException
            {
            target.write(toByteArray(offset, length));
            }

        public void writeTo(OutputStream target) throws IOException
            {
            writeTo(target, 0, f_length);
            }

        public void writeTo(OutputStream target, int offset, int length) throws IOException
            {
            target.write(toByteArray(offset, length));
            }

        private static final class Frame
            {
            Frame(Binary binary, int decodedLength, CompressionStatistics statistics)
                {
                f_statistics = statistics;
                // the owning immutable StoredValue has validated all blocks
                length  = decodedLength;
                source  = ExternalizableHelper.getUndecorated((ReadBuffer) binary)
                        .toByteBuffer().slice().asReadOnlyBuffer();
                offsets = new int[(length + BLOCK - 1) / BLOCK];
                int at = HEADER;
                for (int i = 0; i < offsets.length; i++)
                    {
                    offsets[i] = at;
                    at += Integer.BYTES + Math.abs(source.getInt(at));
                    }
                }

            int size(int page)
                {
                return Math.min(BLOCK, length - page * BLOCK);
                }

            boolean cached(int page)
                {
                Scratch scratch = SCRATCH.get();
                return scratch.owner.get() == this && scratch.page == page;
                }

            byte[] page(int page)
                {
                Scratch scratch = SCRATCH.get();
                if (scratch.owner.get() != this || scratch.page != page)
                    {
                    // invalidate before decoding, including a failing or reentrant read
                    scratch.page = -1;
                    decode(page, scratch.bytes, 0);
                    scratch.owner = reference;
                    scratch.page  = page;
                    }
                return scratch.bytes;
                }

            void decode(int page, byte[] target, int offset)
                {
                if (f_statistics != null) f_statistics.increment(CompressionStatistics.Counter.DecompressionBlockCount);
                try
                    {
                    decodeReadBlock(source, offsets[page], size(page), target, offset);
                    }
                catch (RuntimeException failure)
                    {
                    if (f_statistics != null) f_statistics.increment(CompressionStatistics.Counter.DecompressionFailureCount);
                    throw failure;
                    }
                }

            final CompressionStatistics f_statistics;
            final int length;
            final ByteBuffer source;
            final int[] offsets;
            final WeakReference<Frame> reference = new WeakReference<>(this);
            }

        private static final class Scratch
            {
            final byte[] bytes = new byte[BLOCK];
            WeakReference<Frame> owner = new WeakReference<>(null);
            int page = -1;
            }

        private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
        private final Frame f_frame;
        private final int f_offset;
        private final int f_length;
        }

    /** Decode one independent block directly into a caller-owned destination. */
    private static void decodeReadBlock(ByteBuffer frame, int offset, int length, byte[] target, int at)
        {
        int stored = frame.getInt(offset);
        if (stored < 0)
            {
            frame.get(offset + Integer.BYTES, target, at, length);
            }
        else
            {
            ByteBuffer source = frame.duplicate();
            source.position(offset + Integer.BYTES);
            Lz4.decodeBlock(source, stored, ByteBuffer.wrap(target), at, length);
            }
        }

    // ----- constants and data members ------------------------------------

    public static final int MAX_DECODED_SIZE = 64 * 1024 * 1024;

    public static final ValueCompression DISABLED =
            new ValueCompression(false, 1024, 64, 1250, MAX_DECODED_SIZE);

    public static final ValueCompression ENABLED =
            new ValueCompression(true, 1024, 64, 1250, MAX_DECODED_SIZE);

    // magic, format version, LZ4 id, independent block flag
    private static final int FORMAT = 0xF1010101;
    private static final int HEADER = 16;
    private static final int BLOCK  = 64 * 1024;

    private final CompressionStatistics f_statistics = new CompressionStatistics();
    private final boolean f_fStreaming;
    private final boolean f_fEnabled;
    private final int     f_cbMinimum;
    private final int     f_cbSaving;
    private final int     f_cBasisPoints;
    private final int     f_cbMaximum;
    }
