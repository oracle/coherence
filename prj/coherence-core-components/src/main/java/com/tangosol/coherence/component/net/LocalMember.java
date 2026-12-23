/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.net;

import com.tangosol.coherence.component.util.MemberDrainCoordinator;
import com.tangosol.internal.net.DrainOptions;
import com.tangosol.internal.net.MemberDrainSupport;
import com.tangosol.io.SerializationSupport;
import com.tangosol.net.MemberDrain;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Local identity and control bound to a single ClusterService incarnation.
 * A surrogate can supply identity before startup but cannot control storage.
 *
 * @since 27.01
 */
public class LocalMember extends Member implements MemberDrainSupport, SerializationSupport
    {
    public LocalMember()
        {
        this(null);
        }

    public LocalMember(MemberDrainCoordinator coordinator)
        {
        f_coordinator = coordinator;
        }

    @Override
    public MemberDrain drain(Duration timeout)
        {
        return startDrain(DrainOptions.of(timeout));
        }

    @Override
    public MemberDrain startDrain(DrainOptions options)
        {
        return coordinator().drain(options);
        }

    @Override
    public MemberDrain getDrain(UUID operationId)
        {
        return coordinator().getDrain(operationId);
        }

    @Override
    public Optional<MemberDrain> getCurrentDrain()
        {
        return isCurrent() ? Optional.ofNullable(f_coordinator.getCurrentDrain()) : Optional.empty();
        }

    @Override
    public boolean isDraining()
        {
        return isCurrent() && f_coordinator.excludedUids().contains(getUid32().toString());
        }

    private boolean isCurrent()
        {
        return f_coordinator != null && f_coordinator.isLocalMember(this);
        }

    private MemberDrainCoordinator coordinator()
        {
        if (!isCurrent())
            {
            throw new IllegalStateException("This local member incarnation is not running");
            }
        return f_coordinator;
        }

    /** Only an ordinary member identity may leave this JVM. */
    @Override
    public Object writeReplace()
        {
        // use the ordinary Member wire layout, including all identity metadata
        try
            {
            var buffer = new com.tangosol.io.ByteArrayWriteBuffer(256);
            writeExternal(buffer.getBufferOutput());
            Member identity = new Member();
            identity.readExternal(buffer.getReadBuffer().getBufferInput());
            return identity;
            }
        catch (java.io.IOException e)
            {
            throw new java.io.UncheckedIOException(e);
            }
        }

    private final transient MemberDrainCoordinator f_coordinator;
    }
