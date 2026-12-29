<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Java S4 reference peer

This fixture is a direct-stub Java reference peer for the [S4 process contract](https://github.com/oracle/coherence/issues/219#issuecomment-8110922453), contract SHA-256 `f893d54696944c7536bb0e99b48b4847b1804cf7ddf047d3a747e9a7666b2176`. It is test tooling, not a general application client. It uses the pinned S1 fixture at Java commit `a2163b9e3d960a980196788d77a8d71c0c643625` (manifest 1.1.0, SHA-256 `dfff94c06b9dc453cb5e7ffbdc80435aeb95841a749d1aa83bb58c6ebdda3c19`).

The peer supports CRUD, the greater-than query, and POF Account v1 editing. It reports event listeners, views, near caches, and interruption as unsupported. It does not claim joint S4 sign-off. `build.py` compiles the peer together with the canonical `PortableFixtures`, `Account`, and `CodecCounters` sources from this module and copies the existing POF resources; it does not duplicate or revise the S1 fixture.

The [recurring joint CI runner](joint/README.md) combines this reference peer
with the approved Go, Python and JavaScript adapters. It preserves the
fixture pin and records baseline and current-main results separately.

## Requirements

- Python 3 and JDK 21 or newer to build. The helper emits Java 17 class files with annotation processing disabled.
- A runtime JDK that meets the minimum required by every supplied dependency. The peer is compiled as Java 17 class files; package qualification used JDK 21.
- A caller-supplied, one-line classpath file containing absolute paths to the required Coherence gRPC client and dependency JARs. The helper neither downloads nor bundles client or server artifacts.

From this directory, pass a classpath file for the client build being qualified and a new or empty output directory:

```sh
python3 build.py --classpath-file /path/to/client-classpath.txt --output-dir /path/to/s4-peer-build
```

To build against a separate checkout of the pinned fixture, also pass
`--fixture-module /path/to/pinned/prj/test/functional/grpc-client-tck`.
The helper verifies its S1 manifest; the joint runner additionally verifies
the exact fixture Git revision and clean source checkout.

The build output contains `java-s4-peer.jar`, `manifest.json`, `build.log`, and `launch.sh`. The manifest records the source/resource/class hashes, classpath-file hash, a SHA-256 for each supplied classpath entry, JDK version, artifact hashes, and launch command. The launcher accepts the same classpath file followed by the adapter arguments:

```sh
/path/to/s4-peer-build/launch.sh /path/to/client-classpath.txt HOST PORT CACHE FORMAT ROLE
```

`FORMAT` is `json` or `pof`; `ROLE` is `writer`, `reader`, or `subscriber`. The peer reads JSON Lines from standard input and writes one response per request to standard output. Diagnostics go to standard error. A caller must provide and manage the gRPC endpoint and cache lifecycle according to the S4 contract.

Run the reusable conformance check against the built peer and the same dependency classpath:

```sh
python3 verify.py --manifest /path/to/s4-peer-build/manifest.json \
  --classpath-file /path/to/client-classpath.txt \
  --evidence /path/to/s4-evidence.json
```

The verifier checks the peer artifact, classpath file, and each ordered dependency entry against the build manifest. By default, it starts the sibling `../live/run.py` fixture runner and compiles its canonical test fixture before starting the cluster. Use `--host HOST --port PORT` to check an externally managed endpoint instead; the two options must be supplied together. `--contract` can point to a local contract copy, while the verifier always checks the pinned contract digest. Optional `--java` and `--run-id` select the Java executable and evidence run identifier.
