/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */

package com.tangosol.persistence.journal;

import com.tangosol.io.journal2.JournalRecoveryGuard;
import com.tangosol.net.Member;
import com.tangosol.net.PartitionedService;
import com.tangosol.persistence.CachePersistenceHelper;
import com.tangosol.persistence.GUIDHelper;
import com.tangosol.util.Binary;
import com.tangosol.util.UID;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Strict read-only preflight of a running Unified Persistence Journal service
 * before a full stop after a rolling upgrade.
 * <p>
 * The caller must first fence application writes and topology changes, verify
 * that every storage member runs the fixed implementation, and verify that the
 * service uses synchronous backups. Backup count alone does not establish the
 * synchronous-backup configuration. Supplied directories must be the actual
 * active and backup manager directories for the corresponding live member UID,
 * accessible to this process. They are not an offline import inventory. This
 * class cannot establish authority or completeness for stopped legacy images.
 * <p>
 * After argument and configuration checks, suspension is requested using the
 * public cluster API. This method never resumes the service, on success or
 * failure; an argument rejection before that request does not suspend it.
 * Every retained physical source is checked independently
 * before the ordinary role-aware fork guard is applied. Current primary and
 * backup stores, and their persisted ownership records, must match the observed
 * live ownership, including the complete member ID-to-UID mapping. File contents
 * and member/service lifecycle are checked across
 * the attempt. A change invalidates the attempt; the caller decides when it is
 * appropriate to resume and retry.
 * An unchanged backup can retain an older positive creation generation across
 * primary handoffs. Its current live member binding, replicated contents and
 * persisted global ownership must still agree with the current primary. No
 * declared source may advertise a generation beyond the observed live version
 * (plus one for backups). This is a live-copy check, not historical ancestry.
 * <p>
 * This preflight supports one synchronous backup. Populated stores must be
 * sealed. A byte-empty non-global partition requires actual current primary
 * and backup directories, matching live ownership and validated persisted
 * quorum, and no initialized copy anywhere in the declared inventory. The sole
 * exception is a current primary containing exactly the standard three seal
 * records and no other extent, paired with its lazy backup. That primary still
 * participates in the ordinary guard comparison. Retained initialized copies
 * and additional metadata do not qualify for this exception. Directory
 * coverage alone never establishes empty-state authority. Success is an
 * observation under the caller's fence, not a power-loss durability guarantee
 * or permission to discard another source.
 * A verified snapshot and a subsequent ordinary cold-restart qualification
 * remain necessary parts of an upgrade procedure.
 *
 * @author Aleks Seovic  2026.12.29
 * @since 27.01
 */
