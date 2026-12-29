#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Plan, build, run and independently account for recurring joint interoperability."""
from __future__ import annotations

import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import fcntl
import itertools
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

import publication
from publication import sha256, write_json

HERE = Path(__file__).resolve().parent
MODULE = "prj/test/functional/grpc-client-tck"
CLIENTS = ("python", "go", "javascript")
ROTATIONS = list(itertools.permutations(CLIENTS))


@contextmanager
def work_lock(work, *, build):
    work = Path(work).resolve()
    work.mkdir(parents=True, exist_ok=True)
    with (work / ".joint-interop.lock").open("a") as lock:
        try:
            fcntl.flock(lock, (fcntl.LOCK_EX if build else fcntl.LOCK_SH) | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise RuntimeError("peer directory is already being built or used: " + str(work)) from error
        try:
            yield
        finally:
            fcntl.flock(lock, fcntl.LOCK_UN)


def checked(argv, *, cwd=None, log=None, timeout=900, env=None):
    env = dict(os.environ if env is None else env)
    for key in ("GITHUB_TOKEN", "GH_TOKEN"):
        env.pop(key, None)
    if log:
        with Path(log).open("a", encoding="utf-8") as stream:
            stream.write("$ " + " ".join(map(str, argv)) + "\n")
            stream.flush()
            subprocess.run(list(map(str, argv)), cwd=cwd, env=env, stdout=stream,
                           stderr=subprocess.STDOUT, check=True, timeout=timeout)
        return ""
    return subprocess.run(list(map(str, argv)), cwd=cwd, env=env, capture_output=True,
                          text=True, check=True, timeout=timeout).stdout.strip()


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def harness_hashes():
    paths = list(HERE.glob("*.py")) + [HERE / "pins.json", HERE / "contract.md",
            HERE.parent / "build.py", HERE.parent / "java/grpc/client/interop/JavaS4Peer.java"]
    return {str(p.relative_to(HERE.parent)): sha256(p) for p in sorted(paths)}


def cells(tracks):
    return [{"track": t, "protocol": p, "format": f, "storage": s}
            for t, p, f, s in itertools.product(tracks, ("v0", "mixed"), ("json", "pof"), ("pof", "java"))]


def cell_id(cell):
    return "-".join(cell[k] for k in ("track", "protocol", "format", "storage"))


def python_locks(output, tracks):
    """Python intentionally ignores poetry.lock; resolve it once per run."""
    locks = {}
    for track, specs in tracks.items():
        spec = specs["python"]
        root = output / "python-locks" / track
        root.mkdir(parents=True)
        project = root / "pyproject.toml"
        project.write_bytes(publication.fetch(f"https://raw.githubusercontent.com/{spec['repository']}/{spec['revision']}/pyproject.toml"))
        env = dict(os.environ, POETRY_VIRTUALENVS_IN_PROJECT="false",
                   POETRY_VIRTUALENVS_PATH=str(output.parent / "planner-venvs"))
        checked(["poetry", "env", "use", sys.executable], cwd=root, env=env, log=root / "resolve.log")
        checked(["poetry", "lock", "--no-interaction"], cwd=root, env=env, log=root / "resolve.log")
        locks[track] = {"path": str((root / "poetry.lock").relative_to(output)),
                        "sha256": sha256(root / "poetry.lock"), "pyprojectSha256": sha256(project)}
    return locks


def plan(args):
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    pins = load(HERE / "pins.json")
    if sha256(HERE / "contract.md") != pins["contract"]["sha256"]:
        raise ValueError("contract content differs from its approved pin")
    tracks = {}
    if args.tracks in ("both", "pinned"):
        tracks["pinned"] = pins["clients"]
    if args.tracks in ("both", "current"):
        tracks["current"] = {}
        for name, spec in pins["clients"].items():
            reply = json.loads(publication.fetch(f"https://api.github.com/repos/{spec['repository']}/commits/main", github=True))
            revision = reply["sha"]
            if not re.fullmatch(r"[0-9a-f]{40}", revision):
                raise ValueError("invalid client revision")
            tracks["current"][name] = {"repository": spec["repository"], "revision": revision}
    locks = python_locks(out, tracks)
    published = publication.freeze(out, pins["server"])
    value = {"schema": 1, "created": datetime.now(timezone.utc).isoformat(),
             "pins": pins, "tracks": tracks, "matrix": {"include": cells(tracks)},
             "publication": published, "pythonLocks": locks, "harness": harness_hashes()}
    write_json(out / "plan.json", value)
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a") as target:
            target.write("matrix=" + json.dumps(value["matrix"], separators=(",", ":")) + "\n")
            target.write("plan-sha=" + sha256(out / "plan.json") + "\n")
    print(json.dumps({"build": published["build"], "shards": len(value["matrix"]["include"]),
                      "planSha256": sha256(out / "plan.json")}))


def verify_plan(path, expected=None):
    if expected and sha256(path) != expected:
        raise ValueError("plan hash differs from planning job")
    value = load(path)
    if value["schema"] != 1 or value["pins"] != load(HERE / "pins.json") or value["harness"] != harness_hashes():
        raise ValueError("plan, harness or fixture pins changed between jobs")
    if value["matrix"] != {"include": cells(value["tracks"])}:
        raise ValueError("incomplete or unexpected planned matrix")
    for specs in value["tracks"].values():
        for name in CLIENTS:
            if specs[name]["repository"] != value["pins"]["clients"][name]["repository"] or not re.fullmatch(r"[0-9a-f]{40}", specs[name]["revision"]):
                raise ValueError("unexpected client source")
    if "pinned" in value["tracks"] and value["tracks"]["pinned"] != value["pins"]["clients"]:
        raise ValueError("approved client pins changed")
    publication.common_build(value["publication"]["versions"], value["pins"]["server"]["minimumBuild"])
    return value


def checkout(root, spec, log, sparse=None):
    root = Path(root)
    if not root.exists():
        root.mkdir(parents=True)
        checked(["git", "init", root], log=log)
        checked(["git", "-C", root, "remote", "add", "origin", "https://github.com/" + spec["repository"] + ".git"], log=log)
        if sparse:
            checked(["git", "-C", root, "sparse-checkout", "set", sparse], log=log)
        checked(["git", "-C", root, "fetch", "--depth=1", "--filter=blob:none", "origin", spec["revision"]], log=log)
        checked(["git", "-C", root, "checkout", "--detach", "FETCH_HEAD"], log=log)
    if checked(["git", "-C", root, "rev-parse", "HEAD"]) != spec["revision"]:
        raise ValueError("wrong checkout revision: " + str(root))
    if checked(["git", "-C", root, "status", "--porcelain=v1"]):
        raise ValueError("modified checkout: " + str(root))
    return root.resolve()


def prepare(args):
    with work_lock(args.work, build=True):
        return prepare_locked(args)


def prepare_locked(args):
    plan_path = args.plan.resolve()
    value = verify_plan(plan_path, args.plan_sha)
    specs = value["tracks"][args.track]
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    log = out / "prepare.log"
    fixture = checkout(work / "fixture", value["pins"]["fixture"], log, MODULE)
    module = fixture / MODULE
    if sha256(module / "fixtures/pof/manifest.json") != value["pins"]["fixture"]["manifestSha256"]:
        raise ValueError("fixture manifest changed")
    cp, cp_manifest = publication.materialize(plan_path.parent, value["publication"], out)
    roots = {name: checkout(work / name, spec, log) for name, spec in specs.items()}
    lock = value["pythonLocks"][args.track]
    if sha256(roots["python"] / "pyproject.toml") != lock["pyprojectSha256"]:
        raise ValueError("Python project differs from the frozen dependency resolution")
    shutil.copyfile(publication.verified_path(plan_path.parent, lock), roots["python"] / "poetry.lock")
    java_home = Path(os.environ["JAVA_HOME"]).resolve()
    node = shutil.which("node")
    if not node:
        raise ValueError("Node is required")
    versions = {"java": checked([java_home / "bin/javac", "-version"]),
                "go": checked(["go", "version"]), "node": checked([node, "--version"]),
                "python": sys.version, "poetry": checked(["poetry", "--version"])}
    write_json(out / "versions.json", versions)
    if not versions["java"].startswith("javac 21."):
        raise ValueError("this joint CI profile requires Java 21")
    runtime = value["pins"]["runtime"]
    if (not versions["go"].startswith("go version go" + runtime["go"] + " ")
            or versions["node"] != "v" + runtime["node"]
            or ".".join(map(str, sys.version_info[:3])) != runtime["python"]
            or versions["poetry"] != "Poetry (version " + runtime["poetry"] + ")"):
        raise ValueError("toolchain differs from pins.json; see versions.json")
    checked([sys.executable, HERE.parent / "build.py", "--fixture-module", module,
             "--classpath-file", cp, "--output-dir", out / "java"], log=log)
    go_binary = out / "go-peer"
    checked(["go", "-C", roots["go"] / "test", "build", "-race", "-buildvcs=true", "-o", go_binary, "./conformance"], log=log)
    (out / "go-revision.txt").write_text(specs["go"]["revision"] + "\n")
    checked(["npm", "ci"], cwd=roots["javascript"], log=log)
    checked(["npm", "run", "compile"], cwd=roots["javascript"], log=log)
    js_files = sorted((roots["javascript"] / "lib").rglob("*.js"))
    if not js_files:
        raise ValueError("missing compiled JS")
    js_list = out / "javascript.sha256"
    js_list.write_text("".join(f"{sha256(p)}  {p.relative_to(roots['javascript'])}\n" for p in js_files))
    py_env = dict(os.environ, POETRY_VIRTUALENVS_IN_PROJECT="false", POETRY_VIRTUALENVS_PATH=str(work / "venvs"),
                  PYTHONDONTWRITEBYTECODE="1")
    checked(["poetry", "env", "use", sys.executable], cwd=roots["python"], env=py_env, log=log)
    checked(["poetry", "check", "--lock"], cwd=roots["python"], env=py_env, log=log)
    checked(["poetry", "install", "--only", "main", "--no-interaction"], cwd=roots["python"], env=py_env, log=log)
    if sha256(roots["python"] / "poetry.lock") != lock["sha256"]:
        raise ValueError("Python dependency installation changed the frozen lock")
    python = checked(["poetry", "env", "info", "--executable"], cwd=roots["python"], env=py_env)
    checked([python, "-m", "pip", "freeze"], log=out / "python-dependencies.txt")
    for name in CLIENTS:
        # dependency installation must not rewrite any checked-in lock or source
        checkout(roots[name], specs[name], log)
    common = {"envUnsetPrefixes": ["COHERENCE_"],
              "envUnset": ["GITHUB_TOKEN", "GH_TOKEN", "COHERENCE_GRPC_PROXY_ADDRESS", "COHERENCE_SERVER_ADDRESS", "grpc_proxy_address"],
              "envUnsetPatterns": ["(?i).*tls.*", "(?i).*certificate.*", "(?i).*truststore.*", "(?i).*keystore.*", "(?i).*grpc.*proxy.*"]}
    clients = {}
    for name in CLIENTS:
        clients[name] = dict(common, revision=specs[name]["revision"], cwd=str(roots[name]),
                             helloName="js" if name == "javascript" else name,
                             protocols=["v0"] if name == "javascript" else ["v0", "v1"],
                             mixedProtocol="v0" if name == "javascript" else "v1",
                             nearFormats=["json"] if name == "go" and args.track == "pinned" else ["json", "pof"])
    tail = ["{host}", "{port}", "{cache}", "{format}", "{role}"]
    clients["python"].update(argv=[python, "-m", "tests.conformance.peer"] + tail,
        envSet={"PYTHONPATH": os.pathsep.join([str(roots['python'] / 'src'), str(roots['python'])]), "PYTHONDONTWRITEBYTECODE": "1"})
    clients["go"].update(argv=[str(go_binary)] + tail, binary=str(go_binary), binarySha256=sha256(go_binary),
        revisionFile=str(out / "go-revision.txt"), envSet={"GO_S4_SCOPE": "", "GO_S4_NEAR": "invalidate"})
    js = roots["javascript"]
    clients["javascript"].update(argv=[node, str(js / "test/conformance/peer.js")] + tail,
        peerSource=str(js / "test/conformance/peer.js"), peerSha256=sha256(js / "test/conformance/peer.js"),
        indexSource=str(js / "lib/index.js"), libIndexSha256=sha256(js / "lib/index.js"),
        compiledListPath=str(js_list), compiledListSha256=sha256(js_list), envSet={})
    java_manifest = out / "java/manifest.json"
    java = load(java_manifest)
    peer = out / "java/java-s4-peer.jar"
    class_sha = java["classFiles"]["grpc/client/interop/JavaS4Peer.class"]
    clients["javaReference"] = dict(common, revision=class_sha, helloName="java-reference", protocols=["v0", "v1"],
        cwd=str(out), envSet={}, artifactManifest=str(java_manifest), artifactManifestSha256=sha256(java_manifest),
        peerJar=str(peer), peerJarSha256=sha256(peer), peerClassSha256=class_sha,
        classpathFile=str(cp), classpathSha256=sha256(cp), classpathManifest=str(cp_manifest),
        classpathManifestSha256=sha256(cp_manifest), artifactBuildClasspathSha256=sha256(cp),
        argv=[str(java_home / "bin/java"), "-XX:ActiveProcessorCount=2", "-cp", "{peerJar}:{runtimeClasspath}",
              "grpc.client.interop.JavaS4Peer", "{host}", "{port}", "{cache}", "pof", "reader"])
    runner = module / "fixtures/live/run.py"
    config = {"planSha256": sha256(plan_path), "track": args.track,
        "contract": {"path": str(HERE / "contract.md"), "sha256": value["pins"]["contract"]["sha256"]},
        "fixture": {"runner": str(runner), "runnerSha256": sha256(runner),
            "classpathFile": str(cp), "classpathSha256": sha256(cp), "classpathManifest": str(cp_manifest),
            "classpathManifestSha256": sha256(cp_manifest), "s1ManifestPath": str(module / "fixtures/pof/manifest.json"),
            "s1Revision": "1.1.0", "s1Sha256": value["pins"]["fixture"]["manifestSha256"], "javaHome": str(java_home)},
        "clients": clients, "rotations": {"v0": ROTATIONS, "mixed": ROTATIONS},
        "limits": {"startupMs": 15000, "operationMs": 15000, "eventWaitMs": 2500, "cleanupMs": 15000,
                   "laneMs": 240000, "fixtureStartupMs": 240000, "fixtureShutdownMs": 40000},
        "environment": {"unset": ["GITHUB_TOKEN", "GH_TOKEN", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"],
                        "unsetPrefixes": ["COHERENCE_"]}}
    write_json(out / "config.json", config)
    print(json.dumps({"config": str(out / "config.json"), "track": args.track}))


def validate_shard(directory, cell, plan_sha, clients=None):
    directory = Path(directory)
    summary = load(directory / "summary.json")
    if summary["cell"] != cell or summary["planSha256"] != plan_sha or summary["status"] != "passed":
        raise ValueError("failed or mismatched shard: " + cell_id(cell))
    expected = [("main", n) for n in range(6)] + [("supplement", 0), ("near", 0)]
    if len(summary["lanes"]) != len(expected):
        raise ValueError("missing or additional lane")
    runs = set()
    counts = {"main": 0, "supplement": 0, "near": 0, "notAdvertised": 0}
    for record, (kind, rotation) in zip(summary["lanes"], expected):
        path = publication.verified_path(directory, record)
        lane = load(path)
        if lane.get("status") != "passed" or lane.get("kind") != kind or lane.get("rotation") != rotation:
            raise ValueError("failed or wrong lane: " + str(path))
        if any(lane.get(k) != cell[v] for k, v in (("protocolMode", "protocol"), ("format", "format"), ("storage", "storage"))):
            raise ValueError("lane dimensions differ")
        if lane["runId"] in runs or not lane.get("classOrigins"):
            raise ValueError("duplicate run or missing runtime origins")
        runs.add(lane["runId"])
        if clients:
            actual = lane["pins"]["clientArtifacts"]
            for client, field in (("python", "pythonRevision"), ("go", "goRevision"), ("javascript", "javascriptRevision")):
                if actual[field] != clients[client]["revision"]:
                    raise ValueError("lane used a different client revision: " + client)
        if kind == "main":
            roles = dict(zip(("writer", "reader", "subscriber"), ROTATIONS[rotation]))
            if lane["lane"]["roles"] != roles:
                raise ValueError("wrong role rotation")
            counts["main"] += 1
        elif kind == "supplement":
            counts["supplement"] += 1
        else:
            cases = lane["lane"]["cases"]
            if [case["client"] for case in cases] != list(CLIENTS):
                raise ValueError("missing near client")
            for case in cases:
                excluded = cell["track"] == "pinned" and cell["format"] == "pof" and case["client"] == "go"
                if case["status"] != ("not-advertised" if excluded else "passed"):
                    raise ValueError("near capability failed or was silently excluded")
                counts["notAdvertised" if excluded else "near"] += 1
    return counts


def run(args):
    config = load(args.config)
    work = Path(config["clients"]["python"]["cwd"]).parent
    with work_lock(work, build=False):
        return run_locked(args)


def run_locked(args):
    config = load(args.config)
    cell = {"track": config["track"], "protocol": args.protocol, "format": args.format, "storage": args.storage}
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    summary = {"cell": cell, "planSha256": config["planSha256"], "status": "running", "lanes": []}
    write_json(out / "summary.json", summary)
    failed = False
    for kind, rotation in [("main", n) for n in range(6)] + [("supplement", 0), ("near", 0)]:
        evidence = out / f"{kind}-{rotation}.json"
        completed = subprocess.run([sys.executable, str(HERE / "scenario.py"), "--config", str(args.config.resolve()),
            "--kind", kind, "--rotation", str(rotation), "--protocol", args.protocol, "--format", args.format,
            "--storage", args.storage, "--evidence", str(evidence)], check=False)
        failed |= completed.returncode != 0
        if evidence.exists():
            summary["lanes"].append({"path": evidence.name, "sha256": sha256(evidence)})
        write_json(out / "summary.json", summary)
        if failed:
            # retain the first failure; never conceal it with a workload retry
            break
    summary["status"] = "failed" if failed else "passed"
    write_json(out / "summary.json", summary)
    if not failed:
        summary["counts"] = validate_shard(out, cell, config["planSha256"])
        write_json(out / "summary.json", summary)
    return int(failed)


def summarize(args):
    value = verify_plan(args.plan, args.plan_sha)
    expected = {cell_id(c): c for c in value["matrix"]["include"]}
    found, errors, totals = {}, [], {}
    for path in args.artifacts.rglob("summary.json"):
        data = load(path)
        if "cell" not in data:
            continue
        key = cell_id(data["cell"])
        if key not in expected or key in found:
            errors.append("unexpected or duplicate shard: " + key)
            continue
        found[key] = path
        try:
            counts = validate_shard(path.parent, expected[key], sha256(args.plan), value["tracks"][expected[key]["track"]])
            total = totals.setdefault(expected[key]["track"], {k: 0 for k in counts})
            for k, n in counts.items():
                total[k] += n
        except (ValueError, KeyError, OSError) as error:
            errors.append(key + ": " + str(error))
    errors.extend("missing shard: " + key for key in sorted(expected.keys() - found.keys()))
    write_json(args.output, {"status": "failed" if errors else "passed", "planSha256": sha256(args.plan),
                            "totals": totals, "errors": errors})
    text = f"Joint interoperability — published {value['publication']['version']} build {value['publication']['build']}\n\n"
    text += "| Track | Role rotations | Supplements | Near passed | Not advertised |\n|---|---:|---:|---:|---:|\n"
    for track, n in totals.items():
        text += f"| {track} | {n['main']}/48 | {n['supplement']}/8 | {n['near']} | {n['notAdvertised']} |\n"
    text += "\nJS cache uses v0 in both protocol modes. Fixture: `" + value["pins"]["fixture"]["revision"] + "`.\n"
    for track, specs in value["tracks"].items():
        text += "\n" + track + ": " + ", ".join(name + " `" + s["revision"] + "`" for name, s in specs.items()) + ".\n"
    if errors:
        text += "\n" + "\n".join("- " + e for e in errors) + "\n"
    args.output.with_suffix(".md").write_text(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as target:
            target.write(text)
    print(text)
    return int(bool(errors))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    p = commands.add_parser("plan")
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--tracks", choices=("both", "pinned", "current"), default="both")
    p = commands.add_parser("prepare")
    p.add_argument("--plan", type=Path, required=True)
    p.add_argument("--plan-sha")
    p.add_argument("--track", choices=("pinned", "current"), required=True)
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p = commands.add_parser("run")
    p.add_argument("--config", type=Path, required=True)
    p.add_argument("--protocol", choices=("v0", "mixed"), required=True)
    p.add_argument("--format", choices=("json", "pof"), required=True)
    p.add_argument("--storage", choices=("pof", "java"), required=True)
    p.add_argument("--output", type=Path, required=True)
    p = commands.add_parser("summarize")
    p.add_argument("--plan", type=Path, required=True)
    p.add_argument("--plan-sha")
    p.add_argument("--artifacts", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    return globals()[args.command](args) or 0


if __name__ == "__main__":
    raise SystemExit(main())
