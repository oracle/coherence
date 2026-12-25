# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Resolve message behavior against the catalogs in this checkout, offline."""

import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import posixpath
import re
import sys


REFERENCE = Path(__file__).resolve().parents[2] / "internals/reference"
TRANSPORT_PAGE = "transport-formats.md"
FIELDS = "Source Initiator Recipient Thread Version Outcome Failure Test Owner Question".split()


def unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate behavior key {key}")
        result[key] = value
    return result


def load(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)


def fingerprint(data):
    encoded = json.dumps(data, sort_keys=True, separators=(",", ":")).encode()
    return hashlib.sha256(encoded).hexdigest()[:24]


def grid_registrations(reference):
    for registry in load(reference / "grid-messages.json")["services"]:
        service = registry["service"]
        for msg in registry["messages"]:
            yield (f"Grid/{service}/{msg['type']}", msg["name"], [registry["class"], msg],
                   f"grid-messages.md#{service.lower()}")


def extend_registrations(reference):
    for reg in load(reference / "extend-messages.json")["registries"]:
        protocol, peer = reg["protocol"], reg["peer"]
        versions = f"{reg['firstVersion']}-{reg['lastVersion']}"
        anchor = protocol.lower() + ("" if peer == "shared" else "-" + peer)
        for msg in reg["messages"]:
            yield (f"Extend/{protocol}/{peer}/{versions}/{msg['type']}", msg["name"],
                   [reg["protocolClass"], reg["factory"], msg], f"extend-messages.md#{anchor}")


def grpc_registrations(reference):
    grpc = load(reference / "grpc-messages.json")
    versions = {p["namespace"]: p for p in grpc["protocols"]}
    for file in grpc["files"]:
        for group, family, field in (("rpcs", "RPC", "path"), ("messages", "Protobuf", "name"),
                                     ("enums", "Enum", "name")):
            for item in file[group]:
                name = item[field]
                yield (f"{family}/{name.lstrip('/')}", name,
                       [file["source"], versions.get(file["namespace"]), item], "grpc-messages.md")


def transport_registrations(reference):
    transport = load(reference / "transport-formats.json")
    for packet in transport["packets"]:
        yield (f"Packet/{packet['id']}", packet["name"], packet, TRANSPORT_PAGE)
    bus = transport["socketMessageBus"]
    limits = {k: v for k, v in bus.items() if k not in ("versions", "framingConstants")}
    for frame in bus["framingConstants"]:
        space = frame["name"].split("_", 1)[0]
        yield (f"Frame/{space}/{frame['value']}", frame["name"], [limits, frame], TRANSPORT_PAGE)
    for layout in bus["versions"]:
        yield (f"Bus/{layout['version']}", "SocketMessageBus", [limits, layout], TRANSPORT_PAGE)


def inventory(reference, grid_only=False):
    """Combine identity, dispatch and wire metadata without copying the catalogs."""
    entries = {}
    sources = [grid_registrations]
    if not grid_only:
        sources.extend([extend_registrations, grpc_registrations, transport_registrations])
    for source in sources:
        for key, name, binding, link in source(reference):
            if key in entries:
                raise ValueError(f"ambiguous registration {key}")
            entries[key] = {"name": name, "basis": fingerprint(binding), "catalog": link}
            if key.startswith(("Grid/", "Extend/")):
                entries[key]["message"] = binding[-1]
    return entries


def java_links(value):
    links = []
    for part in value.split("](")[1:]:
        link, end, _ = part.partition(")")
        if end and link.startswith("../") and link.endswith(".java"):
            links.append(link)
    return links