public class JournalRecoveryReadiness
    {
    /**
     * Physical manager directories of one live storage member.
     *
     * @param active  active manager directory, including cluster and service
     * @param backup  backup manager directory, including cluster and service
     */
    public record Roots(Path active, Path backup)
        {
        }

    private record Owner(UID primary, int primaryId, UID backup, int backupId, int version)
        {
        }

    private record View(Map<Integer, UID> members, UID senior, List<Owner> owners)
        {
        }

    /**
     * Suspend the service and validate the complete declared live inventory.
     * This method never opens a persistence manager or modifies a source file.
     * Argument checks may fail before suspension is requested. Once requested,
     * this method does not resume the service; external lifecycle changes still
     * invalidate the attempt.
     *
     * @param service  the running partitioned service
     * @param roots    actual active and backup roots keyed by live member UID
     * @throws IOException if any source is missing, malformed, ambiguous, or changes
     * @throws IllegalArgumentException if the configuration is unsupported
     * @throws IllegalStateException if ownership or service lifecycle is not stable
     */
    public static void check(PartitionedService service, Map<UID, Roots> roots) throws IOException
        {
        Objects.requireNonNull(service, "service");
        roots = Map.copyOf(roots);
        validateRoots(roots.values());
        if (service.getBackupCount() != 1)
            throw new IllegalArgumentException("readiness preflight requires one synchronous backup");
        var changed = new java.util.concurrent.atomic.AtomicBoolean();
        com.tangosol.net.MemberListener listener = new com.tangosol.net.MemberListener()
            {
            public void memberJoined(com.tangosol.net.MemberEvent event)
                {
                changed.set(true);
                }

            public void memberLeaving(com.tangosol.net.MemberEvent event)
                {
                changed.set(true);
                }

            public void memberLeft(com.tangosol.net.MemberEvent event)
                {
                changed.set(true);
                }
            };
        com.tangosol.util.ServiceListener lifecycle = new com.tangosol.util.ServiceListener()
            {
            public void serviceStarting(com.tangosol.util.ServiceEvent event)
                {
                changed.set(true);
                }

            public void serviceStarted(com.tangosol.util.ServiceEvent event)
                {
                changed.set(true);
                }

            public void serviceStopping(com.tangosol.util.ServiceEvent event)
                {
                changed.set(true);
                }

            public void serviceStopped(com.tangosol.util.ServiceEvent event)
                {
                changed.set(true);
                }
            };
        service.addMemberListener(listener);
        service.addServiceListener(lifecycle);
        try
            {
            service.getCluster().suspendService(service.getInfo().getServiceName());
            View before = view(service);
            if (!roots.keySet().equals(new HashSet<>(before.members().values())))
                throw new IllegalStateException("physical roots do not cover the actual live storage identities");
            Map<String, String> manifest = JournalRecoveryInventory.manifest(roots.values());
            var populated = JournalRecoveryInventory.validate(roots.values(),
                    before.owners().stream().mapToInt(Owner::version).toArray());
            Binary expected = null;
            var globals = CachePersistenceHelper.getGlobalPartitions(service);
            for (int part = 0; part < service.getPartitionCount(); part++)
                {
                Owner owner = before.owners().get(part);
                Binary currentContents = null;
                Path currentPrimary = null;
                for (boolean backup : new boolean[] { false, true })
                    {
                    Path root = backup ? roots.get(owner.backup()).backup() : roots.get(owner.primary()).active();
                    List<Path> stores = stores(root, part);
                    if (stores.isEmpty())
                        throw new IOException("missing current store for partition " + part + " at " + root);
                    long newest = stores.stream().mapToLong(p -> GUIDHelper.getVersion(p.getFileName().toString()))
                            .max().orElseThrow();
                    boolean currentFound = false;
                    for (Path store : stores)
                        {
                        String guid = store.getFileName().toString();
                        long version = GUIDHelper.getVersion(guid);
                        if (version != newest)
                            continue;
                        int member = backup ? owner.backupId() : owner.primaryId();
                        // an unchanged backup retains its creation GUID across primary-only handoffs
                        long minimum = backup ? 1L : owner.version();
                        if (version < minimum || version > owner.version() + (backup ? 1L : 0L))
                            throw new IOException("store GUID does not match current role/version: " + store
                                + "; expected " + (backup ? "backup" : "primary") + " member=" + member
                                + " version=" + minimum + ".." + (owner.version() + (backup ? 1L : 0L))
                                + ", actual member=" + GUIDHelper.getMemberId(guid) + " version=" + version);
                        // retained peers at the same generation were independently validated above
                        if (GUIDHelper.getMemberId(guid) != member)
                            continue;
                        currentFound = true;
                        if (!backup)
                            currentPrimary = store;
                        if (JournalRecoveryInventory.emptyPlaceholder(store))
                            {
                            if (globals.contains(part) || expected == null || owner.primaryId() <= 0
                                    || owner.version() <= 0)
                                throw new IOException(
                                        "empty current store lacks validated ownership evidence: " + store);
                            Set<Path> initialized = populated.getOrDefault(part, Set.of());
                            if (!initialized.isEmpty()
                                    && (!backup || currentPrimary == null
                                        || !initialized.equals(Set.of(currentPrimary))
                                        || !JournalRecoveryInventory.sealedEmptyPrimary(currentPrimary,
                                                service.getPartitionCount())))
                                throw new IOException("empty current partition has a populated retained source "
                                        + "or unsupported initialized state: " + part);
                            continue;
                            }
                        JournalRecoveryGuard.validateRecoverySource(store, () ->
                            {
                            });
                        Binary contents = JournalRecoveryGuard.fingerprints(store, () ->
                            {
                            }).replicated();
                        if (currentContents != null && !currentContents.equals(contents))
                            throw new IOException("current primary and backup contents differ for partition " + part);
                        currentContents = contents;
                        Binary raw = JournalRecoveryGuard.readQuorum(store, service.getPartitionCount());
                        if (!globals.contains(part))
                            continue;
                        if (raw == null)
                            throw new IOException("missing physical ownership record at " + store);
                        validate(raw, before);
                        if (expected != null && !expected.equals(raw))
                            throw new IOException("physical ownership records differ");
                        expected = raw;
                        }
                    if (!currentFound)
                        throw new IOException(
                                "no store matches the current owner for partition " + part + " at " + root);
                    }
                }
            if (expected == null)
                throw new IOException("no global ownership record");
            View after = view(service);
            if (!manifest.equals(JournalRecoveryInventory.manifest(roots.values())))
                throw new IOException("physical inventory changed during preflight");
            View finalView = view(service);
            if (changed.get() || !before.equals(after) || !before.equals(finalView))
                throw new IllegalStateException("live ownership changed during preflight");
            } finally
            {
            service.removeServiceListener(lifecycle);
            service.removeMemberListener(listener);
            }
        }

    private static void validateRoots(Collection<Roots> roots) throws IOException
        {
        List<Path> paths = new ArrayList<>();
        for (Roots pair : roots)
            {
            for (Path root : List.of(pair.active(), pair.backup()))
                {
                Path canonical = root.toRealPath();
                for (Path previous : paths)
                    {
                    if (canonical.startsWith(previous) || previous.startsWith(canonical))
                        throw new IllegalArgumentException("duplicate or overlapping manager roots: " + root);
                    }
                paths.add(canonical);
                }
            }
        }

    private static View view(PartitionedService service)
        {
        if (!service.isRunning() || !service.isSuspended())
            throw new IllegalStateException("service must remain running and suspended");
        Map<Integer, UID> members = new HashMap<>();
        Set<UID> identities = new HashSet<>();
        for (Member member : service.getOwnershipEnabledMembers())
            {
            if (member.getId() <= 0 || member.getUid() == null
                    || members.put(member.getId(), member.getUid()) != null
                    || !identities.add(member.getUid()))
                throw new IllegalStateException("invalid live member ID/UID mapping");
            }
        Member senior = service.getOwnershipSenior();
        if (senior == null || members.isEmpty() || !members.containsKey(senior.getId())
                || !Objects.equals(members.get(senior.getId()), senior.getUid()))
            throw new IllegalStateException("no live ownership authority");
        List<Owner> owners = new ArrayList<>();
        for (int part = 0; part < service.getPartitionCount(); part++)
            {
            Member primary = service.getPartitionOwner(part), backup = service.getBackupOwner(part, 1);
            int version = service.getOwnershipVersion(part);
            if (primary == null || backup == null || version < 0
                    || !members.containsKey(primary.getId()) || !members.containsKey(backup.getId())
                    || !Objects.equals(members.get(primary.getId()), primary.getUid())
                    || !Objects.equals(members.get(backup.getId()), backup.getUid()) || primary.equals(backup))
                throw new IllegalStateException("incomplete ownership for partition " + part);
            owners.add(new Owner(primary.getUid(), primary.getId(), backup.getUid(), backup.getId(), version));
            }
        return new View(Map.copyOf(members), senior.getUid(), List.copyOf(owners));
        }

    private static void validate(Binary raw, View view) throws IOException
        {
        var quorum = CachePersistenceHelper.readQuorum(raw);
        Map<Integer, UID> members = new HashMap<>();
        Set<UID> identities = new HashSet<>();
        for (Member member : quorum.getMembers())
            {
            if (member.getId() <= 0 || member.getUid() == null
                    || members.put(member.getId(), member.getUid()) != null
                    || !identities.add(member.getUid()))
                throw new IOException("invalid persisted member ID/UID mapping");
            }
        if (!members.equals(view.members()))
            throw new IOException("record member ID/UID mapping does not match live storage identities");
        if (quorum.getOwners().length != view.owners().size()
                || quorum.getVersions().length != view.owners().size())
            throw new IOException("record does not cover the current live storage identities/partitions");
        for (int part = 0; part < view.owners().size(); part++)
            {
            Owner owner = view.owners().get(part);
            if (quorum.getOwners()[part] != owner.primaryId() || quorum.getVersions()[part] != owner.version())
                throw new IOException("record does not match current ownership for partition " + part);
            }
        }

    private static List<Path> stores(Path root, int part) throws IOException
        {
        if (!Files.isDirectory(root))
            throw new IOException("missing declared live root " + root);
        try (var paths = Files.list(root))
            {
            return paths.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().matches(part + "-[0-9a-f]+-[0-9a-f]+-[0-9]+")).sorted()
                    .toList();
            }
        }
    }
