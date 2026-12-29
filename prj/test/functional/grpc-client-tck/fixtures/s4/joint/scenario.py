#!/usr/bin/env python3
#
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Run one bounded joint S4 scenario; never retry an ambiguous mutation."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import re
import selectors
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from contextlib import ExitStack
from pathlib import Path
from typing import Any

CONTRACT_SHA = "f893d54696944c7536bb0e99b48b4847b1804cf7ddf047d3a747e9a7666b2176"
S1_SHA = "dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19"
S1_REVISION = "1.1.0"
ACCOUNT_43_HEX = "15929c0102004e0341646101422b024e0345555240"


class Failure(AssertionError):
    pass


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def canonical(value: Any) -> Any:
    if isinstance(value, list):
        return [canonical(item) for item in value]
    if isinstance(value, dict):
        return {key: canonical(item) for key, item in value.items()}
    return value


def json_oracle_value(value: Any) -> Any:
    """Normalize explicit POF integer wrappers only for JSON-vs-POF checks."""
    if isinstance(value, dict) and value.get("root") in ("Integer", "Long"):
        raw = value.get("value")
        return int(raw) if isinstance(raw, (int, str)) and str(raw).lstrip("-").isdigit() else value
    if isinstance(value, list):
        return [json_oracle_value(item) for item in value]
    if isinstance(value, dict):
        return {key: json_oracle_value(item) for key, item in value.items()}
    return value


class Session:
    def __init__(self, name: str, argv: list[str], env: dict[str, str], cwd: Path,
                 transcript: Path, startup_ms: int):
        self.name = name
        self.argv = argv
        self.closed = False
        self.sequence = 0
        self.started = time.monotonic()
        self.transcript_path = transcript
        self.transcript_path.parent.mkdir(parents=True, exist_ok=True)
        self.transcript = self.transcript_path.open("w", encoding="utf-8")
        self.process = subprocess.Popen(argv, cwd=str(cwd), env=env,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            bufsize=0, close_fds=True)
        assert self.process.stdin and self.process.stdout and self.process.stderr
        self.selector = selectors.DefaultSelector()
        self.selector.register(self.process.stdout, selectors.EVENT_READ)
        self.buffer = bytearray()
        self.stderr_tail = bytearray()
        self.stderr_thread = threading.Thread(target=self._drain_stderr,
            name=name + "-stderr", daemon=True)
        self.stderr_thread.start()
        if self.process.poll() is not None:
            raise Failure(f"{name}: exited during startup ({self.process.returncode})")
        self.startup_ms = startup_ms

    def _drain_stderr(self) -> None:
        stream = self.process.stderr
        assert stream
        while True:
            chunk = stream.read(4096)
            if not chunk:
                return
            self.stderr_tail.extend(chunk)
            if len(self.stderr_tail) > 32768:
                del self.stderr_tail[:-32768]

    def _readline(self, deadline: float) -> bytes:
        while True:
            idx = self.buffer.find(b"\n")
            if idx >= 0:
                raw = bytes(self.buffer[:idx])
                del self.buffer[:idx + 1]
                if not raw:
                    raise Failure(f"{self.name}: blank stdout line")
                return raw
            remaining = deadline - time.monotonic()
            if remaining <= 0 or not self.selector.select(remaining):
                raise TimeoutError(f"{self.name}: JSONL response deadline")
            stream = self.process.stdout
            assert stream
            chunk = os.read(stream.fileno(), 65536)
            if not chunk:
                raise EOFError(f"{self.name}: stdout closed before terminal response")
            self.buffer.extend(chunk)
            if len(self.buffer) > 16 * 1024 * 1024:
                raise Failure(f"{self.name}: JSONL response exceeds 16 MiB")

    def request(self, op: str, args: dict[str, Any], timeout_ms: int,
                deadline_ms: int | None = None) -> dict[str, Any]:
        if self.closed:
            raise Failure(f"{self.name}: request after close")
        self.sequence += 1
        rid = f"{self.name}-{self.sequence}-{uuid.uuid4().hex[:8]}"
        request: dict[str, Any] = {"id": rid, "op": op, "args": args}
        if deadline_ms is not None:
            request["deadlineMs"] = deadline_ms
        encoded = json.dumps(request, separators=(",", ":"), ensure_ascii=False).encode("utf-8") + b"\n"
        self.transcript.write("< " + encoded.decode("utf-8")); self.transcript.flush()
        stream = self.process.stdin
        assert stream
        stream.write(encoded); stream.flush()
        response_line = self._readline(time.monotonic() + timeout_ms / 1000)
        self.transcript.write("> " + response_line.decode("utf-8", "replace") + "\n"); self.transcript.flush()
        try:
            response = json.loads(response_line)
        except Exception as error:
            raise Failure(f"{self.name}: invalid JSONL response: {response_line!r}") from error
        if not isinstance(response, dict) or response.get("id") != rid or not isinstance(response.get("ok"), bool):
            raise Failure(f"{self.name}: malformed or mismatched response: {response!r}")
        return response

    def ok(self, op: str, args: dict[str, Any], timeout_ms: int, deadline_ms: int | None = None) -> dict[str, Any]:
        response = self.request(op, args, timeout_ms, deadline_ms)
        if response.get("ok") is not True:
            raise Failure(f"{self.name} {op} failed: {response.get('error')!r}")
        result = response.get("result")
        if not isinstance(result, dict):
            raise Failure(f"{self.name} {op} result is not an object: {response!r}")
        return result

    def expect_error(self, op: str, args: dict[str, Any], code: str, timeout_ms: int) -> dict[str, Any]:
        response = self.request(op, args, timeout_ms)
        error = response.get("error")
        if response.get("ok") is not False or not isinstance(error, dict) or error.get("code") != code:
            raise Failure(f"{self.name} {op}: expected {code}, got {response!r}")
        return error

    def hello(self, protocol: str, fmt: str, role: str, timeout_ms: int,
              expected_name: str | None = None, expected_revision: str | None = None) -> dict[str, Any]:
        result = self.ok("hello", {"contractVersion": 1, "protocol": protocol}, timeout_ms)
        if result.get("contractVersion") != 1 or result.get("protocol") != protocol:
            raise Failure(f"{self.name}: protocol/version mismatch in hello: {result!r}")
        if result.get("format") != fmt or result.get("role") != role:
            raise Failure(f"{self.name}: format/role mismatch in hello: {result!r}")
        client = result.get("client", {})
        if expected_name and client.get("name") != expected_name:
            raise Failure(f"{self.name}: hello client identity mismatch: {client!r}")
        if expected_revision and client.get("revision") != expected_revision:
            raise Failure(f"{self.name}: hello revision mismatch: {client!r}")
        fixture = result.get("fixture", {})
        if fixture.get("revision") != S1_REVISION or fixture.get("sha256") != S1_SHA:
            raise Failure(f"{self.name}: S1 fixture pin mismatch: {fixture!r}")
        return result

    def close(self, timeout_ms: int) -> None:
        if self.closed:
            return
        try:
            response = self.request("close", {}, timeout_ms)
            if response.get("ok") is not True:
                raise Failure(f"{self.name}: close failed: {response!r}")
            try:
                self.process.wait(timeout=timeout_ms / 1000)
            except subprocess.TimeoutExpired as error:
                self.kill()
                raise Failure(f"{self.name}: close deadline exceeded") from error
            if self.process.returncode != 0:
                raise Failure(f"{self.name}: exit after close was {self.process.returncode}")
        finally:
            self.dispose()

    def kill(self) -> None:
        if self.process.poll() is None:
            self.process.kill()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                pass

    def dispose(self) -> None:
        if self.closed:
            return
        self.closed = True
        self.selector.close()
        for stream in (self.process.stdin, self.process.stdout, self.process.stderr):
            if stream:
                try:
                    stream.close()
                except OSError:
                    pass
        self.transcript.close()


