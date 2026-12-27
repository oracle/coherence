#!/usr/bin/env python3
#
# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Run independent black-box checks against a built Java S4 reference peer."""
from __future__ import annotations
import argparse, hashlib, importlib.util, json, os, selectors, socket, subprocess, sys, threading, time, uuid
import shutil, tempfile
from contextlib import ExitStack, nullcontext
from pathlib import Path
from typing import Any, Sequence

FIXTURE_REV = "1.1.0"
FIXTURE_SHA = "dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19"
CONTRACT_SHA = "f893d54696944c7536bb0e99b48b4847b1804cf7ddf047d3a747e9a7666b2176"
RUNNER_SHA = "c4f1fb25d60a422d05d36deee797e115a8d7e58bff49013862a7c1653df6a4b7"
PEER_CLASS_SHA: str | None = None
ACCOUNT_43_HEX = "15929c0102004e0341646101422b024e0345555240"
CLEANUP_MS = 15_000

class Failure(AssertionError): pass

class Session:
    def __init__(self, prefix: Sequence[str], host: str, port: int, cache: str,
                 fmt: str, role: str, name: str):
        self.name, self.fmt, self.role = name, fmt, role
        self.p = subprocess.Popen(list(prefix) + [host, str(port), cache, fmt, role],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            bufsize=0, close_fds=True)
        assert self.p.stdin and self.p.stdout and self.p.stderr
        self.sel = selectors.DefaultSelector()
        self.sel.register(self.p.stdout, selectors.EVENT_READ)
        self.buf = bytearray(); self.n = 0; self.closed = False
        self.stderr_tail = bytearray()
        self.stderr_thread = threading.Thread(target=self._drain_stderr, name=f"{name}-stderr", daemon=True)
        self.stderr_thread.start()

    def _drain_stderr(self) -> None:
        assert self.p.stderr
        while True:
            chunk = self.p.stderr.read(4096)
            if not chunk:
                return
            self.stderr_tail.extend(chunk)
            if len(self.stderr_tail) > 16_384:
                del self.stderr_tail[:-16_384]

    def line(self, timeout_s: float) -> bytes:
        end = time.monotonic() + timeout_s
        while True:
            i = self.buf.find(b"\n")
            if i >= 0:
                raw = bytes(self.buf[:i]); del self.buf[:i + 1]
                if not raw: raise Failure(f"{self.name}: blank stdout line")
                return raw
            remain = end - time.monotonic()
            if remain <= 0 or not self.sel.select(remain):
                raise TimeoutError(f"{self.name}: response timeout")
            chunk = os.read(self.p.stdout.fileno(), 65536)
            if not chunk: raise EOFError(f"{self.name}: stdout closed before response")
            self.buf.extend(chunk)

    def request(self, op: str, args: dict[str, Any], *, deadline_ms: int = 15_000,
                rid: str | None = None) -> dict[str, Any]:
        if self.closed: raise Failure(f"{self.name}: request after close")
        self.n += 1; rid = rid or f"{self.name}-{self.n}-{uuid.uuid4().hex[:8]}"
        obj: dict[str, Any] = {"id": rid, "op": op, "args": args}
        if deadline_ms != 15_000: obj["deadlineMs"] = deadline_ms
        self.p.stdin.write((json.dumps(obj, separators=(",", ":"), ensure_ascii=False) + "\n").encode())
        self.p.stdin.flush()
        raw = self.line((deadline_ms + CLEANUP_MS) / 1000 + 1)
        try: res = json.loads(raw.decode("utf-8"))
        except Exception as e: raise Failure(f"{self.name}: stdout is not JSON: {raw!r}") from e
        if not isinstance(res, dict) or res.get("id") != rid:
            raise Failure(f"{self.name}: response id/object mismatch: {res!r}")
        if not isinstance(res.get("ok"), bool) or not isinstance(res.get("ms"), int):
            raise Failure(f"{self.name}: response missing ok/ms: {res!r}")
        return res

    def hello(self, protocol: str = "v0") -> dict[str, Any]:
        r = self.request("hello", {"contractVersion": 1, "protocol": protocol})
        v = ok(r, f"{self.name} hello")
        if (v.get("contractVersion"), v.get("protocol"), v.get("format"), v.get("role")) != (1, protocol, self.fmt, self.role):
            raise Failure(f"{self.name}: hello negotiation mismatch: {v!r}")
        if v.get("fixture") != {"revision": FIXTURE_REV, "sha256": FIXTURE_SHA}:
            raise Failure(f"{self.name}: fixture pin mismatch: {v.get('fixture')!r}")
        client = v.get("client")
        if not isinstance(client, dict) or client.get("revision") != PEER_CLASS_SHA:
            raise Failure(f"{self.name}: loaded peer identity mismatch: {client!r}")
        runtime = client.get("runtime")
        if not isinstance(runtime, dict) or not runtime.get("java") or not runtime.get("coherence"):
            raise Failure(f"{self.name}: missing local Java/Coherence runtime identity: {client!r}")
        return v

    def quiet_stdout(self, ms: int = 50) -> None:
        if self.buf or self.sel.select(ms / 1000):
            raise Failure(f"{self.name}: unsolicited stdout or banner")

    def close(self) -> None:
        if self.closed: return
        try:
            ok(self.request("close", {}), f"{self.name} close")
            code = self.p.wait(timeout=CLEANUP_MS / 1000)
            if code != 0: raise Failure(f"{self.name}: close exit code {code}")
        except subprocess.TimeoutExpired as e:
            self.p.kill(); self.p.wait()
            raise Failure(f"{self.name}: close cleanup timed out") from e
        finally: self.dispose()

    def dispose(self) -> None:
        if self.closed: return
        self.closed = True
        self.sel.close()
        for f in (self.p.stdin, self.p.stdout, self.p.stderr):
            if f and not f.closed: f.close()
        self.stderr_thread.join(timeout=1)

    def kill(self) -> int:
        if self.p.poll() is None: self.p.kill()
        code = self.p.wait(); self.dispose(); return code


