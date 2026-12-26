/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.partitionedCache;

import com.tangosol.coherence.component.util.daemon.queueProcessor.service.grid.partitionedService.PartitionedCache.PartialMapResponse;
import com.tangosol.util.Binary;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A local split invokeAll response retains the original slots of rejected jobs.
 */
public class BinaryMapPartialResultsTest
    {
    @Test
    public void shouldKeepLaterResultsWhenEarlierPartitionsAreRetried()
        {
        Binary key1 = new Binary(new byte[] {1});
        Binary key2 = new Binary(new byte[] {2});
        Binary key3 = new Binary(new byte[] {3});
        Binary done = new Binary(new byte[] {42});

        PartialMapResponse local = new PartialMapResponse();
        local.setKey(new Binary[] {key1, null, key3});
        local.setValue(new Binary[] {done, null, done});
        local.setSize(2);

        PartialMapResponse retry = new PartialMapResponse();
        retry.setKey(new Binary[] {key2});
        retry.setValue(new Binary[] {done});
        retry.setSize(1);

        assertEquals(Map.of(key1, done, key2, done, key3, done),
                new BinaryMap().mergePartialMapResponse(List.of(local, retry)));
        }

    @Test
    public void shouldIgnoreEmptyResponsesAndNullResults()
        {
        PartialMapResponse local = new PartialMapResponse();
        local.setKey(new Binary[] {null, new Binary(new byte[] {1})});
        local.setValue(new Binary[2]);
        local.setSize(1);
        assertTrue(new BinaryMap().mergePartialMapResponse(List.of(new PartialMapResponse(), local)).isEmpty());
        }
    }
