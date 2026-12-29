#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Run isolated, serial S4 CRUD and Account codec supplement lanes."""
from __future__ import annotations

import hashlib
import time
from pathlib import Path
from typing import Any

import scenario as h

ACCOUNT_42 = {"typeId": 10002, "version": 2,
              "fields": {"owner": "Ada", "balance": "42", "currency": "EUR"}}
ACCOUNT_43 = {"typeId": 10002, "version": 2,
              "fields": {"owner": "Ada", "balance": "43", "currency": "EUR"}}
ACCOUNT_43_POF = "15929c0102004e0341646101422b024e0345555240"
def integer(fmt: str, value: int) -> Any:
    return value if fmt == "json" else {"root": "Integer", "value": value}


def same(actual: Any, expected: Any, where: str) -> None:
    if actual != expected:
        raise AssertionError(f"{where}: expected {expected!r}, got {actual!r}")


def previous(result: dict[str, Any], present: bool, value: Any = None, where: str = "previous") -> None:
    prior = result.get("previous")
    if not isinstance(prior, dict) or prior.get("present") is not present:
        raise AssertionError(f"{where}: previous presence mismatch: {result!r}")
    if present:
        same(prior.get("value"), value, where + ".value")


class Lane:
    def __init__(self, cfg: dict[str, Any], module: Any, name: str, budget_ms: int):
        self.cfg = cfg
        self.h = module
        self.name = name
        self.started = time.monotonic()
        self.deadline = self.started + budget_ms / 1000
        self.records: list[dict[str, Any]] = []
        self.checkpoint = None

    def record(self, item: dict[str, Any]) -> None:
        self.records.append(item)
        if self.checkpoint is not None:
            self.checkpoint()

    def remaining(self) -> int:
        left = int((self.deadline - time.monotonic()) * 1000)
        if left <= 0:
            raise TimeoutError(f"lane {self.name} whole-lane deadline expired")
        return min(self.cfg["limits"]["operationMs"], left)

    def call(self, session: Any, op: str, args: dict[str, Any], label: str) -> dict[str, Any]:
        start = time.monotonic()
        result = session.ok(op, args, self.remaining(), self.remaining())
        elapsed = (time.monotonic() - start) * 1000
        record = {"label": label, "session": session.name, "op": op,
                  "args": args, "result": result, "elapsedMs": round(elapsed, 3)}
        self.record(record)
        return result


def timed_fixture(member: Any, command: str, expect: str, lane: Lane, label: str) -> tuple[str, float]:
    start = time.monotonic()
    value = member.request(command, expect)
    elapsed = (time.monotonic() - start) * 1000
    lane.record({"label": label, "fixtureMember": member.role,
                 "command": command, "result": value,
                 "elapsedMs": round(elapsed, 3)})
    return value, elapsed


def fixture_counts(member: Any, lane: Lane, label: str) -> dict[str, int]:
    start = time.monotonic()
    value = member.counts()
    lane.record({"label": label, "fixtureMember": member.role,
                 "command": "counts", "result": value,
                 "elapsedMs": round((time.monotonic() - start) * 1000, 3)})
    return value


