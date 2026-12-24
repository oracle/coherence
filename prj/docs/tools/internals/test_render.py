# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Keep local source links out of revision-specific builds."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from render import check_hosted_links, check_output, source_links


class RenderTests(unittest.TestCase):
    repo = "https://github.com/example/guide"
    sha = "a" * 40

    def test_source_urls(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            folder = root / "prj"
            folder.mkdir()
            page = folder / "A #1.java"
            page.touch()
            local = source_links(root, None, None)
            self.assertEqual(page.as_uri(), local(page))
            link = source_links(root, self.repo, self.sha)
            self.assertEqual(f"{self.repo}/blob/{self.sha}/prj/A%20%231.java", link(page))
            self.assertEqual(f"{self.repo}/tree/{self.sha}/prj", link(folder))
            with self.assertRaises(ValueError):
                link(root.parent)

    def test_require_revision_and_repository(self):
        for repo, revision in [(None, self.sha), (self.repo, None), (self.repo, "main"),
                               ("file:///tmp/repo", self.sha), ("https://user@host/x/y", self.sha)]:
            with self.subTest(repo=repo, revision=revision), self.assertRaises(ValueError):
                source_links(Path.cwd(), repo, revision)

    def test_hosted_links(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            (root / "src").mkdir()
            (root / "src/A #1.java").touch()
            footer = f'<a href="{self.repo}/tree/{self.sha}">Source</a>'
            tree = f"{self.repo}/tree/{self.sha}/src"
            blob = f"{self.repo}/blob/{self.sha}/src/A%20%231.java"
            page = (footer + '<section id="join"><a href="#join">Join</a></section>'
                    + f'<a href="{tree}">Folder</a><a href="{blob}#L5">Source</a>'
                    + '<a href="https://example.org/">External</a>')
            check_hosted_links(page, root, self.repo, self.sha)
            for url in ("#missing", "../src", "//host/path", tree.replace(self.sha, "main"),
                        blob.replace("/blob/", "/tree/"), tree + "/missing", tree + "/%2E%2E/src"):
                with self.subTest(url=url), self.assertRaises(ValueError):
                    check_hosted_links(page + f"<a href='{url}'>Bad</a>", root, self.repo, self.sha)
            with self.assertRaisesRegex(ValueError, "Missing source revision"):
                check_hosted_links(page.removeprefix(footer), root, self.repo, self.sha)

    def test_portable_html(self):
        check_output('<svg marker-end="url(#arrow)"></svg>', True, False)
        check_output('<a href="file:///tmp/file">', False, False)
        for text in ('href="file:///x"', "file%3A%2F%2F%2Fx", "/Users/me/source",
                     '<img src="image.svg">', '<script src="https://host/code.js">',
                     'background: url(../asset.png)', 'href="/home/runner/work/repo"'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                check_output(text, True, True)

    def test_private_supplement(self):
        text = '<a href="https://host/prj/%64esign/notes">COH-123</a>'
        check_output(text, True, True)
        with self.assertRaisesRegex(ValueError, "Private"):
            check_output(text, True, False)
