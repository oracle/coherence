# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Download Oracle JDK archives for the tagged Coherence image recipes."""
import os
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import urlsplit


def request_header(target, token):
    # Only JMS receives a token. Recheck the host after every redirect.
    if target.scheme != "https" or target.username is not None or not target.hostname:
        raise SystemExit("JMS returned an invalid HTTPS download URL")
    jms = target.netloc == "java.oraclecloud.com" or re.fullmatch(
        r"javamanagementservice-download\.[a-z0-9-]+\.oci\.oraclecloud\.com", target.netloc
    )
    if not jms or not token:
        return None
    if "\r" in token or "\n" in token:
        raise SystemExit("JMS download token contains a line break")
    return f"token:{token}\n"


def fetch(url, partial, token):
    for _ in range(10):
        target = urlsplit(url)
        header = request_header(target, token)
        args = ["curl", "--disable", "--silent", "--proto", "=https", "--connect-timeout", "30",
                "--max-time", "900", "--output", str(partial),
                "--write-out", "%{http_code}\\n%{redirect_url}"]
        if header:
            args.extend(["--header", "@-"])
        result = subprocess.run([*args, "--url", url], input=header, capture_output=True, text=True)
        if result.returncode:
            raise SystemExit(f"curl failed for {target.hostname} with exit code {result.returncode}")
        status, _, location = result.stdout.partition("\n")
        if status not in ("301", "302", "303", "307", "308"):
            return status, target.hostname
        if not location:
            raise SystemExit(f"HTTP {status} from {target.hostname} did not include a redirect URL")
        url = location
    raise SystemExit("Too many redirects during the JMS download")


def download(directory, version, arch, token):
    filename = f"jdk-{version}_linux-{arch}_bin.tar.gz"
    url = f"https://java.oraclecloud.com/java/{version}/latest/{filename}"
    partial = directory / (filename + ".part")
    try:
        status, host = fetch(url, partial, token)
        if version == "25" and token and status in ("401", "403", "404"):
            # Public releases can also be downloaded anonymously.
            status, host = fetch(url, partial, None)
        if status != "200":
            raise SystemExit(f"JDK {version} download for linux/{arch} returned HTTP {status} from {host}")
        with partial.open("rb") as archive:
            if archive.read(2) != b"\x1f\x8b":
                raise SystemExit(f"JMS returned a non-gzip response for {filename}")
        partial.replace(directory / filename)
    finally:
        partial.unlink(missing_ok=True)


def stage(version):
    if version == "21":
        folder = "coherence-jdk21"
    elif version == "25":
        folder = "coherence-jdk25"
    else:
        raise SystemExit(f"Unsupported image JDK version: {version}")
    directory = Path(os.environ["RUNNER_TEMP"]) / folder
    if directory.is_symlink():
        raise SystemExit(f"Expected a staging directory for JDK {version}")
    directory.mkdir(mode=0o700, exist_ok=True)
    token = os.environ.get(f"JDK_{version}_DOWNLOAD_TOKEN")
    for arch in ("x64", "aarch64"):
        download(directory, version, arch, token)


if __name__ == "__main__":
    for version in sys.argv[1:]:
        stage(version)
