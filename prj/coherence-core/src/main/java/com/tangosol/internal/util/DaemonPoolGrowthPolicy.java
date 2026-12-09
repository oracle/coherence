/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.coherence.config.Config;

import java.util.Locale;

/**
 * A stateful policy that guards daemon-pool growth above the effective CPU
 * allocation.
 *
 * <p>The policy deliberately does not decide when a pool is busy enough to
 * grow. That remains the responsibility of the existing resize algorithm.
 * Instead, it limits a requested grow to the CPU knee and requires evidence
 * of blocking plus measurable marginal benefit before retaining workers above
 * that knee.</p>
 *
 * @author Aleks Seovic  2026.08.14
 * @since 26.07
 */
public class DaemonPoolGrowthPolicy
    {
    // ----- constructors -------------------------------------------------

    /**
     * Construct a policy using system-property configuration.
     */
    public DaemonPoolGrowthPolicy()
        {
        this(Config.getDouble("coherence.daemonpool.workload.cpu.threshold", 0.90d),
             Config.getInteger("coherence.daemonpool.workload.probe.samples", 5),
             Config.getDouble("coherence.daemonpool.workload.probe.improvement", 0.02d),
             Config.getLong("coherence.daemonpool.workload.probe.cooldown", 30000L),
             Config.getInteger("coherence.daemonpool.workload.baseline.samples", 5),
             Config.getDouble("coherence.daemonpool.workload.baseline.stability", 0.10d),
             Config.getDouble("coherence.daemonpool.workload.baseline.change", 0.20d),
             Config.getDouble("coherence.daemonpool.workload.probe.efficiency", 0.75d));
        }

    /**
     * Construct a policy with explicit settings.
     *
     * @param dflCpuThreshold       the active-wall CPU ratio above which work
     *                              is considered CPU-bound
     * @param cProbeSamples         the number of post-grow samples used to
     *                              evaluate marginal benefit
     * @param dflProbeImprovement   the minimum relative throughput gain needed
     *                              to retain a probe worker
     * @param cProbeCooldownMillis  the delay before retrying a rejected probe
     */
    DaemonPoolGrowthPolicy(double dflCpuThreshold, int cProbeSamples,
            double dflProbeImprovement, long cProbeCooldownMillis)
        {
        this(dflCpuThreshold, cProbeSamples, dflProbeImprovement,
                cProbeCooldownMillis, 3, 0.10d, 0.20d, 0.10d);
        }

    /**
     * Construct a policy with explicit probe and baseline settings.
     */
    DaemonPoolGrowthPolicy(double dflCpuThreshold, int cProbeSamples,
            double dflProbeImprovement, long cProbeCooldownMillis,
            int cBaselineSamples, double dflBaselineStability,
            double dflWorkloadChange, double dflProbeEfficiency)
        {
        f_dflCpuThreshold      = Math.max(0.0d, Math.min(1.0d, dflCpuThreshold));
        f_cProbeSamples        = Math.max(1, cProbeSamples);
        f_dflProbeImprovement  = Math.max(0.0d, dflProbeImprovement);
        f_cProbeCooldownMillis = Math.max(0L, cProbeCooldownMillis);
        f_cBaselineSamples     = Math.max(1, cBaselineSamples);
        f_dflBaselineStability = Math.max(0.0d, dflBaselineStability);
        f_dflWorkloadChange    = Math.max(f_dflBaselineStability, dflWorkloadChange);
        f_dflProbeEfficiency   = Math.max(0.0d, dflProbeEfficiency);
        }

    // ----- policy -------------------------------------------------------

    /**
     * Evaluate an active worker probe using the latest sample.
     *
     * @param sample  the latest interval sample
     *
     * @return the probe decision
     */
    public Decision evaluateProbe(Sample sample)
        {
        if (m_cProbeThreads == 0)
            {
            if (m_cRecoveryThreads > 0 && sample.getThreadCount() >= m_cRecoveryThreads)
                {
                clearRecoveryWindow();
                }
            recordBaseline(sample);
            recordOffCpuSaturation(sample);
            int cMinimum = Math.max(sample.getMinimumThreadCount(),
                    Math.min(sample.getProcessorCount(), sample.getMaximumThreadCount()));
            if (shouldProbeLower(sample, cMinimum))
                {
                boolean fContinuing    = m_fSeekLower;
                boolean fUnderOccupied = isUnderOccupied(sample);
                boolean fShapeChanged  = isWorkloadThroughputDrop(sample);
                int cCurrent = sample.getThreadCount();
                int cTarget = Math.max(cMinimum,
                        cCurrent - Math.max(1, cCurrent / 2));
                if (cTarget >= sample.getThreadCount())
                    {
                    cTarget = cCurrent - 1;
                    }
                if (fUnderOccupied)
                    {
                    rememberRecoveryWindow(cCurrent);
                    }
                else if (fShapeChanged)
                    {
                    clearRecoveryWindow();
                    }
                if (fShapeChanged)
                    {
                    // Throughput is not comparable across workload shapes.
                    // The first lower probe establishes a new reference for
                    // the current shape; only the continuing descent must
                    // remain within tolerance of that reference.
                    setReference(cCurrent, m_dflBaselineAverage);
                    }
                double dflReference = m_dflReferenceThroughput > 0.0d
                        ? m_dflReferenceThroughput : m_dflBaselineAverage;
                startProbe(cCurrent, cTarget, dflReference,
                        m_dflBaselineAverage, sample.getBacklog(), true);
                m_fSeekLower = false;
                return Decision.resize(cTarget - cCurrent,
                        fContinuing
                                ? "a continuing successful lower-worker probe"
                                : fUnderOccupied
                                    ? "a stable under-occupied worker pool"
                                    : fShapeChanged
                                        ? "a stable workload-shape change at the current worker count"
                                        : "a stable zero-backlog worker-pool knee probe");
                }
            if (shouldProbeBlockedWork(sample, cMinimum))
                {
                int cCurrent = sample.getThreadCount();
                int cMaximum = sample.getMaximumThreadCount();
                int cTarget;
                if (cCurrent < cMinimum)
                    {
                    cTarget = cMinimum;
                    }
                else
                    {
                    double dflCpuRatio = sample.getWorkerCpuRatio();
                    int cMeasured = dflCpuRatio > 0.0d
                            ? (int) Math.ceil(sample.getProcessorCount() / dflCpuRatio)
                            : cMaximum;
                    int cFastCeiling = sample.getProcessorCount() > Integer.MAX_VALUE / 2
                            ? Integer.MAX_VALUE : sample.getProcessorCount() * 2;
                    int cStep = Math.max(1, cCurrent /
                            (cCurrent < cFastCeiling ? 2 : 4));
                    cTarget = Math.min(cMaximum,
                            Math.min(cMeasured, cCurrent + cStep));
                    }
                if (cTarget > cCurrent)
                    {
                    if (isUpperProbeRejected(cCurrent, cTarget))
                        {
                        return Decision.hold("the learned worker-probe bound for this workload");
                        }
                    if (m_cUpperRejectedTarget > 0 && cTarget >= m_cUpperRejectedTarget)
                        {
                        clearUpperRejection();
                        }
                    startProbe(cCurrent, cTarget, m_dflBaselineAverage,
                            m_dflBaselineAverage, sample.getBacklog(), false);
                    return Decision.resize(cTarget - cCurrent,
                            "stable off-CPU saturation without runnable backlog");
                    }
                }
            return isOffCpuSaturated(sample) && !hasSustainedOffCpuSaturation(sample)
                    ? Decision.resample()
                    : Decision.none();
            }

        if (sample.getThreadCount() != m_cProbeThreads)
            {
            clearProbe();
            clearBaseline();
            clearReference();
            clearUpperRejection();
            clearRecoveryWindow();
            recordBaseline(sample);
            return Decision.none();
            }

        if (m_fProbeDownward && isOffCpuSaturated(sample))
            {
            int    cPrevious           = m_cProbePrevious;
            int    cProbeDelta         = m_cProbeThreads - cPrevious;
            double dflPreviousThroughput = m_dflProbePreviousThroughput;

            clearProbe();
            setBaseline(cPrevious, dflPreviousThroughput);
            setLowerRejection(cPrevious, dflPreviousThroughput);
            clearOffCpuSaturation();
            m_fSeekLower = false;
            return Decision.resize(-cProbeDelta,
                    "the lower-worker probe created off-CPU saturation");
            }

        // A traffic pause is not evidence that the probed worker count lost
        // throughput.  In particular, a probe started near the end of a
        // benchmark phase used to consume the following idle samples and be
        // rejected as a -100% result.  Pause the evaluation across a brief
        // idle gap and require a complete set of fresh active samples when
        // work resumes. If the pool remains idle, restore the pre-probe
        // worker count without learning an upper rejection. Otherwise an
        // unevaluated grow near the end of one workload becomes the starting
        // point for the next workload and can ratchet the pool upward across
        // repeated idle boundaries.
        if (isIdle(sample))
            {
            m_cProbeSampleCount       = 0;
            m_dflProbeThroughputTotal = 0.0d;
            if (++m_cProbeIdleSampleCount < f_cProbeSamples)
                {
                return Decision.hold("the worker-count probe is paused across an idle workload");
                }

            int cPrevious = m_cProbePrevious;
            int cDelta    = cPrevious - sample.getThreadCount();

            clearProbe();
            clearBaseline();
            clearOffCpuSaturation();
            return cDelta == 0
                    ? Decision.none("the worker-count probe was abandoned across an idle workload")
                    : Decision.resize(cDelta,
                            "the worker-count probe was reverted across an idle workload");
            }
        m_cProbeIdleSampleCount = 0;

        m_dflProbeThroughputTotal += sample.getThroughput();
        if (++m_cProbeSampleCount < f_cProbeSamples)
            {
            return Decision.holdForSample("an above-CPU worker probe still being evaluated");
            }

        double dflAverage     = m_dflProbeThroughputTotal / m_cProbeSampleCount;
        double dflImprovement = m_dflProbeBaseline <= 0.0d
                ? 0.0d
                : (dflAverage - m_dflProbeBaseline) / m_dflProbeBaseline;

        int     cPrevious  = m_cProbePrevious;
        double  dflBaseline = m_dflProbeBaseline;
        double  dflPreviousThroughput = m_dflProbePreviousThroughput;
        int     cPreviousBacklog = m_cProbePreviousBacklog;
        boolean fDownward = m_fProbeDownward;
        int     cProbeDelta = m_cProbeThreads - cPrevious;

        double dflRequired = fDownward
                ? -f_dflProbeImprovement
                : Math.max(f_dflProbeImprovement,
                        cProbeDelta / (double) Math.max(1, cPrevious)
                                * f_dflProbeEfficiency);
        if (dflImprovement >= dflRequired)
            {
            clearProbe();
            if (fDownward)
                {
                // A successful descent intentionally continues quickly so a
                // large inherited I/O window can contract during warmup.
                setBaseline(sample.getThreadCount(), dflAverage);
                }
            else
                {
                // do not treat the samples that admitted this batch as a
                // fully primed baseline for the next batch. Re-observe the
                // retained window before another upward probe; otherwise
                // noisy remote-client traffic can ratchet several accepted
                // probes together faster than a bad window can be reverted.
                clearBaseline();
                recordBaseline(sample);
                setReference(sample.getThreadCount(), dflAverage);
                if (m_cRecoveryThreads > 0
                        && sample.getThreadCount() >= m_cRecoveryThreads)
                    {
                    clearRecoveryWindow();
                    }
                }
            clearLowerRejection();
            m_fSeekLower = fDownward
                    && sample.getThreadCount() > Math.max(sample.getMinimumThreadCount(),
                            Math.min(sample.getProcessorCount(), sample.getMaximumThreadCount()));
            return Decision.none("the above-CPU worker probe improved throughput by "
                    + formatPercent(dflImprovement));
            }

        clearProbe();
        setBaseline(cPrevious, dflPreviousThroughput);
        m_fSeekLower = false;
        if (fDownward)
            {
            setLowerRejection(cPrevious, dflPreviousThroughput);
            }
        else
            {
            setReference(cPrevious, dflBaseline);
            setUpperRejection(cPrevious, cPrevious + cProbeDelta,
                    dflPreviousThroughput, cPreviousBacklog);
            m_ldtProbeRejected = sample.getTimestamp();
            }
        return Decision.resize(-cProbeDelta,
                "the worker-count probe improved throughput by only "
                        + formatPercent(dflImprovement));
        }

    /**
     * Guard a growth requested by the existing resize algorithm.
     *
     * @param sample           the latest interval sample
     * @param cRequestedDelta  the requested number of workers to add
     *
     * @return the growth decision
     */
    public Decision requestGrowth(Sample sample, int cRequestedDelta)
        {
        int cThreads    = sample.getThreadCount();
        int cProcessors = Math.max(1, sample.getProcessorCount());
        int cKnee       = Math.max(sample.getMinimumThreadCount(),
                                  Math.min(cProcessors, sample.getMaximumThreadCount()));

        if (cThreads < cKnee)
            {
            return Decision.grow(Math.min(Math.max(1, cRequestedDelta), cKnee - cThreads), false,
                    "executable pressure below the CPU allocation");
            }

        if (m_cProbeThreads != 0)
            {
            return Decision.holdForSample("an above-CPU worker probe still being evaluated");
            }

        if (cThreads >= sample.getMaximumThreadCount())
            {
            return Decision.hold("the configured maximum worker count");
            }

        if (sample.getBacklog() <= 0)
            {
            return Decision.hold("no queued work at the CPU allocation");
            }

        int cAssociations = sample.getActiveAssociationCount();
        if (cAssociations > 0 && cAssociations <= cThreads)
            {
            return Decision.hold("association-limited work at the CPU allocation");
            }

        double dflCpuRatio = sample.getWorkerCpuRatio();
        if (dflCpuRatio >= f_dflCpuThreshold)
            {
            return Decision.hold("CPU-bound work at the CPU allocation");
            }

        if (dflCpuRatio < 0.0d && sample.getRole() != DaemonPoolSizing.Role.BLOCKING_IO)
            {
            return Decision.hold("no blocking evidence above the CPU allocation");
            }

        boolean fSustainedSaturation = hasSustainedOffCpuSaturation(sample);
        if (m_cRecoveryThreads > cThreads && fSustainedSaturation)
            {
            int cTarget = Math.min(sample.getMaximumThreadCount(), m_cRecoveryThreads);
            int cDelta  = cTarget - cThreads;
            if (cDelta > 0)
                {
                clearOffCpuSaturation();
                return Decision.grow(cDelta, false,
                        "sustained off-CPU saturation restored a recently proven worker window");
                }
            }

        // A rejected probe describes the workload shape under which it was
        // measured, not an eternal ceiling. A materially larger queued
        // pressure means the demand shape has changed even when noisy remote
        // throughput cannot establish a stable five-sample window.
        if (fSustainedSaturation && isUpperRejectionPressureChanged(sample))
            {
            clearUpperRejection();
            m_ldtProbeRejected = Long.MIN_VALUE;
            }

        if (sample.getTimestamp() < m_ldtProbeRejected + f_cProbeCooldownMillis)
            {
            return Decision.hold("the above-CPU worker probe cooldown");
            }

        // A queued/off-CPU ramp proves demand, but it does not provide a
        // throughput reference against which an added worker batch can be
        // judged.  Require the same stable baseline for every PDP probe;
        // otherwise a rising client ramp can make an ineffective batch look
        // proportionally useful and ratchet the pool above its knee.
        if (m_cBaselineConcurrency != cThreads
                || m_cBaselineSampleCount < f_cBaselineSamples)
            {
            return Decision.holdForSample("waiting for a stable throughput baseline");
            }

        int cTarget;
        if (dflCpuRatio > 0.0d)
            {
            // CPU/active-wall ratio estimates how much of each worker's
            // lifetime is executable. Grow toward the concurrency required
            // to occupy the effective CPUs, but preserve the resize
            // algorithm's requested delta and validate the whole batch as a
            // throughput probe.
            cTarget = (int) Math.ceil(cProcessors / dflCpuRatio);
            }
        else
            {
            // A BLOCKING_IO pool may not expose usable worker CPU time. Use a
            // measured geometric probe rather than the old one-thread crawl.
            cTarget = cThreads + Math.max(1, cThreads / 2);
            }

        cTarget = Math.min(sample.getMaximumThreadCount(), cTarget);
        if (cAssociations > 0)
            {
            cTarget = Math.min(cTarget, cAssociations);
            }

        // Below twice the CPU allocation the controller can still approach
        // an I/O window quickly. Above that point use a narrower step so a
        // transient ramp cannot leap over a nearby throughput/latency knee.
        int cFastCeiling = cProcessors > Integer.MAX_VALUE / 2
                ? Integer.MAX_VALUE : cProcessors * 2;
        boolean fBelowFastCeiling = cThreads < cFastCeiling;
        // A sustained saturated ramp has enough evidence to advance faster
        // than the normal quarter-pool probe, but retain a narrower batch
        // than the below-knee half-pool step so it cannot leap across a
        // nearby latency knee in one decision.
        int cDivisor = fBelowFastCeiling ? 2 : fSustainedSaturation ? 3 : 4;
        int cStep = Math.max(1, cThreads / cDivisor);
        if (fBelowFastCeiling)
            {
            cTarget = Math.min(cTarget, cFastCeiling);
            }
        int cDelta = Math.min(Math.min(Math.max(1, cRequestedDelta), cStep),
                cTarget - cThreads);
        if (cDelta <= 0)
            {
            return Decision.hold("the measured blocking-concurrency target");
            }

        int cProbeTarget = cThreads + cDelta;
        if (isUpperProbeRejected(cThreads, cProbeTarget))
            {
            return Decision.hold("the learned worker-probe bound for this workload");
            }
        if (m_cUpperRejectedTarget > 0 && cProbeTarget >= m_cUpperRejectedTarget)
            {
            clearUpperRejection();
            }

        return Decision.grow(cDelta, true, "measured blocking above the CPU allocation");
        }

    /**
     * Record that a probe growth was applied.
     *
     * @param sample       the sample that caused the probe
     * @param cThreadCount the resulting worker count
     */
    public void onProbeApplied(Sample sample, int cThreadCount)
        {
        double dflBaseline = m_cBaselineConcurrency == sample.getThreadCount()
                && m_cBaselineSampleCount >= f_cBaselineSamples
                ? m_dflBaselineAverage : sample.getThroughput();
        startProbe(sample.getThreadCount(), cThreadCount, dflBaseline,
                dflBaseline, sample.getBacklog(), false);
        clearOffCpuSaturation();
        }

    /**
     * Return whether an above-CPU worker probe is active.
     *
     * @return {@code true} if a probe is active
     */
    public boolean isProbeActive()
        {
        return m_cProbeThreads != 0;
        }

    /**
     * Clear active probe state.
     */
    protected void clearProbe()
        {
        m_cProbeThreads           = 0;
        m_cProbePrevious          = 0;
        m_cProbeSampleCount       = 0;
        m_cProbeIdleSampleCount   = 0;
        m_dflProbeBaseline        = 0.0d;
        m_dflProbePreviousThroughput = 0.0d;
        m_cProbePreviousBacklog   = 0;
        m_dflProbeThroughputTotal = 0.0d;
        m_fProbeDownward          = false;
        }

    private void startProbe(int cPrevious, int cTarget, double dflBaseline,
            double dflPreviousThroughput, int cPreviousBacklog,
            boolean fDownward)
        {
        m_cProbePrevious          = cPrevious;
        m_cProbeThreads           = cTarget;
        m_cProbeSampleCount       = 0;
        m_dflProbeBaseline        = dflBaseline;
        m_dflProbePreviousThroughput = dflPreviousThroughput;
        m_cProbePreviousBacklog   = Math.max(0, cPreviousBacklog);
        m_dflProbeThroughputTotal = 0.0d;
        m_fProbeDownward          = fDownward;
        }

    /**
     * Reset probe and stable-baseline state after an external resize.
     */
    public void reset()
        {
        clearProbe();
        clearBaseline();
        clearReference();
        clearUpperRejection();
        clearRecoveryWindow();
        }

    private boolean shouldProbeLower(Sample sample, int cMinimum)
        {
        if (sample.getThreadCount() <= cMinimum
                || m_cBaselineSampleCount < f_cBaselineSamples)
            {
            return false;
            }
        if (m_fSeekLower)
            {
            return sample.getBacklog() <= 0;
            }
        if (m_cLowerRejectedConcurrency == sample.getThreadCount()
                && m_dflLowerRejectedThroughput > 0.0d
                && Math.abs(m_dflBaselineAverage - m_dflLowerRejectedThroughput)
                    < m_dflLowerRejectedThroughput * f_dflWorkloadChange)
            {
            return false;
            }
        boolean fWorkloadChanged = isWorkloadThroughputDrop(sample);
        return isUnderOccupied(sample) || fWorkloadChanged;
        }

    private boolean isWorkloadThroughputDrop(Sample sample)
        {
        return m_cReferenceConcurrency == sample.getThreadCount()
                && m_dflReferenceThroughput > 0.0d
                && m_dflReferenceThroughput - m_dflBaselineAverage
                    >= m_dflReferenceThroughput * f_dflWorkloadChange;
        }

    private boolean isUnderOccupied(Sample sample)
        {
        return sample.getBacklog() <= 0
                && sample.getActiveCount() < sample.getThreadCount() * 0.50d;
        }

    private boolean isIdle(Sample sample)
        {
        return sample.getThroughput() <= 0.0d
                && sample.getActiveCount() <= 0.0d
                && sample.getBacklog() <= 0;
        }

    private boolean isOffCpuSaturated(Sample sample)
        {
        int cThreads = sample.getThreadCount();
        if (sample.getBacklog() <= 0
                || sample.getActiveCount() < cThreads * 0.90d)
            {
            return false;
            }

        int cAssociations = sample.getActiveAssociationCount();
        if (cAssociations > 0 && cAssociations <= cThreads)
            {
            return false;
            }

        double dflCpuRatio = sample.getWorkerCpuRatio();
        return dflCpuRatio < f_dflCpuThreshold
                && (dflCpuRatio >= 0.0d
                    || sample.getRole() == DaemonPoolSizing.Role.BLOCKING_IO);
        }

    private void rememberRecoveryWindow(int cThreads)
        {
        m_cRecoveryThreads = Math.max(m_cRecoveryThreads, cThreads);
        clearOffCpuSaturation();
        }

    private void recordOffCpuSaturation(Sample sample)
        {
        int cThreads = sample.getThreadCount();
        if (!isOffCpuSaturated(sample))
            {
            clearOffCpuSaturation();
            return;
            }

        if (m_cOffCpuSaturationThreads != cThreads)
            {
            m_cOffCpuSaturationThreads     = cThreads;
            m_cOffCpuSaturationSampleCount = 1;
            }
        else
            {
            m_cOffCpuSaturationSampleCount = Math.min(OFF_CPU_SATURATION_SAMPLES,
                    m_cOffCpuSaturationSampleCount + 1);
            }
        }

    private boolean hasSustainedOffCpuSaturation(Sample sample)
        {
        return m_cOffCpuSaturationThreads == sample.getThreadCount()
                && m_cOffCpuSaturationSampleCount >= OFF_CPU_SATURATION_SAMPLES;
        }

    private void clearOffCpuSaturation()
        {
        m_cOffCpuSaturationThreads     = 0;
        m_cOffCpuSaturationSampleCount = 0;
        }

    private void clearRecoveryWindow()
        {
        m_cRecoveryThreads = 0;
        clearOffCpuSaturation();
        }

    private boolean shouldProbeBlockedWork(Sample sample, int cMinimum)
        {
        int cThreads = sample.getThreadCount();
        if (sample.getBacklog() != 0 || cThreads >= sample.getMaximumThreadCount()
                || m_cBaselineSampleCount < f_cBaselineSamples
                || sample.getActiveCount() < cThreads * 0.75d
                || sample.getTimestamp() < m_ldtProbeRejected + f_cProbeCooldownMillis)
            {
            return false;
            }

        int cAssociations = sample.getActiveAssociationCount();
        if (cAssociations > 0 && cAssociations <= cThreads)
            {
            return false;
            }

        double dflCpuRatio = sample.getWorkerCpuRatio();
        return dflCpuRatio < f_dflCpuThreshold
                && (dflCpuRatio >= 0.0d
                    || sample.getRole() == DaemonPoolSizing.Role.BLOCKING_IO)
                && (cThreads < cMinimum || sample.getThroughput() > 0.0d);
        }

    private void recordBaseline(Sample sample)
        {
        double dflThroughput = sample.getThroughput();
        int    cThreads      = sample.getThreadCount();
        if (dflThroughput <= 0.0d)
            {
            clearBaseline();
            return;
            }

        boolean fSameThreads = m_cBaselineConcurrency == cThreads;
        double  dflMinimum   = fSameThreads
                ? Math.min(m_dflBaselineMinimum, dflThroughput) : dflThroughput;
        double  dflMaximum   = fSameThreads
                ? Math.max(m_dflBaselineMaximum, dflThroughput) : dflThroughput;

        // Stability applies to the complete observation window. Comparing
        // only adjacent samples allowed a gradual client ramp to rise by far
        // more than the configured tolerance while every individual step
        // remained just under it. A probe then compared its post-grow window
        // with a stale average and credited the traffic ramp to new workers.
        boolean fStable = fSameThreads && m_dflBaselinePrevious > 0.0d
                && dflMinimum > 0.0d
                && (dflMaximum - dflMinimum) / dflMinimum
                        <= f_dflBaselineStability;
        if (!fStable)
            {
            m_cBaselineConcurrency = cThreads;
            m_cBaselineSampleCount = 1;
            m_dflBaselineAverage   = dflThroughput;
            m_dflBaselineMinimum   = dflThroughput;
            m_dflBaselineMaximum   = dflThroughput;
            }
        else
            {
            int cWeight = Math.min(m_cBaselineSampleCount, f_cBaselineSamples - 1);
            m_dflBaselineAverage = (m_dflBaselineAverage * cWeight + dflThroughput)
                    / (cWeight + 1);
            m_cBaselineSampleCount = Math.min(f_cBaselineSamples,
                    m_cBaselineSampleCount + 1);
            m_dflBaselineMinimum = dflMinimum;
            m_dflBaselineMaximum = dflMaximum;
            }
        m_dflBaselinePrevious = dflThroughput;

        if (m_cBaselineSampleCount >= f_cBaselineSamples)
            {
            if (m_dflReferenceThroughput <= 0.0d
                    || (!m_fSeekLower && m_cReferenceConcurrency != cThreads))
                {
                setReference(cThreads, m_dflBaselineAverage);
                }
            else if (!m_fSeekLower && m_dflBaselineAverage
                    >= m_dflReferenceThroughput * (1.0d - f_dflWorkloadChange))
                {
                m_dflReferenceThroughput = m_dflBaselineAverage;
                }
            }
        }

    private void setBaseline(int cThreads, double dflThroughput)
        {
        m_cBaselineConcurrency = cThreads;
        m_cBaselineSampleCount = f_cBaselineSamples;
        m_dflBaselineAverage   = dflThroughput;
        m_dflBaselinePrevious  = dflThroughput;
        m_dflBaselineMinimum   = dflThroughput;
        m_dflBaselineMaximum   = dflThroughput;
        }

    private void clearBaseline()
        {
        m_cBaselineConcurrency = 0;
        m_cBaselineSampleCount = 0;
        m_dflBaselineAverage   = 0.0d;
        m_dflBaselinePrevious  = 0.0d;
        m_dflBaselineMinimum   = 0.0d;
        m_dflBaselineMaximum   = 0.0d;
        }

    private void setReference(int cThreads, double dflThroughput)
        {
        m_cReferenceConcurrency = cThreads;
        m_dflReferenceThroughput = dflThroughput;
        }

    private void clearReference()
        {
        m_cReferenceConcurrency = 0;
        m_dflReferenceThroughput = 0.0d;
        m_fSeekLower = false;
        clearLowerRejection();
        }

    private boolean isUpperProbeRejected(int cThreads, int cTarget)
        {
        return m_cUpperRejectedConcurrency == cThreads
                && cTarget >= m_cUpperRejectedTarget
                && m_dflUpperRejectedThroughput > 0.0d
                && Math.abs(m_dflBaselineAverage - m_dflUpperRejectedThroughput)
                    < m_dflUpperRejectedThroughput * f_dflWorkloadChange;
        }

    private boolean isUpperRejectionPressureChanged(Sample sample)
        {
        if (m_cUpperRejectedConcurrency != sample.getThreadCount()
                || m_cUpperRejectedTarget <= 0)
            {
            return false;
            }

        int cRejected = Math.max(0, m_cUpperRejectedBacklog);
        int cThreshold = Math.max(cRejected + Math.max(1, sample.getThreadCount()),
                Math.max(1, cRejected) * 2);
        return sample.getBacklog() >= cThreshold;
        }

    private void setUpperRejection(int cThreads, int cTarget, double dflThroughput,
            int cBacklog)
        {
        m_cUpperRejectedConcurrency = cThreads;
        m_cUpperRejectedTarget      = cTarget;
        m_dflUpperRejectedThroughput = dflThroughput;
        m_cUpperRejectedBacklog      = Math.max(0, cBacklog);
        }

    private void clearUpperRejection()
        {
        m_cUpperRejectedConcurrency = 0;
        m_cUpperRejectedTarget      = 0;
        m_dflUpperRejectedThroughput = 0.0d;
        m_cUpperRejectedBacklog      = 0;
        }

    private void setLowerRejection(int cThreads, double dflThroughput)
        {
        m_cLowerRejectedConcurrency = cThreads;
        m_dflLowerRejectedThroughput = dflThroughput;
        }

    private void clearLowerRejection()
        {
        m_cLowerRejectedConcurrency = 0;
        m_dflLowerRejectedThroughput = 0.0d;
        }

    private static String formatPercent(double dfl)
        {
        return String.format(Locale.ROOT, "%.1f%%", dfl * 100.0d);
        }

    // ----- inner class: Sample -----------------------------------------

    /**
     * An interval sample used to classify a requested growth.
     */
    public static class Sample
        {
        public Sample(long ldtTimestamp, int cThreads, int cThreadsMin, int cThreadsMax,
                int cProcessors, int cBacklog, int cAssociations, double dflCpuRatio,
                double dflThroughput, DaemonPoolSizing.Role role)
            {
            this(ldtTimestamp, cThreads, cThreadsMin, cThreadsMax, cProcessors,
                    cThreads, cBacklog, cAssociations, dflCpuRatio, dflThroughput, role);
            }

        public Sample(long ldtTimestamp, int cThreads, int cThreadsMin, int cThreadsMax,
                int cProcessors, double dflActiveCount, int cBacklog, int cAssociations,
                double dflCpuRatio, double dflThroughput, DaemonPoolSizing.Role role)
            {
            f_ldtTimestamp    = ldtTimestamp;
            f_cThreads        = cThreads;
            f_cThreadsMin     = cThreadsMin;
            f_cThreadsMax     = cThreadsMax;
            f_cProcessors     = cProcessors;
            f_dflActiveCount  = dflActiveCount;
            f_cBacklog        = cBacklog;
            f_cAssociations   = cAssociations;
            f_dflCpuRatio     = dflCpuRatio;
            f_dflThroughput   = dflThroughput;
            f_role            = role == null ? DaemonPoolSizing.Role.SERVICE : role;
            }

        public long getTimestamp()                 { return f_ldtTimestamp; }
        public int getThreadCount()                { return f_cThreads; }
        public int getMinimumThreadCount()         { return f_cThreadsMin; }
        public int getMaximumThreadCount()         { return f_cThreadsMax; }
        public int getProcessorCount()             { return f_cProcessors; }
        public double getActiveCount()              { return f_dflActiveCount; }
        public int getBacklog()                    { return f_cBacklog; }
        public int getActiveAssociationCount()     { return f_cAssociations; }
        public double getWorkerCpuRatio()          { return f_dflCpuRatio; }
        public double getThroughput()              { return f_dflThroughput; }
        public DaemonPoolSizing.Role getRole()     { return f_role; }

        private final long                  f_ldtTimestamp;
        private final int                   f_cThreads;
        private final int                   f_cThreadsMin;
        private final int                   f_cThreadsMax;
        private final int                   f_cProcessors;
        private final double                f_dflActiveCount;
        private final int                   f_cBacklog;
        private final int                   f_cAssociations;
        private final double                f_dflCpuRatio;
        private final double                f_dflThroughput;
        private final DaemonPoolSizing.Role f_role;
        }

    // ----- inner class: Decision ---------------------------------------

    /**
     * A policy decision.
     */
    public static class Decision
        {
        public enum Action
            {
            NONE,
            HOLD,
            GROW,
            RESIZE
            }

        private Decision(Action action, int cDelta, boolean fProbe, boolean fResampleSoon, String sReason)
            {
            f_action        = action;
            f_cDelta        = cDelta;
            f_fProbe        = fProbe;
            f_fResampleSoon = fResampleSoon;
            f_sReason       = sReason;
            }

        public static Decision none()                 { return new Decision(Action.NONE, 0, false, false, null); }
        public static Decision none(String sReason)   { return new Decision(Action.NONE, 0, false, false, sReason); }
        public static Decision resample()             { return new Decision(Action.NONE, 0, false, true, null); }
        public static Decision hold(String sReason)   { return new Decision(Action.HOLD, 0, false, false, sReason); }
        public static Decision holdForSample(String sReason)
            {
            return new Decision(Action.HOLD, 0, false, true, sReason);
            }
        public static Decision resize(int cDelta, String sReason)
            {
            if (cDelta == 0)
                {
                throw new IllegalArgumentException("a resize delta must not be zero");
                }
            return new Decision(Action.RESIZE, cDelta, true, false, sReason);
            }
        public static Decision grow(int cDelta, boolean fProbe, String sReason)
            {
            return new Decision(Action.GROW, cDelta, fProbe, false, sReason);
            }

        public Action getAction()       { return f_action; }
        public int getDelta()           { return f_cDelta; }
        public boolean isProbe()        { return f_fProbe; }
        public boolean isResampleSoon() { return f_fResampleSoon; }
        public String getReason()       { return f_sReason; }

        private final Action  f_action;
        private final int     f_cDelta;
        private final boolean f_fProbe;
        private final boolean f_fResampleSoon;
        private final String  f_sReason;
        }

    // ----- data members -------------------------------------------------

    private final double f_dflCpuThreshold;
    private final int    f_cProbeSamples;
    private final double f_dflProbeImprovement;
    private final long   f_cProbeCooldownMillis;
    private final int    f_cBaselineSamples;
    private final double f_dflBaselineStability;
    private final double f_dflWorkloadChange;
    private final double f_dflProbeEfficiency;

    /** Queued/saturated observations needed to act without a stable throughput baseline. */
    private static final int OFF_CPU_SATURATION_SAMPLES = 3;

    private int    m_cProbeThreads;
    private int    m_cProbePrevious;
    private int    m_cProbeSampleCount;
    private int    m_cProbeIdleSampleCount;
    private double m_dflProbeBaseline;
    private double m_dflProbePreviousThroughput;
    private int    m_cProbePreviousBacklog;
    private double m_dflProbeThroughputTotal;
    private long   m_ldtProbeRejected = Long.MIN_VALUE;
    private int    m_cBaselineConcurrency;
    private int    m_cBaselineSampleCount;
    private double m_dflBaselineAverage;
    private double m_dflBaselinePrevious;
    private double m_dflBaselineMinimum;
    private double m_dflBaselineMaximum;
    private int    m_cReferenceConcurrency;
    private double m_dflReferenceThroughput;
    private int    m_cUpperRejectedConcurrency;
    private int    m_cUpperRejectedTarget;
    private int    m_cUpperRejectedBacklog;
    private double m_dflUpperRejectedThroughput;
    private int    m_cLowerRejectedConcurrency;
    private double m_dflLowerRejectedThroughput;
    private boolean m_fProbeDownward;
    private boolean m_fSeekLower;
    private int     m_cRecoveryThreads;
    private int     m_cOffCpuSaturationThreads;
    private int     m_cOffCpuSaturationSampleCount;
    }
