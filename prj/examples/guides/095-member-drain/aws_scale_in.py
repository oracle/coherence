# Copyright (c) 2026, Oracle and/or its affiliates.
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Drain one Coherence member before removing its EC2 Auto Scaling instance."""

import argparse
import base64
import getpass
import http.client
import json
import ssl
import time
import uuid
from urllib.parse import urlsplit

import boto3
from botocore.config import Config


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def management(args):
    """Use one trusted cluster endpoint, including when the target becomes unready."""
    url = urlsplit(args.endpoint)
    context = ssl.create_default_context(cafile=args.ca)
    require(url.scheme == "https" and url.hostname and url.username is None
            and url.path in ("", "/") and not url.query and not url.fragment,
            "Provide an HTTPS origin without credentials or a path")
    if args.cert:
        context.load_cert_chain(args.cert, args.key)
    password = getpass.getpass("Coherence management password: ")
    token = base64.b64encode(f"{args.user}:{password}".encode()).decode()

    def request(path, body=None):
        client = http.client.HTTPSConnection(url.hostname, url.port, context=context, timeout=10)
        try:
            client.request("GET" if body is None else "POST", "/management/coherence/cluster" + path,
                           body=None if body is None else json.dumps(body),
                           headers={"Authorization": "Basic " + token, "Content-Type": "application/json",
                                    "Accept": "application/json"})
            response = client.getresponse()
            require(response.status == (200 if body is None else 202),
                    f"Management returned HTTP {response.status} for {path}")
            return json.load(response)
        finally:
            client.close()

    return request


def inventory(asg, ec2, args):
    """Require a stable, unweighted group and identify the VM by its primary private IP."""
    result = asg.describe_auto_scaling_groups(AutoScalingGroupNames=[args.group])
    require(len(result["AutoScalingGroups"]) == 1, "Expected exactly one Auto Scaling group")
    group = result["AutoScalingGroups"][0]
    instances = group["Instances"]
    require(group["AutoScalingGroupARN"] == args.group_arn, "Unexpected account, region or group")
    require(group["MinSize"] < group["DesiredCapacity"] == len(instances)
            and group.get("DesiredCapacityType", "units") == "units"
            and "MixedInstancesPolicy" not in group, "Check capacity, minimum size and group type")
    require(len(group["AvailabilityZones"]) == 1 or any(
        p["ProcessName"] == "AZRebalance" for p in group["SuspendedProcesses"]),
        "Automatic AZ rebalancing could terminate another member")
    require(all(i["LifecycleState"] == "InService" and i["HealthStatus"] == "Healthy"
                and "WeightedCapacity" not in i for i in instances), "Group is changing or unhealthy")
    ids = frozenset(i["InstanceId"] for i in instances)
    require(args.instance in ids, "Instance is outside the group")
    reservation, = ec2.describe_instances(InstanceIds=[args.instance])["Reservations"]
    vm, = reservation["Instances"]
    require(vm["InstanceId"] == args.instance and vm["State"]["Name"] == "running"
            and "InstanceLifecycle" not in vm and vm["PrivateIpAddress"], "Expected a running On-Demand VM")
    return ids, vm["PrivateIpAddress"]


def discover(request, args, ip):
    """Bind the EC2 identity to the same JVM on both sides of drain discovery."""
    require(request("?fields=clusterName&links=")["clusterName"] == args.cluster, "Wrong cluster")
    fields = "?fields=nodeId,memberName,unicastAddress,UID&links="
    members = request("/members" + fields)["items"]
    matches = [m for m in members if m["memberName"] == args.instance
               or m["unicastAddress"].split("/")[-1] == ip]
    require(len(matches) == 1, "Expected a single member on the selected VM")
    member = matches[0]
    node = int(member["nodeId"])
    require(node > 0 and member["UID"] and member["memberName"] == args.instance
            and member["unicastAddress"].split("/")[-1] == ip, "Member name or IP mismatch")
    path = f"/members/{node}"
    info = request(path + "/drain")
    # The Node MBean UID and the drain protocol targetUid use different representations.
    current = request(path + fields)
    require(all(current[k] == member[k] for k in ("nodeId", "memberName", "unicastAddress", "UID"))
            and info["protocolVersion"] == 1 and info["targetUid"], "Member changed or lacks drain support")
    return path + "/drain", member["UID"], info


def scale_in(asg, ec2, request, args):
    ids, ip = inventory(asg, ec2, args)
    path, uid, info = discover(request, args, ip)
    target = info["targetUid"]
    require(info["draining"] is False and not info.get("id"), "Reconcile the existing drain first")
    print(f"Group {args.group_arn}, instance {args.instance}, address {ip}, {path}, target {target}")
    if not args.execute:
        print("Preview only. No drain or termination requested.")
        return

    token = str(uuid.uuid4())
    print(f"Request {token}", flush=True)
    deadline = time.monotonic() + args.timeout
    op = request(path, {"requestId": token, "expectedTargetUid": target,
                        "timeoutMillis": args.timeout * 1000})
    operation = str(uuid.UUID(op["id"]))
    status_path = path + "/" + operation
    print(f"Monitor {status_path}", flush=True)

    def check(status):
        require(status["targetUid"] == target and status["id"] == operation
                and status["attempt"] == 1, "Unexpected drain identity or attempt")
        require(time.monotonic() < deadline, "Local deadline expired. Inspect the retained drain.")

    check(op)
    while True:
        status = request(status_path)
        check(status)
        if status["state"] == "DRAINED" and status["readyToStop"] is True:
            break
        require(status["state"] in ("PENDING", "DRAINING"),
                f"Keep the VM running. {status['state']} {status.get('blockers', [])}")
        time.sleep(2)

    # A historical success cannot authorize removal of a replacement JVM.
    require(inventory(asg, ec2, args) == (ids, ip), "Group membership or private address changed")
    current_path, current_uid, current = discover(request, args, ip)
    require((current_path, current_uid) == (path, uid) and current["draining"] is True,
            "Member changed or drain withdrawn")
    check(current)
    status = request(status_path)
    check(status)
    require(status["state"] == "DRAINED" and status["readyToStop"] is True, "Readiness changed")
    print(f"Requesting removal of {args.instance}. Reconcile any uncertain result with AWS.", flush=True)
    result = asg.terminate_instance_in_auto_scaling_group(
        InstanceId=args.instance, ShouldDecrementDesiredCapacity=True)
    print("Track Auto Scaling activity", result["Activity"]["ActivityId"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for name in ("group-arn", "instance", "region", "cluster", "endpoint", "user", "ca"):
        parser.add_argument("--" + name, required=True)
    parser.add_argument("--cert", help="Client certificate chain for mutual TLS")
    parser.add_argument("--key", help="Client private key")
    parser.add_argument("--timeout", type=int, default=300, help="Drain deadline in seconds")
    parser.add_argument("--execute", action="store_true", help="Drain and terminate the selected instance")
    options = parser.parse_args()
    if not 1 <= options.timeout <= 604800 or bool(options.cert) != bool(options.key):
        parser.error("Use a timeout of 1 to 604800 seconds and supply --cert and --key together")
    options.group = options.group_arn.split(":autoScalingGroupName/")[-1]
    session = boto3.Session(region_name=options.region)
    # An ambiguous termination result requires reconciliation, not an automatic retry.
    config = Config(retries={"total_max_attempts": 1}, connect_timeout=5, read_timeout=10)
    scale_in(session.client("autoscaling", config=config), session.client("ec2", config=config),
             management(options), options)
