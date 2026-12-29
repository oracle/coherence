#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Freeze one complete public CE snapshot before distributing CI shards."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET

REPOSITORY = "https://central.sonatype.com/repository/maven-snapshots"
GROUP = "com.oracle.coherence.ce"


def sha256(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def fetch(url, *, github=False):
    headers = {"User-Agent": "coherence-joint-interop-ci"}
    if github and os.environ.get("GITHUB_TOKEN"):
        headers["Authorization"] = "Bearer " + os.environ["GITHUB_TOKEN"]
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=90) as response:
        return response.read()


def snapshot_versions(raw, module, base):
    root = ET.fromstring(raw)
    if root.findtext("groupId") != GROUP or root.findtext("artifactId") != module or root.findtext("version") != base:
        raise ValueError("unexpected Maven metadata identity: " + module)
    result = {}
    for entry in root.findall("./versioning/snapshotVersions/snapshotVersion"):
        key = (entry.findtext("extension"), entry.findtext("classifier", ""))
        if key in (("jar", ""), ("jar", "sources"), ("pom", "")):
            if key in result:
                raise ValueError("duplicate Maven snapshot entry: " + module)
            value = entry.findtext("value", "")
            if not re.fullmatch(re.escape(base.removesuffix("SNAPSHOT")) + r"\d{8}\.\d{6}-\d+", value):
                raise ValueError("invalid timestamped snapshot: " + value)
            result[key] = value
    if len(result) != 3 or len(set(result.values())) != 1:
        raise ValueError("incomplete binary/POM/source publication: " + module)
    return next(iter(result.values()))


def common_build(versions, minimum):
    builds = {int(version.rsplit("-", 1)[1]) for version in versions.values()}
    if len(builds) != 1 or min(builds) < minimum:
        raise ValueError("mixed or unsupported CE publication: " + repr(versions))
    return builds.pop()


def freeze(output, server):
    output = Path(output).resolve()
    published = output / "publication"
    published.mkdir(parents=True)
    versions = {}
    base = server["version"]
    for module in server["modules"]:
        url = f"{REPOSITORY}/{GROUP.replace('.', '/')}/{module}/{base}/maven-metadata.xml"
        raw = fetch(url)
        (published / (module + "-metadata.xml")).write_bytes(raw)
        versions[module] = snapshot_versions(raw, module, base)
    build = common_build(versions, server["minimumBuild"])
    records = []
    for module, version in versions.items():
        for suffix in (".jar", ".pom", "-sources.jar"):
            name = module + "-" + version + suffix
            url = f"{REPOSITORY}/{GROUP.replace('.', '/')}/{module}/{base}/{name}"
            raw, sidecar = fetch(url), fetch(url + ".sha1")
            expected = sidecar.decode("ascii").split()[0].lower()
            if not re.fullmatch(r"[0-9a-f]{40}", expected) or hashlib.sha1(raw).hexdigest() != expected:
                raise ValueError("publication SHA1 mismatch: " + name)
            path = published / name
            path.write_bytes(raw)
            path.with_name(name + ".sha1").write_bytes(sidecar)
            records.append({"path": str(path.relative_to(output)), "url": url,
                            "sha1": expected, "sha256": sha256(path)})

    dependencies = "".join(f"<dependency><groupId>{GROUP}</groupId><artifactId>{module}</artifactId>"
                           f"<version>{version}</version></dependency>" for module, version in versions.items())
    pom = output / "classpath.xml"
    pom.write_text(f'''<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>grpc.client.interop</groupId><artifactId>joint-ci-classpath</artifactId><version>1</version>
<repositories><repository><id>central-snapshots</id><url>{REPOSITORY}</url>
<snapshots><enabled>true</enabled></snapshots></repository></repositories>
<dependencyManagement><dependencies>{dependencies}</dependencies></dependencyManagement>
<dependencies>{dependencies}</dependencies></project>
''', encoding="utf-8")
    cp = output / "resolved-classpath.txt"
    with (output / "maven.log").open("w") as log:
        env = {key: value for key, value in os.environ.items() if key not in ("GITHUB_TOKEN", "GH_TOKEN")}
        subprocess.run(["mvn", "-B", "-nsu", "-f", str(pom),
                        "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath",
                        "-DincludeScope=runtime", "-Dmdep.outputFile=" + str(cp)],
                       stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900, env=env)
    runtime = output / "runtime"
    runtime.mkdir()
    artifacts, seen = [], set()
    for source in map(Path, cp.read_text().strip().split(os.pathsep)):
        # Maven can name timestamped artifacts with their base SNAPSHOT version.
        matches = [m for m in versions if source.name in (m + "-" + base + ".jar", m + "-" + versions[m] + ".jar")]
        if len(matches) > 1:
            raise ValueError("ambiguous Coherence dependency: " + str(source))
        if matches:
            module = matches[0]
            canonical = published / (module + "-" + versions[module] + ".jar")
            if sha256(source) != sha256(canonical):
                raise ValueError("resolved Coherence bytes differ from public artifact: " + module)
            source = canonical
            seen.add(module)
        elif "coherence" in source.name and str(source).find("/com/oracle/coherence/") >= 0:
            raise ValueError("unfrozen Coherence dependency: " + str(source))
        target = runtime / source.name
        if target.exists():
            raise ValueError("duplicate runtime filename: " + target.name)
        shutil.copyfile(source, target)
        artifacts.append({"path": str(target.relative_to(output)), "sha256": sha256(target)})
    if seen != set(versions):
        raise ValueError("missing Coherence modules in resolved runtime")
    # No machine-local classpath is carried into another runner.
    cp.unlink()
    result = {"repository": REPOSITORY, "version": base, "build": build, "versions": versions,
              "publication": records, "dependencies": artifacts}
    write_json(output / "publication.json", result)
    return result


def verified_path(root, record):
    root = Path(root).resolve()
    path = (root / record["path"]).resolve()
    if root not in path.parents or not path.is_file() or sha256(path) != record["sha256"]:
        raise ValueError("missing, escaped, or changed artifact: " + record["path"])
    return path


def materialize(root, publication, output):
    for record in publication["publication"]:
        verified_path(root, record)
    paths = [verified_path(root, item) for item in publication["dependencies"]]
    if len(set(paths)) != len(paths):
        raise ValueError("duplicate classpath entry")
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    cp = output / "classpath.txt"
    cp.write_text(os.pathsep.join(map(str, paths)) + "\n", encoding="utf-8")
    manifest = output / "classpath.json"
    write_json(manifest, {"classpath": str(cp), "classpathSha256": sha256(cp),
                         "dependencies": [{"path": str(p), "sha256": sha256(p)} for p in paths]})
    return cp, manifest
