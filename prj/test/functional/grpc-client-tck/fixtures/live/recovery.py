#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#

"""Test the Java recovery fixture over a real POF v1 stream.

Run with the Python client's generated gRPC stubs on PYTHONPATH. Use the
same --classpath-file as run.py. This probe explicitly cancels, subscribes
and repairs. It makes no assumptions about a client's reconnect policy.
"""

import argparse
import asyncio
from contextlib import asynccontextmanager
import json
from pathlib import Path
import tempfile
import uuid

import grpc
from google.protobuf.any_pb2 import Any
from coherence import cache_service_messages_v1_pb2 as cache
from coherence.common_messages_v1_pb2 import BinaryKeyAndValue
from coherence.proxy_service_messages_v1_pb2 import InitRequest, ProxyRequest
from coherence.proxy_service_v1_pb2_grpc import ProxyServiceStub

import run

PACK = json.loads((Path(__file__).resolve().parents[1] / "pof/manifest.json").read_bytes())
FRAMES = {v["id"]: bytes.fromhex(v["framedHex"]) for v in PACK["vectors"]}
REMOVE, UPSERT = 20, 41
FILTERS = {REMOVE: FRAMES["map-event-remove-gt10"], UPSERT: FRAMES["map-event-upsert-gt10"]}


def check(condition, detail):
    if not condition:
        raise AssertionError(detail)


def pack(message):
    envelope = Any()
    envelope.Pack(message)
    return envelope


def unpack(cls, envelope):
    message = cls()
    check(envelope.Unpack(message), (cls, envelope))
    return message


# The writer uses single ASCII keys and small positive Integer values exclusively.
def key(letter):
    check(len(letter) == 1 and letter.isascii(), letter)
    return bytes.fromhex("154e01") + letter.encode()


def number(value):
    check(0 <= value < 64, value)
    return bytes([0x15, 0x41, value])


class Stream:
    def __init__(self, channel):
        self.rpc = ProxyServiceStub(channel).subChannel(timeout=90)
        self.ident = 1
        self.cache_id = 0
        self.state = "opening"

    async def read(self):
        try:
            response = await asyncio.wait_for(self.rpc.read(), 12)
        except asyncio.TimeoutError as error:
            raise TimeoutError(f"Timed out at {self.state}, last request {self.ident}") from error
        check(response != grpc.aio.EOF and not response.HasField("error"), (self.state, response))
        return response

    async def request(self, operation, message):
        self.state = cache.NamedCacheRequestType.Name(operation)
        self.ident += 1
        request = cache.NamedCacheRequest(type=operation, cacheId=self.cache_id, message=pack(message))
        await self.rpc.write(ProxyRequest(id=self.ident, message=pack(request)))
        rows = []
        while True:
            response = await self.read()
            check(response.id == self.ident, (self.state, response))
            if response.HasField("complete"):
                return rows
            rows.append(unpack(cache.NamedCacheResponse, response.message))

    async def open(self, name):
        init = InitRequest(
            protocol="CacheService", protocolVersion=1, supportedProtocolVersion=1, format="pof"
        )
        await self.rpc.write(ProxyRequest(id=self.ident, init=init))
        check((await self.read()).init.protocolVersion == 1, "Expected v1")
        rows = await self.request(cache.EnsureCache, cache.EnsureCacheRequest(cache=name))
        check(len(rows) == 1 and rows[0].cacheId, rows)
        self.cache_id = rows[0].cacheId
        await self.subscribe(True)

    async def subscribe(self, enabled):
        for mask in (REMOVE, UPSERT):
            request = cache.MapListenerRequest(
                subscribe=enabled,
                lite=mask == REMOVE,
                filterId=mask,
                keyOrFilter=cache.KeyOrFilter(filter=FILTERS[mask]),
            )
            await self.request(cache.MapListener, request)

    async def event(self, letter, mask, value=None):
        self.state = f"event key={letter}, filter={mask}, value={value}"
        response = unpack(cache.NamedCacheResponse, (await self.read()).message)
        check(response.cacheId == self.cache_id and response.type == cache.MapEvent, response)
        event = unpack(cache.MapEventMessage, response.message)
        check(event.key == key(letter) and list(event.filterIds) == [mask], (self.state, event))
        if mask == UPSERT:
            check(event.newValue == number(value), (self.state, event))

    async def snapshot(self):
        request = cache.QueryRequest(filter=FRAMES["greater-identity-ten"])
        rows = await self.request(cache.QueryEntries, request)
        values = [unpack(BinaryKeyAndValue, row.message) for row in rows]
        result = {item.key: item.value for item in values}
        check(len(result) == len(rows), "Repeated key in snapshot")
        return result


