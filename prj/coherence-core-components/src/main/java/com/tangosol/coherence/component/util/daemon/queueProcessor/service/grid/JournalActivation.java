/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Service-local journal admission and per-cache write agreement. Only the service
 * thread publishes a reader requirement or opens a write gate. Worker threads read
 * the resulting volatile flag. A member advertises its fence before any owner may
 * write a compressed version. The requirement survives loss of the last writer.
 *
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class JournalActivation
    {
    JournalActivation(PartitionedService service, JournalPersistenceEnvironment environment)
        {
        f_service = service;
        boolean available;
        try
            {
            ValueCompression.requireDecoder();
            available = true;
            }
        catch (IllegalStateException unavailable)
            {
            available = false;
            }
        f_reader = available;
        if (available)
            {
            service.getThisMemberConfigMap().put(READER, FORMAT);
            }
        if (environment.requiresJournalReader())
            {
            requireReaders();
            }
        }

    /** Include pending owners and unknown configurations. Only an explicit client can be skipped. */
    private List<Map> owners()
        {
        var members = f_service.getServiceMemberSet();
        List<Map> configs = new ArrayList<>();
        for (int id : members.toIdArray())
            {
            Map config = members.getMemberConfigMap(id);
            if (!client(config))
                {
                configs.add(config == null ? Map.of() : config);
                }
            }
        return configs;
        }

    static boolean client(Map config)
        {
        return config != null && Integer.valueOf(PartitionedService.OWNERSHIP_DISABLED).equals(config.get(OWNERSHIP));
        }

    static boolean reader(Map config)
        {
        return config != null && FORMAT.equals(config.get(READER));
        }

    static boolean requires(Map config)
        {
        return config != null && Boolean.TRUE.equals(config.get(REQUIRED));
        }

    private void requireReaders()
        {
        if (!f_reader)
            {
            throw new IllegalStateException(INCOMPATIBLE);
            }
        if (!m_required)
            {
            m_required = true;
            f_service.getThisMemberConfigMap().put(REQUIRED, Boolean.TRUE);
            }
        }

    // Check the joining member's own inventory as well as the existing service.
    // A legacy service cannot reject an upgraded member with a framed store.
    boolean canStart()
        {
        List<Map> configs = owners();
        if (m_required || configs.stream().anyMatch(JournalActivation::requires))
            {
            if (!f_reader || !configs.stream().allMatch(JournalActivation::reader))
                {
                return false;
                }
            requireReaders();
            m_acceptsFrames = true;
            }
        return true;
        }

    RuntimeException admit(Map config)
        {
        if (client(config))
            {
            return null;
            }
        if ((m_required && !reader(config)) || (requires(config) && !f_reader))
            {
            return new IllegalStateException(INCOMPATIBLE);
            }
        // Invalidate before the new owner enters the service member set.
        f_gates.values().forEach(gate -> gate.open = false);
        return null;
        }

    /** Register the cache incarnation before it can receive any values. */
    public BooleanSupplier register(long id, ValueCompression policy)
        {
        unregister(id);
        String profile = policy.journalProfile();
        if (!f_reader || profile == null)
            {
            return () -> false;
            }
        Gate gate = new Gate(WRITER + id, profile);
        f_gates.put(id, gate);
        f_service.getThisMemberConfigMap().put(gate.key, profile);
        return gate;
        }

    /** Revoke the old reference even if the same cache ID is subsequently reused. */
    public void unregister(long id)
        {
        Gate gate = f_gates.remove(id);
        if (gate != null)
            {
            gate.open = false;
            f_service.getThisMemberConfigMap().remove(gate.key);
            }
        }

    /** Re-evaluate the two stages on the service thread, including after a departure. */
    void update()
        {
        if (!f_reader || m_acceptsFrames && f_gates.isEmpty())
            {
            return;
            }
        List<Map> configs = owners();
        boolean capable = !configs.isEmpty() && configs.stream().allMatch(JournalActivation::reader);
        if (capable && !m_required && (configs.stream().anyMatch(JournalActivation::requires)
                || f_gates.values().stream().anyMatch(gate -> gate.matches(configs))))
            {
            requireReaders();
            }
        boolean ready = capable && m_required && configs.stream().allMatch(JournalActivation::requires);
        if (ready)
            {
            m_acceptsFrames = true;
            }
        for (Gate gate : f_gates.values())
            {
            gate.open = ready && gate.matches(configs);
            }
        }

    /** Gate the final journal write as well as the primary encoding decision. */
    boolean acceptsFrames()
        {
        return m_acceptsFrames;
        }

    public boolean canWrite(long id)
        {
        Gate gate = f_gates.get(id);
        return gate != null && gate.open;
        }

    private static class Gate implements BooleanSupplier
        {
        Gate(String key, String profile)
            {
            this.key = key;
            this.profile = profile;
            }

        boolean matches(List<Map> owners)
            {
            return owners.stream().allMatch(config ->
                    Integer.valueOf(PartitionedService.OWNERSHIP_ENABLED).equals(config.get(OWNERSHIP))
                            && profile.equals(config.get(key)));
            }

        public boolean getAsBoolean()
            {
            return open;
            }

        final String key;
        final String profile;
        volatile boolean open;
        }

    static final String OWNERSHIP = "ownership-enabled";
    static final String READER = "journal-reader";
    static final String FORMAT = "lz4-v1/" + ValueCompression.MAX_DECODED_SIZE;
    static final String REQUIRED = "journal-reader-required";
    static final String WRITER = "journal-write-v1-";
    static final String INCOMPATIBLE = "Storage member cannot read the active compressed journal format " + FORMAT;

    private final PartitionedService f_service;
    private final boolean f_reader;
    private final Map<Long, Gate> f_gates = new ConcurrentHashMap<>();
    private boolean m_required;
    private volatile boolean m_acceptsFrames;
    }
