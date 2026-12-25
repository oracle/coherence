# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.


"""Launch only disposable local peers. Run from the prj directory."""

import argparse
import errno
import os
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import time
import uuid


def jar_file(value):
    """Require one local archive, never a class path or a launcher option."""
    path = Path(value).resolve()
    if os.pathsep in str(path) or path.suffix != ".jar" or not path.is_file():
        raise argparse.ArgumentTypeError("expected one local JAR file")
    return str(path)


def java21(value):
    path = Path(value).resolve()
    release = path.parent.parent / "release"
    if (path.parts[-2:] != ("bin", "java") or not path.is_file() or not os.access(path, os.X_OK)
            or not release.is_file() or not re.search(r'^JAVA_VERSION="21[."]', release.read_text(), re.M)):
        raise argparse.ArgumentTypeError("expected bin/java from a local JDK 21")
    return str(path)


def cluster_port():
    """Choose a loopback port available for both discovery and TCP connections."""
    for _ in range(10):
        with socket.socket(type=socket.SOCK_DGRAM) as udp, socket.socket() as tcp:
            udp.bind(("127.0.0.1", 0))
            try:
                tcp.bind(udp.getsockname())
                return udp.getsockname()[1]
            except OSError as exc:
                if exc.errno != errno.EADDRINUSE:
                    raise
    raise RuntimeError("No free loopback port for the cluster")


class Peers:
    """Keep the processes and trace files owned by one isolated cluster."""

    def __init__(self, out, jar):
        self.out = out
        self.jar = jar
        self.processes = {}
        self.port = cluster_port()
        self.options = [f"-Dcoherence.cluster=peers-{uuid.uuid4()}",
                        f"-Dcoherence.clusterport={self.port}",
                        "-Dcoherence.localhost=127.0.0.1", "-Dcoherence.wka=127.0.0.1",
                        "-Dcoherence.management=none", "-Dcoherence.log.level=2"]

    def command(self, main):
        return ["java", "-cp", os.pathsep.join([self.jar, str(self.out)]), *self.options, main]

    def log(self, name):
        return (self.out / name).read_text(errors="replace")

    def start(self, name, command):
        with (self.out / name).open("w") as stream:
            self.processes[name] = subprocess.Popen(
                command, stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT)

    def wait(self, name, pattern, timeout=25):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            if re.search(pattern, self.log(name), re.MULTILINE):
                return
            if self.processes[name].poll() is not None:
                break
            time.sleep(.025)
        raise RuntimeError(f"Incomplete trace for {name}, missing {pattern}")

    def signal(self, name):
        self.processes[name].stdin.write(b"x")
        self.processes[name].stdin.flush()

    def kill(self, name):
        peer = self.processes[name]
        peer.kill()
        return peer.wait(timeout=10)

    def compile_peer(self, main, *flags):
        source = Path(__file__).with_name(main + ".java")
        subprocess.run(["javac", *flags, "-cp", self.jar, "-d", self.out, source], check=True)

    def close(self):
        for name, peer in reversed(list(self.processes.items())):
            if peer.poll() is None:
                try:
                    peer.communicate(b"xx", timeout=10)
                except subprocess.TimeoutExpired:
                    peer.kill()
                    peer.wait()
            print(name, self.log(name).strip(), sep="\n")


def run_senior(peers):
    peers.compile_peer("AdmissionTrace")
    peers.options += ["-Dcoherence.profile=thin", "-Dcoherence.distributed.localstorage=true",
                      "-Dcoherence.distributed.partitions=17"]
    for number, name in enumerate("ABC", 1):
        peers.start(name, peers.command("AdmissionTrace") + [name])
        peers.wait(name, f"^CLUSTER {number}$")
        if name != "C":
            peers.wait(name, "^UP " + name + " .* cluster=1 service=1$")
    peers.signal("A")
    peers.wait("A", "^BLOCKED ")
    peers.signal("C")
    peers.wait("A", "^JOINING 3$", 10)
    peers.wait("C", r"^PENDING \d+ to 1$", 4)
    peers.kill("A")
    if "EXPIRED" in peers.log("A"):
        raise RuntimeError("Missed the blocked service window")
    peers.wait("C", "^RECOVERED$", 55)
    peers.wait("C", r"^PENDING \d+ to 2$", 2)
    if peers.processes["C"].wait(timeout=15):
        raise RuntimeError("C failed")


