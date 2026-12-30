#!/usr/bin/env python3
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Qualify LocalMap on three existing OCI hosts without changing their setup."""
import argparse
import concurrent.futures
import hashlib
import json
import pathlib
import shlex
import subprocess
import time
import tempfile

p = argparse.ArgumentParser()
p.add_argument("--hosts", nargs=3, required=True)
p.add_argument("--bastion", required=True)
p.add_argument("--identity", required=True)
p.add_argument("--jar", required=True)
p.add_argument("--fixture", required=True)
p.add_argument("--config", required=True)
p.add_argument("--evidence", required=True)
p.add_argument("--java", default="/home/opc/tmb/jdk-25.0.4/bin/java")
p.add_argument("--port", type=int, default=37920)
p.add_argument("--materialized", action="store_true")
a = p.parse_args()
out = pathlib.Path(a.evidence)
out.mkdir(parents=True, exist_ok=True)
control = tempfile.mkdtemp(prefix="lm4ssh.", dir="/tmp")
opts = ["-i", a.identity, "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
        "-o", "ControlMaster=auto", "-o", "ControlPersist=60", "-o", "ControlPath=" + control + "/%C",
        "-o", "StrictHostKeyChecking=yes", "-o", "UpdateHostKeys=no", "-o", "ConnectTimeout=12",
        "-o", "ProxyCommand=" + shlex.join(["ssh", "-i", a.identity, "-o", "BatchMode=yes",
              "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes",
              "-o", "UpdateHostKeys=no", "-W", "%h:%p", "opc@" + a.bastion])]
roots = {}
members = []
clients = []
halted = set()
client_id = 0
manifest = {"roots": roots, "events": [], "materialized": a.materialized,
            "jar_sha256": hashlib.sha256(pathlib.Path(a.jar).read_bytes()).hexdigest(),
            "fixture_sha256": hashlib.sha256(pathlib.Path(a.fixture).read_bytes()).hexdigest(),
            "config_sha256": hashlib.sha256(pathlib.Path(a.config).read_bytes()).hexdigest()}

def record(event, **data):
    item = {"time": time.time(), "event": event, **data}
    manifest["events"].append(item)
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2))
    print(json.dumps(item), flush=True)

def run(host, command, check=True, timeout=60):
    for attempt in range(3):
        result = subprocess.run(["ssh", *opts, "opc@" + host, command], text=True,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        # Retry only a proven pre-session bastion failure, never an ambiguous launch.
        if result.returncode != 255 or not (
                "banner exchange:" in result.stdout or "UNKNOWN port 65535" in result.stdout):
            break
        time.sleep(2)
    if check and result.returncode:
        raise RuntimeError(f"{host}: {command}\n{result.stdout}")
    return result

def copy(host, source, target):
    for attempt in range(3):
        result = subprocess.run(["scp", "-q", *opts, str(source), "opc@" + host + ":" + target],
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90)
        if result.returncode == 0:
            return
        if "banner exchange:" not in result.stdout and "UNKNOWN port 65535" not in result.stdout:
            break
        time.sleep(2)
    raise RuntimeError(result.stdout)

def await_file(host, directory, name, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        r = run(host, f"test -f {shlex.quote(directory + '/' + name)}", check=False)
        if r.returncode == 0:
            return
        if name != "exit":
            r = run(host, f"test -f {shlex.quote(directory + '/exit')}", check=False)
            if r.returncode == 0:
                raise RuntimeError(run(host, f"tail -100 {shlex.quote(directory + '/process.log')}", check=False).stdout)
        time.sleep(1)
    raise TimeoutError(f"{host}:{directory}/{name}")

def launch(host, factory, label, action, owners=2):
    global client_id
    base = roots[host]
    directory = base + "/" + factory + "-" + label
    port = a.port + (0 if factory == "eccf" else 20)
    storage = action == "server"
    if not storage:
        client_id += 1
    localport = port + 1 if storage else port + 50 + client_id
    command = [a.java, "-Xms256m", "-Xmx1g", "-XX:ActiveProcessorCount=4",
               "-Dcoherence.cluster=localmap-" + base.split(".")[-1] + "-" + factory,
               "-Dcoherence.wka=" + ",".join(a.hosts), "-Dcoherence.clusterport=" + str(port),
               "-Dcoherence.localhost=" + host, "-Dcoherence.localport=" + str(localport),
               "-Dcoherence.localport.adjust=false", "-Dcoherence.ttl=0",
               "-Dcoherence.distributed.localstorage=" + str(storage).lower(),
               "-Dcoherence.log.level=5", "-Dlocalmap.legacy=" + str(factory == "dccf").lower(),
               "-Dcoherence.serialization.allowed=partition.LocalMapProcess$SetValue;partition.LocalMapProcess$Metrics",
               "-Dlocalmap.materialized=" + str(a.materialized).lower(),
               "-Dlocalmap.owners=" + str(owners), "-Dlocalmap.seconds=90",
               "-cp", base + "/classes:" + base + ":" + base + "/coherence.jar",
               "partition.LocalMapProcess", action, directory]
    # All members use the first host's private root token as cluster identity.
    command[4] = "-Dcoherence.cluster=localmap-" + roots[a.hosts[0]].split(".")[-1] + "-" + factory
    shell = shlex.join(command) + " > " + shlex.quote(directory + "/process.log") + " 2>&1; rc=$?; printf '%s\\n' \"$rc\" > " + shlex.quote(directory + "/exit")
    if storage:
        members.append((host, directory))
    else:
        clients.append((host, directory))
    record("launch_intent", host=host, directory=directory, command=command)
    run(host, "mkdir " + shlex.quote(directory) + " || exit 1\nnohup bash -c " + shlex.quote(shell) + " </dev/null >/dev/null 2>&1 &")
    record("launch", host=host, directory=directory, command=command)
    if storage:
        await_file(host, directory, "ready")
    return directory

def finish(host, directory, expected=0, timeout=240):
    await_file(host, directory, "exit", timeout)
    status = run(host, "cat " + shlex.quote(directory + "/exit")).stdout.strip()
    if status != str(expected):
        raise RuntimeError(f"exit {status}, expected {expected}:\n" +
                           run(host, "tail -120 " + shlex.quote(directory + "/process.log")).stdout)
    record("finish", host=host, directory=directory, status=status)

def driver(factory, label, action, owners=2):
    d = launch(a.hosts[0], factory, label, action, owners)
    finish(a.hosts[0], d)
    return d

try:
    for host in a.hosts:
        before = run(host, "df -Pk /var/tmp; ps -eo pid,args | grep '[p]artition.LocalMapProcess' || true").stdout
        record("preflight", host=host, output=before)
        roots[host] = run(host, "mktemp -d /var/tmp/localmap40510976.XXXXXXXX").stdout.strip()
        record("root", host=host, root=roots[host])
    def stage(host):
        base = roots[host]
        copy(host, a.jar, base + "/coherence.jar")
        copy(host, a.fixture, base + "/LocalMapProcess.java")
        copy(host, a.config, base + "/local-map-cache-config.xml")
        result = run(host, "set -e; " + shlex.quote(a.java[:-4] + "javac") + " -cp " + base + "/coherence.jar -d " +
                     base + "/classes " + base + "/LocalMapProcess.java; sha256sum " + base +
                     "/coherence.jar " + base + "/LocalMapProcess.java " + base + "/local-map-cache-config.xml")
        if any(manifest[name] not in result.stdout for name in ("jar_sha256", "fixture_sha256", "config_sha256")):
            raise AssertionError(result.stdout)
        return host, result.stdout
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        for host, result in pool.map(stage, a.hosts):
            record("staged", host=host, output=result)
    for factory in ("eccf", "dccf"):
        first = launch(a.hosts[0], factory, "first", "server")
        second = launch(a.hosts[1], factory, "second", "server")
        driver(factory, "seed", "seed")
        load = launch(a.hosts[0], factory, "load", "load")
        await_file(a.hosts[0], load, "running")
        third = launch(a.hosts[2], factory, "third", "server")
        driver(factory, "three", "owners", 3)
        if run(a.hosts[0], "test -f " + load + "/exit", check=False).returncode == 0:
            raise AssertionError("Workload ended before failure injection")
        run(a.hosts[0], "touch " + first + "/halt")
        halted.add(first)
        finish(a.hosts[0], first, 89)
        driver(factory, "promoted", "owners", 2)
        finish(a.hosts[0], load)
        driver(factory, "recovered", "verify")
        replacement = launch(a.hosts[0], factory, "replacement", "server")
        driver(factory, "rejoined", "owners", 3)
        run(a.hosts[1], "touch " + second + "/stop")
        finish(a.hosts[1], second)
        driver(factory, "lifecycle", "lifecycle")
        for host, d in ((a.hosts[0], replacement), (a.hosts[2], third)):
            run(host, "touch " + d + "/stop")
            finish(host, d)
        record("factory_pass", factory=factory)
    record("PASS")
finally:
    # Request shutdown only from fixture processes in exact private roots.
    for host, d in clients:
        try:
            if run(host, "test -f " + d + "/exit", check=False).returncode != 0:
                run(host, "touch " + d + "/abort", check=False)
                finish(host, d, 90, 30)
        except Exception as failure:
            record("client_cleanup_warning", host=host, directory=d, error=str(failure))
    for host, d in members:
        try:
            run(host, "touch " + d + "/stop", check=False)
            finish(host, d, 89 if d in halted else 0, 60)
        except Exception as failure:
            record("cleanup_warning", host=host, directory=d, error=str(failure))
            if run(host, "test -f " + d + "/exit", check=False).returncode != 0:
                run(host, "touch " + d + "/abort", check=False)
                finish(host, d, 90, 30)
    for host, base in roots.items():
        try:
            run(host, "cd " + base + "; tar --exclude=coherence.jar --exclude=classes -czf evidence.tgz " +
                "local-map-cache-config.xml LocalMapProcess.java eccf-* dccf-*", check=False)
            subprocess.run(["scp", "-q", *opts, "opc@" + host + ":" + base + "/evidence.tgz",
                            str(out / (host + ".tgz"))], check=True, timeout=90)
            record("final_processes", host=host,
                   output=run(host, "ps -eo pid,args | grep '[p]artition.LocalMapProcess' || true", check=False).stdout)
        except Exception as failure:
            record("archive_warning", host=host, error=str(failure))
