/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package partition;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.IntFunction;

/**
 * Independent, bounded record of acknowledged writes to one cache.
 * Access is serialized by the process fixture's writer lock.
 *
 * @author Aleks Seovic  2026.12.30
 * @since 27.01
 */
final class MemberDrainLedger
    {
    MemberDrainLedger(int capacity)
        {
        if (capacity <= 0)
            {
            throw new IllegalArgumentException("capacity must be positive");
            }
        acknowledged = new int[capacity];
        attempted = new int[capacity];
        Arrays.fill(acknowledged, -1);
        Arrays.fill(attempted, -1);
        }

    void attempt(int sequence)
        {
        attempted[sequence % attempted.length] = sequence;
        }

    void acknowledge(int sequence)
        {
        int slot = sequence % acknowledged.length;
        if (attempted[slot] != sequence)
            {
            throw new IllegalStateException("write was not attempted");
            }
        if (acknowledged[slot] < 0)
            {
            size++;
            }
        acknowledged[slot] = sequence;
        }

    boolean matches(int slot, String actual, IntFunction<String> value)
        {
        int confirmed = acknowledged[slot];
        if (confirmed < 0)
            {
            return true;
            }
        // a failed put may have applied before its response was lost
        return Objects.equals(value.apply(confirmed), actual)
                || (attempted[slot] != confirmed && Objects.equals(value.apply(attempted[slot]), actual));
        }

    int size()
        {
        return size;
        }

    private final int[] acknowledged;
    private final int[] attempted;
    private int size;
    }
