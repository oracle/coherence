# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Build a single HTML guide with local or revision-specific repository links."""

import argparse
import html
import os
from html.parser import HTMLParser
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import quote, unquote, urlsplit

from verify import PRIVATE, verify


GROUPS = {
    "Getting started": {
        "README": "Guide overview",
        "components/bootstrap": "Bootstrap",
        "components/services": "Service lifecycle",
        "components/workers": "Worker queues and stalls",
        "concepts/messaging": "Messages and polls",
    },
    "Joining a cluster": {
        "protocols/cluster-join": "Cluster join",
        "protocols/service-join": "Service join",
        "protocols/member-restart": "Departure and restart",
        "examples/join-trace": "Run the join example",
        "examples/admission-and-versions": "Admission and client versions",
        "reference/message-types": "Join message types",
    },
    "Caches and topics": {
        "protocols/single-key-put": "Single-key put",
        "components/storage": "Storage and entry contexts",
        "protocols/event-fabric": "Backing-map events",
        "protocols/ownership-change": "Transfer and failover",
        "examples/put-trace": "Run the put example",
        "protocols/recovery": "Persistence and recovery",
        "examples/recovery-trace": "Run a cold restart",
        "protocols/replicated-cache": "Replicated caches",
        "protocols/topics": "Paged topics",
    },
    "Transport and services": {
        "protocols/transport": "Member transport",
        "protocols/liveness": "Liveness",
        "protocols/invocation": "Invocation",
        "examples/ordered-replies": "Check ordered replies",
        "components/management": "Management and logs",
    },
    "Remote clients": {
        "protocols/extend": "TCP Extend",
        "protocols/grpc": "gRPC",
    },
    "Message reference": {
        "reference/catalog": "Choose a catalog",
        "reference/behavior": "Message behavior",
        "reference/grid-operations": "Grid operations",
        "reference/grid-messages": "Grid messages",
        "reference/transport-formats": "Transport formats",
        "reference/extend-operations": "Extend operations",
        "reference/extend-messages": "Extend messages",
        "reference/grpc-messages": "gRPC descriptors",
    },
}


def browser_executable(value):
    """Select an installed browser from known launchers."""
    for name in ("google-chrome", "google-chrome-stable", "chromium", "chromium-browser"):
        executable = shutil.which(name)
        if executable and value in (name, executable):
            return executable
    for app in ("Google Chrome", "Chromium"):
        executable = f"/Applications/{app}.app/Contents/MacOS/{app}"
        if value == executable and os.access(executable, os.X_OK):
            return executable
    raise argparse.ArgumentTypeError("expected an installed Chrome or Chromium launcher")


def preview_path(value):
    """Confine local HTML previews to the working directory or temporary storage."""
    path = Path(value)
    roots = [Path.cwd(), Path(tempfile.gettempdir())]
    if os.environ.get("RUNNER_TEMP"):
        roots.append(Path(os.environ["RUNNER_TEMP"]))
    parent = path.parent.resolve()
    if not any(parent.is_relative_to(root.resolve()) for root in roots):
        raise argparse.ArgumentTypeError("use the working directory or a temporary directory")
    if not parent.is_dir():
        raise argparse.ArgumentTypeError("create the preview directory first")
    if os.name == "posix":
        info = parent.stat()
        if info.st_uid != os.getuid() or info.st_mode & 0o002:
            raise argparse.ArgumentTypeError("use a directory you own that is not world-writable")
    if path.suffix.lower() not in (".html", ".htm") or path.is_symlink() or (path.exists() and not path.is_file()):
        raise argparse.ArgumentTypeError("expected a regular HTML file")
    return parent / path.name


def preview_arguments(parser):
    parser.add_argument("--chrome", required=True, help="Chrome or Chromium executable")
    args = parser.parse_args()
    try:
        args.chrome = browser_executable(args.chrome)
        args.page = preview_path(args.page)
    except argparse.ArgumentTypeError as exc:
        parser.error(str(exc))
    return args


def source_links(root, repository, revision):
    """Use the same Git revision for file and directory links throughout a build."""
    if repository is None and revision is None:
        return Path.as_uri
    if not re.fullmatch(r"https://[a-zA-Z0-9.-]+(?::\d+)?/[\w.-]+/[\w.-]+", repository or ""):
        raise ValueError("Expected --repository https://host/owner/repo")
    if not re.fullmatch(r"[0-9a-f]{40}", revision or ""):
        raise ValueError("Expected --revision with the full Git commit ID")

    def link(target):
        path = target.relative_to(root).as_posix()
        kind = "tree" if target.is_dir() else "blob"
        return f"{repository}/{kind}/{revision}/{quote(path)}"

    return link


