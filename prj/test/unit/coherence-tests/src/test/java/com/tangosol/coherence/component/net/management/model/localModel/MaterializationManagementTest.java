/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.net.management.model.localModel;

import com.tangosol.internal.net.MessageComponent;
import com.tangosol.internal.util.VersionHelper;

import com.tangosol.io.ByteArrayWriteBuffer;
import com.tangosol.io.WrapperBufferInput;
import com.tangosol.io.WrapperBufferOutput;

import org.junit.Test;

import java.util.Map;
import java.util.function.IntPredicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Verify the actual version-aware snapshot boundary, not just the version predicate. */
public class MaterializationManagementTest
    {
    @Test
    public void restrictAllMutations()
        {
        StorageManagerModel model = new StorageManagerModel();
        model.set_ReadOnly(true);
        assertFalse(model.isMaterializationCacheEnabled());
        assertThrows(SecurityException.class, model::resetStatistics);
        assertThrows(SecurityException.class, model::clearMaterializationCache);
        assertThrows(SecurityException.class, model::warmUpMaterializationCache);
        assertThrows(SecurityException.class, () -> model.resizeMaterializationCache(1));
        }

    @Test
    public void versionedSnapshots() throws Exception
        {
        for (int version : new int[]{VersionHelper.encodeVersion(26, 1, 0, 0, 0),
                VersionHelper.encodeVersion(26, 10, 0), VersionHelper.encodeVersion(15, 0, 0, 26, 32)})
            {
            assertFalse(roundTrip(version, true).containsKey("MaterializationCacheEnabled"));
            }
        for (int version : new int[]{VersionHelper.encodeVersion(27, 1, 0, 0, 0),
                VersionHelper.encodeVersion(27, 1, 0), VersionHelper.encodeVersion(15, 0, 0, 27, 0)})
            {
            Map snap = roundTrip(version, true);
            assertEquals(true, snap.get("MaterializationCacheEnabled"));
            assertEquals("lazy", snap.get("MaterializationCachePopulation"));
            assertEquals(42L, snap.get("MaterializationCacheHits"));
            assertEquals(7L, snap.get("MaterializationCachePrivateConversions"));
            assertEquals(false, roundTrip(version, false).get("MaterializationCacheEnabled"));
            }
        }

    private static Map roundTrip(int version, boolean enabled) throws Exception
        {
        MessageComponent message = mock(MessageComponent.class);
        when(message.isSenderCompatible(org.mockito.ArgumentMatchers.any(IntPredicate.class)))
                .thenAnswer(call -> call.<IntPredicate>getArgument(0).test(version));
        when(message.isRecipientCompatible(org.mockito.ArgumentMatchers.any(IntPredicate.class)))
                .thenAnswer(call -> call.<IntPredicate>getArgument(0).test(version));
        ByteArrayWriteBuffer buffer = new ByteArrayWriteBuffer(512);
        var out = new WrapperBufferOutput.VersionAwareBufferOutput(buffer.getBufferOutput(), message);
        StorageManagerModel source = new StorageManagerModel()
            {
            public boolean isMaterializationCacheEnabled() { return enabled; }
            public String getMaterializationCachePopulation() { return "lazy"; }
            public long getMaterializationCacheHits() { return 42L; }
            public long getMaterializationCachePrivateConversions() { return 7L; }
            };
        source.writeExternal(out);
        out.writeInt(1234567);
        var in = new WrapperBufferInput.VersionAwareBufferInput(buffer.getReadBuffer().getBufferInput(), null, message);
        StorageManagerModel target = new StorageManagerModel();
        target.readExternal(in);
        assertEquals(1234567, in.readInt());
        return target.get_SnapshotMap();
        }
    }
