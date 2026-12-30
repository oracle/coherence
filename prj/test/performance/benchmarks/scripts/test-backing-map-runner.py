#!/usr/bin/env python3
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Offline checks for the backing-map matrix and protocol parser."""
import importlib.util
import pathlib
import subprocess
import unittest
from unittest.mock import Mock
import xml.etree.ElementTree as ET

path = pathlib.Path(__file__).with_name("run-backing-map-oci.py")
spec = importlib.util.spec_from_file_location("backing_map_oci", path)
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)

class MatrixTests(unittest.TestCase):
    def test_only_supported_profiles(self):
        root = ET.fromstring(runner.configuration(runner.MAPS, runner.POLICIES))
        schemes = root.find("{*}caching-schemes")
        self.assertEqual(11, len(schemes))
        for scheme in schemes:
            name = scheme.find("{*}scheme-name").text
            mat = scheme.find("{*}materialization-cache")
            self.assertEqual(not name.endswith("-off"), mat is not None)
            self.assertFalse(name.startswith("cache-") and mat is not None)

    def test_stock_xml_does_not_load_local_map(self):
        xml = runner.configuration(["hash", "cache"], ["off"])
        self.assertNotIn("local-map", xml)
        self.assertNotIn("materialization-cache", xml)
        self.assertEqual(2, len(ET.fromstring(xml).find("{*}caching-schemes")))

    def test_maps_share_service_resources(self):
        root = ET.fromstring(runner.configuration(runner.MAPS, runner.POLICIES))
        for scheme in root.find("{*}caching-schemes"):
            self.assertEqual("61", scheme.find("{*}partition-count").text)
            self.assertEqual("1", scheme.find("{*}backup-count").text)
            self.assertEqual("platform", scheme.find("{*}daemon-pool").text)
            self.assertEqual("4", scheme.find("{*}thread-count").text)
            self.assertEqual("false", scheme.find("{*}backing-map-scheme/{*}partitioned").text)

    def test_limits_and_population(self):
        root = ET.fromstring(runner.configuration(["local", "hash"], runner.POLICIES))
        for scheme in root.find("{*}caching-schemes"):
            name = scheme.find("{*}scheme-name").text
            mat = scheme.find("{*}materialization-cache")
            if mat is not None:
                self.assertEqual("eager" if "-eager" in name else "lazy", mat.find("{*}population").text)
                limit = mat.find("{*}high-units")
                self.assertEqual(name.endswith("Cap"), limit is not None)
                if limit is not None:
                    self.assertEqual("512", limit.text)

    def test_protocol_requires_exactly_one_row(self):
        self.assertEqual([1, 2, 3], runner.numbers(["noise", "RESULT 1 2 3"], "RESULT"))
        for rows in [[], ["RESULT 1", "RESULT 2"]]:
            with self.assertRaises(AssertionError):
                runner.numbers(rows, "RESULT")

    def test_latency_rates_cover_all_workloads(self):
        self.assertTrue({op.removeprefix("indexed-") for op in runner.BASE_OPS} <= set(runner.RATES))
        self.assertTrue(all(rate > 0 for rate in runner.RATES.values()))

    def test_confirmation_profiles_are_exact(self):
        self.assertEqual([("local", "off"), ("local", "lazy"), ("hash", "off"),
                          ("hash", "lazy"), ("cache", "off")],
                         runner.profiles(["local", "hash", "cache"], ["off", "lazy"]))

    def test_fresh_profiles_restart_without_restaging(self):
        driver = self.cleanup_driver()
        from types import SimpleNamespace
        driver.a = SimpleNamespace(maps=["local", "hash", "cache"], policies=["off", "lazy"],
                                   start_round=1, rounds=2, fresh_profiles=True, only_profile=None)
        driver.stage = Mock()
        driver.start = Mock()
        driver.stop = Mock()
        driver.block = Mock()
        driver.roots = {}
        driver.run()
        self.assertEqual(1, driver.stage.call_count)
        self.assertEqual(10, driver.start.call_count)
        self.assertEqual(20, driver.block.call_count)
        labels = [call.args[1] for call in driver.start.call_args_list]
        self.assertEqual(labels[:5], list(reversed(labels[5:])))

    def test_one_profile_keeps_full_xml(self):
        maps, policies = ["local", "hash", "cache"], ["off", "lazy"]
        xml = runner.configuration(maps, policies)
        self.assertEqual([("local", "off")], runner.profiles(maps, policies, "local:off"))
        self.assertEqual(xml, runner.configuration(maps, policies))
        with self.assertRaises(AssertionError):
            runner.profiles(maps, policies, "local:eager")

    def cleanup_driver(self, verified=False):
        driver = object.__new__(runner.Driver)
        driver.roots = {"host": "/var/tmp/backingmap40510976.test"}
        driver.verified_staging = {"host"} if verified else set()
        driver.manifest = {"jar": "expected"}
        driver.emit = Mock()
        driver.remote = Mock(return_value=subprocess.CompletedProcess([], 0, ""))
        return driver

    def test_incomplete_staging_is_not_deleted(self):
        driver = self.cleanup_driver()
        driver.cleanup_host("host")
        self.assertEqual(1, driver.remote.call_count)
        self.assertEqual("retained_incomplete_staging", driver.emit.call_args.args[0])

    def test_live_process_blocks_cleanup(self):
        driver = self.cleanup_driver(True)
        driver.remote.return_value.stdout = "123 java benchmark"
        with self.assertRaises(RuntimeError):
            driver.cleanup_host("host")
        self.assertEqual(1, driver.remote.call_count)

    def test_wrong_hash_blocks_cleanup(self):
        driver = self.cleanup_driver(True)
        driver.remote.side_effect = [subprocess.CompletedProcess([], 0, ""),
                                    subprocess.CompletedProcess([], 0, "wrong  coherence.jar")]
        with self.assertRaises(AssertionError):
            driver.cleanup_host("host")
        self.assertEqual(2, driver.remote.call_count)

    def test_verified_redundant_jar_is_retired(self):
        driver = self.cleanup_driver(True)
        driver.remote.side_effect = [subprocess.CompletedProcess([], 0, ""),
                                    subprocess.CompletedProcess([], 0, "expected  coherence.jar"),
                                    subprocess.CompletedProcess([], 0, "")]
        driver.cleanup_host("host")
        self.assertEqual("rm -- /var/tmp/backingmap40510976.test/coherence.jar", driver.remote.call_args.args[1])
        self.assertEqual("retired_staging_jar", driver.emit.call_args.args[0])

    def test_cached_jar_requires_expected_hash(self):
        driver = self.cleanup_driver()
        driver.remote.return_value.stdout = "wrong  source.jar"
        with self.assertRaises(AssertionError):
            driver.copy_cached_jar("host", "/var/tmp/backingmap40510976.artifacts.test/source.jar", "/new.jar")
        self.assertEqual(1, driver.remote.call_count)

    def test_cached_jar_is_copied_not_moved(self):
        driver = self.cleanup_driver()
        driver.remote.return_value.stdout = "expected  source.jar"
        driver.copy_cached_jar("host", "/var/tmp/backingmap40510976.artifacts.test/source.jar", "/new.jar")
        self.assertEqual("cp -- /var/tmp/backingmap40510976.artifacts.test/source.jar /new.jar",
                         driver.remote.call_args.args[1])

if __name__ == "__main__":
    unittest.main()