class HostedLinks(HTMLParser):
    """Collect links from the delivered HTML, including raw HTML in a chapter."""

    def __init__(self):
        super().__init__()
        self.links = set()
        self.ids = set()

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if "id" in attributes:
            self.ids.add(attributes["id"])
        if tag == "a" and "href" in attributes:
            self.links.add(attributes["href"] or "")


def check_hosted_links(document, root, repository, revision):
    """Check the final links against this checkout without contacting the host."""
    page = HostedLinks()
    page.feed(document)
    page.close()
    footer = f"{repository}/tree/{revision}"
    if footer not in page.links:
        raise ValueError("Missing source revision link in hosted HTML")

    link = source_links(root, repository, revision)
    for url in sorted(page.links - {footer}):
        if url.startswith("#"):
            if unquote(url[1:]) not in page.ids:
                raise ValueError(f"Missing hosted destination: {url}")
            continue
        ref = urlsplit(url)
        if ref.scheme == "mailto":
            continue
        if ref.scheme not in ("http", "https") or not ref.netloc:
            raise ValueError(f"Unresolved hosted link: {url}")
        if not url.startswith((repository + "/blob/", repository + "/tree/")):
            continue
        check_source_target(url, root, repository, revision, link)


def check_source_target(url, root, repository, revision, link):
    # Resolve the emitted path back to a checkout file or directory.
    # Reconstructing its URL also checks the revision, encoding and kind.
    base = url.partition("#")[0]
    parts = base[len(repository) + 1:].split("/", 2)
    if len(parts) != 3 or parts[1] != revision:
        raise ValueError(f"Unexpected source revision: {url}")
    target = (root / unquote(parts[2])).resolve()
    if not target.is_relative_to(root) or not target.exists() or link(target) != base:
        raise ValueError(f"Invalid hosted source target: {url}")


def check_output(document, hosted, internal):
    if not hosted:
        return
    text = unquote(html.unescape(document))
    if re.search(r"(?i)\bfile:/{1,3}|/(?:Users|home|private/tmp|tmp|var/folders)/|[a-z]:\\", text):
        raise ValueError("Local path in hosted HTML")
    if not internal and PRIVATE.search(text):
        raise ValueError("Private content in shared HTML")
    # Diagrams, styles and search must work without a second file or network request.
    asset = re.search(r"(?i)<(?:img|script|iframe|link|image)\b[^>]*\s(?:src|href)\s*=", document)
    external_url = re.search(r"""(?i)url\((?!\s*['"]?#)""", document)
    if asset or external_url:
        raise ValueError("Unexpected external asset in hosted HTML")


def render_chapter(page, anchors, source_link):
    def resolve(match):
        url = html.unescape(match[1])
        if url.startswith(("https://", "http://", "mailto:")):
            return match[0]
        path, _, fragment = url.partition("#")
        target = (page.parent / unquote(path)).resolve(strict=True) if path else page
        if target in anchors:
            url = "#" + anchors[target] + ("--" + fragment if fragment else "")
        else:
            url = source_link(target) + ("#" + fragment if fragment else "")
        return 'href="' + html.escape(url, quote=True) + '"'

    body = subprocess.check_output(
        ["pandoc", "-f", "gfm", "-t", "html5", "--wrap=none", str(page)], text=True)
    expected = len(re.findall(r"^ {0,3}(?:`{3,}|~{3,})mermaid\s*$", page.read_text(encoding="utf-8"), re.M))
    if body.count('<pre class="mermaid">') != expected:
        raise ValueError(f"Check Mermaid fences and Pandoc output in {page}")
    anchor = anchors[page]
    body = re.sub(r' id="([^"]+)"', lambda m: f' id="{anchor}--{m[1]}"', body)
    body = re.sub(r'href="([^"]+)"', resolve, body)
    return f'<section id="{anchor}">{body}</section>'


