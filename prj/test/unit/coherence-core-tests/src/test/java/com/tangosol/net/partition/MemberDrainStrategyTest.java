/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.net.partition;

import com.tangosol.net.Member;
import com.tangosol.net.PartitionedService;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Drain placement must retain copies when topology or the attempt blocks progress.
 *
 * @author Aleks Seovic  2026.11.06
 * @since 27.01
 */
public class MemberDrainStrategyTest
    {
    @Test
    public void shouldSnapshotDrainConstraints()
        {
        Member member = mock(Member.class);
        Set<Member> members = new LinkedHashSet<>(Set.of(member));
        var context = new DrainContext(members, false, SimpleStrategyMBean.HAStatus.MACHINE_SAFE);
        members.clear();
        assertEquals(Set.of(member), context.getDrainingMembers());
        assertThrows(UnsupportedOperationException.class, () -> context.getDrainingMembers().clear());
        assertFalse(context.isEvacuationAllowed());
        assertEquals(SimpleStrategyMBean.HAStatus.MACHINE_SAFE, context.getRequiredStrength());
        }

    @Test
    public void shouldEvacuatePrimaryWithACompleteFinalReplicaSet()
        {
        Fixture fixture = new Fixture(3, new int[] {1, 2}, true);
        fixture.analyze();
        assertEquals(1, fixture.suggestions.size());
        Ownership goal = fixture.suggestions.get(0);
        assertEquals(2, goal.getPrimaryOwner());
        assertEquals(3, goal.getOwner(1));
        assertArrayEquals(new int[] {1, 2}, fixture.current.getOwners());
        }

    @Test
    public void shouldReplaceDrainingBackup()
        {
        Fixture fixture = new Fixture(3, new int[] {2, 1}, true);
        fixture.analyze();
        assertArrayEquals(new int[] {2, 3}, fixture.suggestions.get(0).getOwners());
        }

    @Test
    public void shouldKeepExistingReplicasWhenSurvivorsCannotSustainBackups()
        {
        Fixture fixture = new Fixture(2, new int[] {1, 2}, true);
        fixture.analyze();
        assertTrue(fixture.suggestions.isEmpty());
        }

    @Test
    public void shouldPauseEvacuationAfterTimeout()
        {
        Fixture fixture = new Fixture(3, new int[] {1, 2}, false);
        fixture.analyze();
        assertTrue(fixture.suggestions.isEmpty());
        }

    @Test
    public void shouldRepairMissingBackupWhileEvacuationIsPaused()
        {
        Fixture fixture = new Fixture(2, new int[] {1, 0}, false);
        fixture.analyze();
        assertArrayEquals(new int[] {1, 2}, fixture.suggestions.get(0).getOwners());
        }

    @Test
    public void shouldRepairWeakCopyWithoutEvacuatingPausedPrimary()
        {
        Fixture fixture = new Fixture(3, new int[] {1, 2}, false);
        when(fixture.manager.getMember(2).getMachineId()).thenReturn(1);
        fixture.analyze();
        assertArrayEquals(new int[] {1, 3}, fixture.suggestions.get(0).getOwners());
        }

    @Test
    public void shouldRepairAllWeakCopiesBeforeEvacuation()
        {
        Fixture fixture = new Fixture(5, new int[] {1, 2, 3}, true);
        when(fixture.manager.getMember(2).getMachineId()).thenReturn(1);
        when(fixture.manager.getMember(3).getMachineId()).thenReturn(1);
        fixture.analyze();
        assertArrayEquals(new int[] {1, 4, 5}, fixture.suggestions.get(0).getOwners());
        }

    @Test
    public void shouldKeepWeakBackupUntilSaferMemberIsAvailable()
        {
        Fixture fixture = new Fixture(3, new int[] {1, 2}, false);
        when(fixture.manager.getMember(2).getMachineId()).thenReturn(1);
        when(fixture.manager.getMember(3).getMachineId()).thenReturn(1);
        fixture.analyze();
        assertTrue(fixture.suggestions.isEmpty());
        }

    @Test
    public void shouldPreserveEveryConfiguredBackup()
        {
        Fixture fixture = new Fixture(4, new int[] {1, 2, 3}, true);
        fixture.analyze();
        Ownership goal = fixture.suggestions.get(0);
        Set<Integer> copies = new LinkedHashSet<>();
        for (int owner : goal.getOwners())
            {
            assertTrue(owner > 1);
            assertTrue(copies.add(owner));
            }
        assertEquals(3, copies.size());
        }

    @Test
    public void shouldRequireExplicitQualificationOfCustomSubclasses()
        {
        assertTrue(new SimpleAssignmentStrategy().isMemberDrainSupported());
        assertFalse(new Strategy().isMemberDrainSupported());
        }

    private static class Strategy extends SimpleAssignmentStrategy
        {
        void bind(DistributionManager manager) { m_manager = manager; }
        }

    private static class Fixture
        {
        Fixture(int members, int[] owners, boolean allowed)
            {
            current = new Ownership(owners.length - 1);
            for (int index = 0; index < owners.length; index++)
                {
                current.setOwner(index, owners[index]);
                }
            PartitionedService service = mock(PartitionedService.class);
            when(service.getBackupCount()).thenReturn(owners.length - 1);
            when(service.getPartitionCount()).thenReturn(1);
            when(manager.getService()).thenReturn(service);
            Set<Member> all = new LinkedHashSet<>();
            for (int id = 1; id <= members; id++)
                {
                Member member = mock(Member.class);
                when(member.getId()).thenReturn(id);
                when(member.getMachineId()).thenReturn(id);
                when(member.getRackName()).thenReturn("rack");
                when(member.getSiteName()).thenReturn("site");
                when(manager.getMember(id)).thenReturn(member);
                all.add(member);
                }
            when(manager.getOwnershipMembers()).thenReturn(all);
            when(manager.getOwnershipLeavingMembers()).thenReturn(Set.of());
            when(manager.getDrainContext()).thenReturn(new DrainContext(Set.of(all.iterator().next()),
                    allowed, SimpleStrategyMBean.HAStatus.MACHINE_SAFE));
            when(manager.getPartitionOwnership(0)).thenReturn(current);
            when(manager.getOwnedPartitions(any(), anyInt())).thenAnswer(invocation ->
                {
                Member member = invocation.getArgument(0);
                int index = invocation.getArgument(1);
                PartitionSet parts = new PartitionSet(1);
                if (current.getOwner(index) == member.getId())
                    {
                    parts.add(0);
                    }
                return parts;
                });
            doAnswer(invocation ->
                {
                suggestions.add((Ownership) ((Ownership) invocation.getArgument(1)).clone());
                return null;
                }).when(manager).suggest(any(), any());
            strategy.bind(manager);
            }

        void analyze() { strategy.analyzeDistribution(); }
        final DistributionManager manager = mock(DistributionManager.class);
        final Strategy strategy = new Strategy();
        final Ownership current;
        final List<Ownership> suggestions = new ArrayList<>();
        }
    }
