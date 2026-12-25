# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Match Maven Central versions to the exact Git tags created by the release job."""
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.request import urlopen

CENTRAL = "https://repo.maven.apache.org/maven2/com/oracle/coherence/ce/coherence/maven-metadata.xml"

JAVA_21_VARIANTS = "-java21 -graal"

# First official OCIR patch, build JDK and additional upstream image variants.
LINES = (
    (r"14\.1\.1-0-(\d+)", 29, 8, ""),
    (r"15\.1\.1-0-(\d+)", 6, 25, "-graal"),
    (r"14\.1\.2-0-(\d+)", 10, 21, "-java17 -graal"),
    (r"26\.1\.0-0-(\d+)", 0, 25, JAVA_21_VARIANTS),
    (r"26\.10(?:\.(\d+))?", 0, 25, JAVA_21_VARIANTS),
)


def revision(project):
    pom = project / "coherence-bom/pom.xml"
    if not pom.exists():
        pom = project / "pom.xml"
    return ET.parse(pom).findtext("{*}properties/{*}revision")


def release_images(versions, tags):
    for version in versions:
        for pattern, floor, java, variants in LINES:
            match = re.fullmatch(pattern, version)
            if match and int(match[1] or 0) >= floor and version in tags:
                yield {"version": version, "ref": f"refs/tags/{version}", "java": java, "variants": variants}
                break


def plan():
    if os.environ["SNAPSHOT"] == "true":
        version = revision(Path("prj"))
        if version and re.fullmatch(r"\d{2}\.\d{2}(?:\.\d+)?-SNAPSHOT", version):
            return [{"version": version, "ref": os.environ["GITHUB_SHA"], "java": 25,
                     "variants": JAVA_21_VARIANTS}]
        return []

    with urlopen(CENTRAL, timeout=30) as response:
        versions = [node.text for node in ET.parse(response).findall("versioning/versions/version")]
    if os.environ["GITHUB_REF_TYPE"] == "tag":
        versions = [v for v in versions if v == os.environ["GITHUB_REF_NAME"]]
    refs = subprocess.check_output(["git", "ls-remote", "--refs", "--tags", "origin"], text=True)
    tags = {line.split("refs/tags/", 1)[1] for line in refs.splitlines()}
    return list(release_images(versions, tags))


if __name__ == "__main__":
    if len(sys.argv) == 2:
        print(revision(Path(sys.argv[1])))
    else:
        print("images=" + json.dumps(plan(), separators=(",", ":")))