def clean_env(spec: dict[str, Any], common: dict[str, Any] | None = None) -> dict[str, str]:
    env = dict(os.environ)
    common = common or {}
    for name in common.get("unset", []):
        env.pop(name, None)
    for prefix in common.get("unsetPrefixes", []):
        for name in list(env):
            if name.startswith(prefix):
                env.pop(name, None)
    for pattern in common.get("unsetPatterns", []):
        compiled = re.compile(pattern)
        for name in list(env):
            if compiled.fullmatch(name):
                env.pop(name, None)
    for name in spec.get("envUnset", []):
        env.pop(name, None)
    for prefix in spec.get("envUnsetPrefixes", []):
        for name in list(env):
            if name.startswith(prefix):
                env.pop(name, None)
    for pattern in spec.get("envUnsetPatterns", []):
        compiled = re.compile(pattern)
        for name in list(env):
            if compiled.fullmatch(name):
                env.pop(name, None)
    env.update({str(k): str(v) for k, v in spec.get("envSet", {}).items()})
    return env


def launch_spec(config: dict[str, Any], name: str, host: str, port: int,
                cache: str, fmt: str, role: str, output: Path, label: str = "") -> Session:
    spec = config["clients"][name]
    values = {"host": host, "port": str(port), "cache": cache, "format": fmt, "role": role}
    if name == "javaReference":
        jar = Path(spec["peerJar"])
        if digest(jar) != spec["peerJarSha256"]:
            raise Failure("Java peer JAR digest mismatch")
        manifest_path = Path(spec["artifactManifest"])
        if digest(manifest_path) != spec["artifactManifestSha256"]:
            raise Failure("Java peer build manifest digest mismatch")
        peer_manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        if peer_manifest.get("artifacts", {}).get(jar.name) != spec["peerJarSha256"]:
            raise Failure("Java peer JAR does not match its build manifest")
        if peer_manifest.get("classFiles", {}).get("grpc/client/interop/JavaS4Peer.class") != spec["peerClassSha256"]:
            raise Failure("Java peer class does not match its build manifest")
        if peer_manifest.get("classpathSha256") != spec["artifactBuildClasspathSha256"]:
            raise Failure("Java peer build classpath digest mismatch")
        cp_file = Path(spec["classpathFile"])
        if digest(cp_file) != spec["classpathSha256"]:
            raise Failure("published snapshot runtime classpath digest mismatch")
        cp_manifest = Path(spec["classpathManifest"])
        if digest(cp_manifest) != spec["classpathManifestSha256"]:
            raise Failure("published snapshot artifact manifest digest mismatch")
        runtime_cp = cp_file.read_text(encoding="utf-8").strip()
        argv = [item.format(**values, peerJar=str(jar), runtimeClasspath=runtime_cp) for item in spec["argv"]]
        values["format"] = "pof"
        values["role"] = role
    else:
        argv = [item.format(**values) for item in spec["argv"]]
    cwd = Path(spec["cwd"]) if spec.get("cwd") else Path.cwd()
    suffix = "-" + label if label else ""
    session = Session(name + "-" + role + suffix, argv, clean_env(spec), cwd,
                      output / (name + "-" + role + suffix + ".jsonl"), config["limits"]["startupMs"])
    return session


def integer_for(fmt: str, value: int) -> Any:
    return value if fmt == "json" else {"root": "Integer", "value": value}


def expect_previous(result: dict[str, Any], present: bool | None, value: Any = None,
                    source: str = "preflight-serialized") -> None:
    prior = result.get("previous")
    if not isinstance(prior, dict) or prior.get("present") is not present:
        raise Failure(f"previous presence mismatch: {result!r}")
    if present is True and canonical(prior.get("value")) != canonical(value):
        raise Failure(f"previous value mismatch: {result!r}; expected {value!r}")
    if present is False and prior.get("value") is not None:
        raise Failure(f"absent previous has a non-null value: {result!r}")
    if result.get("presenceSource") != source:
        raise Failure(f"previous source mismatch: {result!r}")


def event_drain(subscriber: Session, sub_id: str, generation: int, cursor: int,
                wait_ms: int, timeout_ms: int) -> tuple[list[dict[str, Any]], int]:
    result = subscriber.ok("events", {"subscriptionId": sub_id, "generation": generation,
        "afterSequence": cursor, "waitMs": min(wait_ms, timeout_ms)}, timeout_ms)
    events = result.get("events")
    next_seq = result.get("nextSequence")
    if not isinstance(events, list) or not isinstance(next_seq, int):
        raise Failure(f"malformed events response: {result!r}")
    sequences = []
    for event in events:
        if not isinstance(event, dict) or event.get("subscriptionId") != sub_id or event.get("generation") != generation:
            raise Failure(f"event identity/generation mismatch: {event!r}")
        sequence = event.get("sequence")
        if not isinstance(sequence, int):
            raise Failure(f"event sequence missing: {event!r}")
        sequences.append(sequence)
    if events:
        if sequences != list(range(cursor + 1, cursor + 1 + len(sequences))) or next_seq != sequences[-1]:
            raise Failure(f"event sequence/cursor gap: cursor={cursor}, events={sequences!r}, next={next_seq}")
    elif next_seq != cursor:
        raise Failure(f"empty event drain advanced cursor: {cursor} -> {next_seq}")
    return events, next_seq