def render_diagrams(document, chrome, mermaid):
    # Render just the diagrams so the preview needs no installed or remote JS libraries.
    pattern = re.compile(r'<pre class="mermaid">.*?</pre>', re.S)
    blocks = pattern.findall(document)
    if any(not re.fullmatch(r'<pre class="mermaid"><code>[^<]*</code></pre>', block) for block in blocks):
        raise ValueError("Expected escaped Mermaid source in a fenced code block")
    with tempfile.TemporaryDirectory() as tmp:
        source = Path(tmp) / "diagrams.html"
        source.write_text('<!doctype html><meta charset="utf-8"><body>'
                          + "".join(blocks) + '<script src="' + mermaid.as_uri() + '"></script>'
                          + """
<script>
mermaid.initialize({startOnLoad: false, securityLevel: 'strict', theme: 'neutral'});
(async () => {
    let i = 0;
    for (const el of document.querySelectorAll('pre.mermaid')) {
        const {svg} = await mermaid.render('mer' + (++i), el.innerText);
        el.outerHTML = '<figure>' + svg + '</figure>';
    }
})();
</script></body>""", encoding="utf-8")
        output = subprocess.check_output([
            chrome, "--headless", "--disable-gpu", "--disable-background-networking", "--disable-extensions",
            "--no-first-run", "--user-data-dir=" + tmp, "--virtual-time-budget=15000",
            "--dump-dom", source.as_uri()], text=True, timeout=90)
    figures = re.findall(r"<figure><svg .*?</svg></figure>", output, re.S)
    if not blocks or len(figures) != len(blocks) or 'class="error-icon"' in output:
        raise ValueError(f"Rendered {len(figures)} of {len(blocks)} diagrams")
    rendered = iter(figures)
    return pattern.sub(lambda _: next(rendered), document)


def main(supplement=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path, help="prj directory for the selected edition")
    parser.add_argument("page", metavar="output", help="output HTML file")
    parser.add_argument("--repository", help="GitHub repository URL for hosted source links")
    parser.add_argument("--revision", help="full Git commit ID for --repository")
    if supplement:
        parser.add_argument("--internal", action="store_true", help="include the private supplement")
    parser.add_argument("--mermaid", type=Path, required=True, help="local mermaid.min.js")
    args = preview_arguments(parser)
    project = args.project.resolve()
    guide = project / "docs/internals"
    verify(guide)
    source_link = source_links(project.parent, args.repository, args.revision)
    groups = [(name, guide, pages, "") for name, pages in GROUPS.items()]
    edition = "Community Edition"
    if supplement and args.internal:
        edition, directory, extra = supplement
        groups.append((edition, project / directory, extra, "internal-"))

    nav = []
    anchors = {}
    for group, base, pages, prefix in groups:
        nav.append(f"<details><summary>{html.escape(group)}</summary>")
        for name, title in pages.items():
            path = (base / (name + ".md")).resolve(strict=True)
            anchor = prefix + path.stem.lower()
            if path in anchors or anchor in anchors.values():
                raise ValueError(f"Duplicate chapter or anchor for {path}")
            anchors[path] = anchor
            nav.append(f'<a href="#{anchor}">{html.escape(title)}</a>')
        nav.append("</details>")
    unlisted = set(guide.rglob("*.md")) - anchors.keys()
    if unlisted:
        raise ValueError(f"Add these chapters to the contents: {sorted(unlisted)}")

    template = Path(__file__).with_name("preview.html").read_text(encoding="utf-8")
    document = template.replace("@EDITION@", edition)
    footer = "Local preview · Source links open files in this checkout."
    if args.repository:
        footer = f'{edition} · Source revision <a href="{args.repository}/tree/{args.revision}">{args.revision}</a>'
    document = document.replace("@FOOTER@", footer)
    document = document.replace("@NAV@", "\n".join(nav))
    chapters = "\n".join(render_chapter(page, anchors, source_link) for page in anchors)
    document = document.replace("@CHAPTERS@", chapters)
    missing = set(re.findall(r'href="#([^"]+)"', document)) - set(re.findall(r' id="([^"]+)"', document))
    if missing:
        raise ValueError(f"Missing destinations: {sorted(missing)}")
    result = render_diagrams(document, args.chrome, args.mermaid.resolve(strict=True))
    check_output(result, bool(args.repository), bool(supplement and args.internal))
    if args.repository:
        check_hosted_links(result, project.parent, args.repository, args.revision)
    args.page.write_text(result, encoding="utf-8")
    print(f"{args.page}: {len(anchors)} chapters, {len(groups)} groups, {result.count('<figure>')} diagrams")


if __name__ == "__main__":
    main()
