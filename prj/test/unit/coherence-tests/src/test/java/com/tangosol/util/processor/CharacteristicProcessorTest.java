/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util.processor;

import com.tangosol.io.pof.ConfigurablePofContext;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.InvocableMap.Entry;
import com.tangosol.util.InvocableMap.EntryProcessor;
import com.tangosol.util.InvocableMapHelper;
import com.tangosol.util.Processors;
import com.tangosol.util.extractor.IdentityExtractor;

import org.junit.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.tangosol.util.InvocableMap.EntryProcessor.*;
import static com.tangosol.util.Processors.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Processor characteristics, composition and wire round trips.
 *
 * @author Aleks Seovic  2027.01.01
 * @since 27.01
 */
public class CharacteristicProcessorTest
    {
    @Test
    public void shouldComposeWithoutNestingOrReplacingUnrelatedWrappers()
        {
        EntryProcessor<Integer, Integer, Integer> plain = Entry::getValue;
        assertEquals(0, plain.characteristics());
        assertFalse(plain.isByMember());
        assertFalse(plain.isByPartition());
        assertFalse(plain.isReadOnly());

        var priority = new PriorityProcessor<>(plain);
        for (var decorated : java.util.List.of(readOnly(byMember(priority)), byMember(readOnly(priority)),
                byPartition(readOnly(priority)), readOnly(byPartition(priority))))
            {
            assertTrue(decorated.isReadOnly());
            assertNotEquals(decorated.isByMember(), decorated.isByPartition());
            assertSame(priority, ((CharacteristicProcessor<?, ?, ?>) decorated).getProcessor());
            assertSame(decorated, readOnly(decorated));
            assertSame(decorated, decorated.isByMember() ? byMember(decorated) : byPartition(decorated));
            assertEquals(decorated.characteristics(), new PriorityProcessor<>(decorated).characteristics());
            }
        }

    @Test
    public void shouldRespectDeclarationsAndRejectConflicts()
        {
        var partition = new Declared(BY_PARTITION | 0x100);
        var member    = new Declared(BY_MEMBER);
        var both      = new Declared(BY_MEMBER | BY_PARTITION);
        assertSame(partition, byPartition(partition));
        assertSame(member, byMember(member));
        assertEquals(READ_ONLY | BY_PARTITION | 0x100, readOnly(partition).characteristics());
        assertThrows(IllegalArgumentException.class, () -> byPartition(member));
        assertThrows(IllegalArgumentException.class, () -> byMember(partition));
        assertThrows(IllegalArgumentException.class, () -> byMember(byPartition(e -> e.getKey())));
        assertThrows(IllegalArgumentException.class, () -> byPartition(readOnly(byMember(e -> e.getKey()))));
        assertThrows(IllegalArgumentException.class, () -> readOnly(both));
        assertThrows(IllegalArgumentException.class, () -> byMember(both));
        assertThrows(IllegalArgumentException.class, () -> InvocableMapHelper.isReadOnlyProcessor(both));
        }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldDelegateBothMethodsAndPreserveTheWorkingSet()
        {
        EntryProcessor<Integer, Integer, Integer> delegate = mock(EntryProcessor.class);
        Entry<Integer, Integer> entry = mock(Entry.class);
        Set<Entry<Integer, Integer>> entries = new HashSet<>(Set.of(entry));
        Map<Integer, Integer> result = Map.of(1, 2);
        when(delegate.process(entry)).thenReturn(2);
        when(delegate.processAll(same(entries))).thenAnswer(call ->
            {
            assertTrue(entries.remove(entry));
            return result;
            });
        var decorated = readOnly(byPartition(delegate));
        assertEquals(Integer.valueOf(2), decorated.process(entry));
        assertSame(result, decorated.processAll(entries));
        assertTrue(entries.isEmpty());
        verify(delegate).processAll(same(entries));
        }

    @Test
    public void shouldRoundTripBothSerializers()
        {
        EntryProcessor<Integer, Integer, Integer> extract = Processors.extract(IdentityExtractor.INSTANCE);
        var agent = byPartition(readOnly(extract));
        ConfigurablePofContext pof = new ConfigurablePofContext("coherence-pof-config.xml");
        EntryProcessor<?, ?, ?> lite = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(agent));
        EntryProcessor<?, ?, ?> portable = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(agent, pof), pof);
        for (var copy : java.util.List.of(lite, portable))
            {
            assertEquals(READ_ONLY | BY_PARTITION, copy.characteristics());
            assertEquals(extract, ((CharacteristicProcessor<?, ?, ?>) copy).getProcessor());
            }
        }

    private record Declared(int characteristics) implements EntryProcessor<Integer, Integer, Integer>
        {
        @Override
        public Integer process(Entry<Integer, Integer> entry)
            {
            return entry.getValue();
            }
        }
    }