def observe_crud(lane: Lane, java: Any, clients: dict[str, Any], fmt: str) -> list[dict[str, Any]]:
    evidence = []
    j0, j1 = integer("pof", 41), integer("pof", 42)
    c0, j2 = integer(fmt, 51), integer("pof", 52)
    for name, client in clients.items():
        key_j = f"s4supp-{lane.name}-{name}-java"
        key_c = f"s4supp-{lane.name}-{name}-client"

        put_j0 = lane.call(java, "put", {"key": key_j, "value": j0, "preflightPresence": True}, name + ".java-put")
        previous(put_j0, False, where=name + ".java-put")
        get_client_j0 = lane.call(client, "get", {"key": key_j}, name + ".client-read-java-put")
        same((get_client_j0.get("present"), get_client_j0.get("value")), (True, integer(fmt, 41)), name + ".client-read-java-put")

        put_client_j1 = lane.call(client, "put", {"key": key_j, "value": integer(fmt, 42)}, name + ".client-update-java-key")
        previous(put_client_j1, True, integer(fmt, 41), name + ".client-update-java-key")
        get_java_j1 = lane.call(java, "get", {"key": key_j}, name + ".java-read-client-update")
        same((get_java_j1.get("present"), get_java_j1.get("value")), (True, j1), name + ".java-read-client-update")
        remove_java = lane.call(java, "remove", {"key": key_j}, name + ".java-remove")
        previous(remove_java, True, j1, name + ".java-remove")
        absent_client = lane.call(client, "get", {"key": key_j}, name + ".client-observes-java-remove")
        same(absent_client.get("present"), False, name + ".client-observes-java-remove")

        put_client = lane.call(client, "put", {"key": key_c, "value": c0, "preflightPresence": True}, name + ".client-put")
        previous(put_client, False, where=name + ".client-put")
        get_java_c0 = lane.call(java, "get", {"key": key_c}, name + ".java-read-client-put")
        same((get_java_c0.get("present"), get_java_c0.get("value")), (True, integer("pof", 51)), name + ".java-read-client-put")
        put_java_j2 = lane.call(java, "put", {"key": key_c, "value": j2}, name + ".java-update-client-key")
        previous(put_java_j2, True, integer("pof", 51), name + ".java-update-client-key")
        get_client_j2 = lane.call(client, "get", {"key": key_c}, name + ".client-read-java-update")
        same((get_client_j2.get("present"), get_client_j2.get("value")), (True, integer(fmt, 52)), name + ".client-read-java-update")
        remove_client = lane.call(client, "remove", {"key": key_c}, name + ".client-remove")
        previous(remove_client, True, integer(fmt, 52), name + ".client-remove")
        absent_java = lane.call(java, "get", {"key": key_c}, name + ".java-observes-client-remove")
        same(absent_java.get("present"), False, name + ".java-observes-client-remove")
        evidence.append({"client": name, "javaToClientKey": key_j,
                         "clientToJavaKey": key_c, "complete": True})
    return evidence


def account_intervals(lane: Lane, java: Any, clients: dict[str, Any], fmt: str,
                      storage: str, proxy: Any, storage_member: Any,
                      progress: Any = None) -> dict[str, Any]:
    if fmt != "pof":
        return {"status": "not-applicable-json", "reason": "JSON Account is not in frozen contract"}
    expected_wire = ACCOUNT_43_POF
    if storage == "java":
        reference, _ = timed_fixture(proxy, "reference", "REFERENCE", lane, "java-storage-account-reference")
        parts = reference.split()
        if len(parts) != 2:
            raise AssertionError(f"malformed Java Account reference frames: {reference!r}")
        expected_wire = parts[1].lower()

    rows = []
    for name, client in clients.items():
        key = f"s4supp-{lane.name}-{name}-account"
        seed = lane.call(java, "put", {"key": key, "value": ACCOUNT_42, "preflightPresence": True}, name + ".account-seed")
        previous(seed, False, where=name + ".account-seed")
        for member in (proxy, storage_member):
            timed_fixture(member, "reset", "OK", lane, name + ".counter-reset-" + member.role)
        mutation = lane.call(client, "put", {"key": key, "value": ACCOUNT_43}, name + ".account-overwrite")
        mutation_elapsed = lane.records[-1]["elapsedMs"]
        previous(mutation, True, ACCOUNT_42, name + ".account-overwrite")

        # Snapshot twice before any storage or Java observer read; any drift means
        # the measured mutation was not settled before this interval was sampled.
        first = {m.role: fixture_counts(m, lane, name + ".measured-counts-1-" + m.role)
                 for m in (proxy, storage_member)}
        second = {m.role: fixture_counts(m, lane, name + ".measured-counts-2-" + m.role)
                  for m in (proxy, storage_member)}
        same(first, second, name + ".stable-codec-snapshot")
        raw, _ = timed_fixture(storage_member, f"observe {lane.cache} {key}", "VALUE", lane, name + ".storage-frame")
        after_observe = {m.role: fixture_counts(m, lane, name + ".post-observe-counts-" + m.role)
                         for m in (proxy, storage_member)}
        same(first, after_observe, name + ".observer-did-not-touch-application-codec")
        java_read = lane.call(java, "get", {"key": key}, name + ".java-account-v2-read")
        same(java_read.get("value"), ACCOUNT_43, name + ".java-account-v2-read")
        wire = java_read.get("wireEvidence")
        if not isinstance(wire, dict) or wire.get("pofHex", "").lower() != ACCOUNT_43_POF:
            raise AssertionError(f"{name}: Java did not observe canonical Account POF bytes: {java_read!r}")
        if java_read.get("reencodedPofHex", "").lower() != ACCOUNT_43_POF:
            raise AssertionError(f"{name}: Java Account v2 re-encoding differs: {java_read!r}")
        if raw.lower() != expected_wire:
            raise AssertionError(f"{name}: storage frame mismatch: {raw!r} != {expected_wire!r}")

        totals = {hook: sum(first[member_name][hook] for member_name in first)
                  for hook in ("pofRead", "pofWrite", "javaRead", "javaWrite")}
        if storage == "pof":
            if any(value != 0 for count in first.values() for value in count.values()):
                raise AssertionError(f"matched POF Account write invoked application codec hooks: {first!r}")
        elif totals["pofRead"] == 0 or totals["javaWrite"] == 0:
            raise AssertionError(f"POF-to-Java conversion did not invoke both application hooks: {first!r}")
        rows.append({"client": name, "key": key, "mutationElapsedMs": mutation_elapsed,
                     "countsByMember": first, "aggregate": totals,
                     "storageFrameHex": raw.lower(), "javaV2": java_read})
        if progress is not None:
            progress({"storage": storage, "wire": "pof", "intervals": list(rows)})
    return {"storage": storage, "wire": "pof", "intervals": rows}


