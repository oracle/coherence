#!/usr/bin/env python3
#
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#

"""Reproduce the offline POF examples with both pinned CE builds."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import uuid

ROOT = Path(__file__).resolve().parent
MAIN = ROOT.parents[1] / "src/main"
BUILDS = [
    ("26.10", "26.10", "1c973969ab3a469d4aa9d7a4d9a1d6841fb2063ff8766252160f19df6f6fa4cf",
     "26.10", "ab83418cb6b137fdd3730bddcfbf7b2ce2b4ffb3b49da73eb867f7103ca50b73"),
    ("27.01-SNAPSHOT", "27.01-20261224.140646-50", "086dad4433727a2b2c95e71fe3b5d2850a657f113579f79d68f1f4baf3dbd375",
     "27.01-20261224.140933-50", "d46cf2298f2af4c26bdd2ae1d4d3552f15e43486e5121b3cf84f0fa7d37b4a83"),
]


def generate(repo, build):
    directory, core, core_hash, writer, writer_hash = build
    jars = []
    for artifact, version, digest in [("coherence", core, core_hash), ("coherence-json", writer, writer_hash)]:
        jar = repo / "com/oracle/coherence/ce" / artifact / directory / f"{artifact}-{version}.jar"
        if hashlib.sha256(jar.read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Wrong artifact digest for {jar}")
        jars.append(str(jar))
    with tempfile.TemporaryDirectory() as temp:
        sources = sorted((MAIN / "java/grpc/client/interop").glob("*.java"))
        subprocess.run(["javac", "-proc:none", "-encoding", "UTF-8", "-cp", os.pathsep.join(jars),
                        "-d", temp, *sources], check=True)
        output = Path(temp) / "results.json"
        classpath = os.pathsep.join([temp, str(MAIN / "resources"), *jars])
        subprocess.run(["java", f"-Dcoherence.cluster=grpc-pof-{uuid.uuid4()}", "-Dcoherence.log.level=1",
                        "-cp", classpath, "grpc.client.interop.PofVectors", output], check=True)
        return json.loads(output.read_bytes())


def schema():
    key = [dict(index=0, name="tenant", type="String", default=None),
           dict(index=1, name="id", type="Long", default="0")]
    account = [dict(index=0, name="owner", type="String", default=None),
               dict(index=1, name="balance", type="Long", default="0")]
    currency = dict(index=2, name="currency", type="String", default=None)
    return [dict(id=10001, name="CompositeKey", version=0, properties=key),
            dict(id=10002, name="Account", version=1, properties=account),
            dict(id=10002, name="Account", version=2, properties=account + [currency])]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.home() / ".m2/repository")
    parser.add_argument("--write", action="store_true", help="replace the checked-in examples and digest")
    args = parser.parse_args()
    baseline, snapshot = [generate(args.repo, build) for build in BUILDS]
    if baseline != snapshot:
        raise SystemExit("The pinned CE builds disagree. Resolve the discrepancy before updating the pack.")
    manifest = dict(formatVersion=1, revision="1.1.0", types=schema(),
                    artifacts=[dict(version=version, sha256=digest) for _, version, digest, _, _ in BUILDS],
                    evolution=dict(input="account-v2", readerVersion=1, update=dict(balance="43"),
                                   expected="account-v2-after-v1-edit"),
                    presence=[dict(present=False, framedHex=""), dict(present=True, vector="null"),
                              dict(present=True, vector="string-empty")], **baseline)
    data = (json.dumps(manifest, indent=2, sort_keys=True) + "\n").encode("ascii")
    digest = hashlib.sha256(data).hexdigest()
    for filename, content in [("manifest.json", data), ("SHA256SUMS.txt", f"{digest}  manifest.json\n".encode())]:
        path = ROOT / filename
        if args.write:
            path.write_bytes(content)
        elif content != path.read_bytes():
            raise SystemExit(f"Generated content differs from {filename}")
    print(f"{len(manifest['vectors'])} wire vectors and {len(manifest['portable']['vectors'])} portable "
          f"vectors agree across both CE builds. SHA-256 {digest}")


if __name__ == "__main__":
    main()
