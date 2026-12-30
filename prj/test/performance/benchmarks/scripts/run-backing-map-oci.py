#!/usr/bin/env python3
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Sequential, order-balanced real-cluster backing-map comparison on existing OCI VMs."""
import argparse
import concurrent.futures
import hashlib
import json
import pathlib
import queue
import shlex
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import uuid

CLASS = "com.tangosol.coherence.performance.benchmarks.cluster.BackingMapLoad"
MAPS = ["local", "hash", "cache"]
POLICIES = ["off", "lazy", "eager", "lazyCap", "eagerCap"]
BASE_OPS = ["get", "put", "putAll", "invoke", "update", "project", "query", "filtered", "scan", "mix", "move", "writes"]
INDEXED_OPS = ["indexed-query", "indexed-filtered", "indexed-scan"]
BASE_OPS += INDEXED_OPS
REUSE_OPS = ["scan", "project", "query", "filtered", "mix", "move", "writes"] + INDEXED_OPS
RATES = {"get": 2000, "put": 500, "putAll": 100, "invoke": 2000, "update": 500,
         "project": 200, "query": 20, "filtered": 50, "scan": 100, "mix": 100, "move": 100, "writes": 200}

def digest(file):
    return hashlib.sha256(pathlib.Path(file).read_bytes()).hexdigest()

def configuration(maps, policies):
    mappings, schemes = [], []
    for backing in maps:
        for policy in policies:
            if backing == "cache" and policy != "off":
                continue
            name = backing + "-" + policy
            inner = {"local": "<local-map/>",
                     "hash": "<class-scheme><class-name>com.tangosol.util.ObservableHashMap</class-name></class-scheme>",
                     "cache": "<local-scheme><high-units>0</high-units><expiry-delay>0</expiry-delay></local-scheme>"}[backing]
            retention = "" if policy == "off" else (
                "<materialization-cache><population>" + ("eager" if policy.startswith("eager") else "lazy") +
                "</population>" + ("<high-units>512</high-units>" if policy.endswith("Cap") else "") +
                "</materialization-cache>")
            mappings.append(f"<cache-mapping><cache-name>{name}-*</cache-name><scheme-name>{name}</scheme-name></cache-mapping>")
            schemes.append(f"""<distributed-scheme><scheme-name>{name}</scheme-name>