def reverse_evolution(lane: Lane, java: Any, clients: dict[str, Any]) -> dict[str, Any]:
    """Have Java edit client-written v2 data through its retained v1 reader."""
    key = f"s4supp-{lane.name}-java-v1-edit"
    writer = clients["go"]
    seed = lane.call(writer, "put", {"key": key, "value": ACCOUNT_42,
        "preflightPresence": True}, "reverse-evolution.client-seed-v2")
    previous(seed, False, where="reverse-evolution.client-seed-v2")
    edit = lane.call(java, "editAccountV1", {"key": key, "typeId": 10002,
        "readerVersion": 1, "patch": {"balance": "43"}},
        "reverse-evolution.java-retained-v1-edit")
    expected_edit = {"value": {"typeId": 10002, "version": 1,
        "fields": {"owner": "Ada", "balance": "43"}}, "dataVersion": 2}
    same(edit, expected_edit, "reverse-evolution.java-retained-v1-edit")
    reads = {}
    for name, client in clients.items():
        observed = lane.call(client, "get", {"key": key},
            "reverse-evolution." + name + "-reads-java-edit")
        same((observed.get("present"), observed.get("value")), (True, ACCOUNT_43),
            "reverse-evolution." + name + "-reads-java-edit")
        reads[name] = observed
    return {"key": key, "seed": seed, "javaV1Edit": edit, "clientV2Reads": reads}



def supplement_lane(config, host, port, run_id, protocol_mode, fmt, storage,
                    roles, role_protocols, output, progress=None, *, storage_member, proxy):
    evidence = {"kind": "java-client-supplement", "format": fmt, "storage": storage,
                "protocolMode": protocol_mode}
    lane = Lane(config, h, run_id, config["limits"]["laneMs"])
    lane.cache = f"{storage}-s4-{run_id}-supplement"
    sessions = []
    failed = False

    def save():
        evidence["operations"] = lane.records
        if progress:
            progress(evidence)
    lane.checkpoint = save
    try:
        clients = {}
        hellos = {}
        for name in ("python", "go", "javascript", "javaReference"):
            is_java = name == "javaReference"
            session = h.launch_spec(config, name, host, port, lane.cache,
                                    "pof" if is_java else fmt, "reader", output, "supplement")
            sessions.append(session)
            cfg = config["clients"][name]
            protocol = "v1" if protocol_mode == "mixed" and name != "javascript" else "v0"
            hello = session.hello(protocol, "pof" if is_java else fmt, "reader",
                                  lane.remaining(), cfg["helloName"], cfg["revision"])
            hellos[name] = hello
            if is_java:
                java = session
            else:
                clients[name] = session
        evidence["hellos"] = hellos
        evidence["crud"] = observe_crud(lane, java, clients, fmt)
        save()
        evidence["accountCodec"] = account_intervals(lane, java, clients, fmt, storage,
                                                      proxy, storage_member)
        if fmt == "pof":
            if hellos["javaReference"]["capabilities"].get("accountV1Edit") is not True:
                raise h.Failure("Java reference no longer supports retained v1 edits")
            evidence["javaV1Edit"] = reverse_evolution(lane, java, clients)
        save()
        return evidence
    except Exception:
        failed = True
        raise
    finally:
        errors = []
        for session in reversed(sessions):
            try:
                session.close(config["limits"]["cleanupMs"])
            except Exception as error:
                session.kill()
                session.dispose()
                errors.append({"session": session.name, "error": str(error)})
        evidence["cleanupFailures"] = errors
        evidence["sessionStderrTail"] = {s.name: bytes(s.stderr_tail).decode("utf-8", "replace") for s in sessions}
        save()
        if errors and not failed:
            raise h.Failure(f"supplement cleanup failed: {errors!r}")
