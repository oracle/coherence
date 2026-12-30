/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import com.tangosol.internal.net.cache.ValueCompression;
import com.tangosol.net.Cluster;
import com.tangosol.net.MemberEvent;
import com.tangosol.net.MemberListener;
import com.tangosol.net.PartitionedService;
import com.tangosol.net.ServiceInfo;
import com.tangosol.net.internal.QuorumInfo;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.journal.JournalPersistenceManager;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;
import com.tangosol.util.SparseArray;
import com.tangosol.util.UID;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.mockito.Mockito.*;

/**
 * Synthetic journal fixtures for live-authority readiness; captured sources remain immutable.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
@org.junit.runner.RunWith(org.junit.runners.Parameterized.class)
public class JournalRecoveryReadinessTest
    {
    static class Fixture
        {
        final Path root;
        final PartitionedService service = mock(PartitionedService.class);
        final Cluster cluster = mock(Cluster.class);
        final ServiceInfo info = mock(ServiceInfo.class);
        final com.tangosol.coherence.component.net.Member first = new com.tangosol.coherence.component.net.Member();
        final com.tangosol.coherence.component.net.Member second = new com.tangosol.coherence.component.net.Member();
        final Map<UID, JournalRecoveryReadiness.Roots> roots;
        final AtomicReference<MemberListener> listener = new AtomicReference<>();

        Fixture() throws Exception
            {
            root = Files.createTempDirectory("jbm-upgrade-readiness-unit-");
            first.configure(
                    new com.tangosol.internal.net.cluster.DefaultMemberIdentity()
                            .setClusterName(root.getFileName().toString()).setMachineName("first"),
                    InetAddress.getLoopbackAddress(), 21001);
            first.setId(1);
            second.configure(
                    new com.tangosol.internal.net.cluster.DefaultMemberIdentity()
                            .setClusterName(root.getFileName().toString()).setMachineName("second"),
                    InetAddress.getLoopbackAddress(), 21002);
            second.setId(2);
            when(service.getCluster()).thenReturn(cluster);
            when(service.getInfo()).thenReturn(info);
            when(info.getServiceName()).thenReturn("Journal");
            when(service.isRunning()).thenReturn(true);
            when(service.isSuspended()).thenReturn(true);
            when(service.getBackupCount()).thenReturn(1);
            when(service.getPartitionCount()).thenReturn(2);
            when(service.getOwnershipEnabledMembers()).thenReturn(Set.of(first, second));
            when(service.getOwnershipSenior()).thenReturn(first);
            for (int part = 0; part < 2; part++)
                {
                when(service.getPartitionOwner(part)).thenReturn(first);
                when(service.getBackupOwner(part, 1)).thenReturn(second);
                when(service.getOwnershipVersion(part)).thenReturn(5);
                }
            doAnswer(call ->
                {
                listener.set(call.getArgument(0));
                return null;
                }).when(service).addMemberListener(any());
            roots = new HashMap<>(Map.of(first.getUid(),
                    new JournalRecoveryReadiness.Roots(root.resolve("first-active"), root.resolve("first-backup")),
                    second.getUid(),
                    new JournalRecoveryReadiness.Roots(root.resolve("second-active"), root.resolve("second-backup"))));
            for (var pair : roots.values())
                {
                Files.createDirectories(pair.active());
                Files.createDirectories(pair.backup());
                }
            write(root.resolve("first-active"), "0-5-a-1", true);
            write(root.resolve("second-backup"), "0-6-b-2", true);
            write(root.resolve("first-active"), "1-5-a-1", false);
            write(root.resolve("second-backup"), "1-6-b-2", false);
            }

        void emptyPartition() throws Exception
            {
            for (String source : List.of("first-active/1-5-a-1", "second-backup/1-6-b-2"))
                {
                Path path = root.resolve(source);
                com.tangosol.io.FileHelper.deleteDir(path.toFile());
                Files.createDirectory(path);
                Files.copy(root.resolve("first-active/0-5-a-1/meta.properties"), path.resolve("meta.properties"));
                }
            }

        void quorumMembers(int firstId, int secondId) throws Exception
            {
            QuorumInfo quorum = new QuorumInfo(service);
            quorum.getMembers().clear();
            quorum.getMembers().add(memberWithId(first, firstId, false));
            quorum.getMembers().add(memberWithId(second, secondId, false));
            writeQuorum(quorum);
            }

        void writeQuorum(QuorumInfo quorum) throws Exception
            {
            for (String path : List.of("first-active/0-5-a-1", "second-backup/0-6-b-2"))
                {
                Path storePath = root.resolve(path);
                var manager = new JournalPersistenceManager(storePath.getParent().toFile(), null, null);
                try
                    {
                    var store = manager.open(storePath.getFileName().toString(), null);
                    CachePersistenceHelper.writeQuorumRaw(store, ExternalizableHelper.toBinary(quorum));
                    manager.close(store.getId());
                    }
                finally
                    {
                    manager.release();
                    }
                }
            }

        com.tangosol.coherence.component.net.Member memberWithId(
                com.tangosol.coherence.component.net.Member source, int id, boolean alias) throws Exception
            {
            var bytes = new java.io.ByteArrayOutputStream();
            source.writeExternal((java.io.DataOutput) new java.io.DataOutputStream(bytes));
            byte[] data = bytes.toByteArray();
            var input = new java.io.ByteArrayInputStream(data);
            var in = new java.io.DataInputStream(input);
            var uuid = new com.tangosol.util.UUID((java.io.DataInput) in);
            int offset = data.length - input.available();
            org.junit.Assert.assertEquals(source.getId(), in.readUnsignedShort());
            data[offset] = (byte) (id >>> 8);
            data[offset + 1] = (byte) id;
            if (alias)
                {
                // the legacy UID retains only the low IPv4-sized portion of an address
                byte[] address = new byte[16];
                address[0] = 0x20;
                address[1] = 0x01;
                byte[] original = uuid.getAddress();
                System.arraycopy(original, original.length - 4, address, 12, 4);
                var other = new com.tangosol.util.UUID(uuid.getTimestamp(), address,
                        uuid.getPort(), uuid.getCount());
                byte[] prefix = other.toByteArray();
                System.arraycopy(prefix, 0, data, 0, prefix.length);
                }
            var result = new com.tangosol.coherence.component.net.Member();
            result.readExternal((java.io.DataInput)
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(data)));
            org.junit.Assert.assertEquals(source.getUid(), result.getUid());
            return result;
            }

        void write(Path dir, String guid, boolean quorum) throws Exception
            {
            var manager = new JournalPersistenceManager(dir.toFile(), null, null);
            try
                {
                var store = manager.open(guid, null);
                CachePersistenceHelper.seal(store, service, null);
                if (quorum)
                    CachePersistenceHelper.writeQuorumRaw(store,
                            ExternalizableHelper.toBinary(new QuorumInfo(service)));
                else
                    store.erase(CachePersistenceHelper.META_EXTENT,
                            new Binary("QUORUM".getBytes(java.nio.charset.StandardCharsets.UTF_8)), null);
                manager.close(guid);
                } finally
                {
                manager.release();
                }
            }

        void addContent(String guid, boolean auxiliary) throws Exception
            {
            addContent(root.resolve("first-active"), guid, auxiliary);
            }

        void addContent(Path directory, String guid, boolean auxiliary) throws Exception
            {
            var manager = new JournalPersistenceManager(directory.toFile(), null, null);
            try
                {
                var store = manager.open(guid, null);
                var names = new SparseArray<String>();
                names.set(1L, "orders");
                CachePersistenceHelper.storeCacheNames(store, names);
                if (auxiliary)
                    CachePersistenceHelper.registerIndex(store, 1L, new Binary(new byte[] {1}),
                            new Binary(new byte[] {2}), null);
                else
                    {
                    store.ensureExtent(1L);
                    store.store(1L, new Binary(new byte[] {1}), new Binary(new byte[] {2}), null);
                    }
                manager.close(guid);
                }
            finally
                {
                manager.release();
                }
            }

        void addCompressedPair(boolean rawBackup, boolean conflict) throws Exception
            {
            for (boolean backup : new boolean[] { false, true })
                {
                var manager = new JournalPersistenceManager(
                        root.resolve(backup ? "second-backup" : "first-active").toFile(), null, null);
                try
                    {
                    var store = manager.open(backup ? "0-6-b-2" : "0-5-a-1", null);
                    var names = new SparseArray<String>();
                    names.set(1L, "orders");
                    CachePersistenceHelper.storeCacheNames(store, names);
                    store.ensureExtent(1L);
                    Binary value = new Binary(new byte[backup && conflict ? 4097 : 4096]);
                    var stored = ValueCompression.ENABLED.store(value);
                    org.junit.Assert.assertTrue(stored.isCompressed());
                    store.store(1L, Binary.TRUE, backup && rawBackup ? value
                            : JournalPersistenceManager.forStore(store, stored), null);
                    manager.close(store.getId());
                    }
                finally
                    {
                    manager.release();
                    }
                }
            }

        void addMetadata(String name, Binary value) throws Exception
            {
            var manager = new JournalPersistenceManager(root.resolve("first-active").toFile(), null, null);
            try
                {
                var store = manager.open("1-5-a-1", null);
                store.store(0L, new Binary(name.getBytes(java.nio.charset.StandardCharsets.US_ASCII)), value, null);
                manager.close(store.getId());
                }
            finally
                {
                manager.release();
                }
            }

        void sealedPrimaryAndLazyBackup() throws Exception
            {
            emptyPartition();
            write(root.resolve("first-active"), "1-5-a-1", false);
            }
        }

    interface Case
        {
        void run(Fixture f) throws Exception;
        }

    @org.junit.runners.Parameterized.Parameters(name = "{0}")
    public static java.util.Collection<Object[]> cases()
        {
        return java.util.Arrays.asList(new Object[] { "resumed-during-final-ownership-view", true, (Case) (f ->
            {
            AtomicInteger calls = new AtomicInteger();
            when(f.service.getOwnershipEnabledMembers()).thenAnswer(call ->
                {
                if (calls.incrementAndGet() == 2)
                    when(f.service.isSuspended()).thenReturn(false);
                return Set.of(f.first, f.second);
                });
            }) }, new Object[] { "matching-physical-records", false, (Case) (f ->
            {
            }) }, new Object[] { "swapped-persisted-member-ids", true,
                        (Case) (f -> f.quorumMembers(2, 1)) },
                new Object[] { "changed-backup-only-member-id", true,
                        (Case) (f -> f.quorumMembers(1, 3)) },
                new Object[] { "duplicate-persisted-member-id", true,
                        (Case) (f -> f.quorumMembers(1, 1)) },
                new Object[] { "zero-persisted-member-id", true,
                        (Case) (f -> f.quorumMembers(1, 0)) },
                new Object[] { "duplicate-persisted-member-uid", true, (Case) (f ->
                    {
                    QuorumInfo quorum = new QuorumInfo(f.service);
                    quorum.getMembers().add(f.memberWithId(f.first, 3, true));
                    org.junit.Assert.assertEquals(3, quorum.getMembers().size());
                    f.writeQuorum(quorum);
                    }) },
                new Object[] { "duplicate-live-member-id", true, (Case) (f ->
                    {
                    var other = f.memberWithId(f.second, 1, false);
                    when(f.service.getOwnershipEnabledMembers())
                            .thenReturn(Set.of(f.first, other));
                    }) },
                new Object[] { "zero-live-member-id", true, (Case) (f ->
                    {
                    var other = f.memberWithId(f.second, 0, false);
                    when(f.service.getOwnershipEnabledMembers())
                            .thenReturn(Set.of(f.first, other));
                    }) },
                new Object[] { "duplicate-live-member-uid", true, (Case) (f ->
                    {
                    var other = f.memberWithId(f.first, 3, true);
                    when(f.service.getOwnershipEnabledMembers())
                            .thenReturn(Set.of(f.first, f.second, other));
                    }) },
                new Object[] { "current-empty-partition-with-live-quorum", false, (Case) (Fixture::emptyPartition) },
                new Object[] { "bare-current-empty-partition-with-live-quorum", false, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.delete(f.root.resolve("first-active/1-5-a-1/meta.properties"));
                    Files.delete(f.root.resolve("second-backup/1-6-b-2/meta.properties"));
                    }) },
                new Object[] { "missing-metadata-with-empty-extent-directory", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    Path store = f.root.resolve("second-backup/1-6-b-2");
                    Files.delete(store.resolve("meta.properties"));
                    Files.createDirectory(store.resolve("extents"));
                    }) },
                new Object[] { "missing-metadata-with-populated-store", true, (Case) (f ->
                    Files.delete(f.root.resolve("second-backup/1-6-b-2/meta.properties"))) },
                new Object[] { "bare-global-store", true, (Case) (f ->
                    {
                    Path store = f.root.resolve("second-backup/0-6-b-2");
                    com.tangosol.io.FileHelper.deleteDir(store.toFile());
                    Files.createDirectory(store);
                    }) },
                new Object[] { "sealed-current-empty-primary-with-lazy-backup", false,
                        (Case) (Fixture::sealedPrimaryAndLazyBackup) },
                new Object[] { "sealed-current-primary-with-unknown-metadata", true, (Case) (f ->
                    {
                    f.sealedPrimaryAndLazyBackup();
                    f.addMetadata("UNKNOWN", new Binary(new byte[] {1}));
                    }) },
                new Object[] { "sealed-current-primary-with-malformed-service-version", true, (Case) (f ->
                    {
                    f.sealedPrimaryAndLazyBackup();
                    f.addMetadata("SERVICE_VERSION", new Binary(new byte[] {1}));
                    }) },
                new Object[] { "sealed-current-primary-with-auxiliary-state", true, (Case) (f ->
                    {
                    f.sealedPrimaryAndLazyBackup();
                    f.addContent("1-5-a-1", true);
                    }) },
                new Object[] { "empty-partition-hides-retained-sealed-source", true, (Case) (f ->
                    {
                    f.sealedPrimaryAndLazyBackup();
                    f.write(f.root.resolve("first-active"), "1-4-a-1", false);
                    }) },
                new Object[] { "empty-partition-hides-retained-populated-source", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    f.write(f.root.resolve("first-active"), "1-4-a-1", false);
                    f.addContent("1-4-a-1", false);
                    }) },
                new Object[] { "empty-partition-missing-current-backup", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("missing-empty-backup"));
                    }) },
                new Object[] { "empty-partition-mismatched-owner-version", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.move(f.root.resolve("first-active/1-5-a-1"), f.root.resolve("first-active/1-4-a-1"));
                    }) },
                new Object[] { "empty-partition-missing-global-quorum", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    f.write(f.root.resolve("second-backup"), "0-6-b-2", false);
                    }) },
                new Object[] { "matching-retained-backup-from-prior-member", false,
                        (Case) (f -> com.tangosol.io.FileHelper.copyDir(
                                f.root.resolve("second-backup/0-6-b-2").toFile(),
                                f.root.resolve("second-backup/0-6-c-9").toFile())) },
                new Object[] { "duplicate-manager-roots", true,
                        (Case) (f -> f.roots.put(f.second.getUid(), f.roots.get(f.first.getUid()))) },
                new Object[] { "overlapping-manager-roots", true, (Case) (f ->
                    {
                    Path nested = Files.createDirectory(f.root.resolve("first-active/nested"));
                    f.roots.put(f.second.getUid(),
                            new JournalRecoveryReadiness.Roots(nested, f.root.resolve("second-backup")));
                    }) },
                new Object[] { "aliased-manager-roots", true, (Case) (f ->
                    {
                    Path alias = Files.createSymbolicLink(f.root.resolve("alias"), f.root.resolve("first-active"));
                    f.roots.put(f.second.getUid(),
                            new JournalRecoveryReadiness.Roots(alias, f.root.resolve("second-backup")));
                    }) },
                new Object[] { "missing-backup-record", true,
                        (Case) (f -> f.write(f.root.resolve("second-backup"), "0-6-b-2", false)) },
                new Object[] { "mismatched-live-version", true,
                        (Case) (f -> when(f.service.getOwnershipVersion(1)).thenReturn(6)) },
                new Object[] { "backup-record-disagreement", true, (Case) (f ->
                    {
                    when(f.service.getOwnershipVersion(1)).thenReturn(6);
                    f.write(f.root.resolve("second-backup"), "0-6-b-2", true);
                    when(f.service.getOwnershipVersion(1)).thenReturn(5);
                    }) },
                new Object[] { "missing-declared-root", true,
                        (Case) (f -> Files.move(f.root.resolve("second-backup"),
                                f.root.resolve("unavailable-backup"))) },
                new Object[] { "corrupt-newest-backup", true,
                        (Case) (f -> Files.write(f.root.resolve("second-backup/0-6-b-2/extents.coh"),
                                new byte[] { 0, 0 })) },
                new Object[] { "missing-current-owner", true,
                        (Case) (f -> when(f.service.getPartitionOwner(1)).thenReturn(null)) },
                new Object[] { "unknown-current-version", true,
                        (Case) (f -> when(f.service.getOwnershipVersion(1)).thenReturn(-1)) },
                new Object[] { "unsupported-backup-count", true,
                        (Case) (f -> when(f.service.getBackupCount()).thenReturn(2)) },
                new Object[] { "stopped-during-read", true,
                        (Case) (f -> when(f.service.isRunning()).thenReturn(true, false)) },
                new Object[] { "not-suspended", true, (Case) (f -> when(f.service.isSuspended()).thenReturn(false)) },
                new Object[] { "lifecycle-change-even-if-view-returns", true, (Case) (f ->
                    {
                    AtomicInteger calls = new AtomicInteger();
                    when(f.service.getOwnershipEnabledMembers()).thenAnswer(call ->
                        {
                        if (calls.incrementAndGet() == 2)
                            f.listener.get().memberLeft(new MemberEvent(f.service, MemberEvent.MEMBER_LEFT, f.second));
                        return Set.of(f.first, f.second);
                        });
                    }) },
                new Object[] { "matching-compressed-stores", false, (Case) (f -> f.addCompressedPair(false, false)) },
                new Object[] { "compressed-primary-raw-backup", false, (Case) (f -> f.addCompressedPair(true, false)) },
                new Object[] { "conflicting-compressed-stores", true, (Case) (f -> f.addCompressedPair(false, true)) },
                new Object[] { "nonempty-manager-lock", true, (Case) (f -> Files.writeString(
                        f.root.resolve("first-active/.lock").resolve(JournalDirectoryLock.FILE_NAME), "unknown")) },
                new Object[] { "populated-primary-and-backup-with-index", false, (Case) (f ->
                    {
                    for (boolean backup : new boolean[] { false, true })
                        {
                        var manager = new JournalPersistenceManager(
                                f.root.resolve(backup ? "second-backup" : "first-active").toFile(), null, null);
                        try
                            {
                            var store = manager.open(backup ? "0-6-b-2" : "0-5-a-1", null);
                            var names = new SparseArray<String>();
                            names.set(1L, "orders");
                            CachePersistenceHelper.storeCacheNames(store, names);
                            store.ensureExtent(1L);
                            store.store(1L, new Binary(new byte[] { 1 }), new Binary(new byte[] { 2 }), null);
                            CachePersistenceHelper.registerIndex(store, 1L, new Binary(new byte[] { 1 }),
                                    new Binary(new byte[] { 2 }), null);
                            manager.close(store.getId());
                            } finally
                            {
                            manager.release();
                            }
                        }
                    }) },
                new Object[] { "file-change-during-final-view", true, (Case) (f ->
                    {
                    AtomicInteger calls = new AtomicInteger();
                    when(f.service.getOwnershipEnabledMembers()).thenAnswer(call ->
                        {
                        if (calls.incrementAndGet() == 2)
                            Files.writeString(f.root.resolve("first-active/changed"), "new");
                        return Set.of(f.first, f.second);
                        });
                    }) },
                new Object[] { "wrong-global-member", true,
                        (Case) (f -> Files.move(f.root.resolve("first-active/0-5-a-1"),
                                f.root.resolve("first-active/0-5-a-9"))) },
                new Object[] { "unknown-newer-backup-generation", true,
                        (Case) (f -> Files.move(f.root.resolve("second-backup/0-6-b-2"),
                                f.root.resolve("second-backup/0-8-b-2"))) },
                new Object[] { "backup-matches-current-generation", false,
                        (Case) (f -> Files.move(f.root.resolve("second-backup/0-6-b-2"),
                                f.root.resolve("second-backup/0-5-b-2"))) },
                new Object[] { "backup-retains-older-creation-generation", false, (Case) (f ->
                    {
                    Files.move(f.root.resolve("second-backup/0-6-b-2"), f.root.resolve("second-backup/0-3-b-2"));
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    }) },
                new Object[] { "empty-pair-with-older-backup-creation-generation", false, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    }) },
                new Object[] { "older-empty-backup-with-wrong-primary-generation", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    Files.move(f.root.resolve("first-active/1-5-a-1"), f.root.resolve("first-active/1-4-a-1"));
                    }) },
                new Object[] { "older-empty-backup-hides-retained-value", true, (Case) (f ->
                    {
                    f.emptyPartition();
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    f.write(f.root.resolve("first-active"), "1-4-a-1", false);
                    f.addContent("1-4-a-1", false);
                    }) },
                new Object[] { "older-backup-has-different-current-content", true, (Case) (f ->
                    {
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    f.addContent(f.root.resolve("second-backup"), "1-3-b-2", false);
                    }) },
                new Object[] { "retained-newer-backup-masks-stale-current-backup", true, (Case) (f ->
                    {
                    Files.move(f.root.resolve("second-backup/1-6-b-2"), f.root.resolve("second-backup/1-3-b-2"));
                    f.addContent(f.root.resolve("second-backup"), "1-3-b-2", false);
                    f.write(f.root.resolve("first-backup"), "1-6-c-1", false);
                    }) },
                new Object[] { "zero-backup-creation-generation", true,
                        (Case) (f -> Files.move(f.root.resolve("second-backup/0-6-b-2"),
                                f.root.resolve("second-backup/0-0-b-2"))) },
                new Object[] { "unknown-newer-primary-outside-current-root", true,
                        (Case) (f -> f.write(f.root.resolve("second-active"), "1-6-c-2", false)) },
                new Object[] { "unknown-newer-placeholder-outside-current-root", true, (Case) (f ->
                    Files.createDirectory(f.root.resolve("first-backup/1-7-c-1"))) },
                new Object[] { "missing-nonglobal-primary", true,
                        (Case) (f -> Files.move(f.root.resolve("first-active/1-5-a-1"),
                                f.root.resolve("unavailable-primary"))) },
                new Object[] { "historical-empty-placeholder", false, (Case) (f ->
                    {
                    var d = f.root.resolve("first-active/0-4-a-1");
                    Files.createDirectory(d);
                    Files.copy(f.root.resolve("first-active/0-5-a-1/meta.properties"), d.resolve("meta.properties"));
                    }) },
                new Object[] { "wrong-nonglobal-partition-count", true, (Case) (f ->
                    {
                    when(f.service.getPartitionCount()).thenReturn(3);
                    f.write(f.root.resolve("first-active"), "1-4-a-1", false);
                    when(f.service.getPartitionCount()).thenReturn(2);
                    }) },
                new Object[] { "unreferenced-extent-directory", true,
                        (Case) (f -> Files
                                .createDirectories(f.root.resolve("first-active/0-5-a-1/extents/0000000000000099"))) },
                new Object[] { "valid-source-fork", true, (Case) (f ->
                    {
                    var manager = new JournalPersistenceManager(f.root.resolve("second-active").toFile(), null, null);
                    try
                        {
                        var store = manager.open("0-5-c-2", null);
                        CachePersistenceHelper.seal(store, f.service, null);
                        var names = new SparseArray<String>();
                        names.set(1L, "orders");
                        CachePersistenceHelper.storeCacheNames(store, names);
                        store.ensureExtent(1L);
                        store.store(1L, new Binary(new byte[] { 1 }), new Binary(new byte[] { 2 }), null);
                        manager.close(store.getId());
                        } finally
                        {
                        manager.release();
                        }
                    }) },
                new Object[] { "empty-promotion-lock", false,
                        (Case) (f -> Files.createFile(f.root.resolve("second-active/.journal-promotion.lock"))) },
                new Object[] { "invalid-promotion-lock", true, (Case) (f -> Files
                        .writeString(f.root.resolve("second-active/.journal-promotion.lock"), "unverified")) },
                new Object[] { "index-only-retained-primary", true, (Case) (f ->
                    {
                    var manager = new JournalPersistenceManager(f.root.resolve("second-active").toFile(), null, null);
                    try
                        {
                        var store = manager.open("0-5-c-2", null);
                        CachePersistenceHelper.registerIndex(store, 1L, new Binary(new byte[] { 1 }),
                                new Binary(new byte[] { 2 }), null);
                        manager.close(store.getId());
                        } finally
                        {
                        manager.release();
                        }
                    }) },
                new Object[] { "backup-registration-without-cache-name", true, (Case) (f ->
                    {
                    var manager = new JournalPersistenceManager(f.root.resolve("first-backup").toFile(), null, null);
                    try
                        {
                        var store = manager.open("0-6-c-1", null);
                        CachePersistenceHelper.seal(store, f.service, null);
                        CachePersistenceHelper.registerIndex(store, 1L, new Binary(new byte[] { 1 }),
                                new Binary(new byte[] { 2 }), null);
                        manager.close(store.getId());
                        } finally
                        {
                        manager.release();
                        }
                    }) },
                new Object[] { "unexpected-store-file", true,
                        (Case) (f -> Files.writeString(f.root.resolve("first-active/0-5-a-1/unaccounted"),
                                "unverified")) },
                new Object[] { "lock-file-instead-of-directory", true,
                        (Case) (f -> Files.writeString(f.root.resolve("second-active/.lock"), "unverified")) },
                new Object[] { "symbolic-link-in-inventory", true, (Case) (f -> Files
                        .createSymbolicLink(f.root.resolve("first-active/link"), f.root.resolve("second-backup"))) });
        }

    private final String name;
    private final boolean reject;
    private final Case action;

    public JournalRecoveryReadinessTest(String name, boolean reject, Case action)
        {
        this.name = name;
        this.reject = reject;
        this.action = action;
        }

    @org.junit.Test
    public void shouldValidateLiveInventory() throws Exception
        {
        Fixture fixture = new Fixture();
        try
            {
            action.run(fixture);
            boolean failed = false;
            try
                {
                JournalRecoveryReadiness.check(fixture.service, fixture.roots);
                } catch (java.io.IOException | IllegalStateException | IllegalArgumentException expected)
                {
                failed = true;
                String category = switch (name) {
                case "swapped-persisted-member-ids", "changed-backup-only-member-id" ->
                    "record member ID/UID mapping does not match live storage identities";
                case "duplicate-persisted-member-id", "zero-persisted-member-id", "duplicate-persisted-member-uid" ->
                    "invalid persisted member ID/UID mapping";
                case "duplicate-live-member-id", "zero-live-member-id", "duplicate-live-member-uid" ->
                    "invalid live member ID/UID mapping";
                case "wrong-global-member" -> "no store matches the current owner";
                case "unknown-newer-backup-generation", "unknown-newer-primary-outside-current-root",
                        "unknown-newer-placeholder-outside-current-root" -> "store generation is newer than live ownership";
                case "zero-backup-creation-generation" -> "store GUID does not match current role/version";
                case "older-empty-backup-with-wrong-primary-generation" -> "store GUID does not match current role/version";
                case "retained-newer-backup-masks-stale-current-backup" -> "current primary and backup contents differ";
                case "missing-nonglobal-primary" -> "missing current store";
                case "empty-partition-hides-retained-populated-source", "empty-partition-hides-retained-sealed-source",
                        "older-empty-backup-hides-retained-value",
                        "sealed-current-primary-with-unknown-metadata",
                        "sealed-current-primary-with-malformed-service-version",
                        "sealed-current-primary-with-auxiliary-state" ->
                    "empty current partition has a populated retained source";
                case "empty-partition-missing-current-backup" -> "missing current store";
                case "empty-partition-mismatched-owner-version" -> "store GUID does not match current role/version";
                case "empty-partition-missing-global-quorum" -> "missing physical ownership record";
                case "missing-metadata-with-empty-extent-directory", "missing-metadata-with-populated-store" ->
                    "nonempty store lacks metadata";
                case "bare-global-store" -> "empty current store lacks validated ownership evidence";
                case "missing-backup-record" -> "missing physical ownership record";
                case "backup-record-disagreement" -> "record does not match current ownership for partition 1";
                case "index-only-retained-primary" -> "invalid extent table";
                case "backup-registration-without-cache-name" -> "unnamed journal extents";
                case "valid-source-fork", "older-backup-has-different-current-content" ->
                    "conflicting or unverifiable newest";
                default -> null;
                };
                if (category != null)
                    org.junit.Assert.assertTrue(name + ": " + expected.getMessage(),
                            expected.getMessage().contains(category));
                }
            org.junit.Assert.assertEquals(name, reject, failed);
            verify(fixture.cluster, atMostOnce()).suspendService("Journal");
            } finally
            {
            com.tangosol.io.FileHelper.deleteDirSilent(fixture.root.toFile());
            }
        }
    }
