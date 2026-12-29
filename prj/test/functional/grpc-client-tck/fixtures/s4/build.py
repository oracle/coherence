#!/usr/bin/env python3
#
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#

"""Build the bounded Java S4 reference peer from the supplied client classpath."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys


TIMEOUTS = {"javacVersion": 10, "compile": 120, "jar": 30}
MAIN_CLASS = "grpc.client.interop.JavaS4Peer"
FIXTURE_DIR = Path("grpc/client/interop")
RESOURCES = (
    FIXTURE_DIR / "pof-config-v1.xml",
    FIXTURE_DIR / "pof-config-v2.xml",
    FIXTURE_DIR / "conversion/pof-config.xml",
)
S1_MANIFEST_SHA256 = "dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def tree_sha256(path):
    """Hash a classpath directory by relative path and file content."""
    digest = hashlib.sha256()
    for child in sorted(item for item in path.rglob("*") if item.is_file()):
        relative = child.relative_to(path).as_posix().encode("utf-8")
        digest.update(len(relative).to_bytes(8, "big"))
        digest.update(relative)
        digest.update(bytes.fromhex(sha256(child)))
    return digest.hexdigest()


def classpath_entries(classpath_file):
    value = classpath_file.read_text(encoding="utf-8")
    if not value.strip() or "\n" in value.strip() or "\r" in value.strip():
        raise RuntimeError("classpath file must contain one nonempty classpath line")
    entries = value.strip().split(os.pathsep)
    if any(not entry for entry in entries):
        raise RuntimeError("classpath contains an empty entry")
    resolved = []
    for entry in entries:
        path = Path(entry).expanduser()
        if not path.is_absolute():
            raise RuntimeError("classpath entries must use absolute paths: " + entry)
        path = path.resolve()
        if not path.exists():
            raise RuntimeError("classpath entry does not exist: " + str(path))
        if not path.is_file() and not path.is_dir():
            raise RuntimeError("classpath entry is not a file or directory: " + str(path))
        resolved.append(path)
    return resolved


def run(command, timeout, log_path, label):
    try:
        completed = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   text=True, timeout=timeout, check=False)
        output = completed.stdout or ""
        with log_path.open("a", encoding="utf-8") as log:
            log.write("$ " + label + "\n" + output)
            if output and not output.endswith("\n"):
                log.write("\n")
        if completed.returncode != 0:
            raise RuntimeError(label + " failed with exit code " + str(completed.returncode))
        return output.strip()
    except subprocess.TimeoutExpired as error:
        output = error.stdout or ""
        if isinstance(output, bytes):
            output = output.decode("utf-8", "replace")
        with log_path.open("a", encoding="utf-8") as log:
            log.write("$ " + label + "\nTIMEOUT after " + str(timeout) + " seconds\n" + output)
        raise RuntimeError(label + " exceeded its " + str(timeout) + " second limit") from error


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath-file", required=True, type=Path,
                        help="one-line dependency classpath for the Coherence gRPC client")
    parser.add_argument("--output-dir", required=True, type=Path,
                        help="new or empty directory for the peer JAR and build metadata")
    parser.add_argument("--fixture-module", type=Path,
                        help="canonical TCK module from the pinned fixture checkout")
    args = parser.parse_args()

    package = Path(__file__).resolve().parent
    module = args.fixture_module.resolve() if args.fixture_module else package.parents[1]
    source_root = module / "src/main/java"
    resource_root = module / "src/main/resources"
    sources = {
        "peer": package / "java/grpc/client/interop/JavaS4Peer.java",
        "portableFixtures": source_root / "grpc/client/interop/PortableFixtures.java",
        "account": source_root / "grpc/client/interop/conversion/Account.java",
        "codecCounters": source_root / "grpc/client/interop/conversion/CodecCounters.java",
    }
    classpath_file = args.classpath_file.expanduser().resolve()
    output = args.output_dir.expanduser().resolve()

    for name, path in sources.items():
        if not path.is_file():
            raise RuntimeError("required " + name + " source is missing: " + str(path))
    for resource in RESOURCES:
        if not (resource_root / resource).is_file():
            raise RuntimeError("required canonical POF resource is missing: " + str(resource))
    if not classpath_file.is_file():
        raise RuntimeError("classpath file does not exist: " + str(classpath_file))
    fixture_manifest = module / "fixtures/pof/manifest.json"
    if not fixture_manifest.is_file() or sha256(fixture_manifest) != S1_MANIFEST_SHA256:
        raise RuntimeError("canonical S1 fixture manifest is missing or does not match the pinned digest")
    dependencies = classpath_entries(classpath_file)
    dependency_classpath = os.pathsep.join(str(path) for path in dependencies)
    if output.exists() and any(output.iterdir()):
        raise RuntimeError("output directory must be empty: " + str(output))
    output.mkdir(parents=True, exist_ok=True)

    log_path = output / "build.log"
    jdk_bin = Path(os.environ["JAVA_HOME"]).expanduser() / "bin" if os.environ.get("JAVA_HOME") else None
    javac = jdk_bin / "javac" if jdk_bin else None
    if javac is None or not javac.is_file():
        found_javac = shutil.which("javac")
        if not found_javac:
            raise RuntimeError("javac was not found; install JDK 21 or newer")
        javac = Path(found_javac).resolve()
        jdk_bin = javac.parent
    jar_tool = jdk_bin / "jar"
    if not jar_tool.is_file():
        raise RuntimeError("jar tool was not found next to javac: " + str(jar_tool))
    javac = str(javac)
    jar_tool = str(jar_tool)

    javac_version = run([javac, "-version"], TIMEOUTS["javacVersion"], log_path, "javac -version")
    match = re.search(r"(?:javac\s+)?(\d+)(?:\.|$)", javac_version)
    if not match or int(match.group(1)) < 21:
        raise RuntimeError("building requires JDK 21 or newer; found " + javac_version)

    classes = output / "classes"
    classes.mkdir()
    source_paths = [str(path) for path in sources.values()]
    compile_command = [javac, "--release", "17", "-proc:none", "-classpath",
                       dependency_classpath, "-d", str(classes)] + source_paths
    run(compile_command, TIMEOUTS["compile"], log_path, "javac --release 17 -proc:none")

    for resource in RESOURCES:
        destination = classes / resource
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(resource_root / resource, destination)

    jar = output / "java-s4-peer.jar"
    run([jar_tool, "--create", "--file", str(jar), "-C", str(classes), "."],
        TIMEOUTS["jar"], log_path, "jar --create")

    launcher = output / "launch.sh"
    launcher.write_text("""#!/bin/sh