def sections(text):
    """Read the same evidence tables that people see on GitHub."""
    parts = re.split(r"^## (.+)$", text, flags=re.M)
    result = {}
    for title, body in zip(parts[1::2], parts[2::2]):
        if "| Check | Evidence |" not in body:
            continue
        slug = re.sub(r"[^\w -]", "", title.lower()).replace(" ", "-")
        body_table = body.split("| Check | Evidence |", 1)[1]
        rows = re.findall(r"^\| ([A-Za-z]+) \| ([^|\n]+) \|$", body_table, re.M)
        if (slug in result or [label for label, _ in rows] != FIELDS
                or any(not value.strip() for _, value in rows)):
            raise ValueError(f"ambiguous or incomplete behavior table: {title}")
        fields = dict(rows)
        for label in ("Source", "Test"):
            if not java_links(fields[label]):
                raise ValueError(f"{title} needs a Java link for {label}")
        result[slug] = (fields, body.strip())
    return result


def validate_index(index, entries, edition):
    if type(index["schemaVersion"]) is not int or index["schemaVersion"] != 1 or index["edition"] != edition:
        raise ValueError(f"expected {edition} behavior index version 1")
    rules = index["mappings"]
    if rules.keys() != entries.keys():
        raise ValueError(f"unclassified mappings {sorted(entries.keys() - rules.keys())}, "
                         f"obsolete mappings {sorted(rules.keys() - entries.keys())}")
    families = index["families"]
    if set(families) != {key.split('/')[0] for key in entries}:
        raise ValueError("check behavior families")
    for family, pending in families.items():
        if not all(isinstance(pending[k], str) and pending[k].strip() for k in ("owner", "question")):
            raise ValueError(f"missing owner or question for {family}")


def validate_rule(key, rule, entry):
    if (rule["name"], rule["basis"]) != (entry["name"], entry["basis"]):
        raise ValueError(f"{key} changed, review behavior against {entry['basis']}")
    choices = set(rule) - {"name", "basis", "review"}
    if choices not in ({"open"}, {"topic"}, {"inherit"}):
        raise ValueError(f"ambiguous or missing behavior rule for {key}")
    if "open" in rule and (rule["open"] is not True or "review" in rule):
        raise ValueError(f"invalid open mapping {key}")


def evidence_for(key, rules, shared, topics, result, backlinks):
    rule = rules[key]
    family = key.split("/")[0]
    target = rule.get("inherit", key)
    parent = rules.get(target) if target in rules else (shared or {}).get(target)
    if (not parent or "topic" not in parent or parent["name"] != rule["name"]
            or target.split("/")[0] != family or target.split("/")[-1] != key.split("/")[-1]):
        raise ValueError(f"invalid behavior inheritance {key} -> {target}")
    slug = parent["topic"]
    if slug not in topics:
        raise ValueError(f"{key} has no evidence section #{slug}")
    evidence, body = topics[slug]
    if f"]({result['catalog']})" not in (backlinks if target not in rules else body):
        raise ValueError(f"missing catalog backlink for {key} in #{slug}")
    result.update(status="explained", topic=slug, evidence=evidence, origin=target)
    result["evidenceBasis"] = fingerprint([result["edition"], key, result["basis"], target, slug, body])


def apply_review(key, result, review):
    if (not review["reviewer"].strip() or not re.fullmatch(r"[0-9a-f]{40}", review["revision"])
            or review["evidence"] != result["evidenceBasis"]):
        raise ValueError(f"stale or incomplete behavior review for {key}")
    result.update(status="reviewed", review=review)


def resolve(index, entries, topics, edition, shared=None, backlinks=""):
    """Use only explicit, single-hop inheritance. Review never propagates."""
    validate_index(index, entries, edition)
    rules = index["mappings"]
    found = {}
    for key, entry in entries.items():
        rule = rules[key]
        validate_rule(key, rule, entry)
        result = {"edition": edition, "key": key, **entry}
        if "open" in rule:
            result.update(status="open", **index["families"][key.split("/")[0]])
        else:
            evidence_for(key, rules, shared, topics, result, backlinks)
            if "review" in rule:
                apply_review(key, result, rule["review"])
        found[key] = result
    return found


