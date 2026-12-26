#!/usr/bin/env python3
#
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#

"""Verify the integrity and basic structure of an offline fixture pack."""

import hashlib
import json
import re
import sys
from pathlib import Path

HEX = re.compile(r"(?:[0-9a-fA-F]{2})*")
SHA = re.compile(r"[0-9a-fA-F]{64}")


def check(ok, message):
    if not ok:
        raise ValueError(message)


def verify(root):
    raw = (root / "manifest.json").read_bytes()
    digest = (root / "SHA256SUMS.txt").read_text(encoding="ascii").split()
    check(digest == [hashlib.sha256(raw).hexdigest(), "manifest.json"], "bad manifest digest")
    pack = json.loads(raw)
    check(pack["formatVersion"] == 1 and pack["revision"], "bad manifest header")
    for field in ("artifacts", "types", "vectors", "invalid"):
        check(isinstance(pack[field], list) and pack[field], f"{field} must be a nonempty array")
    for artifact in pack["artifacts"]:
        check(artifact["version"] and SHA.fullmatch(artifact["sha256"]), "bad artifact")

    names, schemas = {}, {}
    for entry in pack["types"]:
        ident, version, name = entry["id"], entry["version"], entry["name"]
        check(all(type(n) is int and n >= 0 for n in (ident, version)), "bad type ID or version")
        check(names.setdefault(ident, name) == name, "inconsistent type name")
        check((ident, version) not in schemas, "duplicate type ID and version")
        schemas[ident, version] = name
        last = -1
        for prop in entry["properties"]:
            check(type(prop["index"]) is int and prop["index"] > last, "bad property index")
            check(prop["name"] and prop["type"] and "default" in prop, "incomplete property")
            last = prop["index"]

    ids = set()
    for item in pack["vectors"] + pack["invalid"]:
        key = item["id"]
        check(isinstance(key, str) and key and key not in ids, "missing or duplicate ID")
        ids.add(key)
        check(HEX.fullmatch(item["framedHex"]), f"{key} has invalid hex")
    for item in pack["invalid"]:
        check(item["error"], "missing expected error")
    for item in pack["vectors"]:
        key, raw = item["id"], item["rawHex"]
        check("value" in item and type(item["canonical"]) is bool, f"{key} lacks value or canonical flag")
        check(raw and HEX.fullmatch(raw) and item["framedHex"] == "15" + raw, f"{key} has bad framing")
        if item["type"] in names.values() or item.get("typeId") in names:
            check(schemas.get((item["typeId"], item["version"])) == item["type"], f"{key} has wrong schema")
    print(f"Verified {pack['revision']} with {len(pack['vectors'])} vectors")


if __name__ == "__main__":
    try:
        check(len(sys.argv) <= 2, "usage: verify.py [pack-directory]")
        verify(Path(sys.argv[1]) if len(sys.argv) == 2 else Path(__file__).resolve().parent)
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit(f"Invalid pack: {exc}")
