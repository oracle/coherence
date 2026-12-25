# Copyright (c) 2026, Oracle and/or its affiliates.
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Download Oracle JDK archives for the tagged Coherence image recipes."""
import os
import shutil
import sys
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def download(directory, version, arch, token):
    filename = f"jdk-{version}_linux-{arch}_bin.tar.gz"
    request = Request(f"https://java.oraclecloud.com/java/{version}/latest/{filename}")
    if token:
        # Send the token only to JMS, including when JMS redirects to storage.
        request.add_unredirected_header("token", token)
    try:
        with urlopen(request, timeout=120) as response:
            header = response.read(2)
            if header != b"\x1f\x8b":
                raise SystemExit(f"JMS returned a non-gzip response for {filename}")
            partial = directory / (filename + ".part")
            with partial.open("wb") as archive:
                archive.write(header)
                shutil.copyfileobj(response, archive)
            partial.replace(directory / filename)
    except HTTPError as error:
        if token and error.code in (401, 403, 404):
            # JMS also serves public releases without a token.
            return download(directory, version, arch, None)
        raise SystemExit(
            f"JDK {version} download for linux/{arch} returned HTTP {error.code}. "
            f"Check the JDK {version} entitlement and JDK_{version}_DOWNLOAD_TOKEN in Actions secrets."
        ) from None


def stage(version):
    directory = Path(os.environ["RUNNER_TEMP"]) / f"coherence-jdk{version}"
    directory.mkdir(mode=0o700, exist_ok=True)
    token = os.environ.get(f"JDK_{version}_DOWNLOAD_TOKEN")
    for arch in ("x64", "aarch64"):
        download(directory, version, arch, token)


if __name__ == "__main__":
    for version in sys.argv[1:]:
        if version not in ("21", "25"):
            raise SystemExit(f"Unsupported image JDK version: {version}")
        stage(version)
