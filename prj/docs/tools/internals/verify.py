# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Check the shared internals guide offline, without building Coherence.

This checks the Markdown conventions used here (ATX headings, inline and
reference links, fenced code). Java tests compare catalogs to the runtime.
"""

import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

import behavior


GUIDE = Path(__file__).resolve().parents[2] / "internals"
CATALOGS = {"grid-messages", "extend-messages", "grpc-messages", "transport-formats"}
PRIVATE = re.compile(r"oraclecorp|COH-\d+|/design/|//dev/|/private/tmp/|/Users/|\.ai/|FederatedCache|coherence-web", re.I)
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})")
DEFINITION = re.compile(r"^ {0,3}\[([^\]]+)\]:\s*(\S+)", re.M)
INLINE = re.compile(r'\[([^\[\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)')
REFERENCE = re.compile(r"\[([^\[\]]*)\](?:\[([^\]]*)\])?")


def prose_lines(text):
    fence = None
    for number, line in enumerate(text.splitlines(), 1):
        marker = FENCE.match(line)
        if fence:
            if marker and marker[1].startswith(fence) and not line[marker.end():].strip():
                fence = None
        elif marker:
            fence, start = marker[1], number
        else:
            yield line
    if fence:
        raise ValueError(f"unclosed code fence on line {start}")


def heading_ids(lines):
    ids = set()
    for line in lines:
        heading = re.match(r"^ {0,3}#{1,6}\s+(.+)", line)
        if not heading:
            continue
        title = INLINE.sub(r"\1", heading[1])
        title = REFERENCE.sub(r"\1", title).strip().lower()
        slug = re.sub(r"[^\w -]", "", title).replace(" ", "-")
        candidate, suffix = slug, 0
        while candidate in ids:
            suffix += 1
            candidate = f"{slug}-{suffix}"
        ids.add(candidate)
    return ids


def markdown(text):
    """Return the heading IDs and the destinations actually used by the page."""
    lines = list(prose_lines(text))
    body = "\n".join(lines)
    definitions = {key.casefold(): url for key, url in DEFINITION.findall(body)}
    body = DEFINITION.sub("", body)
    body = re.sub(r"`[^`\n]+`", "code", body)
    urls = {url for _, url in INLINE.findall(body)}
    for label, reference in REFERENCE.findall(INLINE.sub("", body)):
        key = (reference or label).casefold()
        if key not in definitions:
            raise ValueError(f"undefined link reference [{key}]")
        urls.add(definitions[key])
    return heading_ids(lines), urls, set(definitions.values())


def local_target(project, page, path):
    target = (page.parent / path).resolve() if path else page
    if (Path(path).is_absolute() or not target.is_relative_to(project)
            or PRIVATE.search("/" + target.relative_to(project).as_posix()) or not target.exists()):
        raise ValueError(f"unavailable or non-public target {path}")
    return target


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key {key}")
        result[key] = value
    return result


def check_unique(items, key, field):
    expected = int if field in ("type", "tag", "number", "id", "version", "value") else str
    seen = set()
    for item in items:
        value = item[field]
        if type(value) is not expected or value == "":
            raise ValueError(f"invalid {key}.{field} {value!r}")
        if value in seen:
            raise ValueError(f"duplicate {key}.{field} {value!r}")
        seen.add(value)


def rows(obj, key, *unique, allow_empty=False):
    items = obj[key]
    if not isinstance(items, list) or (not items and not allow_empty):
        raise ValueError(f"invalid {key} array")
    for field in unique:
        check_unique(items, key, field)
    return items


def extend_registries(data):
    registries = rows(data, "registries")
    ranges = defaultdict(list)
    for reg in registries:
        key = reg["protocol"], reg["peer"]
        lo, hi = reg["firstVersion"], reg["lastVersion"]
        if type(lo) is not int or type(hi) is not int or lo > hi:
            raise ValueError(f"invalid version range for {key}")
        if any(lo <= end and hi >= start for start, end in ranges[key]):
            raise ValueError(f"overlapping versions for {key}")
        ranges[key].append((lo, hi))
    return registries


def grid_classes(reg, messages):
    classes = [reg["class"]]
    fields = ("class", "onReceived", "read", "write")
    classes.extend(msg["poll"] for msg in messages if msg["poll"] is not None)
    classes.extend(msg["readBody"] for msg in messages if "readBody" in msg)
    if "rejected" in reg:
        # Rejected declarations can reuse an active ID.
        rejected = rows(reg, "rejected", "type", allow_empty=True)
        classes.extend(msg["class"] for msg in rejected)
    classes.extend(msg[field] for msg in messages for field in fields)
    return classes


def extend_classes(reg, messages):
    classes = [reg["protocolClass"], reg["factory"]]
    fields = ("class", "handler", "readExternal", "writeExternal")
    classes.extend(msg[field] for msg in messages for field in fields)
    return classes


def check_registries(data, grid, check_source):
    if not isinstance(data["sources"], dict) or not data["sources"]:
        raise ValueError("invalid sources map")
    for path in data["sources"].values():
        check_source(path)
    if grid:
        registries = rows(data, "services", "class", "service")
    else:
        registries = extend_registries(data)
    for reg in registries:
        messages = rows(reg, "messages", "type", "name")
        classes = grid_classes(reg, messages) if grid else extend_classes(reg, messages)
        for name in classes:
            if not isinstance(name, str) or name.split("$")[0] not in data["sources"]:
                raise ValueError(f"missing source for {name}")


def check_grpc(data, check_source):
    for protocol in rows(data, "protocols", "name"):
        check_source(protocol["source"])
    files = rows(data, "files", "source")
    for file in files:
        check_source(file["source"])
    for group, key in (("rpcs", "path"), ("messages", "name"), ("enums", "name")):
        # RPC paths and descriptor names are fully qualified across files.
        entries = [entry for file in files for entry in rows(file, group, allow_empty=True)]
        for entry in rows({group: entries}, group, key):
            if group == "messages":
                rows(entry, "fields", "tag", "name", allow_empty=True)
            elif group == "enums":
                rows(entry, "values", "number", "name")


def check_transport(data, check_source):
    bus = data["socketMessageBus"]
    rows(bus, "versions", "version")
    frames = rows(bus, "framingConstants", "name")
    # CONNECT_, MSG_ and SYNC_CMD_ have independent numeric namespaces.
    groups = defaultdict(list)
    for frame in frames:
        groups[frame["name"].split("_", 1)[0]].append(frame)
    for group in groups:
        rows(groups, group, "value")
    for item in rows(data, "packets", "id", "name") + rows(data, "trintConstants", "name") + frames:
        check_source(item["source"])


def catalog(project, page, text):
    data = json.loads(text, object_pairs_hook=unique_object)
    if type(data["schemaVersion"]) is not int or data["schemaVersion"] != 1:
        raise ValueError("unsupported schemaVersion")

    def check_source(path):
        if not path or not local_target(project, page, path).is_file():
            raise ValueError(f"invalid source {path}")

    if page.stem in ("grid-messages", "extend-messages"):
        check_registries(data, page.stem == "grid-messages", check_source)
    elif page.stem == "grpc-messages":
        check_grpc(data, check_source)
    elif page.stem == "transport-formats":
        check_transport(data, check_source)
    else:
        raise ValueError("unknown catalog")


def read_guide(guide, project):
    pages = {}
    catalogs = set()
    for page in sorted(guide.rglob("*")):
        if not page.is_file():
            continue
        if not page.resolve().is_relative_to(guide):
            raise ValueError(f"file outside guide: {page}")
        try:
            text = page.read_text(encoding="utf-8")
            if PRIVATE.search(text):
                raise ValueError("review private content")
            if page.suffix == ".md":
                pages[page] = markdown(text)
            elif page.relative_to(guide).as_posix() == "reference/behavior-index.json":
                # Check once both the Markdown evidence and all catalogs are available.
                continue
            elif page.suffix == ".json":
                catalog(project, page, text)
                catalogs.add(page.relative_to(guide).as_posix())
        except (ValueError, KeyError, TypeError, AttributeError) as exc:
            raise ValueError(f"{page.relative_to(guide)}: {exc}") from exc

    expected = {f"reference/{name}.json" for name in CATALOGS}
    if expected - catalogs:
        raise ValueError(f"missing catalogs: {sorted(expected - catalogs)}")
    return pages, catalogs


def link_target(project, pages, page, url):
    if PRIVATE.search(unquote(url)):
        raise ValueError(f"{page}: review private link")
    ref = urlsplit(url)
    if ref.scheme in ("https", "http", "mailto"):
        return None
    if ref.scheme or ref.netloc:
        raise ValueError(f"{page}: invalid scheme or host in {url}")
    try:
        target = local_target(project, page, unquote(ref.path))
    except ValueError as exc:
        raise ValueError(f"{page}: {exc}") from exc
    if ref.fragment and target in pages and unquote(ref.fragment) not in pages[target][0]:
        raise ValueError(f"{page}: missing anchor {url}")
    return target


def check_reachability(guide, pages):
    links = defaultdict(set)
    for page, (_, used, defined) in pages.items():
        for url in sorted(used | defined):
            target = link_target(guide.parents[1], pages, page, url)
            if target in pages and url in used:
                links[page].add(target)
    seen = set()
    pending = {guide / "README.md"}
    if not pending <= pages.keys():
        raise ValueError("missing guide README.md")
    while pending:
        page = pending.pop()
        seen.add(page)
        pending.update(links[page] - seen)
    unreachable = sorted(str(p.relative_to(guide)) for p in pages.keys() - seen)
    if unreachable:
        raise ValueError(f"unreachable from README.md: {unreachable}")


def verify(guide):
    pages, catalogs = read_guide(guide, guide.parents[1])
    check_reachability(guide, pages)
    if CATALOGS:
        try:
            behavior.check(guide / "reference")
        except (KeyError, TypeError, AttributeError) as exc:
            raise ValueError(f"invalid behavior index: {exc}") from exc
    return f"Checked {len(pages)} Markdown pages and {len(catalogs)} catalogs in {guide}"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guide", type=Path, nargs="?", default=GUIDE, help="path to docs/internals")
    try:
        print(verify(parser.parse_args().guide.resolve()))
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
