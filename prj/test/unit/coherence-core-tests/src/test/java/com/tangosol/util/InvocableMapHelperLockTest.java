/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util;

import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;

import org.junit.Test;

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests that a failed key in {@link InvocableMapHelper#lockAll} restarts the
 * attempt instead of returning a partial lock set.
 *
 * @author Sebastien Tardif  2027.01.01
 * @since 27.01
 */
public class InvocableMapHelperLockTest
    {
    @Test
    public void testLockAllReturnsNullWhenMiddleKeyFails()
        {
        SelectiveLockMap map = new SelectiveLockMap("b");

        List listLocked = InvocableMapHelper.lockAll(map, orderedKeys(), 0L);

        assertNull(listLocked);
        assertTrue(map.lockedKeys().isEmpty());
        }

    @Test
    public void testLockAllReturnsEveryKey()
        {
        SelectiveLockMap map = new SelectiveLockMap();

        List listLocked = InvocableMapHelper.lockAll(map, orderedKeys(), 0L);

        assertEquals(3, listLocked.size());
        assertTrue(map.lockedKeys().containsAll(orderedKeys()));
        InvocableMapHelper.unlockAll(map, listLocked);
        assertTrue(map.lockedKeys().isEmpty());
        }

    @Test
    public void testRetryWaitsForFailedKeyFirst()
        {
        SelectiveLockMap map = new SelectiveLockMap("b");

        List listLocked = InvocableMapHelper.lockAll(map, orderedKeys(), 25L);

        // the second attempt locks b, a, c and returns them in reverse order
        assertEquals(Arrays.asList("c", "a", "b"), listLocked);
        assertEquals(orderedKeys(), map.lockedKeys());
        InvocableMapHelper.unlockAll(map, listLocked);
        assertTrue(map.lockedKeys().isEmpty());
        }

    @Test
    public void testInvokeAllLockedDoesNotBatchAPartialLock()
        {
        SelectiveLockMap map = new SelectiveLockMap("b");
        RecordingProcessor processor = new RecordingProcessor(map);
        Set<Entry<String, String>> setEntries = new LinkedHashSet<>();
        setEntries.add(new InvocableMapHelper.SimpleEntry<>("a", "a"));
        setEntries.add(new InvocableMapHelper.SimpleEntry<>("b", "b"));
        setEntries.add(new InvocableMapHelper.SimpleEntry<>("c", "c"));

        Map<String, String> result = InvocableMapHelper.invokeAllLocked(map, setEntries, processor);

        assertFalse(processor.wasBatchedWithPartialLock());
        assertEquals(orderedKeys(), result.keySet());
        assertEquals(3, processor.m_cIndividual);
        assertTrue(map.lockedKeys().isEmpty());
        }

    private static Set<String> orderedKeys()
        {
        Set<String> setKeys = new LinkedHashSet<>();
        setKeys.add("a");
        setKeys.add("b");
        setKeys.add("c");
        return setKeys;
        }

    /**
     * A map whose non-blocking lock calls fail for one named key.
     */
    private static class SelectiveLockMap
            extends AbstractMap<String, String>
            implements ConcurrentMap<String, String>
        {
        private final String m_sFailKey;
        private final Set<String> m_setLocked = new HashSet<>();

        private SelectiveLockMap()
            {
            this(null);
            }

        private SelectiveLockMap(String sFailKey)
            {
            m_sFailKey = sFailKey;
            }

        @Override
        public boolean lock(Object oKey, long cWait)
            {
            if (cWait == 0L && oKey.equals(m_sFailKey))
                {
                return false;
                }
            m_setLocked.add((String) oKey);
            return true;
            }

        @Override
        public boolean lock(Object oKey)
            {
            return lock(oKey, 0L);
            }

        @Override
        public boolean unlock(Object oKey)
            {
            return m_setLocked.remove(oKey);
            }

        private Set<String> lockedKeys()
            {
            return m_setLocked;
            }

        @Override
        public Set<Map.Entry<String, String>> entrySet()
            {
            return Collections.emptySet();
            }
        }

    /**
     * Records a batch invocation that ran without every key locked.
     */
    private static class RecordingProcessor
            implements EntryProcessor<String, String, String>
        {
        private final SelectiveLockMap m_map;
        private boolean m_fPartialBatch;
        private int m_cIndividual;

        private RecordingProcessor(SelectiveLockMap map)
            {
            m_map = map;
            }

        @Override
        public String process(Entry<String, String> entry)
            {
            assertEquals(Collections.singleton(entry.getKey()), m_map.lockedKeys());
            m_cIndividual++;
            return entry.getKey();
            }

        @Override
        public Map<String, String> processAll(Set<? extends Entry<String, String>> setEntries)
            {
            m_fPartialBatch = m_map.lockedKeys().size() != setEntries.size();
            return Collections.emptyMap();
            }

        private boolean wasBatchedWithPartialLock()
            {
            return m_fPartialBatch;
            }
        }
    }