def event_value(fmt: str, present: bool, value: Any = None) -> dict[str, Any]:
    result: dict[str, Any] = {"present": present}
    if present:
        result["value"] = integer_for(fmt, value)
    return result


def wait_event(subscriber: Session, sub_id: str, generation: int, cursor: int,
               key: str, mask: int, event_type: str, old: dict[str, Any] | None,
               new: dict[str, Any] | None, timeout_ms: int) -> tuple[dict[str, Any], int]:
    end = time.monotonic() + timeout_ms / 1000
    while True:
        remaining = int((end - time.monotonic()) * 1000)
        if remaining <= 0:
            raise Failure(f"timed out waiting for S3 key={key} mask={mask}")
        events, cursor = event_drain(subscriber, sub_id, generation, cursor,
                                     min(1000, remaining), max(1, remaining))
        if events:
            matches = [event for event in events if event.get("key") == key and event.get("mask") == mask]
            if len(events) != 1 or len(matches) != 1:
                raise Failure(f"unexpected S3 event while waiting for key={key} mask={mask}: {events!r}")
            event = matches[0]
            if event.get("filterId") != mask or event.get("type") != event_type:
                raise Failure(f"event identity/type mismatch; expected {event_type}: {event!r}")
            lite = mask == 20
            if event.get("lite") is not lite:
                raise Failure(f"S3 lite/full marker mismatch: {event!r}")
            if lite:
                if "old" in event or "new" in event:
                    raise Failure(f"lite event invented old/new values: {event!r}")
            elif event.get("old") != old or event.get("new") != new:
                raise Failure(f"full event old/new mismatch; expected {old!r} -> {new!r}: {event!r}")
            return event, cursor


