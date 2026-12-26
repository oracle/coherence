/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package grpc.client.interop.recovery;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic test gates that an external client adapter can drive.
 *
 * @author Aleks Seovic  2026.12.26
 * @since 27.01
 */
public final class InteropBarriers
    {
    public enum Point
        {
        MISS_BEFORE_READ,
        MISS_AFTER_READ,
        SUBSCRIPTION_BEFORE_ACK,
        SNAPSHOT_BEFORE_PUBLISH,
        REPAIR_BEFORE_APPLY
        }

    private final Map<Point, Gate> m_gates = new EnumMap<>(Point.class);
    private final AtomicReference<String> m_lastState = new AtomicReference<>("created");

    public InteropBarriers()
        {
        for (Point point : Point.values())
            {
            m_gates.put(point, new Gate());
            }
        }

    /** Pause the next arrival only. Each arm has its own pair of latches. */
    public void arm(Point point)
        {
        m_gates.get(point).arm(point);
        m_lastState.set("armed " + point);
        }

    public void pause(Point point, String state, Duration timeout) throws InterruptedException
        {
        m_lastState.set(state);
        m_gates.get(point).pause(point, timeout, m_lastState);
        }

    public void awaitReached(Point point, Duration timeout) throws InterruptedException
        {
        m_gates.get(point).awaitReached(point, timeout, m_lastState);
        }

    public void release(Point point)
        {
        m_gates.get(point).release(point);
        m_lastState.set("released " + point);
        }

    public String lastObservedState()
        {
        return m_lastState.get();
        }

    private static final class Gate
        {
        private Pass m_pass;

        synchronized void arm(Point point)
            {
            if (m_pass != null && !m_pass.released)
                {
                throw new IllegalStateException("Gate already armed: " + point);
                }
            m_pass = new Pass();
            }

        void pause(Point point, Duration timeout, AtomicReference<String> lastState) throws InterruptedException
            {
            Pass pass;
            synchronized (this)
                {
                pass = m_pass;
                if (pass == null || pass.released || pass.reached.getCount() == 0)
                    {
                    return;
                    }
                pass.reached.countDown();
                }
            if (!pass.release.await(timeout.toNanos(), TimeUnit.NANOSECONDS))
                {
                throw new AssertionError("Timed out at " + point + "; last observed state: " + lastState.get());
                }
            }

        void awaitReached(Point point, Duration timeout, AtomicReference<String> lastState) throws InterruptedException
            {
            Pass pass;
            synchronized (this)
                {
                pass = m_pass;
                }
            if (pass == null)
                {
                throw new IllegalStateException("Gate is not armed: " + point);
                }
            if (!pass.reached.await(timeout.toNanos(), TimeUnit.NANOSECONDS))
                {
                throw new AssertionError("Timed out waiting for " + point + "; last observed state: " + lastState.get());
                }
            }

        synchronized void release(Point point)
            {
            Pass pass = m_pass;
            if (pass == null)
                {
                throw new IllegalStateException("Gate is not armed: " + point);
                }
            pass.released = true;
            pass.release.countDown();
            }
        }

    private static final class Pass
        {
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private boolean released;
        }
    }
