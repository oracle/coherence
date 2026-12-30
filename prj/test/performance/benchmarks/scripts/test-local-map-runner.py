#!/usr/bin/env python3
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Test the runner's polling contract without SSH or a Coherence process."""
import ast
import pathlib
import shlex
import types
import unittest

source = pathlib.Path(__file__).with_name("run-local-map-oci.py").read_text()
module = ast.parse(source)
function = next(n for n in module.body if isinstance(n, ast.FunctionDef) and n.name == "await_file")
code = compile(ast.Module(body=[function], type_ignores=[]), str(__file__), "exec")

class PollingTests(unittest.TestCase):
    def fixture(self, returns):
        calls = []
        values = iter(returns)
        clock = iter(range(1000))
        def run(host, command, **kwargs):
            calls.append(command)
            return types.SimpleNamespace(returncode=next(values), stdout="early exit log")
        namespace = {"run": run, "shlex": shlex,
                     "time": types.SimpleNamespace(monotonic=lambda: next(clock), sleep=lambda n: None)}
        exec(code, namespace)
        return namespace["await_file"], calls

    def test_normal_exit_between_polls_is_success(self):
        poll, calls = self.fixture([1, 0])
        poll("host", "/private/test", "exit")
        self.assertEqual(2, len(calls))
        self.assertTrue(all(command.endswith("/exit") for command in calls))

    def test_early_exit_before_ready_is_failure(self):
        poll, calls = self.fixture([1, 0, 0])
        with self.assertRaisesRegex(RuntimeError, "early exit log"):
            poll("host", "/private/test", "ready")

    def test_ready_is_success(self):
        poll, calls = self.fixture([0])
        poll("host", "/private/test", "ready")
        self.assertEqual(1, len(calls))

    def test_deadline_is_bounded(self):
        poll, calls = self.fixture([1] * 10)
        with self.assertRaises(TimeoutError):
            poll("host", "/private/test", "exit", timeout=3)

if __name__ == "__main__":
    unittest.main()
