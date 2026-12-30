/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.util.Binary;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Opt-in, primary-local materializations. A slot is never reused.
 * Readers do not wait for realization and writers never call application code.
 *
 * @author Aleks Seovic  2026.12.24
 * @since 27.01
 */
public final class Materializations
        implements MaterializationObserver
    {
    /** One set per enabled storage, shared by all its partition lifetimes. */
    public static final class Statistics
        {
        public final LongAdder hits = new LongAdder();
        public final LongAdder misses = new LongAdder();
        public final LongAdder bypasses = new LongAdder();
        public final LongAdder admissions = new LongAdder();
        public final LongAdder invalidations = new LongAdder();
        public final LongAdder cancelledFills = new LongAdder();
        public final LongAdder copies = new LongAdder();
        public final LongAdder copyFailures = new LongAdder();
        public final LongAdder privateConversions = new LongAdder();

        public void reset()
            {
            hits.reset();
            misses.reset();
            bypasses.reset();
            admissions.reset();
            invalidations.reset();
            cancelledFills.reset();
            copies.reset();
            copyFailures.reset();
            privateConversions.reset();
            }
        }

    /** Bounded, coalescing key-only signals. Never run a callback on a writer. */
    public static final class Refresh
        {
        public synchronized void changed(Binary key)
            {
            if (!m_closed)
                {
                if (f_keys.size() < 1024)
                    {
                    f_keys.add(key);
                    }
                else
                    {
                    m_scan = true;
                    }
                notifyAll();
                }
            }

        public synchronized Binary poll()
            {
            return f_keys.isEmpty() ? null : f_keys.removeFirst();
            }

        public synchronized void rescan()
            {
            if (!m_closed)
                {
                m_scan = true;
                notifyAll();
                }
            }

        /** Check ownership without discarding completed partition scans. */
        public synchronized void reconcile()
            {
            if (!m_closed)
                {
                m_reconcile = true;
                notifyAll();
                }
            }

        public synchronized boolean beginReconcile()
            {
            boolean pending = m_reconcile;
            m_reconcile = false;
            return pending;
            }

        public synchronized boolean beginScan()
            {
            boolean scan = m_scan;
            m_scan = false;
            return scan;
            }

        public synchronized boolean idle()
            {
            return !m_scan && !m_reconcile && f_keys.isEmpty();
            }

        public synchronized void clear()
            {
            m_reconcile = false;
            m_scan = false;
            f_keys.clear();
            }

        public synchronized void close()
            {
            m_closed = true;
            clear();
            notifyAll();
            }

        private final java.util.LinkedHashSet<Binary> f_keys = new java.util.LinkedHashSet<>();
        private boolean m_scan = true;
        private boolean m_reconcile;
        private boolean m_closed;
        }

    public Materializations()
        {
        this(null, null);
        }

    public Materializations(Budget budget, Refresh refresh)
        {
        this(budget, refresh, new Statistics());
        }

    public Materializations(Budget budget, Refresh refresh, Statistics stats)
        {
        m_budget  = budget;
        m_refresh = refresh;
        f_stats   = stats;
        }

    public Statistics statistics()
        {
        return f_stats;
        }

    /** Only the single eager worker reads or writes this lifetime-local flag. */
    private boolean m_scanned;

    public boolean scanned()
        {
        return m_scanned;
        }

    public void markScanned()
        {
        m_scanned = true;
        }

    public int size()
        {
        var slots = m_slots;
        return slots == null ? 0 : Math.max(0, slots.size() - f_pending.get());
        }

    /**
     * Acquire a proven candidate or a private fill reservation, before reading
     * bytes. Null means bypass; no caller ever joins someone else's fill.
     */
    public Slot acquire(Binary key)
        {
        Slot slot = reserve(key, false);
        if (slot instanceof Resident resident)
            {
            resident.touch();
            }
        return slot;
        }

    /**
     * Scans reuse values without giving them a CLOCK second chance. Check
     * capacity only on a miss, and publish reservations speculatively: the
     * budget can fill or shrink before conversion completes.
     */
    public Slot acquireForScan(Binary key)
        {
        var slots = m_slots;
        if (slots == null)
            {
            return null;
            }
        Slot slot = slots.get(key);
        if (slot != null)
            {
            return slot.value == null || slots != m_slots ? null : slot;
            }
        Budget budget = m_budget;
        return budget != null && budget.m_full ? null : reserveMissing(key, slots, false);
        }

    /**
     * The single eager worker may supersede a pending read, but must
     * fetch fresh bytes under its own marker. The reader may never ask
     * for the object (for example, a binary-only processor). Do not
     * wait for it or promote entries encountered by a scan.
     */
    public Slot reserveForWarmup(Binary key)
        {
        Budget budget = m_budget;
        if (budget == null)
            {
            return reserve(key, true);
            }
        // Do not supersede a pending reader between victim selection
        // and conditional publication.
        synchronized (budget)
            {
            return reserve(key, true);
            }
        }

    private Slot reserve(Binary key, boolean warming)
        {
        var slots = m_slots;
        if (slots == null)
            {
            return null;
            }
        Slot slot = slots.get(key);
        if (slot == null)
            {
            return reserveMissing(key, slots, warming);
            }
        return existing(key, slots, slot, warming);
        }

    private Slot reserveMissing(Binary key, ConcurrentHashMap<Binary, Slot> slots, boolean warming)
        {
        if (warming || f_pending.get() < 1024)
            {
            // Leave room for one eager fill even when all reader slots are occupied.
            if (f_pending.incrementAndGet() > 1024 && !warming)
                {
                f_pending.decrementAndGet();
                return null;
                }
            Slot reservation = new Slot(null);
            Slot slot = slots.putIfAbsent(key, reservation);
            if (slot == null)
                {
                if (slots != m_slots)
                    {
                    // Detached tables are unreachable once in-flight operations finish.
                    f_pending.decrementAndGet();
                    return null;
                    }
                return reservation;
                }
            f_pending.decrementAndGet();
            return existing(key, slots, slot, warming);
            }
        return null;
        }

    private Slot existing(Binary key, ConcurrentHashMap<Binary, Slot> slots, Slot slot, boolean warming)
        {
        if (warming && slot.value == null)
            {
            Slot replacement = new Slot(null);
            if (slots.replace(key, slot, replacement))
                {
                return slots == m_slots ? replacement : null;
                }
            // A cancelled reader can leave a hole. A writer will also
            // signal the key; coalescing makes a redundant signal cheap.
            Refresh refresh = m_refresh;
            if (refresh != null && !slots.containsKey(key))
                {
                refresh.changed(key);
                }
            return null;
            }
        if (slot.value == null || slots != m_slots)
            {
            return null;
            }
        return slot;
        }

    /** Look up a ready slot without reserving a fill or marking a reference. */
    public Slot peek(Binary key)
        {
        var slots = m_slots;
        Slot slot = slots == null ? null : slots.get(key);
        return slot == null || slot.value == null || slots != m_slots ? null : slot;
        }

    /** Demand lookup without installing a pending marker. */
    public Slot ready(Binary key)
        {
        Slot slot = peek(key);
        if (slot instanceof Resident resident)
            {
            resident.touch();
            }
        return slot;
        }

    /** Capture before a synchronized read whose consumer may never run. */
    public long stamp()
        {
        return f_changes.get();
        }

    /**
     * A write before reservation changes the stamp; a later one removes
     * the reservation. Unrelated writes can only suppress an optional fill.
     * The stamp never certifies a hit or replaces a slot identity check.
     */
    public Slot reserveUnchanged(Binary key, long stamp)
        {
        return reserveUnchanged(key, stamp, false);
        }

    public Slot reserveUnchanged(Binary key, long stamp, boolean scan)
        {
        Slot slot = scan ? acquireForScan(key) : acquire(key);
        if (slot != null && slot.value == null && stamp == stamp())
            {
            return slot;
            }
        cancel(key, slot);
        return null;
        }

    public boolean current(Binary key, Slot slot)
        {
        var slots = m_slots;
        return slots != null && slot != null && slots.get(key) == slot && slots == m_slots;
        }

    public boolean publish(Binary key, Slot slot, Object value)
        {
        return publish(key, slot, value, 0, false);
        }

    public boolean publish(Binary key, Slot slot, Object value, int length, boolean speculative)
        {
        if (publishCurrent(key, slot, value, length, speculative))
            {
            f_stats.admissions.increment();
            return true;
            }
        if (slot != null && slot.value == null && !current(key, slot))
            {
            f_stats.cancelledFills.increment();
            }
        return false;
        }

    private boolean publishCurrent(Binary key, Slot slot, Object value, int length, boolean speculative)
        {
        Budget budget = m_budget;
        var slots = m_slots;
        if (slots == null || slot == null || slot.value != null || value == null || value instanceof Binary)
            {
            return false;
            }
        if (budget != null)
            {
            return budget.admit(this, key, slot, value, length, speculative);
            }
        if (slots.replace(key, slot, new Slot(value)))
            {
            f_pending.decrementAndGet();
            return slots == m_slots;
            }
        return false;
        }

    public void cancel(Binary key, Slot slot)
        {
        if (slot == null || slot.value != null)
            {
            return;
            }
        Budget budget = m_budget;
        if (budget == null)
            {
            cancelPending(key, slot);
            }
        else
            {
            synchronized (budget)
                {
                cancelPending(key, slot);
                }
            }
        }

    private void cancelPending(Binary key, Slot slot)
        {
        var slots = m_slots;
        if (slots != null && slots.remove(key, slot))
            {
            f_pending.decrementAndGet();
            }
        }

    /**
     * Called before visibility while holding the authoritative write lock.
     * New misses must acquire the corresponding read lock before fetching.
     */
    public void invalidate(Binary key)
        {
        Budget budget = m_budget;
        if (budget == null)
            {
            discard(key, null);
            }
        else
            {
            synchronized (budget)
                {
                discard(key, budget);
                }
            }
        Refresh refresh = m_refresh;
        if (refresh != null)
            {
            refresh.changed(key);
            }
        }

    private void discard(Binary key, Budget budget)
        {
        var slots = m_slots;
        f_changes.incrementAndGet();
        Slot old = slots == null ? null : slots.remove(key);
        if (budget != null)
            {
            budget.unlink(old);
            }
        if (old != null && old.value != null)
            {
            f_stats.invalidations.increment();
            }
        else if (old != null)
            {
            f_pending.decrementAndGet();
            }
        }

    public void retire()
        {
        retire(true);
        }

    /** A failed attach (e.g. no extent yet) is not a reason to scan again. */
    public void retire(boolean reconcile)
        {
        // A map or extent may retain its retired observer. Drop the table,
        // not just its contents. This state can never be bound again.
        Budget budget = m_budget;
        if (budget == null)
            {
            m_slots = null;
            }
        else
            {
            synchronized (budget)
                {
                var slots = m_slots;
                m_slots = null;
                m_budget = null;
                if (slots != null)
                    {
                    slots.values().forEach(budget::unlink);
                    }
                }
            }
        Refresh refresh = m_refresh;
        m_refresh = null;
        if (reconcile && refresh != null)
            {
            // Only this extent lost its observer. Its replacement starts unscanned.
            refresh.reconcile();
            }
        }

    public boolean retired()
        {
        return m_slots == null;
        }

    public static class Slot
        {
        private Slot(Object value)
            {
            this.value = value;
            }

        public final Object value;
        }

    /** Logical units only. Calculators run outside policy and backing-map locks. */
    @FunctionalInterface
    public interface Weigher
        {
        long units(Binary key, int length, Object value);
        }

    public static final Weigher FIXED  = (key, length, value) -> 1L;
    public static final Weigher BINARY = (key, length, value) -> 64L + key.length() + length;

    /**
     * Optional member-local budget shared by all primary states of one cache.
     * Two CLOCK hands protect repeat hits from one-pass scans. Demand hits
     * set a bit on their own resident; only a sweep changes queue membership.
     * Each ready slot is linked exactly once; no history of evicted keys.
     * No backing-map operations or application callbacks under this monitor.
     */
    public static final class Budget
        {
        public Budget(long limit, Weigher weigher)
            {
            f_weigher = java.util.Objects.requireNonNull(weigher);
            resize(limit);
            }

        public synchronized void resize(long limit)
            {
            if (limit <= 0)
                {
                throw new IllegalArgumentException("High units must be positive");
                }
            m_limit = limit;
            demote();
            trim(limit, false);
            m_full = m_units == limit;
            }

        public synchronized void resetStatistics()
            {
            m_evictions = m_rejections = 0;
            }

        public synchronized long units() { return m_units; }
        public synchronized long limit() { return m_limit; }
        public synchronized int size() { return f_cold.size() + f_hot.size(); }
        public synchronized long evictions() { return m_evictions; }
        public synchronized long rejections() { return m_rejections; }
        public synchronized boolean full() { return m_units == m_limit; }

        private long hotLimit()
            {
            return m_limit - Math.max(1L, m_limit / 4);
            }

        private void demote()
            {
            while (m_hotUnits > hotLimit())
                {
                demote(next(f_hot));
                }
            }

        private void demote(Resident resident)
            {
            f_hot.removeFirst();
            resident.hot = false;
            m_hotUnits -= resident.units;
            f_cold.add(resident);
            }

        /**
         * A disjoint demand stream can keep evicting its own cold entries
         * without ever promoting one. Give the protected hand one step
         * on such a replacement, even if the protected share is within
         * its limit. An idle resident joins the cold tail for a later sweep.
         */
        private void ageProtected()
            {
            Resident head = f_hot.getFirst();
            if (head.referenced)
                {
                head.referenced = false;
                f_hot.addLast(head);
                }
            else
                {
                demote(head);
                }
            }

        /** Advance the protected hand at most once around the queue. */
        private Resident next(java.util.LinkedHashSet<Resident> queue)
            {
            int remaining = queue.size();
            Resident head = queue.getFirst();
            while (remaining-- > 0 && head.referenced)
                {
                head.referenced = false;
                queue.addLast(head);
                head = queue.getFirst();
                }
            return head;
            }

        private void trim(long target, boolean demand)
            {
            // Give each original cold resident at most one chance per sweep.
            // Concurrent hits must never keep an admission or shrink spinning.
            int remaining = f_cold.size();
            boolean promoted = false;
            while (m_units > target)
                {
                Resident victim;
                if (f_cold.isEmpty())
                    {
                    victim = next(f_hot);
                    }
                else
                    {
                    victim = f_cold.getFirst();
                    if (remaining > 0 && victim.referenced)
                        {
                        --remaining;
                        victim.referenced = false;
                        if (victim.units <= hotLimit())
                            {
                            f_cold.removeFirst();
                            victim.hot = true;
                            f_hot.add(victim);
                            m_hotUnits += victim.units;
                            demote();
                            promoted = true;
                            }
                        else
                            {
                            // An oversized resident cannot displace the entire protected set.
                            f_cold.addLast(victim);
                            }
                        continue;
                        }
                    }

                victim.owner.m_slots.remove(victim.key, victim);
                unlink(victim);
                ++m_evictions;
                if (demand && !promoted && !victim.hot && !f_hot.isEmpty())
                    {
                    ageProtected();
                    }
                promoted = false;
                }
            }

        private void unlink(Slot slot)
            {
            if (slot instanceof Resident resident && (resident.hot ? f_hot : f_cold).remove(resident))
                {
                resident.owner = null;
                m_units -= resident.units;
                m_full = false;
                if (resident.hot)
                    {
                    m_hotUnits -= resident.units;
                    }
                }
            }

        private boolean admit(Materializations owner, Binary key, Slot pending, Object value,
                              int length, boolean speculative)
            {
            long units;
            try
                {
                units = f_weigher.units(key, length, value);
                }
            catch (RuntimeException ignored)
                {
                units = 0;
                }
            synchronized (this)
                {
                if (!owner.current(key, pending))
                    {
                    return false;
                    }
                if (units <= 0 || units > m_limit || speculative && units > m_limit - m_units)
                    {
                    ++m_rejections;
                    return false;
                    }
                // Subtract before adding: even Long.MAX_VALUE is a valid limit.
                trim(m_limit - units, !speculative);
                Resident resident = new Resident(owner, key, value, units);
                if (!owner.m_slots.replace(key, pending, resident))
                    {
                    return false;
                    }
                owner.f_pending.decrementAndGet();
                m_units += units;
                f_cold.add(resident);
                m_full = m_units == m_limit;
                return true;
                }
            }

        private final Weigher f_weigher;
        private final java.util.LinkedHashSet<Resident> f_cold = new java.util.LinkedHashSet<>();
        private final java.util.LinkedHashSet<Resident> f_hot  = new java.util.LinkedHashSet<>();
        // Lock-free scan hint only. Admission always checks exact units under the monitor.
        private volatile boolean m_full;
        private long m_limit;
        private long m_units;
        private long m_hotUnits;
        private long m_evictions;
        private long m_rejections;
        }

    private static final class Resident extends Slot
        {
        Resident(Materializations owner, Binary key, Object value, long units)
            {
            super(value);
            this.owner = owner;
            this.key   = key;
            this.units = units;
            }

        private void touch()
            {
            // A racing sweep may miss a hint. A late reader can only mark
            // its own slot, never a replacement or a detached policy queue.
            if (!referenced)
                {
                referenced = true;
                }
            }

        private volatile boolean referenced;
        private Materializations owner;
        private final Binary key;
        private final long units;
        private boolean hot;
        }

    private final Statistics f_stats;
    private volatile Budget m_budget;
    private volatile Refresh m_refresh;
    private final java.util.concurrent.atomic.AtomicLong f_changes = new java.util.concurrent.atomic.AtomicLong();
    private final AtomicInteger f_pending = new AtomicInteger();
    private volatile ConcurrentHashMap<Binary, Slot> m_slots = new ConcurrentHashMap<>();
    }