async def exercise(members):
    storage, _, port = members
    name = "pof-recovery-" + uuid.uuid4().hex

    def java(command):
        return storage.request(f"recovery {name} {command}", "RECOVERY")

    @asynccontextmanager
    async def connection():
        async with grpc.aio.insecure_channel(f"{run.HOST}:{port}") as channel:
            stream = Stream(channel)
            try:
                await stream.open(name)
                yield stream
            finally:
                stream.rpc.cancel()

    async with connection() as stream:
        for case in PACK["view"]["events"]:
            before, after = case["old"], case["new"]
            if before is not None:
                java(f"put k {before}")
                if before > 10:
                    await stream.event("k", UPSERT, before)
            java("remove k" if after is None else f"put k {after}")
            if case["action"] != "ignore":
                await stream.event("k", PACK["view"]["masks"][case["action"]], after)
            # A same-key marker bounds the negative assertion without a sleep.
            java("put k 31")
            await stream.event("k", UPSERT, 31)
            java("remove k")
            await stream.event("k", REMOVE)

        java("put a 12")
        await stream.event("a", UPSERT, 12)
        initial = await stream.snapshot()
        check(initial == {key("a"): number(12)}, initial)
        java("put a 17")
        await stream.event("a", UPSERT, 17)
        check(initial != await stream.snapshot(), "Stale snapshot was not detected")

    # Miss both an addition and a removal while the gRPC stream is cancelled.
    java("put b 24")
    java("put a 8")
    for cycle in range(3):
        async with connection() as stream:
            repaired = await stream.snapshot()
            check(repaired == {key("b"): number(24)} and java("query 10") == "{b=24}", (cycle, repaired))
            java("put b 33")
            await stream.event("b", UPSERT, 33)
            check(await stream.snapshot() == {key("b"): number(33)}, "Missed write during repair")
            await stream.subscribe(False)
            java("put b 24")
            check(await stream.snapshot() == repaired, "Unexpected result after unsubscribe")

    java("truncate")
    check(java("size") == "0", "Truncate failed")
    java("put a 16")
    java("destroy")
    async with connection() as stream:
        check(await stream.snapshot() == {}, "Old values survived cache recreation")
        java("put a 22")
        await stream.event("a", UPSERT, 22)
        check(
            java("query 10") == "{a=22}" and await stream.snapshot() == {key("a"): number(22)},
            "Recreated cache diverged from the independent Java query",
        )
    print(
        "Verified eight transitions, stale snapshot, interrupted stream, three repairs and cache recreation"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath-file", type=Path, required=True)
    args = parser.parse_args()
    src = run.MAIN / "java/grpc/client/interop/recovery"
    extra = [
        src / f"{name}.java" for name in ("InteropBarriers", "InteropReferenceCache", "RecoveryCommands")
    ]
    with tempfile.TemporaryDirectory() as temp:
        cp = run.compile_fixture(args.classpath_file.read_text().strip(), temp, extra)
        with run.cluster(cp, "grpc.client.interop.recovery.RecoveryCommands") as members:
            asyncio.run(exercise(members))


if __name__ == "__main__":
    main()
