# Proposed gRPC client adapter contract v1

**Status:** implementation contract v1, aligned with Python, Go, and JavaScript; joint S4 execution and sign-off remain separate.

This is the process boundary for the joint runner. It leaves the shared Java
wire fixture unchanged and does not claim capability that an adapter does not
advertise.

## Shared fixture and existing tools

Keep the current S1/S3 pin for this draft: Java commit
[`a2163b9e3d960a980196788d77a8d71c0c643625`](https://github.com/oracle/coherence/commit/a2163b9e3d960a980196788d77a8d71c0c643625), manifest revision `1.1.0`,
SHA-256 `dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19`.
The manifest defines POF CompositeKey 10001, Account 10002 versions 1 and 2,
canonical wire vectors, and absent/null distinctions. Its v2 Account read and
edited through a v1 schema changes balance `"42"` to `"43"` while retaining
currency `"EUR"` and future data. S3 uses string keys, integer scores, a
greater-than-10 predicate, lite mask `0x14` for deletion/leaving the predicate,
and full mask `0x29` for insertion/entering/remaining within it.

There is no existing language-neutral persistent adapter protocol. The
`fixtures/live/run.py` driver contract is one-shot `HOST PORT CACHE OP`; it
starts its own temporary cluster. `fixtures/live/recovery.py` is a
Python-specific direct v1 POF recovery driver. Java `LiveMemberFixture` uses a
persistent text command loop for fixture control, not client adapters. Java
`InteropBarriers` has deterministic S3 points, but `RecoveryCommands` does not
expose them externally.

## Invocation and JSON Lines

Launch one persistent process per coordinator-assigned role:

```text
adapter HOST PORT CACHE FORMAT ROLE
```

`FORMAT` is `json` or `pof`; `ROLE` is `writer`, `reader`, or `subscriber`.
Role labels the current turn and does not restrict operations. Use CACHE exactly as supplied. The runner allocates a unique run ID and S2 names such as `pof-s4-<runId>-scores`, `pof-s4-<runId>-evolution`, or `java-s4-<runId>-scores`. The prefix selects storage format; FORMAT selects client serialization independently. The protocol is
selected in `hello`. Startup prints nothing. Standard output contains only
UTF-8 JSON Lines; diagnostics go to standard error.

Every input line is one request with a unique nonempty string `id`:

```json
{"id":"r1","op":"get","args":{"key":"a"},"deadlineMs":15000}
```

`args` is an object. `deadlineMs` is optional, defaults to 15000 ms, and is
bounded to `[1,120000]`. It covers the entire operation and uses a monotonic
clock. Startup/connection setup and `close` also have finite 15000 ms limits. Cleanup after a timeout is bounded by a separate 15000 ms limit; the runner fails that lane and does not retry an ambiguous mutation.
`events.waitMs` is clamped to the request deadline; expiration of the request
deadline is an error, while an ordinary empty poll is a successful result.
The runner sends one operation at a time and waits for its terminal response
before sending the next; adapters must not create an unbounded command queue.
A valid request with unsupported operations or invalid arguments returns an
error and leaves the process usable. Malformed JSON or a missing/invalid ID is
fatal: write diagnostics to stderr and exit nonzero. On command timeout, write
the error response, close owned resources, and exit nonzero. Blank lines are
fatal.

Each request has exactly one terminal response with the same `id`:

```json
{"id":"r1","ok":true,"result":{"present":false},"ms":2}
```

```json
{"id":"r2","ok":false,"error":{"code":"TIMEOUT","message":"event wait expired","phase":"events"},"ms":15000}
```

`ms` is elapsed whole milliseconds. Use stable error codes `INVALID_REQUEST`,
`UNSUPPORTED`, `TIMEOUT`, `RPC`, `INTERRUPTED`, `CURSOR_EXPIRED`, and `CLOSED`; include a concise
diagnostic `message` and operation `phase`. Do not write banners or log lines
to stdout.

## Handshake and capabilities

The first request is explicit. There is no unsolicited `ready` response:

```json
{"id":"h1","op":"hello","args":{"contractVersion":1,"protocol":"v0"}}
```

Its response reports the selected client build, fixture pin, process settings,
and capabilities:

```json
{"id":"h1","ok":true,"result":{"contractVersion":1,"protocol":"v0","format":"pof","role":"subscriber","client":{"name":"js","version":"…","revision":"…"},"fixture":{"revision":"1.1.0","sha256":"dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19"},"capabilities":{"protocols":["v0"],"formats":["json","pof"],"view":true,"nearCache":false,"events":true,"interrupt":true,"accountV1Edit":true,"rawWireEvidence":false,"ackUidAvailable":false,"previousPresence":"unavailable","barriers":[]}},"ms":4}
```

Reject an unsupported protocol with `UNSUPPORTED`. For example, JavaScript's
current live POF path advertises v0 only. `view`, `nearCache`, `events`,
`interrupt`, `accountV1Edit`, `rawWireEvidence`, and `ackUidAvailable` describe
measured support for this client build/configuration. `previousPresence` is
`atomic` or `unavailable` by default. Do not synthesize raw bytes or listener
acknowledgement UIDs. Omit `ackUid` when the protocol does
not expose one; the request ID and `acknowledged` result still correlate the
registration operation. The reported protocol must be the negotiated protocol, verified against the request. A test relay refusing v1 is permitted for Go v0 qualification; report `protocolSelection:"relay-v1-unimplemented"` in hello rather than claiming a public force-v0 option.

## Operations and data types

Keys are strings in the shared base cases (`"a"`, `"b"`, and `"k"`). JSON
scalars stay JSON-native. POF root types are explicit. A POF `Long` is a
base-10 string, never a JSON number:

| Value | Representation |
| --- | --- |
| JSON integer score | `12` |
| POF Integer score | `{"root":"Integer","value":12}` |
| POF String | `{"root":"String","value":"EUR"}` |
| POF Boolean | `{"root":"Boolean","value":true}` |
| POF Long balance | `{"root":"Long","value":"9007199254740993"}` |
| Present null in either format | `null` |
| POF Account v2 | `{"typeId":10002,"version":2,"fields":{"owner":"Ada","balance":"42","currency":"EUR"}}` |

The runner performs equality and null-presence reads after writes settle. `get.present` is boolean and comes from an uncached/sentinel-aware lookup, or a documented quiescent existence check where the public API collapses null and absence. Such a check does not claim an atomic read during competing writes. For
prior values from `put`/`remove`, `present` is `true`, `false`, or `null`
(`null` means the protocol cannot distinguish absent from present-null).
A present null is `present:true,value:null`; an ambiguous return is
`{present:null,value:null}` with source `unavailable`. In the latter form the
null is an ambiguity marker, not evidence of a present-null entry. Do not
interpret an empty transport payload as absence.

Required operations:

- `put {key,value,preflightPresence?}` returns
  `{previous:{present,value?},presenceSource}` after completion. `atomic` means
  the protocol supplied a presence bit. When the return is ambiguous, the
  exact default is `{previous:{present:null,value:null},presenceSource:"unavailable"}`.
  Only explicit `preflightPresence:true` may use a prior `containsKey`/`get`;
  the runner must guarantee a single-writer/quiescent phase, and the result is
  marked `preflight-serialized` with boolean `previous.present`. Never preflight
  during concurrent expiry or mutation.
- `get {key}` returns `{present,value?}`.
- `remove {key,preflightPresence?}` returns the same tri-state previous value
  and presence-source fields as `put`.
- `query {predicate:{kind:"greaterThan",threshold:...}}` returns server-query
  `{entries:[{key,value}]}` after completion. Sort entries by UTF-8 key bytes.
- `subscribe {subscriptionId,filters:[...],view:true|false}` registers one
  active subscription per process. S3 filters are exactly
  `{id:20,predicate:{kind:"greaterThan",threshold:10},mask:20,lite:true}` and
  `{id:41,predicate:{kind:"greaterThan",threshold:10},mask:41,lite:false}`. Register lite first, then full. In POF, use an explicit Integer threshold; adapters may also accept the unambiguous small integer shorthand. IDs are logical adapter IDs, not claimed raw server IDs.
  `view:true` explicitly opens a continuous query cache using the shared
  predicate when `view` is advertised; no view is implicit. The event-only path may be used with `view:false`. Return after
  listener ACKs with `{acknowledged:true,generation,subscriptions:[subscriptionId],viewReady}` and actual ACK UIDs only when available. A requested view must also become ready before this operation reports `viewReady:true`.
- `snapshot {subscriptionId}` returns `{entries:[{key,value}],generation,state:"ready"}` from that maintained view only, sorted by UTF-8 key bytes. Fail with `INTERRUPTED` while recovery prevents a complete view; do not fall back to a fresh query or return a partial view. Generation is the logical adapter subscription generation, correlated with event evidence; report an underlying client generation separately if useful.
- `nearGet {key}` is available only when `nearCache` is advertised.
- `events {subscriptionId,generation,afterSequence,waitMs}` drains retained
  evidence in sequence order. Sequence starts at 1 per generation;
  `afterSequence:0` is the initial cursor. Return `{events,nextSequence}` where
  `nextSequence` is the highest returned sequence, or the unchanged cursor for
  an empty drain. Include `filterId` and mask in every event. A wait with no
  event succeeds. Retain old-generation cursors until unsubscribe or close,
  subject to finite retention; return `CURSOR_EXPIRED` rather than silently
  dropping or reordering evidence.
- `unsubscribe {subscriptionId}` returns after removal is acknowledged and
  closes its view.
- `interrupt {subscriptionId}` closes the stream and holds reconnect. The
  adapter must observe retirement and gate reconnect for all streams belonging to this logical subscription, including a private view stream if used. It returns `{generation,state:"interrupted",reconnectHeld:true}` after that barrier. The coordinator may mutate through another role/process before calling `resume`;
  queued evidence remains available through `events`.
- `resume {subscriptionId}` reopens the stream, re-registers listeners, waits
  for their ACKs, then completes snapshot/repair when `view` is supported. It
  returns `{generation,state:"ready",subscriptions:[subscriptionId],viewReady}`. Each successful restore advances the logical subscription generation. `viewReady` is false when no view was requested.
  The coordinator still compares the detached snapshot with Java after writes
  settle.
- `editAccountV1 {key,typeId:10002,readerVersion:1,patch:{balance:"43"}}` is
  POF-only. Read the POF Account as version 1, mutate that retained object, and
  write it back. Do not construct a replacement from returned JSON fields.
  Return `{value:{typeId:10002,version:1,fields:{owner:"Ada",balance:"43"}},dataVersion:2}` for the canonical edit; the v1 editor need not decode the
  unknown currency. A separate Java v2 reader verifies currency `EUR`, future
  fields, and exact canonical re-encoded bytes.
- `close` releases this role's resources and exits after flushing its response.

An event drained by `events` has this shape:

```json
{"subscriptionId":"s1","generation":2,"sequence":1,"filterId":41,"ackUid":"…","mask":41,"lite":false,"type":"update","key":"k","old":{"present":true,"value":{"root":"Integer","value":12}},"new":{"present":true,"value":{"root":"Integer","value":17}}}
```

For full events, encode old/new presence explicitly. For lite events, omit the
old/new fields and set `lite:true`; do not invent values. Each record preserves
its filter ID, generation, and sequence. `ackUid` is optional and only included
when the server exposes the actual UID. If raw bytes were captured, report them
under an explicit `wireEvidence` field and identify the source; otherwise
advertise `rawWireEvidence:false`.

`subscribe` ACK, `resume` readiness, and event evidence are separate facts. No
ACK alone proves delivery, convergence, or absence of a partial view.

## Deterministic barriers

Barrier support is optional and capability-advertised; the base v1 contract
uses `barriers:[]`. When supported, use S3 points
`MISS_BEFORE_READ`, `MISS_AFTER_READ`, `SUBSCRIPTION_BEFORE_ACK`,
`SNAPSHOT_BEFORE_PUBLISH`, and `REPAIR_BEFORE_APPLY`, scoped by
`{runId,cache,role,requestId,point}` with finite deadlines. A held request
cannot be released through the same serial stdin stream. A future barrier
extension needs a separate control channel or nonblocking begin/poll; do not
add a blocking barrier operation to the base protocol. Existing Java points
are not exposed by `RecoveryCommands`, so mark those windows unverified until
a control path is available.

## Reporting and fixture pin

Report the client revision, fixture revision/SHA, Java/Coherence build, role,
protocol, format, cache, timing, and failure diagnostics. The joint table
separates measured pass-through, measured conversion, and unverified paths.
Do not change the S1 fixture pin for this process contract; propose a new pin
only if the shared scenarios require a new value or wire vector.
