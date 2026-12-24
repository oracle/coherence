# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.


"""Launch only disposable local peers. Run from the prj directory."""

import argparse
import os
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import time
import uuid


def run(args, out):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    options = [f"-Dcoherence.cluster=peers-{uuid.uuid4()}", f"-Dcoherence.clusterport={port}",
               "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.wka=127.0.0.1",
               "-Dcoherence.management=none", "-Dcoherence.log.level=2"]
    peers = {}

    def log(name):
        return (out / name).read_text(errors="replace")

    def start(name, command):
        with (out / name).open("w") as stream:
            peers[name] = subprocess.Popen(command, stdin=subprocess.PIPE,
                                           stdout=stream, stderr=subprocess.STDOUT)

    def wait(name, pattern, timeout=25):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            if re.search(pattern, log(name), re.MULTILINE):
                return
            if peers[name].poll() is not None:
                break
            time.sleep(.025)
        raise RuntimeError(f"Incomplete trace for {name}, missing {pattern}")

    def signal(name):
        peers[name].stdin.write(b"x")
        peers[name].stdin.flush()

    def compile_peer(main, *flags):
        source = Path(__file__).with_name(main + ".java")
        subprocess.run(["javac", *flags, "-cp", args.jar, "-d", out, source], check=True)

    try:
        if args.mode == "senior":
            compile_peer("AdmissionTrace")
            options += ["-Dcoherence.profile=thin", "-Dcoherence.distributed.localstorage=true",
                        "-Dcoherence.distributed.partitions=17"]
            for number, name in enumerate("ABC", 1):
                start(name, ["java", "-cp", os.pathsep.join([args.jar, str(out)]),
                             *options, "AdmissionTrace", name])
                wait(name, f"^CLUSTER {number}$")
                if name != "C":
                    wait(name, "^UP " + name + " .* cluster=1 service=1$")
            signal("A")
            wait("A", "^BLOCKED ")
            signal("C")
            wait("A", "^JOINING 3$", 10)
            wait("C", r"^PENDING \d+ to 1$", 4)
            peers["A"].kill()
            peers["A"].wait(timeout=10)
            if "EXPIRED" in log("A"):
                raise RuntimeError("Missed the blocked service window")
            wait("C", "^RECOVERED$", 55)
            wait("C", r"^PENDING \d+ to 2$", 2)
            if peers["C"].wait(timeout=15):
                raise RuntimeError("C failed")
        elif args.mode == "topic":
            compile_peer("TopicReassignmentTrace")
            command = ["java", "-cp", os.pathsep.join([args.jar, str(out)]), *options,
                       "TopicReassignmentTrace"]
            start("proxy", command + ["proxy"])
            wait("proxy", "^PROXYREADY$")
            if args.disconnect:
                start("owner", command + ["owner-" + args.disconnect])
                wait("owner", "^HELD$")
                start("survivor", command + ["survivor"])
                wait("survivor", "^WAITING$")
                signal("owner")
                wait("owner", "^EXPECT last=")
                if peers["owner"].poll() is not None or "ASSIGNED 0" in log("survivor"):
                    raise RuntimeError("Missed the owner-loss window")
                peers["owner"].kill()
                if peers["owner"].wait(timeout=10) == 0:
                    raise RuntimeError("Owner exited normally")
                if peers["survivor"].wait(timeout=95):
                    raise RuntimeError("Survivor failed")
                wait("survivor", "^ASSIGNED 0 on ")
                expected = re.search(r"^EXPECT (.+)$", log("owner"), re.MULTILINE)
                observed = re.search(r"^ACTUAL (.+)$", log("survivor"), re.MULTILINE)
                if not observed or expected[1] != observed[1]:
                    raise RuntimeError("Unexpected group commit or first delivery after disconnect")
                return
            start("client", command + [args.seek or "client"])
            if peers["client"].wait(timeout=120):
                raise RuntimeError("Topic client failed")
        else:
            compile_peer("ClientVersionTrace", "--release", "21")
            resources = "test/functional/extend/src/main/resources"
            options.append(f"-Dtest.multicast.port={port}")

            def command(java, jar, config):
                return [java, "-cp", os.pathsep.join([jar, str(out), resources]), *options,
                        f"-Dcoherence.cacheconfig={config}-cache-config-simple.xml", "ClientVersionTrace"]

            start("proxy", command("java", args.jar, "server") + ["proxy"])
            wait("proxy", "^PROXYREADY$")
            previous = "absent"
            for label, jar, java, version in (("22.06.8", args.older, args.java21, "11"),
                                              ("24.09", args.newer, args.java21, "11"),
                                              ("27.1", args.jar, "java", "13")):
                start(label, command(java, jar, "client") + [label, previous, version])
                if peers[label].wait(timeout=30):
                    raise RuntimeError(f"Client {label} failed")
                previous = label
    finally:
        for name, peer in reversed(list(peers.items())):
            if peer.poll() is None:
                try:
                    peer.communicate(b"xx", timeout=10)
                except subprocess.TimeoutExpired:
                    peer.kill()
                    peer.wait()
            print(name, log(name).strip(), sep="\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("senior").add_argument("jar")
    topic = modes.add_parser("topic")
    topic.add_argument("jar")
    probe = topic.add_mutually_exclusive_group()
    probe.add_argument("--disconnect", choices=("before", "after"), help="kill the owner before or after commit")
    probe.add_argument("--seek", choices=("before", "at", "after"), help="compare position and timestamp seeks after replay")
    versions = modes.add_parser("versions")
    for option in ("jar", "java21", "older", "newer"):
        versions.add_argument(option)
    with tempfile.TemporaryDirectory() as folder:
        run(parser.parse_args(), Path(folder))
