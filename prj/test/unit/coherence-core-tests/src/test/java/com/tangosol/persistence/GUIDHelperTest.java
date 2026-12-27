/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence;

import com.oracle.coherence.common.base.Logger;

import com.oracle.coherence.persistence.PersistentStoreInfo;

import com.tangosol.io.pof.PortableObjectSerializer;
import com.tangosol.io.pof.SimplePofContext;

import com.tangosol.net.ConfigurableQuorumPolicy.MembershipQuorumPolicy.QuorumRule;
import com.tangosol.net.ConfigurableQuorumPolicy.PartitionedCacheQuorumPolicy;
import com.tangosol.net.Member;
import com.tangosol.net.PartitionedService.PartitionRecoveryAction;
import com.tangosol.net.internal.QuorumInfo;

import com.tangosol.net.partition.PartitionSet;

import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.UID;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import java.util.Collections;
import java.util.Date;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.*;

import static org.mockito.Mockito.*;

/**
 * UnitTests for GUIDHelper.
 *
 * @author rhl 2012.07.09
 */
public class GUIDHelperTest
    {
    @Test
    public void testJournalRecoveryPrefersPopulatedBackup()
        {
        PersistentStoreInfo empty     = new PersistentStoreInfo("0-1-ff-1", true);
        PersistentStoreInfo populated = new PersistentStoreInfo("1-1-ff-1", false);
        PersistentStoreInfo untouched = new PersistentStoreInfo("2-1-ff-1", true);
        PersistentStoreInfo[] active = GUIDHelper.getJournalRecoveryPrimaries(
                new PersistentStoreInfo[] {empty, populated, untouched},
                new PersistentStoreInfo[] {new PersistentStoreInfo(empty.getId(), false),
                        new PersistentStoreInfo("1-2-ab-2", false), new PersistentStoreInfo("2-2-ab-2", true)});

        assertEquals(1, active.length);
        assertEquals(untouched.getId(), active[0].getId());
        assertTrue(active[0].isEmptyPrimary());
        }

    @Test
    public void testJournalRecoveryKeepsEqualOrNewerPopulatedPrimary()
        {
        PersistentStoreInfo equal = new PersistentStoreInfo("0-3-ff-1", false);
        PersistentStoreInfo newer = new PersistentStoreInfo("1-4-ff-1", false);
        PersistentStoreInfo[] active = GUIDHelper.getJournalRecoveryPrimaries(
                new PersistentStoreInfo[] {equal, newer},
                new PersistentStoreInfo[] {new PersistentStoreInfo("0-3-ab-2", false),
                        new PersistentStoreInfo("1-3-ab-2", false)});

        assertArrayEquals(new PersistentStoreInfo[] {equal, newer}, active);
        }

    @Test
    public void testEmptyRemoteCopyCannotRecoverOrInvalidatePopulatedJournalStore()
        {
        Member emptyMember = getMockMember(1);
        Member dataMember  = getMockMember(2);
        String guid        = "0-2-ff-1";
        GUIDHelper.GUIDResolver resolver = new GUIDHelper.GUIDResolver(1, true);

        resolver.registerStoreInfo(emptyMember, new PersistentStoreInfo[] {new PersistentStoreInfo(guid, true)});
        resolver.registerStoreInfo(dataMember, new PersistentStoreInfo[] {new PersistentStoreInfo(guid, false)});

        assertTrue(resolver.resolve().get(dataMember).contains(0));
        assertTrue(resolver.resolve().get(emptyMember).isEmpty());
        assertTrue(resolver.getInvalidGUIDs().isEmpty());
        }

    @Test
    public void testOnlyLastPrimaryCanConfirmEmptyJournalPartition()
        {
        GUIDHelper.GUIDResolver resolver = new GUIDHelper.GUIDResolver(5);
        PartitionSet all = new PartitionSet(5);
        all.fill();
        resolver.registerStoreInfo(getMockMember(1), new PersistentStoreInfo[] {
                PersistentStoreInfo.emptyPrimary("0-2-ff-1"),
                new PersistentStoreInfo("1-2-ff-1", true),
                PersistentStoreInfo.emptyPrimary("2-1-ff-1"),
                PersistentStoreInfo.emptyPrimary("3-2-ff-2"),
                new PersistentStoreInfo("4-2-ff-1", false)});

        PartitionSet ambiguous = new PartitionSet(5);
        for (int i = 0; i < 4; i++)
            {
            ambiguous.add(i);
            }
        assertEquals(ambiguous, resolver.getUnconfirmedEmptyPartitions(all, null));

        QuorumInfo quorum = mock(QuorumInfo.class);
        when(quorum.getOwners()).thenReturn(new int[] {1, 1, 1, 1, 1});
        when(quorum.getVersions()).thenReturn(new int[] {2, 2, 2, 2, 2});
        ambiguous.remove(0);
        assertEquals(ambiguous, resolver.getUnconfirmedEmptyPartitions(all, quorum));

        resolver.registerStoreInfo(getMockMember(2), new PersistentStoreInfo[] {
                new PersistentStoreInfo("1-3-ab-2", false)});
        ambiguous.remove(1);
        assertEquals(ambiguous, resolver.getUnconfirmedEmptyPartitions(all, quorum));
        }

    @Test
    public void testBackupOnlyInventoryIsDistinctFromFreshDeployment()
        {
        GUIDHelper.GUIDResolver resolver = new GUIDHelper.GUIDResolver(1);
        PartitionSet all = new PartitionSet(1);
        all.fill();
        assertTrue(resolver.getUnresolvedPartitions().isFull());
        assertTrue(resolver.getUnconfirmedEmptyPartitions(all, null).isEmpty());

        resolver.registerStoreInfo(getMockMember(1),
                new PersistentStoreInfo[] {new PersistentStoreInfo("0-1-ff-1", true)});
        assertTrue(resolver.getUnresolvedPartitions().isEmpty());
        assertEquals(all, resolver.getUnconfirmedEmptyPartitions(all, null));
        }

    @Test
    public void testExplicitQuorumCannotAuthorizeAnEmptyJournalPlaceholder()
        {
        var policy = new PartitionedCacheQuorumPolicy(new QuorumRule[] {
                new QuorumRule(PartitionedCacheQuorumPolicy.MASK_RECOVER, 2)}, null)
            {
            boolean allows(PartitionRecoveryAction action)
                {
                return checkRecoveryMembership(action) == null;
                }
            };

        PartitionSet all = new PartitionSet(1);
        all.fill();
        GUIDHelper.GUIDResolver resolver = new GUIDHelper.GUIDResolver(1, true);
        PartitionRecoveryAction action = new PartitionRecoveryAction(all, resolver, null);

        assertTrue("fresh deployment", policy.allows(action));
        Member one = getMockMember(1);
        Member two = getMockMember(2);
        resolver.registerStoreInfo(one, new PersistentStoreInfo[] {new PersistentStoreInfo("0-1-ff-1", true)});
        resolver.registerStoreInfo(two, new PersistentStoreInfo[] {PersistentStoreInfo.emptyPrimary("0-1-ab-2")});
        assertFalse("two reports without ownership evidence", policy.allows(action));
        resolver.registerStoreInfo(two, new PersistentStoreInfo[] {new PersistentStoreInfo("0-2-ab-2", false)});
        assertTrue("populated copy available", policy.allows(action));
        }

    @Test
    public void testEmptyPrimaryWireCompatibility() throws Exception
        {
        String              id   = "0-2-ff-1";
        PersistentStoreInfo info = PersistentStoreInfo.emptyPrimary(id);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        info.writeExternal(out);
        DataInputStream oldReader = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(id, oldReader.readUTF());
        assertTrue(oldReader.readBoolean());
        assertEquals(-1, oldReader.read());

        PersistentStoreInfo copy = new PersistentStoreInfo();
        copy.readExternal(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertTrue(copy.isEmptyPrimary());

        bytes.reset();
        out.writeUTF(id);
        out.writeBoolean(true);
        copy.readExternal(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertTrue(copy.isEmpty());
        assertFalse(copy.isEmptyPrimary());

        SimplePofContext pof = new SimplePofContext();
        pof.registerUserType(1000, PersistentStoreInfo.class, new PortableObjectSerializer(1000));
        PersistentStoreInfo pofCopy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(info, pof), pof);
        assertEquals(id, pofCopy.getId());
        assertTrue(pofCopy.isEmptyPrimary());
        }

    @Test
    public void testJournalGlobalPrimarySurvivesLocalVersionPruning()
        {
        var primary = new PersistentStoreInfo("0-1-a-1", false);
        assertArrayEquals(new PersistentStoreInfo[]{primary}, GUIDHelper.getJournalRecoveryPrimaries(
                new PersistentStoreInfo[]{primary}, new PersistentStoreInfo[]{
                        new PersistentStoreInfo("0-2-b-2", false)}));
        }

    @Test
    public void testJournalSelectsPhysicalPrimaryForGlobalMetadata()
        {
        for (String backupGuid : new String[]{"0-1-a-1", "0-2-b-2"})
            {
            Member primary = getMockMember(1);
            Member backup = getMockMember(2);
            var resolver = new GUIDHelper.GUIDResolver(1, true);
            resolver.registerStoreInfo(primary, new PersistentStoreInfo[]{new PersistentStoreInfo("0-1-a-1", false)});
            resolver.registerStoreInfo(backup, new PersistentStoreInfo[]{new PersistentStoreInfo(backupGuid, false)});
            var data = new com.tangosol.util.Binary(new byte[32]);
            resolver.registerJournalEvidence(1, java.util.List.of(
                    new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate("0-1-a-1", false, data, data)));
            resolver.registerJournalEvidence(2, java.util.List.of(
                    new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate(backupGuid, true, data, data)));
            assertEquals("0-1-a-1", resolver.getNewestGUID(0));
            assertTrue(resolver.resolve().get(primary).contains(0));
            assertTrue(resolver.resolve().get(backup).isEmpty());
            }
        }

    @Test
    public void testUnknownNewerPrimaryCannotBeBypassedByMetadataPreference()
        {
        Member older = getMockMember(1);
        Member newer = getMockMember(2);
        var resolver = new GUIDHelper.GUIDResolver(1, true);
        resolver.registerStoreInfo(older, new PersistentStoreInfo[]{new PersistentStoreInfo("0-1-a-1", false)});
        resolver.registerStoreInfo(newer, new PersistentStoreInfo[]{new PersistentStoreInfo("0-2-b-2", false)});
        resolver.registerJournalEvidence(1, java.util.List.of(
                new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate("0-1-a-1",
                        new com.tangosol.util.Binary(new byte[32]))));
        resolver.registerJournalEvidence(2, java.util.List.of(
                new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate("0-2-b-2", null)));
        assertEquals("0-2-b-2", resolver.getNewestGUID(0));
        assertTrue(resolver.resolve().get(newer).contains(0));
        assertTrue(resolver.resolve().get(older).isEmpty());
        }

    @Test
    public void testRecoveryVersionIncludesUnprunedBackupGenerations()
        {
        var resolver = new GUIDHelper.GUIDResolver(2, true);
        resolver.registerStoreInfo(getMockMember(1), new PersistentStoreInfo[]{
                new PersistentStoreInfo("0-1-a-1", false), new PersistentStoreInfo("1-7-a-1", false)});
        var data = new com.tangosol.util.Binary(new byte[32]);
        resolver.registerJournalEvidence(1, java.util.List.of(
                new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate("0-1-a-1", false, data)));
        resolver.registerJournalEvidence(2, java.util.List.of(
                new com.tangosol.io.journal2.JournalRecoveryGuard.Candidate("0-64-b-2", true, data)));
        assertEquals("0-1-a-1", resolver.getNewestGUID(0));
        assertArrayEquals(new int[]{100, 7}, resolver.getRecoveryVersions(
                new String[]{"0-1-a-1", "1-7-a-1"}));
        }

    @Test
    public void testGenerateGUID()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID1 = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        String sGUID = String.format("%d-%x-%x-%d", 42, 17742L, ldt,
                member1.getId());
        assertEquals(sGUID, sGUID1);

        Member member2 = getMockMember(2);

        String sGUID2 = GUIDHelper.generateGUID(0, 0L, ldt, member2);

        sGUID = String.format("%d-%x-%x-%d", 0, 0L, ldt,
                member2.getId());
        assertEquals(sGUID, sGUID2);
        }

    @Test
    public void testValidateGUID()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        assertTrue (GUIDHelper.validateGUID(sGUID));
        assertFalse(GUIDHelper.validateGUID(null));
        assertFalse(GUIDHelper.validateGUID("foobar"));
        assertTrue (GUIDHelper.validateGUID("1-1-1-1"));
        assertFalse(GUIDHelper.validateGUID("g-1-1-1"));
        assertFalse(GUIDHelper.validateGUID("1-g-1-1"));
        assertFalse(GUIDHelper.validateGUID("1-1-g-1"));
        assertFalse(GUIDHelper.validateGUID("1-1-1-g"));
        }

    @Test
    public void testGetPartition()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID1 = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        assertEquals(42, GUIDHelper.getPartition(sGUID1));

        Member member2 = getMockMember(2);

        String sGUID2 = GUIDHelper.generateGUID(0, 0L, ldt, member2);

        assertEquals(0, GUIDHelper.getPartition(sGUID2));
        }

    @Test
    public void testGetVersion()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID1 = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        assertEquals(17742L, GUIDHelper.getVersion(sGUID1));

        Member member2 = getMockMember(2);

        String sGUID2 = GUIDHelper.generateGUID(0, 0L, ldt, member2);

        assertEquals(0L, GUIDHelper.getVersion(sGUID2));
        }

    @Test
    public void testGetTimestamp()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID1 = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        assertEquals(1341890565000L, GUIDHelper.getServiceJoinTime(sGUID1));

        Member member2 = getMockMember(2);

        String sGUID2 = GUIDHelper.generateGUID(0, 0L, ldt, member2);

        assertEquals(1341890565000L, GUIDHelper.getServiceJoinTime(sGUID2));
        }

    @Test
    public void testGetMemberId()
        {
        Member member1 = getMockMember(1);

        long ldt = new Date("Mon Jul 09 20:22:45 PDT 2012").getTime(); //1341890565000
        String sGUID1 = GUIDHelper.generateGUID(42, 17742L, ldt, member1);

        assertEquals(1, GUIDHelper.getMemberId(sGUID1));

        Member member2 = getMockMember(2);

        String sGUID2 = GUIDHelper.generateGUID(0, 0L, ldt, member2);

        assertEquals(2, GUIDHelper.getMemberId(sGUID2));
        }

    @Test
    public void testGUIDResolver()
        {
        GUIDHelper.GUIDResolver   resolver;
        Map<Member, PartitionSet> mapAvail;

        Member[] aMembers = new Member[10];
        for (int i = 0; i < 10; i++)
            {
            aMembers[i] = getMockMember(i);
            }

        // test empty resolver
        resolver = new GUIDHelper.GUIDResolver(7);
        resolver.registerStoreInfo(aMembers[1], new PersistentStoreInfo[] {});
        resolver.registerStoreInfo(aMembers[2], new PersistentStoreInfo[] {});
        resolver.registerStoreInfo(aMembers[3], new PersistentStoreInfo[] {});
        resolver.registerStoreInfo(aMembers[4], new PersistentStoreInfo[] {});
        resolver.registerStoreInfo(aMembers[5], new PersistentStoreInfo[] {});
        resolver.registerStoreInfo(aMembers[6], new PersistentStoreInfo[] {});

        try
            {
            mapAvail = resolver.resolve();

            assertEquals(6, mapAvail.size());
            assertEquals(0, mapAvail.get(aMembers[1]).cardinality());
            assertEquals(0, mapAvail.get(aMembers[2]).cardinality());
            assertEquals(0, mapAvail.get(aMembers[3]).cardinality());
            assertEquals(0, mapAvail.get(aMembers[4]).cardinality());
            assertEquals(0, mapAvail.get(aMembers[5]).cardinality());
            assertEquals(0, mapAvail.get(aMembers[6]).cardinality());
            }
        catch (Exception e)
            {
            Logger.info("## got exception ", e);
            fail("Resolve failed");
            }

        // test a uniform view (everybody sees the newest)
        resolver = new GUIDHelper.GUIDResolver(7);
        resolver.registerStoreInfo(aMembers[1], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false)});
        resolver.registerStoreInfo(aMembers[2], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo( GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false)});
        resolver.registerStoreInfo(aMembers[3], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false),});
        resolver.registerStoreInfo(aMembers[4], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false),});
        resolver.registerStoreInfo(aMembers[5], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false),});
        resolver.registerStoreInfo(aMembers[6], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false),});

        mapAvail = resolver.resolve();
        assertEquals(6, mapAvail.size());
        assertTrue(mapAvail.get(aMembers[1]).isFull());
        assertTrue(mapAvail.get(aMembers[2]).isFull());
        assertTrue(mapAvail.get(aMembers[3]).isFull());
        assertTrue(mapAvail.get(aMembers[4]).isFull());
        assertTrue(mapAvail.get(aMembers[5]).isFull());
        assertTrue(mapAvail.get(aMembers[6]).isFull());

        // test a mixed view (everybody sees some version)
        resolver = new GUIDHelper.GUIDResolver(7);
        resolver.registerStoreInfo(aMembers[1], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo( GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), true),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), true)});
        resolver.registerStoreInfo(aMembers[2], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), false)});
        resolver.registerStoreInfo(aMembers[3], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), true),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,5,1341890565000L,aMembers[1]), false),});
        resolver.registerStoreInfo(aMembers[4], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,5,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,5,1341890565000L,aMembers[1]), true),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,5,1341890565000L,aMembers[1]), false)});
        resolver.registerStoreInfo(aMembers[5], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo( GUIDHelper.generateGUID(2,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,2,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,2,1341890565000L,aMembers[1]), false)});
        resolver.registerStoreInfo(aMembers[6], new PersistentStoreInfo[]
                {new PersistentStoreInfo(GUIDHelper.generateGUID(0,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(1,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(2,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(3,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(4,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(5,10,1341890565000L,aMembers[1]), false),
                 new PersistentStoreInfo(GUIDHelper.generateGUID(6,10,1341890565000L,aMembers[1]), true)});

        mapAvail = resolver.resolve();
        assertEquals(6, mapAvail.size());
        assertTrue(mapAvail.get(aMembers[1]).contains(3));
        assertTrue(mapAvail.get(aMembers[1]).contains(4));
        assertTrue(mapAvail.get(aMembers[1]).contains(5));
        assertTrue(mapAvail.get(aMembers[1]).contains(6));
        assertTrue(mapAvail.get(aMembers[2]).contains(3));
        assertTrue(mapAvail.get(aMembers[2]).contains(4));
        assertTrue(mapAvail.get(aMembers[2]).contains(5));
        assertTrue(mapAvail.get(aMembers[2]).contains(6));
        assertTrue(mapAvail.get(aMembers[3]).contains(1));
        assertTrue(mapAvail.get(aMembers[3]).contains(2));
        assertTrue(mapAvail.get(aMembers[3]).contains(3));
        assertTrue(mapAvail.get(aMembers[4]).contains(1));
        assertTrue(mapAvail.get(aMembers[4]).contains(3));
        assertTrue(mapAvail.get(aMembers[4]).contains(5));
        assertTrue(mapAvail.get(aMembers[5]).isEmpty());
        assertTrue(mapAvail.get(aMembers[6]).isFull());
        }

    @Test
    public void shouldConstrainRecoveryToMembersThatSeeTheSelectedStore()
        {
        Member memberOne = getMockMember(1);
        Member memberTwo = getMockMember(2);
        long   ldt       = 1341890565000L;

        String sNonEmpty = GUIDHelper.generateGUID(0, 1, ldt, memberOne);
        String sEmpty    = GUIDHelper.generateGUID(0, 1, ldt, memberTwo);
        String sShared   = GUIDHelper.generateGUID(1, 1, ldt, memberOne);

        GUIDHelper.GUIDResolver resolver = new GUIDHelper.GUIDResolver(2);
        resolver.registerStoreInfo(memberOne, new PersistentStoreInfo[]
            {
            new PersistentStoreInfo(sNonEmpty, false),
            new PersistentStoreInfo(sShared, false)
            });
        resolver.registerStoreInfo(memberTwo, new PersistentStoreInfo[]
            {
            new PersistentStoreInfo(sEmpty, true),
            new PersistentStoreInfo(sShared, false)
            });

        Map<Member, PartitionSet> mapAvailable = resolver.resolve();

        assertEquals(sNonEmpty, resolver.getNewestGUID(0));
        assertTrue(mapAvailable.get(memberOne).contains(0));
        assertFalse(mapAvailable.get(memberTwo).contains(0));

        // A shared store remains recoverable by every member that can see it.
        assertTrue(mapAvailable.get(memberOne).contains(1));
        assertTrue(mapAvailable.get(memberTwo).contains(1));

        assertEquals(Collections.singletonList(sEmpty),
                resolver.getInvalidGUIDs().get(memberTwo));
        }

    // ----- helpers --------------------------------------------------------

    /**
     * Create and return a mock member.
     *
     * @param nMember  the member id
     *
     * @return the mock member
     */
    public static Member getMockMember(int nMember)
        {
        Member member = mock(Member.class);
        when(member.getId()).thenReturn(nMember);
        when(member.getUid()).thenReturn(
                new UID(2130706433 /*127.0.0.1*/, new Date().getTime(), nMember));

        return member;
        }
    }
