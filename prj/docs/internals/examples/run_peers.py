# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.


"""Launch only disposable local peers. Run from the prj directory."""

import argparse
import errno
from enum import Enum
import os
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import time
import uuid


class Seek(str, Enum):
    BEFORE = "before"
    AT = "at"
    AFTER = "after"


def jar_file(value):
    """Require one local archive, never a class path or a launcher option."""
    path = Path(value).resolve()
    if os.pathsep in str(path) or path.suffix != ".jar" or not path.is_file():
        raise argparse.ArgumentTypeError("expected one local JAR file")
    return str(path)


def java21(value):
    home = os.environ.get("JAVA21_HOME")
    if not home:
        raise argparse.ArgumentTypeError("export JAVA21_HOME for the older clients")
    path = (Path(home) / "bin/java").resolve()
    if Path(value).resolve() != path:
        raise argparse.ArgumentTypeError("expected the launcher from JAVA21_HOME")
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

    def environment(self, jar, *resources):
        # keep the class path separate from the launcher options
        classpath = os.pathsep.join([jar, str(self.out), *resources])
        return {**os.environ, "CLASSPATH": classpath}

    def log(self, name):
        return (self.out / name).read_text(errors="replace")

    def start(self, name, main, *arguments, java="java", jar=None, config=None):
        options = self.options.copy()
        resources = []
        if config:
            options.append(f"-Dcoherence.cacheconfig={config}-cache-config-simple.xml")
            resources.append("test/functional/extend/src/main/resources")
        with (self.out / name).open("w") as stream:
            self.processes[name] = subprocess.Popen(
                [java, *options, main, *arguments], env=self.environment(jar or self.jar, *resources),
                stdin=subprocess.PIPE, stdout=stream, stderr=subprocess.STDOUT)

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
        subprocess.run(["javac", *flags, "-d", self.out, source], env=self.environment(self.jar), check=True)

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
        peers.start(name, "AdmissionTrace", name)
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


def disconnect_owner(peers, main, timing):
    mode = {"before": "owner-before", "after": "owner-after"}[timing]
    peers.start("owner", main, mode)
    peers.wait("owner", "^HELD$")
    peers.start("survivor", main, "survivor")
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
    main = "TopicReassignmentTrace"
    peers.compile_peer(main)
    peers.start("proxy", main, "proxy")
    peers.wait("proxy", "^PROXYREADY$")
    if args.disconnect:
        disconnect_owner(peers, main, args.disconnect)
        return
    # use the parsed option to select a fixed Java argument
    if args.seek is Seek.BEFORE:
        mode = Seek.BEFORE.value
    elif args.seek is Seek.AT:
        mode = Seek.AT.value
    elif args.seek is Seek.AFTER:
        mode = Seek.AFTER.value
    else:
        mode = "client"
    peers.start("client", main, mode)
    if peers.processes["client"].wait(timeout=120):
        raise RuntimeError("Topic client failed")


def run_versions(peers, args):
    older_java = java21(args.java21)
    main = "ClientVersionTrace"
    peers.compile_peer(main, "--release", "21")
    peers.options.append(f"-Dtest.multicast.port={peers.port}")
    peers.start("proxy", main, "proxy", config="server")
    peers.wait("proxy", "^PROXYREADY$")
    previous = "absent"
    for label, jar, java, version in (("22.06.8", args.older, older_java, "11"),
                                      ("24.09", args.newer, older_java, "11"),
                                      ("27.1", peers.jar, "java", "13")):
        peers.start(label, main, label, previous, version, java=java, jar=jar, config="client")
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
    probe.add_argument("--seek", type=Seek, metavar="{before,at,after}", help="compare position and timestamp seeks after replay")
    versions = modes.add_parser("versions")
    versions.add_argument("jar", type=jar_file)
    versions.add_argument("java21")
    versions.add_argument("older", type=jar_file)
    versions.add_argument("newer", type=jar_file)
    with tempfile.TemporaryDirectory() as folder:
        try:
            run(parser.parse_args(), Path(folder))
        except argparse.ArgumentTypeError as error:
            parser.error(str(error))