def ok(r: dict[str, Any], where: str) -> dict[str, Any]:
    if r.get("ok") is not True or not isinstance(r.get("result"), dict):
        raise Failure(f"{where}: expected success, got {r!r}")
    return r["result"]

def err(r: dict[str, Any], code: str, where: str) -> dict[str, Any]:
    e = r.get("error")
    if r.get("ok") is not False or not isinstance(e, dict) or e.get("code") != code:
        raise Failure(f"{where}: expected {code}, got {r!r}")
    return e

def tree_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    for child in sorted(item for item in path.rglob("*") if item.is_file()):
        relative = child.relative_to(path).as_posix().encode("utf-8")
        digest.update(len(relative).to_bytes(8, "big"))
        digest.update(relative)
        digest.update(bytes.fromhex(hashlib.sha256(child.read_bytes()).hexdigest()))
    return digest.hexdigest()


def verify_dependencies(classpath_file: Path, manifest: dict[str, Any]) -> None:
    text = classpath_file.read_text(encoding="utf-8").strip()
    if not text or "\n" in text or "\r" in text:
        raise Failure("classpath file must contain one nonempty line")
    entries = text.split(os.pathsep)
    expected = manifest.get("dependencies")
    if not isinstance(expected, list) or len(expected) != len(entries):
        raise Failure("manifest dependency list does not match classpath entry count")
    for index, entry in enumerate(entries):
        path = Path(entry).expanduser()
        if not path.is_absolute():
            path = classpath_file.parent / path
        path = path.resolve()
        if not path.exists():
            raise Failure(f"classpath entry does not exist: {path}")
        actual = tree_sha256(path) if path.is_dir() else hashlib.sha256(path.read_bytes()).hexdigest()
        wanted = expected[index]
        kind = "directory" if path.is_dir() else "file"
        if (wanted.get("index"), wanted.get("kind"), wanted.get("name"), wanted.get("sha256")) != (index, kind, path.name, actual):
            raise Failure(f"classpath dependency {index} does not match build manifest: {path.name}")


