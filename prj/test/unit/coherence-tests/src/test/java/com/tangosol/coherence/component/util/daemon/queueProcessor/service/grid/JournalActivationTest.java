/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid;

import com.tangosol.coherence.component.net.memberSet.actualMemberSet.ServiceMemberSet;
import com.tangosol.internal.net.cache.CompressedLocalCache;
import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.persistence.journal.JournalPersistenceEnvironment;
import com.tangosol.util.Binary;
import com.tangosol.util.ObservableHashMap;

import org.junit.Before;
import org.junit.Test;

import java.util.Map;

import static com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.JournalActivation.*;
import static com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.PartitionedService.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Journal reader admission is independent of whether the local policy writes new frames. */
@SuppressWarnings({"unchecked", "rawtypes"})
public class JournalActivationTest
    {
    @Before
    public void setUp()
        {
        local.put(OWNERSHIP, OWNERSHIP_ENABLED);
        peer.put(OWNERSHIP, OWNERSHIP_ENABLED);
        when(service.getThisMemberConfigMap()).thenReturn(local);
        when(service.getServiceMemberSet()).thenReturn(members);
        when(members.toIdArray()).thenReturn(new int[]{1, 2});
        when(members.getMemberConfigMap(1)).thenReturn(local);
        when(members.getMemberConfigMap(2)).thenReturn(peer);
        state = new JournalActivation(service, environment);
        }

    @Test
    public void shouldRequireTwoStagesIncludingPendingOwners()
        {
        var gate = state.register(17, ValueCompression.ENABLED);
        peer.put(WRITER + 17, local.get(WRITER + 17));
        state.update();
        assertFalse(requires(local));
        assertFalse(gate.getAsBoolean());
        peer.put(READER, FORMAT);
        peer.put(OWNERSHIP, OWNERSHIP_PENDING);
        state.update();
        assertFalse(requires(local));
        peer.put(OWNERSHIP, OWNERSHIP_ENABLED);
        state.update();
        assertTrue(requires(local));
        assertFalse(gate.getAsBoolean());
        assertFalse(state.acceptsFrames());
        peer.put(REQUIRED, true);
        state.update();
        assertTrue(gate.getAsBoolean());
        assertTrue(state.acceptsFrames());
        assertNull(state.admit(Map.of(OWNERSHIP, OWNERSHIP_DISABLED)));
        assertTrue(gate.getAsBoolean());
        assertNotNull(state.admit(Map.of(OWNERSHIP, OWNERSHIP_PENDING)));
        assertNotNull(state.admit(Map.of(READER, "lz4-v1/1024")));
        assertNull(state.admit(Map.of(READER, FORMAT, OWNERSHIP, OWNERSHIP_PENDING)));
        assertFalse(gate.getAsBoolean());
        }

    @Test
    public void shouldHonorCachePolicyAndPreserveReadersWhenWritesStop()
        {
        var gate = state.register(17, ValueCompression.ENABLED);
        peer.put(READER, FORMAT);
        peer.put(REQUIRED, true);
        peer.put(WRITER + 17, new ValueCompression(true, 2048, 64, 1250, ValueCompression.MAX_DECODED_SIZE).journalProfile());
        state.update();
        assertFalse(gate.getAsBoolean());
        peer.put(WRITER + 17, local.get(WRITER + 17));
        state.update();
        assertTrue(gate.getAsBoolean());
        assertFalse(state.register(18, ValueCompression.DISABLED).getAsBoolean());
        assertThrows(IllegalArgumentException.class,
                () -> state.register(19, new ValueCompression(true, 50, 0, 0, 1024)));
        state.unregister(17);
        assertFalse(gate.getAsBoolean());
        assertFalse(state.canWrite(17));
        assertFalse(local.containsKey(WRITER + 17));
        assertNotNull(state.admit(Map.of()));
        }

    @Test
    public void shouldRevokeStaleGatesOnCacheRecreation()
        {
        peer.put(OWNERSHIP, OWNERSHIP_DISABLED);
        var first = state.register(17, ValueCompression.ENABLED);
        state.update();
        assertTrue(first.getAsBoolean());
        var replacement = state.register(17, ValueCompression.DISABLED);
        state.update();
        assertFalse(first.getAsBoolean());
        assertFalse(replacement.getAsBoolean());
        assertFalse(local.containsKey(WRITER + 17));
        var third = state.register(17, ValueCompression.ENABLED);
        state.update();
        assertTrue(third.getAsBoolean());
        assertFalse(first.getAsBoolean());
        assertTrue(requires(local));
        }

    @Test
    public void shouldKeepTerminatingOwnersInTheAgreementUntilDeparture()
        {
        var gate = state.register(17, ValueCompression.ENABLED);
        state.update();
        assertFalse(gate.getAsBoolean());
        when(members.toIdArray()).thenReturn(new int[]{1});
        state.update();
        assertTrue(gate.getAsBoolean());
        }

    @Test
    public void shouldRejectStartingWithAnIncompatibleOwnerAndExistingFrames()
        {
        when(environment.requiresJournalReader()).thenReturn(true);
        var recovered = new JournalActivation(service, environment);
        assertTrue(requires(local));
        assertFalse(recovered.canStart());
        peer.put(READER, FORMAT);
        assertTrue(recovered.canStart());
        assertTrue(recovered.acceptsFrames());
        assertFalse(recovered.canWrite(17));
        assertNotNull(recovered.admit(Map.of(OWNERSHIP, OWNERSHIP_ENABLED)));
        }

    @Test
    public void shouldAllowLegacyClientsAndBlockAbsentConfiguration()
        {
        var gate = state.register(17, ValueCompression.ENABLED);
        when(members.getMemberConfigMap(2)).thenReturn(null);
        state.update();
        assertFalse(gate.getAsBoolean());
        when(members.getMemberConfigMap(2)).thenReturn(peer);
        peer.put(OWNERSHIP, OWNERSHIP_DISABLED);
        state.update();
        assertTrue(gate.getAsBoolean());
        }

    @Test
    public void shouldOnlyCompressNewWritesAfterAgreement()
        {
        Binary value = new Binary(new byte[8192]);
        var heap = new CompressedLocalCache(ValueCompression.ENABLED);
        heap.setJournalWriteGate(state.register(17, ValueCompression.ENABLED));
        state.update();
        heap.put(Binary.FALSE, value);
        assertFalse(heap.snapshot(Binary.FALSE).value().isCompressed());
        peer.put(READER, FORMAT);
        peer.put(REQUIRED, true);
        peer.put(WRITER + 17, local.get(WRITER + 17));
        state.update();
        heap.put(Binary.TRUE, value);
        assertTrue(heap.snapshot(Binary.TRUE).value().isCompressed());
        assertFalse(heap.snapshot(Binary.FALSE).value().isCompressed());
        state.unregister(17);
        assertEquals(value, heap.get(Binary.TRUE));
        }

    private final PartitionedService service = mock(PartitionedService.class);
    private final ServiceMemberSet members = mock(ServiceMemberSet.class);
    private final ObservableHashMap local = new ObservableHashMap();
    private final ObservableHashMap peer = new ObservableHashMap();
    private final JournalPersistenceEnvironment environment = mock(JournalPersistenceEnvironment.class);
    private JournalActivation state;
    }