set -eu
if [ "$#" -ne 6 ]; then
  echo "usage: launch.sh CLASSPATH_FILE HOST PORT CACHE FORMAT ROLE" >&2
  exit 2
fi
classpath_file=$1
shift
if [ ! -r "$classpath_file" ]; then
  echo "classpath file is not readable: $classpath_file" >&2
  exit 2
fi
dependency_classpath=$(cat "$classpath_file")
if [ -z "$dependency_classpath" ]; then
  echo "classpath file is empty" >&2
  exit 2
fi
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec "${JAVA:-java}" -cp "$script_dir/java-s4-peer.jar:$dependency_classpath" grpc.client.interop.JavaS4Peer "$@"
""", encoding="utf-8")
    launcher.chmod(0o755)

    class_files = sorted(path for path in classes.rglob("*.class"))
    source_hashes = {name: sha256(path) for name, path in sources.items()}
    resource_hashes = {str(path): sha256(resource_root / path) for path in RESOURCES}
    dependency_hashes = [
        {
            "index": index,
            "kind": "directory" if path.is_dir() else "file",
            "name": path.name,
            "sha256": tree_sha256(path) if path.is_dir() else sha256(path),
        }
        for index, path in enumerate(dependencies)
    ]
    manifest = {
        "mainClass": MAIN_CLASS,
        "peerClassRelease": 17,
        "buildJdk": javac_version,
        "runtimeRequirement": "Use a JDK meeting the minimum required by every supplied dependency; package qualification was performed on JDK 21.",
        "classpathFileName": classpath_file.name,
        "classpathSha256": sha256(classpath_file),
        "dependencies": dependency_hashes,
        "canonicalS1ManifestSha256": S1_MANIFEST_SHA256,
        "sources": source_hashes,
        "canonicalResources": resource_hashes,
        "classFiles": {str(path.relative_to(classes)): sha256(path) for path in class_files},
        "artifacts": {jar.name: sha256(jar), launcher.name: sha256(launcher)},
        "launchCommand": "./launch.sh <classpath-file> HOST PORT CACHE FORMAT ROLE",
    }
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"status": "built", "artifact": jar.name, "manifest": "manifest.json"}))


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError) as error:
        print("S4 Java peer build failed: " + str(error), file=sys.stderr)
        sys.exit(1)