def no_event_wait(subscriber: Session, sub_id: str, generation: int,
                  cursor: int, wait_ms: int, timeout_ms: int) -> int:
    safe_wait_ms = min(wait_ms, max(1, timeout_ms - min(100, max(1, timeout_ms // 10))))
    events, next_seq = event_drain(subscriber, sub_id, generation, cursor, safe_wait_ms, timeout_ms)
    if events:
        raise Failure(f"unexpected event during nonmatching S3 transition: {events!r}")
    return next_seq


def entry_map(entries: Any) -> dict[str, Any]:
    if not isinstance(entries, list):
        raise Failure(f"entries must be an array: {entries!r}")
    result: dict[str, Any] = {}
    keys: list[str] = []
    for entry in entries:
        if not isinstance(entry, dict) or not isinstance(entry.get("key"), str):
            raise Failure(f"invalid entry: {entry!r}")
        key = entry["key"]
        if key in result:
            raise Failure(f"duplicate entry key: {key!r}")
        result[key] = canonical(entry.get("value"))
        keys.append(key)
    if keys != sorted(keys, key=lambda item: item.encode("utf-8")):
        raise Failure(f"entries are not sorted by UTF-8 key bytes: {keys!r}")
    return result


def compare_snapshot(snapshot: dict[str, Any], java_query: dict[str, Any], label: str, fmt: str) -> dict[str, Any]:
    if snapshot.get("state") != "ready":
        raise Failure(f"{label}: snapshot not ready: {snapshot!r}")
    left = entry_map(snapshot.get("entries"))
    right = entry_map(java_query.get("entries"))
    if left != right:
        if fmt == "json":
            left = json_oracle_value(left)
            right = json_oracle_value(right)
        if left != right:
            raise Failure(f"{label}: maintained view differs from independent Java query: {left!r} != {right!r}")
    return {"view": left, "javaQuery": right}


def converged_snapshot(subscriber: Session, java: Session, sub_id: str,
                      predicate: dict[str, Any], fmt: str, label: str,
                      timeout_ms: int, operation_timeout: Any) -> tuple[dict[str, Any], dict[str, Any]]:
    java_query = java.ok("query", {"predicate": predicate}, operation_timeout())
    deadline = time.monotonic() + timeout_ms / 1000
    observations: list[dict[str, Any]] = []
    last_error: str | None = None
    while True:
        snapshot = subscriber.ok("snapshot", {"subscriptionId": sub_id}, operation_timeout())
        observations.append(snapshot)
        try:
            agreement = compare_snapshot(snapshot, java_query, label, fmt)
            agreement["observedSnapshots"] = observations
            agreement["javaQuery"] = java_query
            return snapshot, agreement
        except Failure as error:
            last_error = str(error)
            if time.monotonic() >= deadline:
                raise Failure(f"{label}: maintained view did not converge within {timeout_ms} ms; "
                    f"last mismatch: {last_error}; snapshots={observations!r}") from error
            time.sleep(min(0.1, max(0.0, deadline - time.monotonic())))


def lane(config: dict[str, Any], host: str, port: int, run_id: str,
         protocol_mode: str, fmt: str, storage: str, roles: dict[str, str],
         role_protocols: dict[str, str], output: Path,
         progress: Any = None) -> dict[str, Any]:
    limits = config["limits"]
    op_ms = limits["operationMs"]
    cache_prefix = "pof" if storage == "pof" else "java"
    scores = f"{cache_prefix}-s4-{run_id}-scores"
    evolution = f"{cache_prefix}-s4-{run_id}-evolution"
    sessions: list[Session] = []
    ev: dict[str, Any] = {"protocolMode": protocol_mode, "roleProtocols": role_protocols,
        "format": fmt, "storage": storage, "roles": roles,
        "caches": {"scores": scores, "evolution": evolution}, "phases": {},
        "codecCounters": "measured separately by the isolated Account supplement"}
    lane_start = time.monotonic()
    lane_deadline = lane_start + limits["laneMs"] / 1000
    if progress:
        progress(ev)
    def remaining() -> int:
        value = int((lane_deadline - time.monotonic()) * 1000)
        if value <= 0:
            raise TimeoutError("whole-lane deadline expired")
        return min(op_ms, value)
    primary_failure: dict[str, str] | None = None
    try:
        writer = launch_spec(config, roles["writer"], host, port, scores, fmt, "writer", output); sessions.append(writer)
        reader = launch_spec(config, roles["reader"], host, port, scores, fmt, "reader", output); sessions.append(reader)
        subscriber = launch_spec(config, roles["subscriber"], host, port, scores, fmt, "subscriber", output); sessions.append(subscriber)
        java = launch_spec(config, "javaReference", host, port, scores, "pof", "reader", output); sessions.append(java)
        hellos = {
            "writer": writer.hello(role_protocols["writer"], fmt, "writer", remaining(), config["clients"][roles["writer"]]["helloName"], config["clients"][roles["writer"]]["revision"]),
            "reader": reader.hello(role_protocols["reader"], fmt, "reader", remaining(), config["clients"][roles["reader"]]["helloName"], config["clients"][roles["reader"]]["revision"]),
            "subscriber": subscriber.hello(role_protocols["subscriber"], fmt, "subscriber", remaining(), config["clients"][roles["subscriber"]]["helloName"], config["clients"][roles["subscriber"]]["revision"]),
            "javaReference": java.hello("v1" if protocol_mode == "mixed" else "v0", "pof", "reader", remaining(), config["clients"]["javaReference"]["helloName"], config["clients"]["javaReference"]["revision"]),
        }
        for label, hello in hellos.items():
            negotiated = "v1" if label == "javaReference" and protocol_mode == "mixed" else ("v0" if label == "javaReference" else role_protocols[label])
            capabilities = hello.get("capabilities")
            if not isinstance(capabilities, dict) or negotiated not in capabilities.get("protocols", []):
                raise Failure(f"{label} did not advertise negotiated protocol {negotiated}: {hello!r}")
        ev["hellos"] = hellos

        # Ambiguous previous-value protocols get an explicit serialized preflight
        # only while this lane has a single writer and no overlapping mutations.
        presence_key = "presence-" + run_id
        first = writer.ok("put", {"key": presence_key, "value": integer_for(fmt, 42), "preflightPresence": True}, remaining())
        expect_previous(first, False)
        ambiguous_key = "presence-ambiguous-" + run_id
        default_absent = writer.ok("put", {"key": ambiguous_key, "value": integer_for(fmt, 7)}, remaining())
        previous_mode = hellos["writer"].get("capabilities", {}).get("previousPresence")
        if previous_mode == "unavailable":
            expect_previous(default_absent, None, source="unavailable")
        elif previous_mode == "atomic":
            expect_previous(default_absent, False, source="atomic")
        else:
            raise Failure(f"unknown previousPresence capability: {previous_mode!r}")
        found = reader.ok("get", {"key": presence_key}, remaining())
        if found.get("present") is not True or canonical(found.get("value")) != canonical(integer_for(fmt, 42)):
            raise Failure(f"cross-client settled read mismatch: {found!r}")
        null_key = "presence-null-" + run_id
        null_put = writer.ok("put", {"key": null_key, "value": None, "preflightPresence": True}, remaining())
        expect_previous(null_put, False)
        null_read = reader.ok("get", {"key": null_key}, remaining())
        if null_read.get("present") is not True or null_read.get("value") is not None:
            raise Failure(f"explicit present null lost: {null_read!r}")
        null_remove = writer.ok("remove", {"key": null_key, "preflightPresence": True}, remaining())
        expect_previous(null_remove, True, None)
        if reader.ok("get", {"key": null_key}, remaining()).get("present") is not False:
            raise Failure("removed explicit null remained present")
        ambiguous_null_key = "presence-ambiguous-null-" + run_id
        absent_null = writer.ok("put", {"key": ambiguous_null_key, "value": None}, remaining())
        if previous_mode == "unavailable":
            expect_previous(absent_null, None, source="unavailable")
        else:
            expect_previous(absent_null, False, source="atomic")
        present_null = writer.ok("put", {"key": ambiguous_null_key, "value": None, "preflightPresence": True}, remaining())
        expect_previous(present_null, True, None)
        removed_null = writer.ok("remove", {"key": ambiguous_null_key}, remaining())
        if previous_mode == "unavailable":
            expect_previous(removed_null, None, source="unavailable")
        else:
            expect_previous(removed_null, True, None, source="atomic")
        ev["phases"]["quiescentPresence"] = {"putAbsent": first, "defaultAbsentPut": default_absent,
            "crossClientGet": found, "putNullAbsent": null_put, "nullGet": null_read,
            "removeNull": null_remove, "defaultAbsentNullPut": absent_null,
            "preflightPresentNullPut": present_null, "defaultNullRemove": removed_null}

        # S3 starts below the predicate, registers lite then full, and records
        # every logical transition with actual response bytes retained by Session.
        low = integer_for(fmt, 5)
        writer.ok("put", {"key": "a", "value": low}, remaining())
        sub_id = "s4-" + run_id
        sub_caps = hellos["subscriber"].get("capabilities", {})
        if sub_caps.get("view") is not True:
            raise Failure("subscriber does not advertise maintained views; view equality is unmeasured")
        filters = [
            {"id": 20, "predicate": {"kind": "greaterThan", "threshold": integer_for(fmt, 10)}, "mask": 20, "lite": True},
            {"id": 41, "predicate": {"kind": "greaterThan", "threshold": integer_for(fmt, 10)}, "mask": 41, "lite": False},
        ]
        registered = subscriber.ok("subscribe", {"subscriptionId": sub_id, "filters": filters, "view": True}, remaining())
        if (registered.get("acknowledged") is not True or registered.get("viewReady") is not True
                or registered.get("subscriptions") != [sub_id]):
            raise Failure(f"subscription ACK/view readiness missing: {registered!r}")
        generation = registered.get("generation")
        if not isinstance(generation, int):
            raise Failure(f"subscription generation missing: {registered!r}")
        cursor = 0
        changes = [
            ("low-to-low", "put", "a", 6, None, None, None, None),
            ("low-to-high", "put", "a", 11, 41, "update", 6, 11),
            ("high-to-high", "put", "a", 12, 41, "update", 11, 12),
            ("high-to-low", "put", "a", 8, 20, "update", 12, 8),
            ("low-to-low-again", "put", "a", 9, None, None, None, None),
            ("low-to-high-again", "put", "a", 15, 41, "update", 9, 15),
            ("high-to-remove", "remove", "a", None, 20, "delete", 15, None),
            ("absent-to-high", "put", "b", 20, 41, "insert", None, 20),
        ]
        transition_evidence = []
        for label, op, key, score, expected_mask, expected_type, old_score, new_score in changes:
            if op == "remove":
                writer.ok("remove", {"key": key}, remaining())
            else:
                writer.ok("put", {"key": key, "value": integer_for(fmt, score)}, remaining())
            if expected_mask is None:
                cursor = no_event_wait(subscriber, sub_id, generation, cursor,
                    limits["eventWaitMs"], remaining())
                transition_evidence.append({"label": label, "expectedEvent": False})
            else:
                old = event_value(fmt, old_score is not None, old_score)
                new_value = event_value(fmt, new_score is not None, new_score)
                event, cursor = wait_event(subscriber, sub_id, generation, cursor, key,
                    expected_mask, expected_type, old, new_value, remaining())
                transition_evidence.append({"label": label, "event": event})
        ev["phases"]["s3"] = {"subscribe": registered, "transitions": transition_evidence, "generation": generation}
        if progress:
            progress(ev)

        # Compare the detached view against the independent Java query, not
        # against another read through the subscriber's view.
        predicate = {"kind": "greaterThan", "threshold": integer_for(fmt, 10)}
        java_predicate = {"kind": "greaterThan", "threshold": {"root": "Integer", "value": 10}}
        snapshot, before = converged_snapshot(subscriber, java, sub_id, java_predicate,
            fmt, "pre-interrupt", limits["eventWaitMs"], remaining)
        ev["phases"]["preInterruptAgreement"] = before
        if progress:
            progress(ev)

        interrupted = subscriber.ok("interrupt", {"subscriptionId": sub_id}, remaining())
        if interrupted.get("state") != "interrupted" or interrupted.get("reconnectHeld") is not True:
            raise Failure(f"interrupt barrier not held: {interrupted!r}")
        held_error = subscriber.expect_error("snapshot", {"subscriptionId": sub_id}, "INTERRUPTED", remaining())
        # Mutations and a read go through separate processes while subscriber is held.
        writer.ok("put", {"key": "a", "value": integer_for(fmt, 30)}, remaining())
        writer.ok("put", {"key": "c", "value": integer_for(fmt, 13)}, remaining())
        held_read = reader.ok("get", {"key": "a"}, remaining())
        if held_read.get("present") is not True or canonical(held_read.get("value")) != canonical(integer_for(fmt, 30)):
            raise Failure(f"independent read during held interrupt mismatch: {held_read!r}")
        resumed = subscriber.ok("resume", {"subscriptionId": sub_id}, remaining())
        if (resumed.get("state") != "ready" or resumed.get("viewReady") is not True
                or resumed.get("subscriptions") != [sub_id] or resumed.get("generation") == generation):
            raise Failure(f"resume ACK/readiness/generation mismatch: {resumed!r}")
        repaired, after = converged_snapshot(subscriber, java, sub_id, java_predicate,
            fmt, "post-resume", limits["eventWaitMs"], remaining)
        old_generation_events, old_generation_cursor = event_drain(
            subscriber, sub_id, generation, cursor, limits["eventWaitMs"], remaining())
        resume_generation = resumed["generation"]
        resumed_events, resume_cursor = event_drain(subscriber, sub_id, resume_generation, 0, limits["eventWaitMs"], remaining())
        # Recovery must continue delivering predicate transitions after repair.
        writer.ok("put", {"key": "b", "value": integer_for(fmt, 8)}, remaining())
        b_exit, resume_cursor = wait_event(subscriber, sub_id, resume_generation, resume_cursor,
            "b", 20, "update", event_value(fmt, True, 20), event_value(fmt, True, 8), remaining())
        writer.ok("put", {"key": "marker", "value": integer_for(fmt, 13)}, remaining())
        c_insert, resume_cursor = wait_event(subscriber, sub_id, resume_generation, resume_cursor,
            "marker", 41, "insert", event_value(fmt, False), event_value(fmt, True, 13), remaining())
        writer.ok("remove", {"key": "marker"}, remaining())
        c_delete, resume_cursor = wait_event(subscriber, sub_id, resume_generation, resume_cursor,
            "marker", 20, "delete", event_value(fmt, True, 13), event_value(fmt, False), remaining())
        writer.ok("put", {"key": "marker", "value": integer_for(fmt, 14)}, remaining())
        c_reinsert, resume_cursor = wait_event(subscriber, sub_id, resume_generation, resume_cursor,
            "marker", 41, "insert", event_value(fmt, False), event_value(fmt, True, 14), remaining())
        post_markers, marker_agreement = converged_snapshot(subscriber, java, sub_id,
            java_predicate, fmt, "post-resume-markers", limits["eventWaitMs"], remaining)
        unsubscribed = subscriber.ok("unsubscribe", {"subscriptionId": sub_id}, remaining())
        if unsubscribed.get("acknowledged") is not True:
            raise Failure(f"unsubscribe removal ACK missing: {unsubscribed!r}")
        ev["phases"]["recovery"] = {"interrupt": interrupted, "heldSnapshotError": held_error,
            "readDuringHold": held_read, "resume": resumed, "resumedEvents": resumed_events,
            "resumedCursor": resume_cursor, "oldGenerationEvents": old_generation_events,
            "oldGenerationCursor": old_generation_cursor, "postResumeAgreement": after,
            "postResumeMarkers": {"predicateExit": b_exit, "insert": c_insert,
                "delete": c_delete, "reinsert": c_reinsert, "viewAgreement": marker_agreement},
            "unsubscribe": unsubscribed}
        if progress:
            progress(ev)

        # POF Account v2 / retained-v1 edit / separate v2 readers are independent
        # of the scalar S3 pass. JSON does not claim an Account edit.
        if fmt == "pof":
            account_writer = launch_spec(config, roles["writer"], host, port, evolution, fmt,
                "writer", output, "account")
            sessions.append(account_writer)
            account_reader = launch_spec(config, roles["reader"], host, port, evolution, fmt,
                "reader", output, "account")
            sessions.append(account_reader)
            account_java = launch_spec(config, "javaReference", host, port, evolution,
                "pof", "reader", output, "account")
            sessions.append(account_java)
            account_protocol = role_protocols["writer"]
            account_writer_hello = account_writer.hello(account_protocol, fmt, "writer", remaining(),
                config["clients"][roles["writer"]]["helloName"], config["clients"][roles["writer"]]["revision"])
            account_reader.hello(role_protocols["reader"], fmt, "reader", remaining(),
                config["clients"][roles["reader"]]["helloName"], config["clients"][roles["reader"]]["revision"])
            account_java.hello("v1" if protocol_mode == "mixed" else "v0", "pof", "reader", remaining(),
                config["clients"]["javaReference"]["helloName"], config["clients"]["javaReference"]["revision"])
            caps = account_writer_hello.get("capabilities", {})
            if caps.get("accountV1Edit") is not True:
                raise Failure("POF writer does not advertise retained Account v1 editing")
            account_key = "account-" + run_id
            if account_reader.ok("get", {"key": account_key}, remaining()).get("present") is not False:
                raise Failure("evolution cache was not initially absent")
            value = {"typeId": 10002, "version": 2, "fields": {"owner": "Ada", "balance": "42", "currency": "EUR"}}
            seed = account_writer.ok("put", {"key": account_key, "value": value, "preflightPresence": True}, remaining())
            expect_previous(seed, False)
            edit = account_writer.ok("editAccountV1", {"key": account_key, "typeId": 10002,
                "readerVersion": 1, "patch": {"balance": "43"}}, remaining())
            expected_edit = {"value": {"typeId": 10002, "version": 1,
                "fields": {"owner": "Ada", "balance": "43"}}, "dataVersion": 2}
            if edit != expected_edit:
                raise Failure(f"retained v1 Account edit mismatch: {edit!r}")
            client_v2 = account_reader.ok("get", {"key": account_key}, remaining())
            expected_v2 = {"typeId": 10002, "version": 2,
                "fields": {"owner": "Ada", "balance": "43", "currency": "EUR"}}
            if client_v2.get("present") is not True or client_v2.get("value") != expected_v2:
                raise Failure(f"cross-client Account v2 read lost fields: {client_v2!r}")
            java_v2 = account_java.ok("get", {"key": account_key}, remaining())
            wire = java_v2.get("wireEvidence")
            if java_v2.get("value") != expected_v2 or not isinstance(wire, dict):
                raise Failure(f"Java independent Account v2 read mismatch: {java_v2!r}")
            if wire.get("pofHex", "").lower() != ACCOUNT_43_HEX or java_v2.get("reencodedPofHex", "").lower() != ACCOUNT_43_HEX:
                raise Failure(f"Java Account raw/re-encoded bytes mismatch: {java_v2!r}")
            ev["phases"]["accountEvolution"] = {"cache": evolution,
                "writerHello": account_writer_hello, "seed": seed, "v1Edit": edit,
                "clientV2Read": client_v2, "javaV2Read": java_v2}
            if progress:
                progress(ev)
        else:
            if hellos["writer"].get("capabilities", {}).get("accountV1Edit") is not False:
                raise Failure("JSON writer must advertise accountV1Edit:false")
            ev["phases"]["accountEvolution"] = {"status": "not-applicable-json",
                "accountV1Edit": False}
        return ev
    except Exception as error:
        primary_failure = {"type": type(error).__name__, "message": str(error)}
        ev["primaryFailure"] = primary_failure
        if progress:
            progress(ev)
        raise
    finally:
        failures = []
        for session in reversed(sessions):
            if session.closed:
                continue
            try:
                session.close(limits["cleanupMs"])
            except Exception as error:
                session.kill()
                session.dispose()
                failures.append({"session": session.name, "error": str(error),
                    "stderr": bytes(session.stderr_tail).decode("utf-8", "replace")})
        ev["cleanupFailures"] = failures
        ev["elapsedMs"] = int((time.monotonic() - lane_start) * 1000)
        ev["sessionStderrTail"] = {session.name: bytes(session.stderr_tail).decode("utf-8", "replace") for session in sessions}
        if progress:
            progress(ev)
        if failures and primary_failure is None:
            raise Failure(f"owned-process cleanup failed: {failures!r}")


def validate_pins(config: dict[str, Any]) -> dict[str, Any]:
    contract = Path(config["contract"]["path"])
    runner = Path(config["fixture"]["runner"])
    cp = Path(config["fixture"]["classpathFile"])
    cp_manifest_path = Path(config["fixture"]["classpathManifest"])
    s1_manifest = Path(config["fixture"]["s1ManifestPath"])
    if digest(contract) != CONTRACT_SHA or config["contract"]["sha256"] != CONTRACT_SHA:
        raise Failure("S4 contract content pin mismatch")
    if digest(runner) != config["fixture"]["runnerSha256"]:
        raise Failure("fixture runner content pin mismatch")
    if digest(cp) != config["fixture"]["classpathSha256"]:
        raise Failure("fixture runtime classpath pin mismatch")
    if digest(cp_manifest_path) != config["fixture"]["classpathManifestSha256"]:
        raise Failure("published snapshot artifact manifest pin mismatch")
    if digest(s1_manifest) != config["fixture"]["s1Sha256"]:
        raise Failure("canonical S1 manifest digest mismatch")
    cp_value = cp.read_text(encoding="utf-8").strip()
    if not cp_value or "\n" in cp_value or "\r" in cp_value:
        raise Failure("runtime classpath must be one nonempty line")
    cp_entries = cp_value.split(os.pathsep)
    if any(not Path(entry).is_absolute() or not Path(entry).exists() for entry in cp_entries):
        raise Failure("runtime classpath has a missing or non-absolute entry")
    cp_manifest = json.loads(cp_manifest_path.read_text(encoding="utf-8"))
    if cp_manifest.get("classpath") != str(cp) or cp_manifest.get("classpathSha256") != digest(cp):
        raise Failure("published snapshot manifest does not identify the selected classpath")
    dependencies = cp_manifest.get("dependencies", [])
    if [item.get("path") for item in dependencies] != cp_entries:
        raise Failure("published snapshot dependency order differs from the selected classpath")
    for dependency in dependencies:
        dep_path = Path(dependency["path"])
        if not dep_path.is_file() or digest(dep_path) != dependency.get("sha256"):
            raise Failure(f"published snapshot dependency digest mismatch: {dep_path}")
    pins: dict[str, Any] = {"contractSha256": CONTRACT_SHA, "runnerSha256": digest(runner),
            "runtimeClasspathSha256": digest(cp), "runtimeClasspathManifestSha256": digest(cp_manifest_path),
            "s1ManifestSha256": digest(s1_manifest), "s1Revision": S1_REVISION,
            "s1Sha256": S1_SHA}
    clients = config["clients"]
    go = clients["go"]
    go_binary = Path(go["binary"])
    if digest(go_binary) != go["binarySha256"]:
        raise Failure("Go peer binary digest mismatch")
    revision_file = Path(go["revisionFile"])
    if revision_file.read_text(encoding="utf-8").split()[0] != go["revision"]:
        raise Failure("Go peer source revision mismatch")
    js = clients["javascript"]
    js_peer = Path(js["peerSource"])
    js_index = Path(js["indexSource"])
    compiled_list = Path(js["compiledListPath"])
    if digest(js_peer) != js["peerSha256"] or digest(js_index) != js["libIndexSha256"]:
        raise Failure("JavaScript peer source digest mismatch")
    if digest(compiled_list) != js["compiledListSha256"]:
        raise Failure("JavaScript compiled digest-list mismatch")
    js_root = Path(js["cwd"])
    for line in compiled_list.read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if len(parts) != 2 or not re.fullmatch(r"[0-9a-fA-F]{64}", parts[0]):
            raise Failure(f"invalid JavaScript compiled digest-list line: {line!r}")
        artifact = (js_root / parts[1]).resolve()
        if js_root.resolve() not in artifact.parents or not artifact.is_file() or digest(artifact) != parts[0].lower():
            raise Failure(f"JavaScript compiled artifact digest mismatch: {parts[1]}")
    py = clients["python"]
    py_cwd = Path(py["cwd"])
    completed = subprocess.run(["git", "-C", str(py_cwd), "rev-parse", "HEAD"],
        capture_output=True, text=True, timeout=10, check=True)
    if completed.stdout.strip() != py["revision"]:
        raise Failure("Python peer source revision mismatch")
    status = subprocess.run(["git", "-C", str(py_cwd), "status", "--porcelain=v1"],
        capture_output=True, text=True, timeout=10, check=True)
    if status.stdout.strip():
        raise Failure("Python approved checkout is modified")
    java = clients["javaReference"]
    java_manifest = Path(java["artifactManifest"])
    java_jar = Path(java["peerJar"])
    if digest(java_manifest) != java["artifactManifestSha256"] or digest(java_jar) != java["peerJarSha256"]:
        raise Failure("Java reference artifact digest mismatch")
    pins["clientArtifacts"] = {
        "pythonRevision": clients["python"]["revision"],
        "goRevision": go["revision"], "goBinarySha256": digest(go_binary),
        "javascriptRevision": js["revision"], "javascriptPeerSha256": digest(js_peer),
        "javascriptIndexSha256": digest(js_index), "javascriptCompiledListSha256": digest(compiled_list),
        "javaPeerJarSha256": digest(java_jar), "javaPeerManifestSha256": digest(java_manifest),
    }
    return pins


def select_roles(config: dict[str, Any], protocol_mode: str, rotation: int) -> tuple[dict[str, str], dict[str, str]]:
    rotations = config["rotations"][protocol_mode]
    if not 0 <= rotation < len(rotations):
        raise Failure(f"{protocol_mode} rotation must be 0..{len(rotations)-1}")
    writer, reader, subscriber = rotations[rotation]
    roles = {"writer": writer, "reader": reader, "subscriber": subscriber}
    if protocol_mode == "mixed":
        role_protocols = {role: config["clients"][name]["mixedProtocol"] for role, name in roles.items()}
    else:
        role_protocols = {role: "v0" for role in roles}
    return roles, role_protocols


def verify_class_origins(output: Path, fixture_classes: Path, config: dict[str, Any]) -> dict[str, Any]:
    logs = sorted(output.glob("classload-*.log"))
    if not logs:
        raise Failure("no per-PID JVM class-load logs were captured")
    lines = {path: path.read_text(encoding="utf-8", errors="replace").splitlines() for path in logs}
    cp = Path(config["fixture"]["classpathFile"]).read_text(encoding="utf-8").strip().split(os.pathsep)
    core = next((p for p in cp if Path(p).name.startswith("coherence-27.01-")), None)
    proxy = next((p for p in cp if Path(p).name.startswith("coherence-grpc-proxy-27.01-")), None)
    peer = str(Path(config["clients"]["javaReference"]["peerJar"]))
    if not core or not proxy:
        raise Failure("pinned runtime classpath lacks core/proxy artifacts")
    expected = {
        "grpc.client.interop.conversion.LiveMemberFixture": str(fixture_classes),
        "com.tangosol.net.CacheFactory": core,
        "com.oracle.coherence.grpc.proxy.NettyNamedCacheService": proxy,
        "grpc.client.interop.JavaS4Peer": peer,
    }
    found: dict[str, str] = {}
    for class_name, source_path in expected.items():
        source_uri = "file:" + str(Path(source_path).resolve())
        matching = [(path, line) for path, contents in lines.items() for line in contents
            if class_name in line and "source: file:" in line and source_uri in line]
        if not matching:
            raise Failure(f"expected class origin was not observed for {class_name}: {source_uri}")
        found[class_name] = str(matching[0][0]) + ":" + matching[0][1].strip()
        for path, contents in lines.items():
            loads = [line for line in contents if f"] {class_name} source:" in line]
            if any(source_uri not in line for line in loads):
                raise Failure(f"unexpected class origin for {class_name} in {path}")
    members = [path for path, contents in lines.items()
               if any("] grpc.client.interop.conversion.LiveMemberFixture source:" in line for line in contents)]
    if len(members) != 2:
        raise Failure(f"expected storage and proxy class logs, found {len(members)}")
    for path in members:
        if not any("] com.tangosol.net.CacheFactory source: file:" + core in line for line in lines[path]):
            raise Failure(f"missing exact core origin in {path}")
    return {"logs": [str(path) for path in logs], "origins": found}

def worker_main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--kind", choices=("main", "near", "supplement"), default="main")
    parser.add_argument("--rotation", type=int, default=0)
    parser.add_argument("--format", choices=("json", "pof"), required=True)
    parser.add_argument("--storage", choices=("java", "pof"), required=True)
    parser.add_argument("--protocol", choices=("v0", "mixed"), required=True)
    parser.add_argument("--evidence", required=True, type=Path)
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8"))
    run_id = uuid.uuid4().hex[:12]
    output = args.evidence.parent / (args.evidence.stem + "-transcripts")
    evidence: dict[str, Any] = {"status": "running", "runId": run_id,
        "kind": args.kind, "contractVersion": 1, "protocolMode": args.protocol, "format": args.format,
        "storage": args.storage, "rotation": args.rotation,
        "pins": {}, "lane": None, "transcriptDirectory": str(output)}
    def persist() -> None:
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        temporary = args.evidence.with_suffix(args.evidence.suffix + ".partial")
        temporary.write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        temporary.replace(args.evidence)
    persist()
    try:
        evidence["pins"] = validate_pins(config)
        evidence["phase"] = "pins-validated"
        persist()
        roles, role_protocols = select_roles(config, args.protocol, args.rotation)
        for role, client in roles.items():
            spec = config["clients"][client]
            negotiated = role_protocols[role]
            if negotiated not in spec.get("protocols", ["v0", "v1"]):
                raise Failure(f"{client} does not declare {negotiated} for {role}")
            if client == "javascript" and negotiated != "v0":
                raise Failure("JavaScript S4 peer is v0-only")
        output.mkdir(parents=True, exist_ok=True)
        runner = Path(config["fixture"]["runner"])
        spec = importlib.util.spec_from_file_location("s4_live_fixture", runner)
        if spec is None or spec.loader is None:
            raise Failure("cannot import canonical LiveMemberFixture runner")
        fixture = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(fixture)
        java_home = Path(config["fixture"]["javaHome"])
        java_bin = java_home / "bin"
        if not (java_bin / "java").is_file() or not (java_bin / "javac").is_file():
            raise Failure(f"fixture JDK is incomplete: {java_home}")
        os.environ["JAVA_HOME"] = str(java_home)
        os.environ["PATH"] = str(java_bin) + os.pathsep + os.environ.get("PATH", "")
        os.environ["JAVA_TOOL_OPTIONS"] = "-Xlog:class+load=info:file=" + str(output / "classload-%p.log") + ":time,level,tags"
        cp_value = Path(config["fixture"]["classpathFile"]).read_text(encoding="utf-8").strip()
        classes = output / "fixture-classes"
        classes.mkdir(parents=True, exist_ok=True)
        evidence["fixtureClasses"] = str(classes)
        persist()
        classpath = fixture.compile_fixture(cp_value, str(classes))
        with fixture.cluster(classpath) as (_storage, _proxy, port):
            host = "127.0.0.1"
            evidence["fixture"] = {"host": host, "port": int(port),
                "storageCountsBefore": _storage.counts(), "proxyCountsBefore": _proxy.counts()}
            evidence["phase"] = "fixture-ready"
            persist()
            run_lane = lane
            extra = {}
            if args.kind == "near":
                from near import near_lane
                run_lane = near_lane
            elif args.kind == "supplement":
                from supplement import supplement_lane
                run_lane = supplement_lane
                extra = {"storage_member": _storage, "proxy": _proxy}
            evidence["lane"] = run_lane(config, host, int(port), run_id,
                args.protocol, args.format, args.storage, roles, role_protocols, output,
                lambda partial: (evidence.__setitem__("lane", partial), persist()), **extra)
            evidence["fixture"]["storageCountsAfter"] = _storage.counts()
            evidence["fixture"]["proxyCountsAfter"] = _proxy.counts()
        evidence["classOrigins"] = verify_class_origins(output, classes, config)
        evidence["phase"] = "lane-complete"
        evidence["status"] = "passed"
        return_code = 0
    except Exception as error:
        evidence["status"] = "failed"
        evidence["failure"] = {"type": type(error).__name__, "message": str(error)}
        return_code = 1
    persist()
    print(json.dumps({"status": evidence["status"], "evidence": str(args.evidence)}, separators=(",", ":")))
    return return_code


def main() -> int:
    if os.environ.get("S4_INTERNAL_WORKER") == "1":
        return worker_main()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--kind", choices=("main", "near", "supplement"), default="main")
    parser.add_argument("--rotation", type=int, default=0)
    parser.add_argument("--format", choices=("json", "pof"), required=True)
    parser.add_argument("--storage", choices=("java", "pof"), required=True)
    parser.add_argument("--protocol", choices=("v0", "mixed"), required=True)
    parser.add_argument("--evidence", required=True, type=Path)
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8"))
    limits = config["limits"]
    watchdog_ms = (limits["laneMs"] + limits.get("fixtureStartupMs", 240000)
        + limits.get("fixtureShutdownMs", 40000) + limits["cleanupMs"] * 8)
    args.evidence.parent.mkdir(parents=True, exist_ok=True)
    stdout_path = args.evidence.with_suffix(args.evidence.suffix + ".worker.stdout.log")
    stderr_path = args.evidence.with_suffix(args.evidence.suffix + ".worker.stderr.log")
    command = [sys.executable, str(Path(__file__).resolve()), "--config", str(args.config.resolve()),
        "--kind", args.kind, "--rotation", str(args.rotation), "--format", args.format, "--storage", args.storage,
        "--protocol", args.protocol, "--evidence", str(args.evidence.resolve())]
    env = clean_env({}, config.get("environment"))
    env["S4_INTERNAL_WORKER"] = "1"
    started = time.monotonic()
    with stdout_path.open("wb") as stdout, stderr_path.open("wb") as stderr:
        process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr,
            env=env, start_new_session=True, close_fds=True)
        try:
            process.wait(timeout=watchdog_ms / 1000)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(process.pid, 15)
            except ProcessLookupError:
                pass
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                pass
            # The worker leader may exit on TERM while a fixture JVM ignores it.
            # Kill the owned process group independently of leader status.
            try:
                os.killpg(process.pid, 9)
            except ProcessLookupError:
                pass
            process.wait(timeout=5)
            try:
                evidence = json.loads(args.evidence.read_text(encoding="utf-8"))
            except Exception:
                evidence = {"status": "failed", "lane": None}
            evidence["status"] = "failed"
            evidence["failure"] = {"type": "WholeLaneWatchdog", "message": f"outer watchdog expired after {watchdog_ms} ms"}
            evidence["watchdogMs"] = watchdog_ms
            evidence["elapsedMs"] = int((time.monotonic() - started) * 1000)
            evidence["workerStdoutLog"] = str(stdout_path)
            evidence["workerStderrLog"] = str(stderr_path)
            args.evidence.write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
            print(json.dumps({"status": "failed", "evidence": str(args.evidence)}, separators=(",", ":")))
            return 1
    try:
        evidence = json.loads(args.evidence.read_text(encoding="utf-8"))
    except Exception as error:
        evidence = {"status": "failed", "failure": {"type": "MissingWorkerEvidence", "message": str(error)}}
    evidence["watchdogMs"] = watchdog_ms
    evidence["elapsedMs"] = int((time.monotonic() - started) * 1000)
    evidence["workerStdoutLog"] = str(stdout_path)
    evidence["workerStderrLog"] = str(stderr_path)
    args.evidence.write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(json.dumps({"status": evidence.get("status"), "evidence": str(args.evidence)}, separators=(",", ":")))
    return 0 if process.returncode == 0 and evidence.get("status") == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