<service-name>BackingMapLoad</service-name><daemon-pool>platform</daemon-pool><thread-count>4</thread-count>
<partition-count>61</partition-count><backup-count>1</backup-count>
<backing-map-scheme><partitioned>false</partitioned>{inner}</backing-map-scheme>{retention}</distributed-scheme>""")
    return ('<?xml version="1.0"?>\n<cache-config xmlns="http://xmlns.oracle.com/coherence/coherence-cache-config">'
            "<caching-scheme-mapping>" + "".join(mappings) + "</caching-scheme-mapping><caching-schemes>" +
            "".join(schemes) + "</caching-schemes></cache-config>")

def numbers(lines, prefix):
    rows = [line for line in lines if line.startswith(prefix + " ")]
    assert len(rows) == 1, (prefix, lines)
    return [int(n) for n in rows[0].split()[1:]]

def profiles(maps, policies, only=None):
    selected = [(m, p) for m in maps for p in policies if m != "cache" or p == "off"]
    if only:
        target = tuple(only.split(":"))
        assert target in selected, "profile is not in the configured matrix"
        return [target]
    return selected

def parallel(function, values):
    with concurrent.futures.ThreadPoolExecutor(max_workers=len(values)) as pool:
        return list(pool.map(function, values))

class Process:
    def __init__(self, driver, host, index, cluster, round_number):
        self.driver, self.host, self.index, self.cluster = driver, host, index, cluster
        self.lines = queue.Queue()
        self.pid = None
        root = driver.roots[host]
        server = index < 3
        first = 0 if server or index == 3 else 4
        port = driver.a.port + round_number * 20
        name = f"r{round_number}{driver.profile_label}-n{index}"
        allowed = ";".join(CLASS + "$" + n for n in ["Score", "Project", "Replace"])
        java = [driver.a.java, "-Xms1g", "-Xmx1g", "-XX:ActiveProcessorCount=4", "-XX:+UseG1GC",
                "-Dcoherence.cluster=" + cluster, "-Dcoherence.localhost=" + host,
                "-Dcoherence.wka=" + driver.a.hosts[0], "-Dcoherence.clusterport=" + str(port),
                "-Dcoherence.localport=" + str(port + index + 1), "-Dcoherence.localport.adjust=false",
                "-Dcoherence.management=none", "-Dcoherence.ttl=0", "-Dcoherence.log.level=3",
                "-Dcoherence.distributed.localstorage=" + str(server).lower(),
                "-Dcoherence.serialization.allowed=" + allowed, "-Dcoherence.cacheconfig=" + root + "/cache.xml",
                "-cp", root + "/classes:" + root + "/coherence.jar", CLASS, str(server).lower(),
                str(max(0, index - 3))]
        command = ["timeout", "-k", "10s", "9000s", "taskset", "-c", f"{first}-{first + 3}", *java]
        driver.emit("launch", host=host, index=index, cluster=cluster, command=command)
        self.err = (driver.out / (name + ".stderr")).open("w")
        self.log = (driver.out / (name + ".stdout")).open("w")
        self.proc = subprocess.Popen(driver.ssh(host) + [shlex.join(command)], text=True,
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, bufsize=1)
        def pump():
            for line in self.proc.stdout:
                self.log.write(line)
                self.log.flush()
                self.lines.put(line.strip())
            self.lines.put(None)
        threading.Thread(target=pump, daemon=True).start()

    def receive(self, marker="DONE", seconds=150):
        rows = []
        deadline = time.monotonic() + seconds
        while True:
            try:
                line = self.lines.get(timeout=max(0.1, deadline - time.monotonic()))
            except queue.Empty:
                raise TimeoutError((self.host, self.index, marker))
            if line is None:
                raise RuntimeError(f"JVM exited early: {self.host}/{self.index}; inspect retained stderr")
            if line.startswith("PID "):
                self.pid = int(line[4:])
            if line == marker:
                return rows
            rows.append(line)

    def send(self, command):
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()
        return self.receive()

    def stop(self):
        if self.proc.poll() is None:
            try:
                self.proc.stdin.write("exit\n")
                self.proc.stdin.close()
            except (BrokenPipeError, OSError):
                pass
        try:
            code = self.proc.wait(timeout=45)
        except subprocess.TimeoutExpired:
            if self.pid is None:
                raise RuntimeError("no verified JVM PID for cleanup")
            command = self.driver.remote(self.host, f"ps -p {self.pid} -o args=", check=False).stdout.strip()
            root = self.driver.roots[self.host]
            if root + "/coherence.jar" not in command or "-Dcoherence.cluster=" + self.cluster not in command or CLASS not in command:
                raise RuntimeError("cleanup process identity mismatch: " + command)
            self.driver.remote(self.host, f"kill -TERM {self.pid}")
            code = self.proc.wait(timeout=20)
        self.err.close()
        self.log.close()
        self.driver.emit("exit", host=self.host, index=self.index, cluster=self.cluster, code=code)
        assert code == 0, ("nonzero JVM exit", code)

class Driver:
    def __init__(self, args):
        self.a = args
        self.out = pathlib.Path(args.output)
        self.out.mkdir(parents=True, exist_ok=False)
        self.roots, self.processes = {}, []
        self.verified_staging = set()
        self.control = tempfile.mkdtemp(prefix="bm6ssh.", dir="/tmp")
        self.opts = ["-i", args.identity, "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                     "-o", "StrictHostKeyChecking=yes", "-o", "UpdateHostKeys=no", "-o", "ConnectTimeout=12",
                     "-o", "ControlMaster=auto", "-o", "ControlPersist=60", "-o", "ControlPath=" + self.control + "/%C",
                     "-o", "ServerAliveInterval=15",
                     "-o", "ProxyCommand=" + shlex.join(["ssh", "-i", args.identity, "-o", "BatchMode=yes",
                     "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes", "-W", "%h:%p", "opc@" + args.bastion])]
        self.manifest = {"arguments": vars(args), "roots": self.roots, "jar": digest(args.jar),
                         "fixture": digest(args.fixture), "runner": digest(__file__), "events": []}
        shutil.copy2(args.fixture, self.out / "BackingMapLoad.java")
        shutil.copy2(__file__, self.out / "run-backing-map-oci.py")
        self.xml = self.out / "cache.xml"
        self.xml.write_text(configuration(args.maps, args.policies))
        self.manifest["configuration"] = digest(self.xml)

    def emit(self, event, **details):
        item = {"time": time.time(), "event": event, **details}
        self.manifest["events"].append(item)
        (self.out / "manifest.json").write_text(json.dumps(self.manifest, indent=2))
        print(json.dumps(item), flush=True)

    def ssh(self, host):
        return ["ssh", *self.opts, "opc@" + host]

    def remote(self, host, command, check=True):
        result = subprocess.run(self.ssh(host) + [command], text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=90)
        if check and result.returncode:
            raise RuntimeError((host, command, result.stdout))
        return result

    def stage(self):
        for host in self.a.hosts:
            space = self.remote(host, "df -Pk /var/tmp; uptime; ps -eo pid,pcpu,comm | head -8").stdout
            self.emit("preflight", host=host, output=space)
            available = int(space.splitlines()[1].split()[3]) * 1024
            assert available > pathlib.Path(self.a.jar).stat().st_size + 220 * 1024 * 1024, "low staging space"
            self.roots[host] = self.remote(host, "mktemp -d /var/tmp/backingmap40510976.XXXXXXXX").stdout.strip()
        def copy(host):
            root = self.roots[host]
            sources = [(self.a.jar, "coherence.jar"), (self.a.fixture, "BackingMapLoad.java"), (self.xml, "cache.xml")]
            if self.a.remote_jars:
                source = self.a.remote_jars[self.a.hosts.index(host)]
                self.copy_cached_jar(host, source, root + "/coherence.jar")
                sources = sources[1:]
            for source, name in sources:
                subprocess.run(["scp", "-q", *self.opts, str(source), "opc@" + host + ":" + root + "/" + name],
                               check=True, timeout=300)
            output = self.remote(host, shlex.quote(self.a.java[:-4] + "javac") + " -cp " + root +
                                 "/coherence.jar -d " + root + "/classes " + root +
                                 "/BackingMapLoad.java && sha256sum " + root +
                                 "/coherence.jar " + root + "/BackingMapLoad.java " + root + "/cache.xml").stdout
            assert all(self.manifest[k] in output for k in ["jar", "fixture", "configuration"]), output
            return host, output
        for host, output in parallel(copy, self.a.hosts):
            self.verified_staging.add(host)
            if self.a.remote_jars:
                self.emit("reused_verified_artifact", host=host,
                          source=self.a.remote_jars[self.a.hosts.index(host)], sha256=self.manifest["jar"])
            self.emit("staged", host=host, output=output)

    def copy_cached_jar(self, host, source, target):
        assert source.startswith("/var/tmp/backingmap40510976.artifacts.")
        remote_hash = self.remote(host, "sha256sum " + shlex.quote(source)).stdout.split()[0]
        assert remote_hash == self.manifest["jar"], "cached artifact mismatch"
        self.remote(host, "cp -- " + shlex.quote(source) + " " + shlex.quote(target))

    def all(self, command, processes=None):
        return parallel(lambda p: p.send(command), self.processes if processes is None else processes)

    def start(self, round_number, profile_label=""):
        cluster = "backingmap-" + uuid.uuid4().hex[:12]
        self.profile_label = profile_label
        self.processes = []
        for index in range(3):
            p = Process(self, self.a.hosts[index], index, cluster, round_number)
            self.processes.append(p)
            p.receive("READY")
        for index in range(3, 5):
            p = Process(self, self.a.hosts[3], index, cluster, round_number)
            self.processes.append(p)
        for p in self.processes[3:]:
            p.receive("READY")

    def stop(self):
        errors = []
        for p in reversed(self.processes):
            try:
                p.stop()
            except Exception as failure:
                errors.append(str(failure))
        self.processes = []
        assert not errors, errors

    def block(self, round_number, backing, policy, shape):
        name = f"{backing}-{policy}-{shape}"
        label = dict(round=round_number, backing=backing, policy=policy, shape=shape)
        self.emit("block", **label)
        self.all(f"cache {name} {policy} {backing}")
        servers, clients = self.processes[:3], self.processes[3:]
        empty = [numbers(r, "LIVE")[0] for r in self.all("heap", servers)]
        init = numbers(clients[0].send("init"), "INIT")[0]
        before = [numbers(r, "LOCAL") for r in self.all("settle", servers)]
        assert sum(r[0] for r in before) == 6144 and sorted(r[2] for r in before) == [20, 20, 21], before
        expected = 0 if policy == "off" or policy.startswith("lazy") else 1536 if policy.endswith("Cap") else 6144
        assert sum(r[1] for r in before) == expected, before
        first = numbers(clients[0].send("first"), "FIRST")[0]
        live = [numbers(r, "LIVE")[0] for r in self.all("heap", servers)]
        self.emit("initialized", **label, empty=empty, init=init, first=first, before=before, live=live)
        ops = self.a.operations or (BASE_OPS if policy == "off" else REUSE_OPS)
        if round_number % 2 == 0:
            ops = list(reversed(ops))
        for operation in ops:
            indexed = operation.startswith("indexed-")
            op = operation.removeprefix("indexed-")
            if indexed:
                clients[0].send("index")
            self.all(f"load {op} 8 {self.a.warm_ms} 0", clients)
            windows = [("capacity", 0, self.a.measure_ms)]
            if self.a.latency_ms:
                windows.append(("latency", RATES[op], self.a.latency_ms))
            if round_number % 2 == 0:
                windows.reverse()
            for window, rate, duration in windows:
                self.emit("window_start", **label, operation=operation, window=window)
                self.all("begin")
                active = clients[:1] if rate else clients
                results = [numbers(r, "RESULT") for r in self.all(f"load {op} 8 {duration} {rate}", active)]
                metrics = [numbers(r, "METRIC") for r in self.all("end")]
                assert all(len(r) == 5 and all(x > 0 for x in r) for r in results), results
                assert all(len(r) == 13 and all(x >= 0 for x in r) for r in metrics), metrics
                count = sum(r[1] for r in results)
                if rate:
                    assert count == (duration * rate + 999) // 1000
                if policy == "off":
                    assert all(all(x == 0 for x in r[4:]) for r in metrics)
                else:
                    # binary-only gets and pure writes need not retain any objects
                    if op not in ("get", "put", "putAll", "update"):
                        assert sum(r[-1] for r in metrics[:3]) > 0, (label, operation, metrics)
                    if not policy.endswith("Cap") and op == "scan" and not indexed:
                        assert sum(r[6] for r in metrics[:3]) == count * 6144, (label, count, metrics)
                self.emit("measurement", **label, operation=operation, window=window, rate=rate, duration=duration,
                          results=results, metrics=metrics)
            checks = [numbers(r, "CHECK") for r in self.all("check", clients)]
            assert all(r[0] == 6144 for r in checks)
            self.emit("checked", **label, operation=operation, checks=checks)
            if indexed:
                clients[0].send("unindex")
        clients[0].send("destroy")

    def run(self):
        try:
            self.stage()
            selected = profiles(self.a.maps, self.a.policies, self.a.only_profile)
            for number in range(self.a.start_round, self.a.start_round + self.a.rounds):
                if not self.a.fresh_profiles:
                    self.start(number)
                order = selected if number % 2 else list(reversed(selected))
                for backing, policy in order:
                    if self.a.fresh_profiles:
                        self.start(number, "-" + backing + "-" + policy)
                    shapes = ["long", "nested"] if number % 2 else ["nested", "long"]
                    for shape in shapes:
                        self.block(number, backing, policy, shape)
                    if self.a.fresh_profiles:
                        self.stop()
                if not self.a.fresh_profiles:
                    self.stop()
                self.emit("round_pass", round=number)
            self.emit("PASS")
        finally:
            original_failure = sys.exc_info()[0] is not None
            cleanup_errors = []
            try:
                self.stop()
            except Exception as failure:
                cleanup_errors.append(str(failure))
            for host in self.roots:
                try:
                    self.cleanup_host(host)
                except Exception as failure:
                    cleanup_errors.append(host + ": " + str(failure))
            if cleanup_errors:
                self.emit("cleanup_errors", errors=cleanup_errors)
                if not original_failure:
                    raise RuntimeError(cleanup_errors)

    def cleanup_host(self, host):
        state = self.remote(host, "ps -eo pid,args | grep '[b]enchmarks.cluster.BackingMapLoad' || true", check=False)
        self.emit("final_processes", host=host, output=state.stdout, code=state.returncode)
        if state.returncode != 0 or state.stdout.strip():
            raise RuntimeError("final process check is not clean")
        artifact = self.roots[host] + "/coherence.jar"
        if host not in self.verified_staging:
            # incomplete or missing staging is retained for explicit verification
            self.emit("retained_incomplete_staging", host=host, path=artifact)
            return
        remote_hash = self.remote(host, "sha256sum " + shlex.quote(artifact)).stdout.split()[0]
        assert remote_hash == self.manifest["jar"]
        self.remote(host, "rm -- " + shlex.quote(artifact))
        self.emit("retired_staging_jar", host=host, path=artifact, sha256=remote_hash)

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--hosts", nargs=4, required=True)
    p.add_argument("--bastion", required=True)
    p.add_argument("--identity", required=True)
    p.add_argument("--jar", required=True)
    p.add_argument("--remote-jars", nargs=4,
                   help="optional hash-verified private artifact paths, one per host; never removed")
    p.add_argument("--fixture", required=True)
    p.add_argument("--output", required=True)
    p.add_argument("--java", default="/home/opc/tmb/jdk-25.0.4/bin/java")
    p.add_argument("--port", type=int, default=38520)
    p.add_argument("--rounds", type=int, default=2)
    p.add_argument("--start-round", type=int, default=1)
    p.add_argument("--fresh-profiles", action="store_true",
                   help="start fresh JVMs per map/profile while reusing verified staged artifacts")
    p.add_argument("--only-profile", choices=[m + ":" + p for m, p in profiles(MAPS, POLICIES)],
                   help="run one profile without changing the complete configuration XML")
    p.add_argument("--maps", nargs="+", choices=MAPS, default=MAPS)
    p.add_argument("--policies", nargs="+", choices=POLICIES, default=POLICIES)
    p.add_argument("--operations", nargs="+", choices=BASE_OPS)
    p.add_argument("--warm-ms", type=int, default=2000)
    p.add_argument("--measure-ms", type=int, default=5000)
    p.add_argument("--latency-ms", type=int, default=3000)
    a = p.parse_args()
    assert 1 <= a.rounds <= 6 and 1 <= a.start_round <= 6 and 30000 <= a.port <= 39000
    assert 100 <= a.warm_ms <= 60000 and 100 <= a.measure_ms <= 60000 and 0 <= a.latency_ms <= 60000
    Driver(a).run()

if __name__ == "__main__":
    main()
