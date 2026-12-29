<!--
  Copyright (c) 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Recurring joint interoperability

The **Joint gRPC interoperability** workflow runs the accepted Java, Go,
Python and JavaScript S4 checks daily at 07:23 UTC, on relevant pull requests,
and after relevant changes reach Java `main`. Maintainers can also dispatch
it manually. GitHub schedules can run later than their requested time.

The workflow belongs to the Java repository. A single planning job freezes
the client commits and a complete public `27.01-SNAPSHOT` before any test
starts. All shards consume the same artifact bundle. No client repository
credentials, private server artifacts, overlays, or image tags are required.

## Preserved contract and pins

[`pins.json`](pins.json) retains the approved fixture and client baseline:

| Input | Immutable revision |
| --- | --- |
| Java S1/S2/S3 fixture | `a2163b9e3d960a980196788d77a8d71c0c643625` |
| Python baseline | `441bd9de50085e68aa3d4a525e849c9529398583` |
| Go baseline | `9f1b9a8211acac5e4ca7329a331543f24f2ae1fd` |
| JavaScript baseline | `dfd0a942f39df0a49fe1c1c7539626c7301d5336` |

The S1 manifest remains revision `1.1.0`, SHA-256
`dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19`.
[`contract.md`](contract.md) preserves the exact S4 version-1 bytes, SHA-256
`f893d54696944c7536bb0e99b48b4847b1804cf7ddf047d3a747e9a7666b2176`.
The [joint acceptance record](https://github.com/oracle/coherence/issues/219#issuecomment-8166952251)
remains the provenance for these scenarios.

There are two independent tracks:

* **pinned** rebuilds the original approved client commits.
* **current** resolves each client's `main` once, records the full commit,
  and builds that exact commit for every shard. It uses the same fixture and
  S4 contract. It additionally requires the Go POF invalidation capability
  added after the original baseline.

Neither track updates the fixture or baseline pins. A failed current track
cannot be hidden by a passing baseline. `workflow_dispatch` can select one
track for diagnosis; normal scheduled and change-triggered runs require both.

## Coverage and boundaries

Each track runs eight shards: two protocol modes, JSON/POF client formats,
and Java/POF storage. Each shard contains all six distinct writer, reader,
and subscriber permutations of Go, Python and JavaScript. Java is an
independent reference reader/writer, not a subscriber or near-cache peer.

| Protocol mode | Python | Go | Java reference | JS cache |
| --- | --- | --- | --- | --- |
| `v0` | v0 | v0 | v0 | v0 |
| `mixed` | v1 | v1 | v1 | v0 |

The 48 role rotations cover exact CRUD and previous-value semantics, absent
versus mapped null, full/lite events, the `0x14` and `0x29` masks, held
interruptions, unavailable snapshots, acknowledged restoration, fresh-query
agreement, and post-restoration transitions. POF lanes also exercise
Account `10002` evolution and preservation of its unknown `EUR` field.
Eight isolated supplements check Java/client CRUD, stored frames, Account
codec counters, and Java retained-version edits without mixing observer
reads into the counter interval.

The near supplement reports every client separately. The pinned track
requires 20 passed cases and four explicit **not advertised** cases: the
original Go peer has no POF near front. The current track requires all 24
near cases, with Go `GO_S4_NEAR=invalidate`. An advertised capability must
pass; losing it fails the run. Exclusions never count as passes.

The recurring server profile requires a complete published `27.01-SNAPSHOT`
at build 67 or later and JDK 21. Core and companion timestamps may differ,
but their build numbers must agree, and each binary, POM, and source JAR
must be published with matching checksums. A partial publication fails setup
instead of combining builds or silently selecting an older one.

This profile retains the existing string-key/scalar/canonical-Account
contract. It does not claim arbitrary JSON numeric-key identity, all POF
types, older-server compatibility, TLS, throughput, messaging, barrier/ACK
UID evidence, or graceful proxy shutdown coverage. JS's separate v1
messaging work does not change its v0 S4 cache boundary. Existing client
release and TLS matrices remain independent. No Helidon dependency or
runtime is part of this workflow.

## Local execution

Use JDK 21, Python 3.13.15, Go 1.27.5, Node 26.15.1, Poetry 2.5.3,
Git, npm and Maven on `PATH`; set `JAVA_HOME`. The CI workflow installs these
tools. npm dependencies come from each client's checked-in lock. Python
does not check in its Poetry lock, so the planning job resolves each frozen
`pyproject.toml` once and distributes a hashed lock to every shard. Go uses
the checked-in modules and builds its peer with the race detector.

From the Java repository root, use a fresh scratch directory:

```bash
joint=prj/test/functional/grpc-client-tck/fixtures/s4/joint
work=$(mktemp -d)
python "$joint/ci.py" plan --tracks both --output "$work/frozen"
python "$joint/ci.py" prepare --plan "$work/frozen/plan.json" \
  --track pinned --work "$work/peers" --output "$work/prepared"
python "$joint/ci.py" run --config "$work/prepared/config.json" \
  --protocol mixed --format pof --storage java --output "$work/results"
```

The last command runs one complete shard. A directory lease prevents peer
rebuilds while scenarios use that directory. Run the other seven dimension
combinations with distinct output directories, then repeat preparation and
the matrix for `current` using a separate peer directory. The workflow does
this automatically with at most four shards active. A local summary must
contain every shard selected by the plan:

```bash
python "$joint/ci.py" summarize --plan "$work/frozen/plan.json" \
  --artifacts "$work" --output "$work/joint-result.json"
```

Use `--plan-sha` on `prepare` and `summarize` to require the planning job's
recorded SHA-256, as CI does. Only the planning step receives a read-only
GitHub token for resolving public heads. The runner removes that token
before invoking dependency resolvers, builds or peers.

## Evidence and failures

Every lane has a unique isolated cluster and cache names, request deadlines,
a whole-lane watchdog, and bounded owned-process cleanup. Workload failures
are not retried. The first failing lane leaves its partial report and
transcripts; the shard fails and later missing lanes remain failures.

Thirty-day artifacts retain the frozen publication and classpath, source
revisions, tool versions, peer hashes, JSONL transcripts, codec observations,
per-JVM class origins, worker logs, and partial or complete results. The
final job checks hashes, all expected dimensions and rotations, client
revisions, actual origins, and near-capability dispositions. Missing,
duplicate, canceled, or failed shards cannot produce a green result.

For a failed run, start with `joint-result.md` and the affected shard's
`summary.json`, then read the first failed lane and its worker logs. A
publication or build failure is a setup failure, not a client conformance
pass. Preserve the original evidence when investigating; a later manual
run is a separate run with its own frozen plan.

The harness negative controls run without a cluster:

```bash
python -m unittest discover -s "$joint" -p 'test_*.py' -v
```
