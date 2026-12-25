# Copyright (c) 2026, Oracle and/or its affiliates.
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Stage the same Oracle JMS JDK 21 archives used by the 26.10 image recipe."""
import os
import shutil
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def download(directory, arch, token):
    filename = f"jdk-21_linux-{arch}_bin.tar.gz"
    request = Request(f"https://java.oraclecloud.com/java/21/latest/{filename}")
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
        raise SystemExit(
            f"JDK 21 download for linux/{arch} returned HTTP {error.code}. "
            "Check the JDK 21 entitlement and JDK_21_DOWNLOAD_TOKEN in Actions secrets."
        ) from None


if __name__ == "__main__":
    directory = Path(os.environ["RUNNER_TEMP"]) / "coherence-jdk21"
    directory.mkdir(mode=0o700, exist_ok=True)
    for arch in ("x64", "aarch64"):
        download(directory, arch, os.environ.get("JDK_21_DOWNLOAD_TOKEN"))