def check(reference):
    topics = sections((reference / "behavior.md").read_text(encoding="utf-8"))
    index = load(reference / "behavior-index.json")
    results = resolve(index, inventory(reference), topics, "shared")
    unused = topics.keys() - {r.get("topic") for r in results.values()}
    if unused:
        raise ValueError(f"unreferenced behavior sections {sorted(unused)}")
    return results


def variants(results):
    """Group common names whose effective handlers, polls or codecs differ."""
    groups = defaultdict(lambda: defaultdict(list))
    for key, entry in results.items():
        if "message" in entry:
            signature = tuple(entry["message"].get(field) for field in
                              ("onReceived", "poll", "read", "readBody", "write",
                               "handler", "readExternal", "writeExternal"))
            groups[key.split("/")[0], entry["name"]][signature].append(key)
    return {f"{family}/{name}": list(group.values())
            for (family, name), group in sorted(groups.items()) if len(group) > 1}


def affected(results, paths):
    """Find the shared mappings whose tables cite a changed Java file."""
    paths = set(paths)
    matches = defaultdict(list)
    for key, item in results.items():
        if "evidence" not in item:
            continue
        for field in item["evidence"].values():
            links = java_links(field)
            if any(posixpath.normpath("prj/docs/internals/reference/" + link) in paths for link in links):
                matches[item["topic"]].append(key)
                break
    return dict(matches)


def report(results):
    counts = {}
    for key, item in results.items():
        count = counts.setdefault(key.split("/")[0], Counter())
        count[item["status"]] += 1
        if "origin" in item:
            count["direct" if key == item["origin"] else "inherited"] += 1
    lines = ["Family       Registered  Explained  Reviewed  Direct  Inherited  Open"]
    for family, count in sorted(counts.items()):
        explained = count["explained"] + count["reviewed"]
        lines.append(f"{family:12} {explained + count['open']:10} "
                     f"{explained:10} {count['reviewed']:9} {count['direct']:7} "
                     f"{count['inherited']:10} {count['open']:5}")
    return "\n".join(lines)


def lookup(results, key):
    if key in results:
        return results[key]
    parts = key.split("/")
    if len(parts) == 5 and parts[0] == "Extend" and parts[3].isdigit():
        matches = []
        for name, result in results.items():
            candidate = name.split("/")
            if candidate[:3] == parts[:3] and candidate[-1] == parts[-1]:
                low, high = map(int, candidate[3].split("-"))
                if low <= int(parts[3]) <= high:
                    matches.append(result)
        if len(matches) == 1:
            return matches[0]
    raise ValueError(f"unknown or ambiguous mapping {key}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("key", nargs="?", help="Grid/PartitionedCache/42 or Extend/NamedCacheProtocol/shared/12/0")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--affected", action="store_true", help="read NUL-separated changed paths from git diff -z")
    mode.add_argument("--variants", action="store_true", help="group same-name mappings by dispatch and codec")
    mode.add_argument("--draft", action="store_true", help="print current registration metadata without accepting it")
    args = parser.parse_args()
    if (args.variants or args.affected) and args.key:
        parser.error("--variants and --affected take no key")
    try:
        if args.draft:
            current = inventory(REFERENCE)
            print(json.dumps(lookup(current, args.key) if args.key else current, indent=2))
        else:
            resolved = check(REFERENCE)
            if args.affected:
                paths = sys.stdin.buffer.read().decode("utf-8", "surrogateescape").split("\0")
                for topic, keys in sorted(affected(resolved, paths).items()):
                    print(f"- Review `behavior.md#{topic}` for " + ", ".join(f"`{key}`" for key in keys))
            elif args.variants:
                print(json.dumps(variants(resolved), indent=2))
            else:
                print(json.dumps(lookup(resolved, args.key), indent=2) if args.key else report(resolved))
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        parser.exit(1, f"{error}\n")
