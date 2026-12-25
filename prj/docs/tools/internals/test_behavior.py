# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Exercise behavior coverage independently of catalog regeneration."""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import behavior


class BehaviorTests(unittest.TestCase):
    def setUp(self):
        self.key = "Grid/A/42"
        self.alias = "Grid/B/42"
        self.items = {key: dict(name="Request", basis="current", catalog=f"grid-messages.md#{s}")
                      for key, s in ((self.key, "a"), (self.alias, "b"))}
        self.rules = {self.key: dict(name="Request", basis="current", topic="join"),
                      self.alias: dict(name="Request", basis="current", inherit=self.key)}
        self.index = dict(schemaVersion=1, edition="shared", mappings=self.rules,
                          families={"Grid": dict(owner="Membership", question="Which senior?")})
        self.topics = {"join": ({}, "[A](grid-messages.md#a) and [B](grid-messages.md#b)")}

    def resolve(self):
        return behavior.resolve(self.index, self.items, self.topics, "shared")

    def test_changed_dispatch_with_stable_id_and_name(self):
        # Recompute the snapshot with a new owner, as regeneration would.
        with TemporaryDirectory() as folder:
            reference = Path(folder)
            path = reference / "grid-messages.json"
            msg = dict(type=42, name="Request", onReceived="Base", readBody="Request")
            def snapshot():
                path.write_text(json.dumps(dict(services=[{"service": "A", "class": "A", "messages": [msg]}])))
                return behavior.inventory(reference, grid_only=True)[self.key]
            self.rules[self.key]["basis"] = snapshot()["basis"]
            for field in ("onReceived", "readBody", "poll", "write", "class"):
                with self.subTest(field=field):
                    original = msg.copy()
                    msg[field] = "Override"
                    self.items[self.key] = snapshot()
                    with self.assertRaisesRegex(ValueError, "Grid/A/42 changed"):
                        self.resolve()
                    msg.clear()
                    msg.update(original)

    def test_java_links(self):
        field = ("[Source](../../Example.java) [Table](../example.md) "
                 "[Other](../Other.java) [External](https://example.org/Example.java)")
        self.assertEqual(behavior.java_links(field), ["../../Example.java", "../Other.java"])

    def test_explicit_inheritance_and_exception(self):
        self.assertEqual(self.resolve()[self.alias]["origin"], self.key)
        self.rules[self.alias].pop("inherit")
        self.rules[self.alias]["topic"] = "override"
        self.topics["override"] = ({}, "[B](grid-messages.md#b)")
        self.assertEqual(self.resolve()[self.alias]["topic"], "override")

    def test_missing_and_obsolete_records(self):
        for data in (self.items, self.rules):
            value = data.pop(self.alias)
            with self.assertRaisesRegex(ValueError, "Grid/B/42"):
                self.resolve()
            data[self.alias] = value

    def test_reject_ambiguous_and_indirect_rules(self):
        for change in (dict(topic="join"), dict(inherit=self.alias), dict(inherit="Grid/A/9"),
                       dict(open=True)):
            with self.subTest(change=change):
                original = self.rules[self.alias]
                self.rules[self.alias] = dict(original, **change)
                with self.assertRaises(ValueError):
                    self.resolve()
                self.rules[self.alias] = original
        with self.assertRaisesRegex(ValueError, "duplicate behavior key"):
            json.loads('{"a":1,"a":2}', object_pairs_hook=behavior.unique)

    def test_evidence_and_backlinks(self):
        self.topics["join"] = ({}, "[A](grid-messages.md#a)")
        with self.assertRaisesRegex(ValueError, "backlink"):
            self.resolve()
        self.topics.clear()
        with self.assertRaisesRegex(ValueError, "no evidence section"):
            self.resolve()
        with self.assertRaisesRegex(ValueError, "incomplete"):
            behavior.sections("## Join\n| Check | Evidence |\n| Test | absent |\n")

    def test_review_is_per_mapping_and_bound_to_evidence(self):
        self.rules[self.key]["review"] = dict(reviewer="Example", revision="f" * 40,
                                               evidence=self.resolve()[self.key]["evidenceBasis"])
        resolved = self.resolve()
        self.assertEqual(resolved[self.key]["status"], "reviewed")
        self.assertEqual(resolved[self.alias]["status"], "explained")
        self.assertEqual(behavior.report(resolved).splitlines()[1].split(), ["Grid", "2", "2", "1", "1", "1", "0"])
        self.topics["join"] = ({}, self.topics["join"][1] + " changed")
        with self.assertRaisesRegex(ValueError, "stale"):
            self.resolve()

    def test_changed_java_link_flags_direct_and_inherited_mappings(self):
        self.topics["join"][0].update(Source="[Handler](../../../src/Handler.java)",
                                      Test="[Trace](../examples/Trace.java)")
        results = self.resolve()
        expected = {"join": [self.key, self.alias]}
        self.assertEqual(behavior.affected(results, ["prj/src/Handler.java"]), expected)
        self.assertEqual(behavior.affected(results, ["prj/docs/internals/examples/Trace.java"]), expected)
        self.assertFalse(behavior.affected(results, ["prj/other/Handler.java"]))

    def test_proxy_body_change_flags_cleanup_without_catalog_changes(self):
        changed = "prj/coherence-core-components/src/main/java/com/tangosol/coherence/component/net/extend/proxy/NamedCacheProxy.java"
        results = behavior.check(behavior.REFERENCE)
        keys = behavior.affected(results, [changed])["delayed-cache-proxy-cleanup"]
        for number in (11, 31):
            self.assertIn(f"Extend/NamedCacheProtocol/shared/2-13/{number}", keys)

    def test_pending_requires_an_owner_and_a_question(self):
        self.rules[self.alias].pop("inherit")
        self.rules[self.alias]["open"] = True
        self.assertEqual(self.resolve()[self.alias]["owner"], "Membership")
        self.index["families"]["Grid"]["question"] = " "
        with self.assertRaisesRegex(ValueError, "owner or question"):
            self.resolve()

    def test_variant_groups_preserve_registry_keys(self):
        results = behavior.check(behavior.REFERENCE)
        groups = behavior.variants(results)
        shutdown = groups["Grid/NotifyShutdown"]
        self.assertEqual(len(shutdown), 3)
        self.assertTrue(any("Grid/PartitionedCache/-13" in keys and "Grid/PagedTopic/-13" in keys
                            for keys in shutdown))
        self.assertIn("Extend/Response", groups)

    def test_explained_variants(self):
        results = behavior.check(behavior.REFERENCE)
        groups = behavior.variants(results)
        # Track the groups checked so far. A new name can still enter the index as open.
        covered = {
            "Extend": "OpenConnection OpenConnectionRequest OpenConnectionResponse PingRequest Response",
            "Grid": ("ConfigUpdate MemberConfigUpdate MemberJoined MemberWelcome MemberWelcomeRequest "
                     "NewMemberInduct NewMemberTimestampRequest NewMemberWelcomeRequest NotifyMemberLeft "
                     "NotifyResponse NotifyServiceJoining NotifyServiceLeaving NotifyServiceQuiescence "
                     "NotifyShutdown PingRequest QuorumRollCall ServiceJoinRequest ServiceJoining "
                     "ServiceQuiescenceRequest ServiceRegister ServiceRegisterRequest StorageIdRequest WitnessRequest"),
        }
        for family, names in covered.items():
            for name in names.split():
                for keys in groups[f"{family}/{name}"]:
                    for key in keys:
                        with self.subTest(key=key):
                            self.assertIn("evidence", results[key])

    def test_grid_delivery_and_lifecycle(self):
        results = behavior.check(behavior.REFERENCE)
        services = ("ClusterService ClusterServiceBase InvocationService Optimistic PagedTopic "
                    "PartitionedCache ProxyService ReplicatedCache SimpleCache TransportService")
        topics = {
            "delivery-receipts": (-7,),
            "poll-closure": (-8,),
            "client-connection-events": (-24, -23),
            "bus-events-on-the-service-thread": (-21,),
            "roll-call-acknowledgment": (1,),
            "startup-and-client-readiness": (-14,),
            "service-departure-and-pending-polls": (-12,),
            "local-membership-announcements": (-9, -5, -4),
            "configuration-request-and-retry": (-15, -16),
            "configuration-snapshot-after-departure": (-17,),
        }
        for service in services.split():
            for topic, numbers in topics.items():
                for number in numbers:
                    key = f"Grid/{service}/{number}"
                    with self.subTest(key=key):
                        self.assertEqual(results[key]["topic"], topic)
            response = results[f"Grid/{service}/2"]
            if service == "SimpleCache":
                self.assertEqual(response["name"], "ResourceRemove")
                self.assertNotEqual(response.get("topic"), "interpret-a-grid-response")
            else:
                topic = "put-result" if service == "PartitionedCache" else "interpret-a-grid-response"
                self.assertEqual(response["topic"], topic)

    def test_scheduled_backup_stream_and_receipts(self):
        results = behavior.check(behavior.REFERENCE)
        topics = {
            "Grid/PartitionedCache/53": "scheduled-backup",
            "RPC/coherence.proxy.v1.ProxyService/subChannel": "grpc-stream-cancellation",
            "Protobuf/coherence.common.v1.HeartbeatMessage": "grpc-heartbeats",
            "Frame/MSG/1": "socket-bus-receipt-exchange",
            "Frame/MSG/2": "socket-bus-stream-synchronization",
        }
        for key, topic in topics.items():
            with self.subTest(key=key):
                self.assertEqual(results[key]["topic"], topic)

    def test_service_specific_paths(self):
        results = behavior.check(behavior.REFERENCE)
        for suffix, topic in (("ClusterService/33", "send-a-member-heartbeat"),
                              ("TransportService/33", "probe-an-idle-transport"),
                              ("InvocationService/33", "correlate-an-invocation-reply"),
                              ("ReplicatedCache/33", "choose-a-lease-issuer"),
                              ("SimpleCache/2", "remove-a-simplecache-resource"),
                              ("Optimistic/129", "clear-an-optimistic-cache"),
                              ("ProxyService/259", "redirect-a-proxy-connection"),
                              ("PagedTopic/1002", "confirm-a-subscriber-assignment"),
                              ("PagedTopic/1004", "count-remaining-topic-messages")):
            with self.subTest(suffix=suffix):
                self.assertEqual(results[f"Grid/{suffix}"]["topic"], topic)
        for number in (7, 17, 33, 45, 55, 58):
            self.assertEqual(results[f"Grid/ClusterServiceBase/{number}"]["origin"], f"Grid/ClusterService/{number}")
        for number in range(33, 45):
            self.assertEqual(results[f"Grid/Optimistic/{number}"]["origin"], f"Grid/ReplicatedCache/{number}")

    def test_partitioned_service_paths(self):
        results = behavior.check(behavior.REFERENCE)
        for service in ("PartitionedCache", "PagedTopic"):
            for number, topic in ((34, "transfer-fragments"), (38, "transfer-response-and-confirmation"),
                                  (18, "snapshot-recovery-and-notification"), (44, "snapshot-recovery-and-notification"),
                                  (81, "key-locks-and-backup-leases"), (88, "query-fragments-and-retries")):
                key = f"Grid/{service}/{number}"
                with self.subTest(key=key):
                    self.assertEqual(results[key]["topic"], topic)
        for number in (53, 68, 72, 80):
            self.assertEqual(results[f"Grid/PagedTopic/{number}"]["topic"], "topic-storage-messages")
        self.assertEqual(results["Grid/PartitionedCache/89"]["topic"], "continuous-aggregation-definitions")
        self.assertNotIn("Grid/PagedTopic/89", results)

    def test_failure_examples_are_scoped_to_their_registry(self):
        results = behavior.check(behavior.REFERENCE)
        self.assertEqual(results["Grid/PartitionedCache/72"]["topic"], "a-put-with-a-missing-reply")
        self.assertNotEqual(results["Grid/PagedTopic/72"].get("topic"), "a-put-with-a-missing-reply")
        for packet in (0x0DDF00D1, 0x0DDF00D5, 0x0DDF00D9):
            self.assertEqual(results[f"Packet/{packet}"]["topic"], "a-gap-in-a-multipart-reply")
        for version in (2, 11, 13):
            for number in (11, 31):
                key = f"Extend/NamedCacheProtocol/shared/{version}/{number}"
                self.assertEqual(behavior.lookup(results, key)["topic"], "delayed-cache-proxy-cleanup")

    def test_connected_investigations(self):
        results = behavior.check(behavior.REFERENCE)
        paths = {
            "Grid/ClusterService": (42, 43, 48, 49),
            "Grid/PartitionedCache": (-1, -2, 72, 80, 2, 68, 33, 42, 43, 45, 83),
            "Extend/NamedCacheProtocol/shared/13": (11, 31, 32),
        }
        for peer in ("initiator", "acceptor", "name-service", "cluster-name-service"):
            version = 3 if peer == "cluster-name-service" else 4
            paths[f"Extend/MessagingProtocol/{peer}/{version}"] = (1, -2, -3, 10, 20)
        for prefix, numbers in paths.items():
            for number in numbers:
                key = f"{prefix}/{number}"
                with self.subTest(key=key):
                    self.assertIn("evidence", behavior.lookup(results, key))
        for peer in ("name-service/4", "cluster-name-service/3"):
            opening = behavior.lookup(results, f"Extend/MessagingProtocol/{peer}/1")
            self.assertEqual(opening["origin"], "Extend/MessagingProtocol/acceptor/2-4/1")

    def test_extend_channel_and_receiver_boundaries(self):
        results = behavior.check(behavior.REFERENCE)
        base = "Extend/MessagingProtocol"
        for peer in ("initiator", "acceptor", "name-service", "cluster-name-service"):
            last = 3 if peer == "cluster-name-service" else 4
            for version in range(2, last + 1):
                for number in (-10, -7, -6, -5, -4, -1, 11, 12, 13, 14):
                    key = f"{base}/{peer}/{version}/{number}"
                    with self.subTest(key=key):
                        self.assertEqual(behavior.lookup(results, key)["origin"],
                                         f"{base}/initiator/2-4/{number}")
        with self.assertRaisesRegex(ValueError, "unknown"):
            behavior.lookup(results, f"{base}/cluster-name-service/4/14")
        for protocol, version, number, topic in (
            ("NamedCache", 2, 42, "change-a-remote-index"),
            ("NamedCache", 13, 1000, "resume-a-cache-query"),
            ("TopicService", 1, 1, "inspect-a-remote-topic"),
            ("NamedTopic", 1, 1, "manage-a-subscriber-group"),
            ("TopicService", 1, 12, "create-a-remote-subscriber"),
            ("NamedTopic", 1, 12, "initialize-a-remote-subscription"),
            ("NamedTopic", 1, 17, "commit-after-remote-reassignment"),
            ("NamedTopic", 1, 23, "seek-on-a-remote-topic"),
        ):
            key = f"Extend/{protocol}Protocol/shared/{version}/{number}"
            with self.subTest(key=key):
                self.assertEqual(behavior.lookup(results, key)["topic"], topic)

    def test_grpc_methods_and_descriptors(self):
        results = behavior.check(behavior.REFERENCE)
        expected = {
            "RPC/coherence.NamedCacheService/aggregate": "select-a-legacy-aggregation-target",
            "RPC/coherence.NamedCacheService/events": "open-the-legacy-event-stream",
            "Protobuf/coherence.MapListenerErrorResponse": "match-a-legacy-listener-reply",
            "Protobuf/coherence.cache.v1.ExecuteRequest": "select-a-grpc-aggregation-target",
            "Enum/coherence.cache.v1.ContinuousAggregationRequest.Operation": "manage-a-continuous-grpc-aggregate",
            "Protobuf/coherence.common.v1.CollectionOfInt64": "identify-the-grpc-long-collection",
            "Protobuf/coherence.concurrent.queue.v1.QueueOfferResult": "interpret-a-grpc-queue-offer",
            "Enum/coherence.topic.v1.CommitResponseStatus": "grpc-topic-commit",
            "Protobuf/coherence.topic.v1.SeekResponse": "grpc-topic-seek",
        }
        for key, topic in expected.items():
            with self.subTest(key=key):
                result = behavior.lookup(results, key)
                self.assertEqual(result["topic"], topic)
                self.assertEqual(result["origin"], key)
        with self.assertRaisesRegex(ValueError, "unknown"):
            behavior.lookup(results, "RPC/coherence.NamedCacheService/Aggregate")

    def test_real_registry_boundaries(self):
        results = behavior.check(behavior.REFERENCE)
        for service, name in (("ClusterService", "ServiceJoinRequest"),
                              ("PartitionedCache", "OwnershipResponse"),
                              ("ReplicatedCache", "LeaseUpdateRequest")):
            self.assertEqual(behavior.lookup(results, f"Grid/{service}/42")["name"], name)
        self.assertEqual(len({results[f"Grid/{s}/-13"]["topic"]
                              for s in ("ClusterService", "PartitionedCache", "ProxyService")}), 3)
        for number in (52, 62, 73, 87):
            self.assertEqual(results[f"Grid/PagedTopic/{number}"]["topic"], "filter-requests")
        key = "Extend/MessagingProtocol/cluster-name-service"
        self.assertEqual(behavior.lookup(results, key + "/3/-9")["topic"], "local-peer-responses")
        with self.assertRaisesRegex(ValueError, "unknown"):
            behavior.lookup(results, key + "/4/-9")
        self.assertEqual(behavior.lookup(results, "Extend/NamedCacheProtocol/shared/12/0")["name"], "Response")
