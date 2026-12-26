/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.conversion;

import java.util.concurrent.atomic.LongAdder;

/**
 * Process-local counters for application Account serialization hooks.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class CodecCounters
    {
    private static final LongAdder POF_READS  = new LongAdder();
    private static final LongAdder POF_WRITES = new LongAdder();
    private static final LongAdder JAVA_READS  = new LongAdder();
    private static final LongAdder JAVA_WRITES = new LongAdder();

    private CodecCounters()
        {
        }

    static void pofRead()
        {
        POF_READS.increment();
        }

    static void pofWrite()
        {
        POF_WRITES.increment();
        }

    static void javaRead()
        {
        JAVA_READS.increment();
        }

    static void javaWrite()
        {
        JAVA_WRITES.increment();
        }

    /** Reset only after setup has finished and all measured operations have settled. */
    public static void reset()
        {
        POF_READS.reset();
        POF_WRITES.reset();
        JAVA_READS.reset();
        JAVA_WRITES.reset();
        }

    public static Snapshot snapshot()
        {
        return new Snapshot(POF_READS.sum(), POF_WRITES.sum(), JAVA_READS.sum(), JAVA_WRITES.sum());
        }

    /** Immutable snapshot of application codec hooks. */
    public record Snapshot(long pofReads, long pofWrites, long javaReads, long javaWrites)
        {
        }
    }
