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
DECIMAL = re.compile(r"-?(?:0|[1-9][0-9]*)")
PORTABLE_IDS = {
    "long-compact", "first-nonzero-index", "int-zero-and-bounds",
    "long-zero-and-bounds", "first-false", "first-true", "null-and-empty",
}


def check(ok, message):
    if not ok:
        raise ValueError(message)


def check_portable(portable, ids):
    check(isinstance(portable, dict) and type(portable.get("typeId")) is int and portable["typeId"] == 10003
          and type(portable.get("version")) is int and portable["version"] == 0,
          "bad portable fixture header")
    rows = portable.get("vectors")
    check(isinstance(rows, list) and len(rows) == len(PORTABLE_IDS),
          "portable vectors must contain seven rows")
    remaining = PORTABLE_IDS.copy()
    for row in rows:
        check(isinstance(row, dict), "bad portable vector")
        key = row.get("id")
        check(isinstance(key, str) and key in remaining and key not in ids,
              "missing, unknown, or duplicate portable ID")
        remaining.remove(key)
        calls = row.get("calls")
        check(isinstance(calls, list) and calls, f"{key} has no calls")
        previous = -1
        for call in calls:
            check(isinstance(call, list) and len(call) == 3, f"{key} has bad call")
            method, index, value = call
            check(method in ("writeInt", "writeLong", "writeBoolean", "writeString"),
                  f"{key} has unsupported writer")
            check(type(index) is int and previous < index < 2**31,
                  f"{key} has invalid property indexes")
            previous = index
            if method == "writeBoolean":
                check(type(value) is bool, f"{key} has invalid boolean")
            elif method == "writeString":
                check(value is None or isinstance(value, str), f"{key} has invalid string")
            else:
                check(isinstance(value, str) and DECIMAL.fullmatch(value),
                      f"{key} has invalid decimal value")
                limit = 2**31 if method == "writeInt" else 2**63
                check(-limit <= int(value) < limit, f"{key} value is outside {method} width")
        framed = row.get("framedHex")
        # external marker, packed type 10003, version 0, properties and end marker
        check(isinstance(framed, str) and re.fullmatch(r"15939c0100(?:[0-9a-f]{2}){2,}40", framed),
              f"{key} has bad framing")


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
    portable_count = 0
    if pack["revision"] != "1.0.0" or "portable" in pack:
        check_portable(pack.get("portable"), ids)
        portable_count = len(pack["portable"]["vectors"])
    print(f"Verified {pack['revision']} with {len(pack['vectors'])} wire vectors, "
          f"{portable_count} portable vectors and {len(pack['invalid'])} invalid inputs")


if __name__ == "__main__":
    try:
        check(len(sys.argv) <= 2, "usage: verify.py [pack-directory]")
        verify(Path(sys.argv[1]) if len(sys.argv) == 2 else Path(__file__).resolve().parent)
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit(f"Invalid pack: {exc}")
