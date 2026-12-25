<!--
  Copyright (c) 2000, 2026, Oracle and/or its affiliates.

  Licensed under the Universal Permissive License v 1.0 as shown at
  https://oss.oracle.com/licenses/upl.
  -->


# Check the internals guide

Run these checks from the repository root with Python 3.9 or later.
They need only the standard library and the source checkout.

```sh
python3 -B -m unittest discover -s prj/docs/tools/internals
python3 -B prj/docs/tools/internals/verify.py
```

The [verifier](verify.py) follows links from the [guide index](../../internals/README.md).
It checks local targets, heading anchors, fenced blocks, selected private
markers and the structure of four JSON catalogs. It scopes identifiers
by registry, protocol version or descriptor. It understands the guide's
Markdown conventions and leaves external URLs unchecked.

For a new chapter, add a link from the guide and an entry in
[`GROUPS`](render.py). To check the table of contents and render the
diagrams, install Pandoc and Chrome or Chromium. Set `CHROME` to
`google-chrome`, `google-chrome-stable`, `chromium` or `chromium-browser`
on your `PATH`, or to the full path of that launcher. On macOS you can
also use the executable inside the standard Google Chrome or Chromium
app in `/Applications`. Set `MERMAID` to a local copy of `mermaid.min.js`.
Save the preview under the working directory or in a directory created
by `mktemp -d`. On POSIX systems, the directory must belong to you and
must not be world-writable. Both commands reject symbolic links to the
HTML file.
The [workflow](../../../../.github/workflows/internals.yaml) pins the
Mermaid version and checksum.

```sh
out=$(mktemp -d)
python3 -B prj/docs/tools/internals/render.py prj "$out/guide.html" \
  --chrome "$CHROME" --mermaid "$MERMAID"
echo "$out/guide.html"
```

## Check a revision-specific preview

The default HTML embeds diagrams and links to files in your checkout.
Keep it local. To prepare a single HTML file for a GitHub repository,
use a clean checkout of the commit to review. Set `REPOSITORY` to the
HTTPS repository URL without a trailing slash or `.git`. Use the same
browser and Mermaid bundle as above.

```sh
out=$(mktemp -d)
python3 -B prj/docs/tools/internals/render.py prj "$out/guide.html" \
  --repository "$REPOSITORY" --revision "$(git rev-parse HEAD)" \
  --chrome "$CHROME" --mermaid "$MERMAID"
python3 -B prj/docs/tools/internals/check_preview.py "$out/guide.html" --chrome "$CHROME"
```

The renderer keeps chapter links within the page. It uses the supplied
commit for source files, directories and JSON catalogs. It checks the
final HTML for missing anchors, unresolved relative links and the source
revision link. File and directory URLs for this repository must match
the selected revision and resolve in the checkout. The renderer also
rejects local paths, unexpected assets and private markers in shared
hosted output. It cannot
verify that the commit is available on the server. Open a source file,
a directory and a JSON catalog from the intended host before release.

**Try the search box.** Enter `42` to compare numeric IDs across tables.
Enter `PartitionedCache 42` to find `OwnershipResponse` or enter
`StorageConfirmRequest` to find a symbol. A signed number matches the
first column exactly. Other terms match text, chapter or section names
without regard to case. Press Enter to follow the first match or clear
the field to restore the contents. Search runs in the browser using
the rendered page. No search service or separate index is required.

## Check message behavior

Run `python3 -B prj/docs/tools/internals/behavior.py` from the repository
root for counts by family. Direct and inherited mappings add up to
explained mappings. Reviewed mappings are a subset of those explanations.
Open mappings still need evidence. The
[lookup examples](../../internals/reference/behavior.md#look-up-a-mapping)
show how to select a single mapping. Run the same tool with
`--variants` to group names by effective handler, poll and codec
declarations. Each inner list contains mappings with the same declarations.
Check the sources before sharing an explanation. All checks run offline.

1. Compare the regenerated catalog with the old one. Use
   `python3 -B prj/docs/tools/internals/behavior.py --draft Grid/PartitionedCache/42`
   to inspect the current name and basis for one key. The basis records
   the registry binding and message metadata, including inherited
   handlers, polls and codecs. A method body change can still require
   manual review.
2. Update the [index](../../internals/reference/behavior-index.json)
   deliberately. For a new mapping copy the name and basis and choose
   one rule. Use `"open": true` to assign the family owner and question,
   `"topic": "ownership-response"` to select a table heading, or
   `"inherit": "Grid/PartitionedCache/42"` to reuse a direct explanation
   of the same type and name. Give an exception its own topic.
3. Use the existing table labels and link each applicable registry,
   Java implementation and test. Describe what the test actually proves.
   A changed mapping needs a fresh decision. Remove stale approval.
4. After maintainer review, add a `review` object on the exact mapping.
   Record `reviewer`, the full Git `revision` inspected and `evidence`
   copied from that lookup's `evidenceBasis`. Keep personal details
   appropriate for the public repository. Rerun the verifier and tests.
   Editing the evidence invalidates the recorded review.

### Find evidence affected by a source change

A handler can change without altering any catalog entry. From the
repository root, compare a branch with its base or check local edits.

```sh
git diff --name-only --no-renames -z HEAD | python3 -B prj/docs/tools/internals/behavior.py --affected
```

Replace `HEAD` with the base commit to include committed changes.
The tool reads NUL-separated paths and reports every mapping whose
table links directly to a changed Java file, including inherited mappings.
Check the listed handlers, examples and tests against the new behavior.
A file match can include unrelated edits. The tool cannot follow indirect
calls or detect unlinked dependencies. It never grants approval.

## What CI requires

The read-only workflow runs on pull requests, pushes and manual dispatch.
One job verifies and renders the guide, then exercises navigation and
search in Chrome at two widths. It also checks the type 42, repeated
put and missing-owner routes from the guide index. On pull requests
it lists affected evidence in the job summary. A separate job builds
Coherence, runs the listener and lock regression both inline and after
detachment, then compares all four catalogs with the implementation.
It checks the individual Surefire reports so a skipped or missing case
fails the job. Neither job deploys the guide.

When changing a protocol, run the [Grid, Extend and transport checks](../../internals/reference/catalog.md#check-or-regenerate-the-catalog)
or the [gRPC check](../../internals/protocols/grpc.md#check-or-regenerate-the-grpc-catalog)
before regenerating anything. Review changes to message meaning and
compatibility even when the identifiers stay the same.