def disconnect_owner(peers, command, timing):
    peers.start("owner", command + ["owner-" + timing])
    peers.wait("owner", "^HELD$")
    peers.start("survivor", command + ["survivor"])
    peers.wait("survivor", "^WAITING$")
    peers.signal("owner")
    peers.wait("owner", "^EXPECT last=")
    if peers.processes["owner"].poll() is not None or "ASSIGNED 0" in peers.log("survivor"):
        raise RuntimeError("Missed the owner-loss window")
    if peers.kill("owner") == 0:
        raise RuntimeError("Owner exited normally")
    if peers.processes["survivor"].wait(timeout=95):
        raise RuntimeError("Survivor failed")
    peers.wait("survivor", "^ASSIGNED 0 on ")
    expected = re.search(r"^EXPECT (.+)$", peers.log("owner"), re.MULTILINE)
    observed = re.search(r"^ACTUAL (.+)$", peers.log("survivor"), re.MULTILINE)
    if not observed or expected[1] != observed[1]:
        raise RuntimeError("Unexpected group commit or first delivery after disconnect")


def run_topic(peers, args):
    peers.compile_peer("TopicReassignmentTrace")
    command = peers.command("TopicReassignmentTrace")
    peers.start("proxy", command + ["proxy"])
    peers.wait("proxy", "^PROXYREADY$")
    if args.disconnect:
        disconnect_owner(peers, command, args.disconnect)
        return
    peers.start("client", command + [args.seek or "client"])
    if peers.processes["client"].wait(timeout=120):
        raise RuntimeError("Topic client failed")


def run_versions(peers, args):
    peers.compile_peer("ClientVersionTrace", "--release", "21")
    resources = "test/functional/extend/src/main/resources"
    peers.options.append(f"-Dtest.multicast.port={peers.port}")

    def command(java, jar, config):
        return [java, "-cp", os.pathsep.join([jar, str(peers.out), resources]), *peers.options,
                f"-Dcoherence.cacheconfig={config}-cache-config-simple.xml", "ClientVersionTrace"]

    peers.start("proxy", command("java", args.jar, "server") + ["proxy"])
    peers.wait("proxy", "^PROXYREADY$")
    previous = "absent"
    for label, jar, java, version in (("22.06.8", args.older, args.java21, "11"),
                                      ("24.09", args.newer, args.java21, "11"),
                                      ("27.1", args.jar, "java", "13")):
        peers.start(label, command(java, jar, "client") + [label, previous, version])
        if peers.processes[label].wait(timeout=30):
            raise RuntimeError(f"Client {label} failed")
        previous = label


def run(args, out):
    peers = Peers(out, args.jar)
    try:
        if args.mode == "senior":
            run_senior(peers)
        elif args.mode == "topic":
            run_topic(peers, args)
        else:
            run_versions(peers, args)
    finally:
        peers.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("senior").add_argument("jar", type=jar_file)
    topic = modes.add_parser("topic")
    topic.add_argument("jar", type=jar_file)
    probe = topic.add_mutually_exclusive_group()
    probe.add_argument("--disconnect", choices=("before", "after"), help="kill the owner before or after commit")
    probe.add_argument("--seek", choices=("before", "at", "after"), help="compare position and timestamp seeks after replay")
    versions = modes.add_parser("versions")
    versions.add_argument("jar", type=jar_file)
    versions.add_argument("java21", type=java21)
    versions.add_argument("older", type=jar_file)
    versions.add_argument("newer", type=jar_file)
    with tempfile.TemporaryDirectory() as folder:
        run(parser.parse_args(), Path(folder))
