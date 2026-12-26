<!--
  Copyright (c) 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->

# Java POF examples for gRPC clients

Pin the revision and SHA-256 of [manifest.json](manifest.json) in the client
suite. The manifest is self-contained. Clients can read it without a JVM,
a cluster, or a network connection. To check the copy in this directory,
run `python3 verify.py` or `shasum -a 256 -c SHA256SUMS.txt`.

## Compare a client with Java

Look up each example by `id`. Use `type` to interpret `value` as both the
writer input and the expected reader result. Long integers use decimal strings
to preserve all 64 bits. Octets use arrays of unsigned numbers. Use the
application schemas in `types` for the composite key and accounts. Other
registered types use the platform IDs from `coherence-pof-config.xml`.

* Decode `rawHex` as a POF root. In a gRPC value field, use `framedHex`,
  which adds one external serializer marker (`0x15`) before the root.
  The field excludes the enclosing protobuf message. Strip exactly one marker.
  The valid `raw-leading-marker` example starts with `1515` because the
  platform ID of `BigDecimalMax` is 21. Check the root type and structure
  to detect the double-framed integer in the negative cases.
* Compare bytes exactly for `canonical` examples, including keys. Compare
  decoded contents for other examples. The two maps with reversed insertion
  order have equal contents and different bytes.
* Test `presence` separately. A missing entry has no encoded value. A present
  null has bytes `1564` and an empty string has bytes `154e00`. Reject each
  `invalid` example at the indicated framing or POF decoding step.
* Follow `evolution` to read a version 2 account with a version 1 reader,
  change its balance and write it back. Check the expected bytes and use a
  version 2 reader to confirm the currency and data version survived.
* Each `view.events` row represents one independent change to key `k`.
  In this table null means absent. The predicate `gt10` selects integers
  greater than 10. Mask 20 removes a key and mask 41 inserts or updates it.

## Replay indexed property writes

Revision 1.1.0 adds seven cases in `portable.vectors`. The 49 original
examples and five invalid inputs are unchanged. Each new case describes
a separate test object with `portable.typeId` 10003 and `portable.version` 0.
Use a fresh writer for each case. Register the type only in the test context.

1. Replay each `[method, index, value]` in `calls` in order. Parse the decimal
   strings for `writeInt` and `writeLong` as signed 32-bit and 64-bit values
   respectively. Avoid a floating-point conversion, which can lose bits.
2. Compare the complete encoded value with `framedHex`, including the single
   external marker. The first property is explicit even when its index is
   nonzero or its value is a default. Later writes can omit zero, false and
   null. They retain empty strings and use compact encodings for small integers.
3. Read the frame with the corresponding typed readers at the same indexes.
   Check that omitted properties yield their defaults and that null and the
   empty string remain distinct.

## Reproduce the manifest

Use Python 3.9 or later and a JDK with `javac` and `java` on the path
(tested with JDK 25). Run `python3 generate.py` in this directory to
reproduce and compare the manifest and digest. The script verifies the
exact CE jars in the local Maven repository before running Java. Pass
`--repo PATH` to select a repository other than `~/.m2/repository`.

| CE artifact | Release | Timestamped snapshot under 27.01-SNAPSHOT |
| --- | --- | --- |
| coherence | 26.10 | 27.01-20261224.140646-50 |
| coherence-json | 26.10 | 27.01-20261224.140933-50 |

To publish a new revision, update the revision in [generate.py](generate.py),
run `python3 generate.py --write`, inspect the changes and rerun both checks.
Keep the old revision and digest available to suites that have pinned them.
