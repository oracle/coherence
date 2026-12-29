#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Negative controls for incomplete publications and falsely green joint reports."""
from pathlib import Path
import tempfile
import unittest

import ci
import publication as pub


def metadata(version="27.01-20261229.132000-82", sources=None):
    entries = [("jar", "", version), ("pom", "", version), ("jar", "sources", sources or version)]
    return ("<metadata><groupId>com.oracle.coherence.ce</groupId><artifactId>coherence</artifactId>"
            "<version>27.01-SNAPSHOT</version><versioning><snapshotVersions>" + "".join(
        f"<snapshotVersion><extension>{e}</extension><classifier>{c}</classifier><value>{v}</value></snapshotVersion>"
        for e, c, v in entries) + "</snapshotVersions></versioning></metadata>").encode()


class PublicationTests(unittest.TestCase):
    def test_live_peer_directory_cannot_be_rebuilt(self):
        with tempfile.TemporaryDirectory() as tmp:
            with ci.work_lock(tmp, build=False):
                with ci.work_lock(tmp, build=False):
                    pass
                with self.assertRaisesRegex(RuntimeError, "already being"):
                    with ci.work_lock(tmp, build=True):
                        self.fail("live peers were not protected")
            with ci.work_lock(tmp, build=True):
                with self.assertRaises(RuntimeError):
                    with ci.work_lock(tmp, build=False):
                        self.fail("partially built peers were admitted")

    def test_peer_directory_unlocks_on_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(ValueError):
                with ci.work_lock(tmp, build=True):
                    raise ValueError("build failed")
            with ci.work_lock(tmp, build=False):
                pass

    def test_complete_timestamp_set(self):
        self.assertEqual(pub.snapshot_versions(metadata(), "coherence", "27.01-SNAPSHOT"), "27.01-20261229.132000-82")

    def test_sources_must_match_binary(self):
        with self.assertRaisesRegex(ValueError, "incomplete"):
            pub.snapshot_versions(metadata(sources="27.01-20261228.132000-81"), "coherence", "27.01-SNAPSHOT")

    def test_core_and_companions_may_have_different_timestamps(self):
        self.assertEqual(pub.common_build({"core": "27.01-20261229.132000-82", "proxy": "27.01-20261229.132241-82"}, 67), 82)

    def test_partial_publication_fails(self):
        for versions in ({"core": "27.01-20261229.132000-82", "proxy": "27.01-20261229.132241-81"},
                         {"core": "27.01-20261229.132000-66"}):
            with self.assertRaises(ValueError):
                pub.common_build(versions, 67)

    def test_relocated_runtime_rechecks_bytes_and_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            jar = root / "a.jar"
            jar.write_bytes(b"published")
            record = {"path": "a.jar", "sha256": pub.sha256(jar)}
            self.assertEqual(pub.verified_path(root, record), jar.resolve())
            jar.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                pub.verified_path(root, record)
            with self.assertRaises(ValueError):
                pub.verified_path(root, {"path": "../escape.jar", "sha256": "0" * 64})


class AccountingTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.cell = {"track": "pinned", "protocol": "mixed", "format": "pof", "storage": "java"}
        self.summary = {"cell": self.cell, "planSha256": "plan", "status": "passed", "lanes": []}
        for kind, rotation in [("main", n) for n in range(6)] + [("supplement", 0), ("near", 0)]:
            evidence = {"status": "passed", "kind": kind, "rotation": rotation, "runId": kind + str(rotation),
                        "protocolMode": "mixed", "format": "pof", "storage": "java", "classOrigins": {"verified": True},
                        "lane": {"roles": dict(zip(("writer", "reader", "subscriber"), ci.ROTATIONS[rotation]))}}
            if kind == "near":
                evidence["lane"]["cases"] = [{"client": name, "status": "not-advertised" if name == "go" else "passed"} for name in ci.CLIENTS]
            path = self.root / f"{kind}-{rotation}.json"
            pub.write_json(path, evidence)
            self.summary["lanes"].append({"path": path.name, "sha256": pub.sha256(path)})
        self.save()

    def save(self):
        pub.write_json(self.root / "summary.json", self.summary)

    def change_lane(self, index, change):
        record = self.summary["lanes"][index]
        path = self.root / record["path"]
        value = ci.load(path)
        change(value)
        pub.write_json(path, value)
        record["sha256"] = pub.sha256(path)
        self.save()

    def validate(self):
        return ci.validate_shard(self.root, self.cell, "plan")

    def test_exact_counts_keep_exclusions_separate(self):
        self.assertEqual(self.validate(), {"main": 6, "supplement": 1, "near": 2, "notAdvertised": 1})

    def test_missing_lane_is_not_success(self):
        self.summary["lanes"].pop()
        self.save()
        with self.assertRaisesRegex(ValueError, "missing"):
            self.validate()

    def test_duplicated_rotation_is_not_coverage(self):
        self.change_lane(1, lambda v: v.update(rotation=0))
        with self.assertRaisesRegex(ValueError, "wrong lane"):
            self.validate()

    def test_failure_cannot_be_overridden_by_green_summary(self):
        self.change_lane(0, lambda v: v.update(status="failed"))
        with self.assertRaises(ValueError):
            self.validate()

    def test_lost_capability_cannot_be_skipped(self):
        self.change_lane(7, lambda v: v["lane"]["cases"][0].update(status="not-advertised"))
        with self.assertRaisesRegex(ValueError, "silently excluded"):
            self.validate()

    def test_current_go_pof_near_is_required(self):
        self.cell["track"] = "current"
        self.save()
        with self.assertRaisesRegex(ValueError, "silently excluded"):
            self.validate()

    def test_wrong_plan_and_changed_evidence_fail(self):
        with self.assertRaises(ValueError):
            ci.validate_shard(self.root, self.cell, "other-plan")
        (self.root / "main-0.json").write_text("{}")
        with self.assertRaises(ValueError):
            self.validate()

    def test_missing_origins_fail(self):
        self.change_lane(0, lambda v: v.update(classOrigins={}))
        with self.assertRaisesRegex(ValueError, "runtime origins"):
            self.validate()

    def test_matrix_contains_every_role_and_storage_dimension(self):
        self.assertEqual(len(ci.cells(("pinned", "current"))), 16)
        self.assertEqual(len(set(ci.ROTATIONS)), 6)
        self.assertTrue(all(set(r) == set(ci.CLIENTS) for r in ci.ROTATIONS))


if __name__ == "__main__":
    unittest.main()
