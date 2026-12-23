# Copyright (c) 2026, Oracle and/or its affiliates.
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Offline checks for the EC2 scale-in example. No AWS credentials or network required."""

from contextlib import redirect_stdout
from copy import deepcopy
from io import StringIO
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from uuid import UUID

import aws_scale_in


class ScaleInTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(group="orders", group_arn="orders-arn", instance="i-1",
                                    cluster="orders-cluster", timeout=30, execute=True)
        self.group = dict(AutoScalingGroupARN=self.args.group_arn, MinSize=2, DesiredCapacity=3,
                          AvailabilityZones=["us-east-1a"], SuspendedProcesses=[],
                          Instances=[dict(InstanceId=f"i-{i}", LifecycleState="InService",
                                          HealthStatus="Healthy") for i in range(1, 4)])
        self.vm = dict(InstanceId="i-1", PrivateIpAddress="10.0.0.1", State={"Name": "running"})
        self.asg, self.ec2 = Mock(), Mock()
        self.asg.describe_auto_scaling_groups.return_value = {"AutoScalingGroups": [self.group]}
        self.ec2.describe_instances.return_value = {"Reservations": [{"Instances": [self.vm]}]}
        self.terminate = self.asg.terminate_instance_in_auto_scaling_group
        self.terminate.return_value = {"Activity": {"ActivityId": "simulated"}}
        self.member = dict(nodeId="7", UID="node", memberName="i-1", unicastAddress="/10.0.0.1")
        self.info = dict(protocolVersion=1, targetUid="target", draining=False)
        self.operation = dict(id="15d4a9cc-b0b4-4897-8c6c-01ddadb749bb", attempt=1, targetUid="target")
        self.ready = dict(self.operation, state="DRAINED", readyToStop=True)
        self.current = dict(self.info, **self.operation, draining=True)
        self.request = Mock(side_effect=self.management)
        self.status = Mock(return_value=self.ready)
        self.admitted = False

    def management(self, path, body=None):
        if path.startswith("?"):
            return {"clusterName": self.args.cluster}
        if path.startswith("/members?"):
            return {"items": [self.member]}
        if path.startswith("/members/7?"):
            return self.member
        if path == "/members/7/drain":
            if body is None:
                return self.current if self.admitted else self.info
            self.assertFalse(self.admitted)
            self.assertEqual(body["expectedTargetUid"], "target")
            self.assertEqual(body["timeoutMillis"], 30000)
            UUID(body["requestId"])
            self.admitted = True
            return dict(self.operation, state="PENDING")
        self.assertEqual(path, "/members/7/drain/" + self.operation["id"])
        return self.status()

    def run_example(self):
        with redirect_stdout(StringIO()), patch("aws_scale_in.time.sleep"):
            aws_scale_in.scale_in(self.asg, self.ec2, self.request, self.args)

    def assert_stopped(self):
        with self.assertRaises(RuntimeError):
            self.run_example()
        self.terminate.assert_not_called()

    def test_preview_only_reads(self):
        self.args.execute = False
        self.run_example()
        self.assertFalse(self.admitted)
        self.terminate.assert_not_called()

    def test_wait_and_recheck_before_targeted_decrement(self):
        self.status.side_effect = [dict(self.ready, state="DRAINING", readyToStop=False),
                                   self.ready, self.ready]
        self.run_example()
        self.assertEqual(self.status.call_count, 3)
        self.assertEqual(self.asg.describe_auto_scaling_groups.call_count, 2)
        self.assertEqual(self.ec2.describe_instances.call_count, 2)
        self.terminate.assert_called_once_with(InstanceId="i-1", ShouldDecrementDesiredCapacity=True)

    def test_wrong_ip(self):
        self.vm["PrivateIpAddress"] = "10.0.0.2"
        self.assert_stopped()
        self.assertFalse(self.admitted)

    def test_existing_drain(self):
        self.info = self.current
        self.assert_stopped()
        self.assertFalse(self.admitted)

    def test_uncontrolled_zone_rebalancing(self):
        self.group["AvailabilityZones"].append("us-east-1b")
        self.assert_stopped()
        self.request.assert_not_called()

    def test_minimum_group_size(self):
        self.group["MinSize"] = self.group["DesiredCapacity"]
        self.assert_stopped()
        self.request.assert_not_called()

    def test_local_deadline_at_final_check(self):
        with patch("aws_scale_in.time.monotonic", side_effect=[0, 1, 2, 3, self.args.timeout]):
            self.assert_stopped()
        self.assertEqual(self.status.call_count, 2)

    def test_vm_address_changed(self):
        replacement = dict(self.vm, PrivateIpAddress="10.0.0.2")
        self.ec2.describe_instances.side_effect = [
            {"Reservations": [{"Instances": [vm]}]} for vm in (self.vm, replacement)]
        self.assert_stopped()
        self.assertTrue(self.admitted)

    def test_group_changed(self):
        other = deepcopy(self.group)
        other["Instances"][1]["InstanceId"] = "i-4"
        self.asg.describe_auto_scaling_groups.side_effect = [
            {"AutoScalingGroups": [group]} for group in (self.group, other)]
        self.assert_stopped()

    def test_blocked_or_timed_out(self):
        for state in ("BLOCKED", "TIMED_OUT", "FAILED", "CANCELLED", "TARGET_LEFT"):
            with self.subTest(state=state):
                self.admitted = False
                self.status.return_value = dict(self.ready, state=state, readyToStop=False)
                self.assert_stopped()

    def test_new_member_or_different_operation(self):
        for change in (dict(targetUid="replacement"), dict(id="other"), dict(attempt=2),
                       dict(draining=False)):
            with self.subTest(change=change):
                self.admitted = False
                with patch.dict(self.current, change):
                    self.assert_stopped()

    def test_lost_readiness(self):
        self.status.side_effect = [self.ready, dict(self.ready, readyToStop=False)]
        self.assert_stopped()

    def test_no_termination_after_lost_management_response(self):
        self.status.side_effect = TimeoutError
        with self.assertRaises(TimeoutError):
            self.run_example()
        self.terminate.assert_not_called()

    def test_no_retry_or_cancellation_after_uncertain_termination(self):
        self.terminate.side_effect = TimeoutError
        with self.assertRaises(TimeoutError):
            self.run_example()
        self.terminate.assert_called_once_with(InstanceId="i-1", ShouldDecrementDesiredCapacity=True)
        self.assertEqual(sum(len(call.args) == 2 for call in self.request.call_args_list), 1)