def fatal(prefix: Sequence[str], host: str, port: int, cache: str, raw: bytes, label: str) -> dict[str, Any]:
    p = subprocess.Popen(list(prefix) + [host, str(port), cache, "json", "reader"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0, close_fds=True)
    assert p.stdin
    began = time.monotonic()
    try: out, diagnostic = p.communicate(input=raw, timeout=16)
    except subprocess.TimeoutExpired:
        p.kill(); out, diagnostic = p.communicate()
        raise Failure(f"{label}: fatal line did not terminate process")
    elapsed = int((time.monotonic() - began) * 1000)
    code = p.returncode
    if code == 0: raise Failure(f"{label}: fatal line exited zero: stdout={out!r}")
    if label == "empty-id" and out:
        raise Failure(f"{label}: empty ID must be fatal with zero stdout, got {out!r}")
    return {"case": label, "exitCode": code, "elapsedMs": elapsed,
            "stdoutBytes": len(out), "stderrTail": diagnostic.decode("utf-8", "replace")[-400:]}

def strict_ids_and_version(prefix: Sequence[str], host: str, port: int, cache: str) -> dict[str, Any]:
    s = Session(prefix, host, port, cache, "json", "reader", "strict-id")
    try:
        response = s.request("hello", {"contractVersion": 2, "protocol": "v0"})
        if response.get("ok") is True or response.get("error", {}).get("code") not in ("INVALID_REQUEST", "UNSUPPORTED"):
            raise Failure(f"unsupported contractVersion 2 was not rejected: {response!r}")
        s.kill()
    except Exception:
        if not s.closed:
            if s.p.poll() is None: s.kill()
            else: s.dispose()
        raise
    d = Session(prefix, host, port, cache, "json", "reader", "duplicate-id")
    try:
        d.hello()
        first = d.request("get", {"key": "s4-duplicate-check"}, rid="same-id")
        if first.get("ok") is not True: raise Failure(f"first request with ID failed: {first!r}")
        d.p.stdin.write(b'{"id":"same-id","op":"get","args":{"key":"s4-duplicate-check"}}\n')
        d.p.stdin.flush()
        second = json.loads(d.line(5).decode("utf-8"))
        if second.get("id") != "same-id" or second.get("ok") is True or second.get("error", {}).get("code") != "INVALID_REQUEST":
            raise Failure(f"duplicate ID was not rejected: {second!r}")
        return {"badContractVersion": response, "duplicateId": second}
    finally:
        if not d.closed:
            if d.p.poll() is None: d.close()
            else: d.dispose()


def basic(prefix: Sequence[str], host: str, port: int, cache: str, evidence: dict[str, Any]) -> None:
    s = Session(prefix, host, port, cache, "json", "writer", "json-basic")
    try:
        hello = s.hello(); s.quiet_stdout(); caps = hello.get("capabilities", {})
        if caps.get("accountV1Edit") is not False:
            raise Failure(f"JSON accountV1Edit must be false: {caps!r}")
        evidence["jsonHello"] = hello
        err(s.request("notAnOperation", {}), "UNSUPPORTED", "unsupported command")
        err(s.request("put", {"key": 7, "value": 1}), "INVALID_REQUEST", "invalid key type")
        key = "s4-prev-" + uuid.uuid4().hex[:10]
        first = ok(s.request("put", {"key": key, "value": 12}), "absent put")
        if caps.get("previousPresence") == "atomic": expected = ({"present": False}, "atomic")
        elif caps.get("previousPresence") == "unavailable": expected = ({"present": None, "value": None}, "unavailable")
        else: raise Failure(f"unknown previousPresence capability {caps!r}")
        if (first.get("previous"), first.get("presenceSource")) != expected:
            raise Failure(f"absent no-preflight result mismatch: {first!r}")
        evidence["absentNoPreflight"] = first
        prev = ok(s.request("put", {"key": key, "value": 13, "preflightPresence": True}), "preflight put")
        if prev.get("presenceSource") != "preflight-serialized" or prev.get("previous") != {"present": True, "value": 12}:
            raise Failure(f"preflight previous value mismatch: {prev!r}")
        evidence["actualPrevious"] = prev
        removed = ok(s.request("remove", {"key": key, "preflightPresence": True}), "preflight remove")
        if removed.get("presenceSource") != "preflight-serialized" or removed.get("previous") != {"present": True, "value": 13}:
            raise Failure(f"remove did not return actual previous value: {removed!r}")
        evidence["actualRemovePrevious"] = removed
        nk = "s4-null-" + uuid.uuid4().hex[:10]
        ok(s.request("put", {"key": nk, "value": None}), "put null")
        nullv = ok(s.request("get", {"key": nk}), "get null")
        if nullv != {"present": True, "value": None}: raise Failure(f"present null lost: {nullv!r}")
        evidence["explicitNull"] = nullv
        pre = "s4-query-" + uuid.uuid4().hex[:10]
        ok(s.request("put", {"key": pre + "-a", "value": 11}), "query seed high")
        ok(s.request("put", {"key": pre + "-b", "value": 9}), "query seed low")
        result = ok(s.request("query", {"predicate": {"kind": "greaterThan", "threshold": 10}}), "query after errors")
        entries = result.get("entries")
        if not isinstance(entries, list): raise Failure(f"missing query entries: {result!r}")
        keys = [e.get("key") for e in entries]
        if keys != sorted(keys, key=lambda k: k.encode("utf-8")): raise Failure(f"query not UTF-8-key sorted: {keys!r}")
        if not any(e.get("key") == pre + "-a" and e.get("value") == 11 for e in entries): raise Failure("query omitted >10 seed")
        if any(e.get("key") == pre + "-b" for e in entries): raise Failure("query included <=10 seed")
        evidence["queryAfterErrors"] = result
        evidence["wholeOperationTimeout"] = whole_operation_timeout(prefix, cache)

    finally:
        if not s.closed: s.close()

def invalid_pof_values(prefix: Sequence[str], host: str, port: int, cache: str,
                      protocol: str) -> dict[str, Any]:
    s = Session(prefix, host, port, cache, "pof", "writer", f"pof-validation-{protocol}")
    try:
        hello = s.hello(protocol)
        cases = [
            ("integer-fraction", {"root": "Integer", "value": 1.5}),
            ("integer-out-of-range", {"root": "Integer", "value": 2147483648}),
            ("long-number-not-string", {"root": "Long", "value": 42}),
            ("boolean-string", {"root": "Boolean", "value": "true"}),
            ("string-number", {"root": "String", "value": 42}),
            ("account-type-fraction", {"typeId": 10002.5, "version": 2, "fields": {"owner": "Ada", "balance": "42", "currency": "EUR"}}),
            ("account-version-fraction", {"typeId": 10002, "version": 2.5, "fields": {"owner": "Ada", "balance": "42", "currency": "EUR"}}),
            ("account-wrong-fields", {"typeId": 10002, "version": 2, "fields": {"owner": "Ada", "balance": "42", "currency": "EUR", "unexpected": "x"}}),
            ("missing-put-value", None),
        ]
        results = []
        for label, value in cases:
            key = "s4-invalid-" + uuid.uuid4().hex[:10]
            args = {"key": key}
            if value is not None: args["value"] = value
            response = s.request("put", args)
            failure = err(response, "INVALID_REQUEST", label)
            if failure.get("phase") != "put": raise Failure(f"{label}: error phase is not current put operation: {failure!r}")
            found = ok(s.request("get", {"key": key}), f"post-{label} validity probe")
            if found != {"present": False}: raise Failure(f"{label}: invalid request mutated cache: {found!r}")
            results.append({"case": label, "error": failure, "followupGet": found})
        return {"hello": hello, "cases": results}
    finally:
        s.close()


def encoded_null_previous_v1(prefix: Sequence[str], host: str, port: int, cache: str) -> dict[str, Any]:
    s = Session(prefix, host, port, cache, "pof", "writer", "v1-java-null-previous")
    try:
        hello = s.hello("v1")
        caps = hello.get("capabilities", {})
        if caps.get("previousPresence") != "unavailable":
            raise Failure(f"v1 previousPresence should be unavailable: {caps!r}")
        key = "s4-null-previous-" + uuid.uuid4().hex[:10]
        ambiguous = {"previous": {"present": None, "value": None}, "presenceSource": "unavailable"}
        initial = ok(s.request("put", {"key": key, "value": {"root": "Integer", "value": 42}}), "v1 absent initial put")
        if initial != ambiguous: raise Failure(f"v1 Java-storage absent encoded-null previous misclassified: {initial!r}")
        found = ok(s.request("get", {"key": key}), "v1 get after absent put")
        if found.get("present") is not True or found.get("value") != {"root": "Integer", "value": 42}:
            raise Failure(f"v1 CRUD read mismatch: {found!r}")
        evidence = found.get("wireEvidence")
        if not isinstance(evidence, dict) or evidence.get("source") != "gRPC v1 Get response" or not isinstance(evidence.get("pofHex"), str):
            raise Failure(f"v1 scalar get lacks captured raw POF evidence: {found!r}")
        null_key = key + "-present-null"
        ok(s.request("put", {"key": null_key, "value": None}), "v1 put present null")
        null_read = ok(s.request("get", {"key": null_key}), "v1 get present null")
        null_wire = null_read.get("wireEvidence")
        if (null_read.get("present") is not True or null_read.get("value") is not None
                or not isinstance(null_wire, dict) or null_wire.get("pofHex", "").lower() != "1564"):
            raise Failure(f"v1 present-null raw Get bytes mismatch: {null_read!r}")
        query = ok(s.request("query", {"predicate": {"kind": "greaterThan", "threshold": {"root": "Integer", "value": 10}}}), "v1 query")
        if not any(item.get("key") == key and item.get("value") == {"root": "Integer", "value": 42} for item in query.get("entries", [])):
            raise Failure(f"v1 query omitted seeded value: {query!r}")
        to_null = ok(s.request("put", {"key": key, "value": None, "preflightPresence": True}), "v1 preflight set null")
        if to_null != {"previous": {"present": True, "value": {"root": "Integer", "value": 42}}, "presenceSource": "preflight-serialized"}:
            raise Failure(f"v1 preflight integer previous mismatch: {to_null!r}")
        from_null = ok(s.request("put", {"key": key, "value": {"root": "Integer", "value": 13}}), "v1 null previous put")
        if from_null != ambiguous: raise Failure(f"v1 present encoded-null put previous misclassified: {from_null!r}")
        to_null_again = ok(s.request("put", {"key": key, "value": None, "preflightPresence": True}), "v1 preflight set null again")
        if to_null_again != {"previous": {"present": True, "value": {"root": "Integer", "value": 13}}, "presenceSource": "preflight-serialized"}:
            raise Failure(f"v1 preflight second previous mismatch: {to_null_again!r}")
        removed_null = ok(s.request("remove", {"key": key}), "v1 null previous remove")
        if removed_null != ambiguous: raise Failure(f"v1 present encoded-null remove previous misclassified: {removed_null!r}")
        absent_preflight = ok(s.request("put", {"key": key, "value": None, "preflightPresence": True}), "v1 preflight absent put")
        if absent_preflight != {"previous": {"present": False}, "presenceSource": "preflight-serialized"}:
            raise Failure(f"v1 explicit preflight absent did not return boolean: {absent_preflight!r}")
        present_null_preflight = ok(s.request("remove", {"key": key, "preflightPresence": True}), "v1 preflight remove present null")
        if present_null_preflight != {"previous": {"present": True, "value": None}, "presenceSource": "preflight-serialized"}:
            raise Failure(f"v1 explicit preflight present-null did not return boolean: {present_null_preflight!r}")
        return {"hello": hello, "initialAbsentPrevious": initial, "scalarGetRawEvidence": evidence,
                "presentNullGetRawEvidence": null_read,
                "query": query, "presentNullPutPrevious": from_null, "presentNullRemovePrevious": removed_null,
                "preflightAbsent": absent_preflight, "preflightPresentNull": present_null_preflight}
    finally:
        s.close()


def whole_operation_timeout(prefix: Sequence[str], cache: str) -> dict[str, Any]:
    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    listener.bind(("127.0.0.1", 0)); listener.listen(8); listener.settimeout(0.2)
    port = listener.getsockname()[1]
    stop = threading.Event(); accepted: list[socket.socket] = []
    def blackhole() -> None:
        while not stop.is_set():
            try:
                conn, _ = listener.accept()
                accepted.append(conn)
                conn.settimeout(0.2)
            except socket.timeout:
                continue
            except OSError:
                return
    thread = threading.Thread(target=blackhole, name="s4-local-blackhole", daemon=True)
    thread.start()
    s = Session(prefix, "127.0.0.1", port, cache, "json", "writer", "deadline-blackhole")
    try:
        began = time.monotonic()
        timed = s.request("hello", {"contractVersion": 1, "protocol": "v0"}, deadline_ms=200)
        elapsed = int((time.monotonic() - began) * 1000)
        te = err(timed, "TIMEOUT", "whole-operation blackhole timeout")
        if te.get("phase") != "hello": raise Failure(f"timeout phase mismatch: {te!r}")
        try: code = s.p.wait(timeout=CLEANUP_MS / 1000)
        except subprocess.TimeoutExpired:
            s.p.kill(); s.p.wait(); raise Failure("timeout cleanup exceeded 15s")
        if code == 0 or elapsed > 200 + CLEANUP_MS + 1000:
            raise Failure(f"timeout exit/bound failed: {code}, {elapsed}ms")
        s.dispose()
        return {"response": timed, "exitCode": code, "elapsedMs": elapsed,
                "blackholePort": port, "scope": "local-only"}
    finally:
        if not s.closed:
            if s.p.poll() is None: s.kill()
            else: s.dispose()
        stop.set(); listener.close()
        for conn in accepted:
            try: conn.close()
            except OSError: pass
        thread.join(timeout=1)


def account(prefix: Sequence[str], host: str, port: int,
            cache: str, evidence: dict[str, Any]) -> None:
    w = Session(prefix, host, port, cache, "pof", "writer", "pof-writer")
    peer = None
    try:
        hello = w.hello()
        if hello.get("capabilities", {}).get("accountV1Edit") is not True: raise Failure("accountV1Edit not advertised")
        null_key = "s4-pof-null-" + uuid.uuid4().hex[:10]
        ok(w.request("put", {"key": null_key, "value": None}), "POF put null")
        pof_null = ok(w.request("get", {"key": null_key}), "POF get null")
        if pof_null.get("present") is not True or pof_null.get("value") is not None: raise Failure(f"POF explicit null lost: {pof_null!r}")
        null_wire = pof_null.get("wireEvidence")
        if not isinstance(null_wire, dict) or null_wire.get("pofHex", "").lower() != "1564":
            raise Failure(f"POF explicit null raw Get bytes mismatch: {pof_null!r}")
        evidence["pofExplicitNull"] = pof_null
        key = "s4-account-" + uuid.uuid4().hex[:10]
        value = {"typeId": 10002, "version": 2, "fields": {"owner": "Ada", "balance": "42", "currency": "EUR"}}
        seeded = ok(w.request("put", {"key": key, "value": value}), "seed Account v2")
        edited = ok(w.request("editAccountV1", {"key": key, "typeId": 10002, "readerVersion": 1, "patch": {"balance": "43"}}), "v1 edit")
        want = {"value": {"typeId": 10002, "version": 1, "fields": {"owner": "Ada", "balance": "43"}}, "dataVersion": 2}
        if edited != want: raise Failure(f"v1 edit mismatch: {edited!r}")
        evidence["accountEdit"] = {"seed": seeded, "edit": edited}
        peer = Session(prefix, host, port, cache, "pof", "reader", "java-v2-reader")
        ph = peer.hello()
        if ph.get("capabilities", {}).get("rawWireEvidence") is not True: raise Failure("Java peer lacks POF rawWireEvidence")
        read = ok(peer.request("get", {"key": key}), "independent Java v2 get")
        v2 = {"typeId": 10002, "version": 2, "fields": {"owner": "Ada", "balance": "43", "currency": "EUR"}}
        if read.get("present") is not True or read.get("value") != v2: raise Failure(f"Java v2 value mismatch: {read!r}")
        wire = read.get("wireEvidence")
        if not isinstance(wire, dict) or wire.get("pofHex", "").lower() != ACCOUNT_43_HEX or not wire.get("source"):
            raise Failure(f"Java v2 exact raw bytes/source mismatch: {wire!r}")
        if read.get("reencodedPofHex", "").lower() != wire["pofHex"].lower():
            raise Failure(f"Java v2 re-encoded bytes differ from raw Get bytes: {read!r}")
        evidence["accountJavaV2Read"] = {"hello": ph, "result": read}
    finally:
        if peer: peer.close()
        w.close()

def main() -> int:
    global PEER_CLASS_SHA
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--manifest", required=True, type=Path, help="build.py manifest.json for the peer artifact")
    ap.add_argument("--classpath-file", required=True, type=Path, help="exact classpath file recorded by the build manifest")
    ap.add_argument("--fixture-runner", type=Path, help="bounded LiveMemberFixture runner; defaults to sibling fixtures/live/run.py")
    ap.add_argument("--contract", type=Path, help="optional local contract.md to verify against the pinned digest")
    ap.add_argument("--java", type=Path, help="Java executable; defaults to java on PATH")
    ap.add_argument("--host")
    ap.add_argument("--port", type=int)
    ap.add_argument("--run-id", default=uuid.uuid4().hex[:12])
    ap.add_argument("--evidence", required=True, type=Path)
    args = ap.parse_args()
    ev: dict[str, Any] = {"contractVersion": 1, "fixture": {"revision": FIXTURE_REV, "sha256": FIXTURE_SHA}, "runId": args.run_id, "tests": {}}
    try:
        def sha(path: Path) -> str:
            return hashlib.sha256(path.read_bytes()).hexdigest()
        manifest_path = args.manifest.expanduser().resolve()
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        artifacts = manifest.get("artifacts", {})
        jar_names = [name for name in artifacts if name.endswith(".jar")]
        class_sha = manifest.get("classFiles", {}).get("grpc/client/interop/JavaS4Peer.class")
        if len(jar_names) != 1 or not isinstance(class_sha, str):
            raise Failure("build manifest must identify one peer JAR and JavaS4Peer class hash")
        jar_path = manifest_path.parent / jar_names[0]
        classpath_file = args.classpath_file.expanduser().resolve()
        jar_sha, cp_sha = sha(jar_path), sha(classpath_file)
        if jar_sha != artifacts[jar_names[0]]:
            raise Failure("peer JAR does not match build manifest")
        if cp_sha != manifest.get("classpathSha256"):
            raise Failure("classpath file does not match build manifest")
        verify_dependencies(classpath_file, manifest)
        raw_entries = classpath_file.read_text(encoding="utf-8").strip().split(os.pathsep)
        if any(not Path(entry).is_absolute() for entry in raw_entries):
            raise Failure("classpath entries must be absolute as required by build.py")
        PEER_CLASS_SHA = class_sha
        contract_path = args.contract.expanduser().resolve() if args.contract else None
        if contract_path and sha(contract_path) != CONTRACT_SHA:
            raise Failure("S4 contract content changed")
        fixture_runner = args.fixture_runner.expanduser().resolve() if args.fixture_runner else Path(__file__).resolve().parent.parent / "live" / "run.py"
        if sha(fixture_runner) != RUNNER_SHA:
            raise Failure("live fixture runner content changed")
        java = args.java.expanduser().resolve() if args.java else Path(shutil.which("java") or "java")
        cp = str(jar_path) + os.pathsep + classpath_file.read_text(encoding="utf-8").strip()
        prefix = [str(java), "-XX:ActiveProcessorCount=2", "-cp", cp, "grpc.client.interop.JavaS4Peer"]
        if java.is_absolute():
            os.environ["JAVA_HOME"] = str(java.parent.parent)
            os.environ["PATH"] = str(java.parent) + os.pathsep + os.environ.get("PATH", "")
        if (args.host is None) != (args.port is None):
            raise Failure("--host and --port must be supplied together")
        with ExitStack() as stack:
            if args.host is not None:
                host, port = args.host, args.port
                context = nullcontext((None, None, str(port)))
                fixture_source = "externally managed bounded fixture"
            else:
                spec = importlib.util.spec_from_file_location("grpc_live_fixture", fixture_runner)
                if spec is None or spec.loader is None: raise Failure(f"cannot load fixture runner {fixture_runner}")
                fixture = importlib.util.module_from_spec(spec); spec.loader.exec_module(fixture)
                classes = stack.enter_context(tempfile.TemporaryDirectory(prefix="grpc-s4-live-"))
                fixture_cp = fixture.compile_fixture(cp, classes)
                context = fixture.cluster(fixture_cp)
                host, fixture_source = "127.0.0.1", str(fixture_runner)
            scores, evolution = f"java-s4-{args.run_id}-scores", f"pof-s4-{args.run_id}-evolution"
            ev.update({"client": {"name": "JavaS4Peer", "jarSha256": jar_sha,
                        "classResourceSha256": PEER_CLASS_SHA, "classpathSha256": cp_sha,
                        "manifestSha256": sha(manifest_path)},
                       "contract": {"sha256": CONTRACT_SHA,
                        **({"path": str(contract_path)} if contract_path else {})},
                       "fixtureSource": fixture_source, "fixtureRunnerSha256": RUNNER_SHA,
                       "cacheNames": {"scores": scores, "evolution": evolution},
                       "expectedAccountV2AfterEditHex": ACCOUNT_43_HEX})
            with context as (_storage, _proxy, port):
                port = int(port)
                ev["endpoint"] = {"host": host, "port": port, "scope": "bounded fixture context"}
                ev["tests"]["fatalJsonl"] = [
                    fatal(prefix, host, port, scores, b"{bad json\n", "malformed-json"),
                    fatal(prefix, host, port, scores, b'{"op":"hello","args":{"contractVersion":1,"protocol":"v0"}}\n', "missing-id"),
                    fatal(prefix, host, port, scores, b'{"id":17,"op":"hello","args":{"contractVersion":1,"protocol":"v0"}}\n', "non-string-id"),
                    fatal(prefix, host, port, scores, b'{"id":"","op":"hello","args":{"contractVersion":1,"protocol":"v0"}}\n', "empty-id"),
                    fatal(prefix, host, port, scores, b"\n", "blank-line"),
                ]
                ev["tests"]["strictIdsAndContractVersion"] = strict_ids_and_version(prefix, host, port, scores)
                basic(prefix, host, port, scores, ev["tests"])
                for protocol in ("v0", "v1"):
                    cache = f"pof-s4-{args.run_id}-validation-{protocol}"
                    ev["tests"][f"invalidPofValues-{protocol}"] = invalid_pof_values(prefix, host, port, cache, protocol)
                null_cache = f"java-s4-{args.run_id}-null-previous"
                ev["tests"]["v1JavaEncodedNullPrevious"] = encoded_null_previous_v1(prefix, host, port, null_cache)
                account(prefix, host, port, evolution, ev["tests"])
        ev["status"] = "passed"
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        args.evidence.write_text(json.dumps(ev, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(json.dumps({"status": "passed", "evidence": str(args.evidence)}, separators=(",", ":")))
        return 0
    except Exception as e:
        ev["status"] = "failed"; ev["failure"] = {"type": type(e).__name__, "message": str(e)}
        args.evidence.parent.mkdir(parents=True, exist_ok=True)
        args.evidence.write_text(json.dumps(ev, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(json.dumps(ev["failure"], separators=(",", ":")), file=sys.stderr)
        return 1

if __name__ == "__main__": raise SystemExit(main())
