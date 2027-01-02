/*
 * Copyright (c) 2027, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.util.filter;

import com.tangosol.internal.util.UnsafeSubSet;
import com.tangosol.net.BackingMapManagerContext;
import com.tangosol.net.partition.PartitionSet;
import com.tangosol.util.Filter;
import com.tangosol.util.InvocableMap;
import com.tangosol.util.InvocableMapHelper;
import com.tangosol.util.SimpleMapEntry;
import com.tangosol.util.SimpleMapIndex;
import com.tangosol.util.extractor.IdentityExtractor;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Regression checks for index candidates containing keys absent from storage.
 *
 * @author Aleks Seovic  2027.01.02
 * @since 27.01
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class InKeySetFilterIndexTest
    {
    @Test
    public void shouldRejectAbsentKeyWithAlwaysFilter()
        {
        assertMembership(AlwaysFilter.INSTANCE, Collections.emptyMap());
        }

    @Test
    public void shouldRejectAbsentKeyWithoutInnerFilter()
        {
        assertMembership(null, Collections.emptyMap());
        }

    @Test
    public void shouldRejectAbsentKeyWithPresentFilter()
        {
        assertMembership(PresentFilter.INSTANCE, Collections.emptyMap());
        }

    @Test
    public void shouldPreserveUnindexedPredicate()
        {
        Filter filter = (Filter<String>) value -> "match".equals(value);
        Set keys = candidates();
        Filter remaining = new InKeySetFilter(filter, requested()).applyIndex(Collections.emptyMap(), keys);
        assertTrue(matches(remaining, true, "match"));
        assertFalse(matches(remaining, true, "other"));
        assertFalse(matches(remaining, false, "match"));
        }

    @Test
    public void shouldCheckPresenceAfterFullIndexMatch()
        {
        SimpleMapIndex index = new SimpleMapIndex(IdentityExtractor.INSTANCE, false, null, null);
        index.insert(new SimpleMapEntry("present", null));
        index.insert(new SimpleMapEntry("absent", null));
        assertMembership(new EqualsFilter(IdentityExtractor.INSTANCE, null),
                Collections.singletonMap(IdentityExtractor.INSTANCE, index));
        }

    @Test
    public void shouldPreservePresenceThroughAndFilter()
        {
        Set keys = candidates();
        Filter remaining = new AndFilter(new InKeySetFilter(AlwaysFilter.INSTANCE, requested()),
                AlwaysFilter.INSTANCE).applyIndex(Collections.emptyMap(), keys);
        assertTrue(matches(remaining, true, null));
        assertFalse(matches(remaining, false, null));
        }

    @Test
    public void shouldKeepEmptyRestrictionEmpty()
        {
        Set keys = candidates();
        new InKeySetFilter(AlwaysFilter.INSTANCE, Collections.emptySet()).applyIndex(Collections.emptyMap(), keys);
        assertTrue(keys.isEmpty());
        }

    @Test
    public void shouldNotModifyRequestedKeys()
        {
        Set requested = Collections.unmodifiableSet(new HashSet(Arrays.asList("present", "absent")));
        new InKeySetFilter(AlwaysFilter.INSTANCE, requested).applyIndex(Collections.emptyMap(), candidates());
        assertEquals(requested(), requested);
        }

    private void assertMembership(Filter filter, Map indexes)
        {
        Set keys = candidates();
        Filter remaining = new InKeySetFilter(filter, requested()).applyIndex(indexes, keys);
        assertTrue(keys.contains("present"));
        assertTrue(matches(remaining, true, null));
        assertFalse("A missing entry must not match", matches(remaining, false, null));
        }

    private Set candidates()
        {
        BackingMapManagerContext context = mock(BackingMapManagerContext.class);
        when(context.getKeyPartition(any())).thenReturn(0);
        PartitionSet partitions = new PartitionSet(257);
        partitions.add(0);
        return new UnsafeSubSet(new HashSet(Collections.singleton("present")), context, partitions);
        }

    private Set requested()
        {
        return new HashSet(Arrays.asList("present", "absent"));
        }

    private boolean matches(Filter remaining, boolean present, Object value)
        {
        InvocableMap.Entry entry = mock(InvocableMap.Entry.class);
        when(entry.isPresent()).thenReturn(present);
        when(entry.getValue()).thenReturn(value);
        return remaining == null || InvocableMapHelper.evaluateEntry(remaining, entry);
        }
    }
