#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#

"""Run a storage JVM, a storage-disabled gRPC proxy and independent clients.

From this directory with a JDK and Maven, create a classpath for the desired CE build.
    mvn -nsu -f classpath.xml -Dce.version=26.10 dependency:build-classpath -Dmdep.outputFile=cp.txt
    python3 run.py --classpath-file cp.txt

The classpath must contain one coherent CE release (including the JSON and gRPC modules). Supply one or more --driver arguments
as NAME:PROTOCOL:EXECUTABLE. Each executable receives HOST PORT CACHE OP and
must log the actual POF value frames as hex and exit nonzero on a mismatch. Operations run in
order against an initially empty cache. The Java reference probe is included
by default. Results are JSON Lines on stdout, diagnostics go to stderr.
"""

import argparse
from collections import Counter
from contextlib import contextmanager, ExitStack
import json
import os
from pathlib import Path
import queue
import random
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import uuid

MAIN = Path(__file__).resolve().parents[2] / "src/main"
PACKAGE = "grpc.client.interop.conversion."
HOST = "127.0.0.1"
HOOKS = ("pofRead", "pofWrite", "javaRead", "javaWrite")
OPS = ("put", "overwrite", "get", "putall", "getall")
EXPECTED = {
    42: "15929c0102004e0341646101422a024e0345555240",
    43: "15929c0102004e0341646101422b024e0345555240",
}


def ports():
    with ExitStack() as stack:
        # Keep member discovery away from the OS ephemeral ports used by clients.
        allocated = []
        for port in random.sample(range(20000, 45000), 100):
            try:
                for kind in (socket.SOCK_STREAM, socket.SOCK_DGRAM):
                    endpoint = stack.enter_context(socket.socket(socket.AF_INET, kind))
                    endpoint.bind((HOST, port))
            except OSError:
                continue
            allocated.append(port)
            if len(allocated) == 3:
                return allocated
        raise OSError("No free ports for the isolated cluster")


class Member:
    def __init__(self, process, role):
        self.process = process
        self.role = role
        self.responses = queue.Queue()
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self):
        try:
            for line in self.process.stdout:
                if line.startswith("INTEROP "):
                    self.responses.put(line[len("INTEROP ") :].rstrip())
                else:
                    print(f"[{self.role}] {line}", file=sys.stderr, end="")
        finally:
            self.responses.put(None)

    def request(self, command, expected):
        if command:
            self.process.stdin.write(command + "\n")
            self.process.stdin.flush()
        try:
            result = self.responses.get(timeout=60)
        except queue.Empty as error:
            raise TimeoutError(f"{self.role} waiting for {command or 'startup'}") from error
        if result is None or not (result == expected or result.startswith(expected + " ")):
            raise RuntimeError(f"{self.role} {command or 'startup'} returned {result!r}, expected {expected}")
        return result[len(expected) :].strip()

    def counts(self):
        counts = [int(n) for n in self.request("counts", "COUNTS").split()]
        if len(counts) != len(HOOKS) or min(counts) < 0:
            raise ValueError(f"Invalid counts from {self.role}: {counts}")
        return dict(zip(HOOKS, counts))


@contextmanager
def member(cp, role, cluster, cluster_port, grpc_port, ns_port, main_class):
    storage = role == "storage"
    cmd = [
        "java",
        "-Xmx384m",
        "-XX:ActiveProcessorCount=4",
        f"-Dfixture.role={role}",
        f"-Dcoherence.cluster={cluster}",
        f"-Dcoherence.clusterport={cluster_port}",
        f"-Dcoherence.nameservice.port={ns_port}",
        f"-Dcoherence.localhost={HOST}",
        f"-Dcoherence.wka={HOST}",
        "-Dcoherence.ttl=0",
        "-Djava.net.preferIPv4Stack=true",
        "-Dcoherence.log.level=2",
        f"-Dcoherence.distributed.localstorage={str(storage).lower()}",
        f"-Dcoherence.grpc.server.address={HOST}",
        f"-Dcoherence.grpc.server.port={grpc_port}",
        f"-Dcoherence.grpc.enabled={str(not storage).lower()}",
        "-Dcoherence.pof.config=grpc/client/interop/conversion/pof-config.xml",
        "-Dcoherence.cacheconfig=grpc/client/interop/conversion/cache-config.xml",
        f"-Dcoherence.serialization.allowed={PACKAGE}Account",
        "-cp",
        cp,
        main_class,
    ]
    with subprocess.Popen(cmd, text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        client = Member(process, role)
        try:
            client.request(None, "READY")
            yield client
        finally:
            if process.poll() is None:
                try:
                    process.stdin.write("stop\n")
                    process.stdin.flush()
                    process.wait(timeout=12)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    process.terminate()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
            client.reader.join(timeout=5)


@contextmanager
def cluster(cp, main_class=PACKAGE + "LiveMemberFixture"):
    name = "grpc-interop-" + uuid.uuid4().hex
    allocated = ports()
    with member(cp, "storage", name, *allocated, main_class) as storage, member(
        cp, "proxy", name, *allocated, main_class
    ) as proxy:
        yield storage, proxy, str(allocated[1])


def compile_fixture(cp, classes, extra=()):
    src = MAIN / "java/grpc/client/interop/conversion"
    subprocess.run(
        [
            "javac",
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-cp",
            cp,
            "-d",
            classes,
            *sorted(src.glob("*.java")),
            *extra,
        ],
        check=True,
        timeout=90,
        stdout=sys.stderr,
    )
    # Load only the interop mappings. The full TCK also registers unrelated DTOs.
    config = Path("grpc/client/interop/conversion")
    shutil.copytree(MAIN / "resources" / config, Path(classes) / config, dirs_exist_ok=True)
    return os.pathsep.join((str(classes), str(Path(__file__).resolve().parent / "resources"), cp))


def run_operation(command):
    process = subprocess.run(command, timeout=75, text=True, stdout=subprocess.PIPE)
    if process.returncode:
        print(process.stdout, file=sys.stderr)
        process.check_returncode()
    return process.stdout.strip()


def measure(cluster_members, driver, protocol, wire, service, invoke, version):
    storage, proxy, _ = cluster_members
    name = f"{service}-{uuid.uuid4().hex}"
    reference = EXPECTED
    if service == "java":
        first, second = storage.request("reference", "REFERENCE").split()
        reference = {42: first, 43: second}
    for op in OPS:
        for member in (storage, proxy):
            member.request("reset", "OK")
        result = invoke(name, op)
        counts = {m.role: m.counts() for m in (proxy, storage)}
        wanted = {"a": 42 if op == "put" else 43}
        if op in ("putall", "getall"):
            wanted = {"a": 42, "b": 43}
        observed = {key: storage.request(f"observe {name} {key}", "VALUE").lower() for key in wanted}
        if storage.counts() != counts["storage"]:
            raise AssertionError(f"Storage observer invoked a codec in {name}/{op}")
        for key, balance in wanted.items():
            if observed[key] != reference[balance]:
                raise AssertionError(f"{name}/{op}/{key}: {observed[key]} != {reference[balance]}")
        if wire == "pof":
            # Each driver checks which key/value was sent and received. Independently check the
            # exact set of frames, allowing either order for the two bulk entries.
            values = [42] if op == "put" else [43] if op == "get" else [42, 43]
            frames = re.findall(r"(?i)\b15929c01[0-9a-f]*\b", result)
            if Counter(f.lower() for f in frames) != Counter(EXPECTED[v] for v in values):
                raise AssertionError(f"{name}/{op}: unexpected Account frame(s) {frames}")
        hooks = {k: sum(c[k] for c in counts.values()) for k in HOOKS}
        request = op in ("put", "overwrite", "putall")
        response = op in ("get", "overwrite", "getall")
        row = dict(
            ce=version,
            client=driver,
            protocol=protocol,
            format=wire,
            service=service,
            operation=op,
            valueIn=request,
            valueOut=response,
            hooks=counts,
            stored=observed,
            clientEvidence=result,
        )
        print(json.dumps(row, sort_keys=True), flush=True)
        if wire == service:
            if any(hooks.values()):
                raise AssertionError(f"Unexpected application codec hook in {name}/{op}: {hooks}")
        else:
            # Require both ends of the conversion when the corresponding codec is instrumented.
            required = []
            if request:
                required.append(service + "Write")
                if wire == "pof":
                    required.append("pofRead")
            if response:
                required.append(service + "Read")
                if wire == "pof":
                    required.append("pofWrite")
            if any(hooks[k] == 0 for k in required):
                raise AssertionError(f"Missing conversion in {name}/{op}: {required}, got {hooks}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath-file", type=Path, required=True)
    parser.add_argument("--driver", action="append", default=[], metavar="NAME:PROTOCOL:EXECUTABLE")
    parser.add_argument("--skip-reference", action="store_true")
    parser.add_argument("--protocol", choices=["v0", "v1"], action="append")
    args = parser.parse_args()
    deps = args.classpath_file.read_text().strip()
    core = [
        Path(p).name
        for p in deps.split(os.pathsep)
        if Path(p).name.startswith("coherence-") and Path(p).name[len("coherence-") :][:1].isdigit()
    ]
    if len(core) != 1:
        parser.error("classpath must contain one CE core artifact")
    if args.skip_reference and not args.driver:
        parser.error("supply at least one driver")
    with tempfile.TemporaryDirectory() as temp:
        cp = compile_fixture(deps, temp)
        with cluster(cp) as members:
            port = members[2]
            if not args.skip_reference:
                for protocol in args.protocol or ("v0", "v1"):
                    for wire, service in (("pof", "pof"), ("pof", "java"), ("json", "pof")):

                        def java(cache, op):
                            return run_operation(
                                [
                                    "java",
                                    "-XX:ActiveProcessorCount=2",
                                    "-Dcoherence.log.level=1",
                                    f"-Dcoherence.serialization.allowed={PACKAGE}Account",
                                    f"-Dcoherence.cluster=grpc-probe-{uuid.uuid4().hex}",
                                    "-cp",
                                    cp,
                                    PACKAGE + "InteropReferenceClient",
                                    HOST,
                                    port,
                                    protocol,
                                    wire,
                                    cache,
                                    op,
                                ]
                            )

                        measure(members, "java", protocol, wire, service, java, core[0])
            for driver in args.driver:
                name, protocol, path = driver.split(":", 2)
                if protocol not in ("v0", "v1"):
                    parser.error("expected v0 or v1")

                def client(cache, op):
                    return run_operation([path, HOST, port, cache, op])

                for service in ("pof", "java"):
                    measure(members, name, protocol, "pof", service, client, core[0])


if __name__ == "__main__":
    main()
