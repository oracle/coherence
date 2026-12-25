# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Keep local source links out of revision-specific builds."""

from argparse import ArgumentTypeError
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from render import browser_executable, check_hosted_links, check_output, preview_path, source_links


class RenderTests(unittest.TestCase):
    repo = "https://github.com/example/guide"
    sha = "a" * 40

    @patch("render.shutil.which")
    def test_browser_launchers(self, which):
        launcher = "/opt/bin/google-chrome"
        which.side_effect = lambda name: launcher if name == "google-chrome" else None
        self.assertEqual(browser_executable("google-chrome"), launcher)
        self.assertEqual(browser_executable(launcher), launcher)
        with self.assertRaises(ArgumentTypeError):
            browser_executable("other-browser")

    def test_preview_path(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            page = root / "guide.html"
            self.assertEqual(preview_path(page), page.resolve())
            page.touch()
            link = root / "link.html"
            link.symlink_to(page)
            directory = root / "folder.html"
            directory.mkdir()
            for path in (root / "notes.txt", link, directory):
                with self.subTest(path=path), self.assertRaises(ArgumentTypeError):
                    preview_path(path)
            self.assertEqual(preview_path(page), page.resolve())

    def test_preview_stays_under_allowed_roots(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            with patch("render.Path.cwd", return_value=root), patch("render.tempfile.gettempdir", return_value=tmp):
                with self.assertRaises(ArgumentTypeError):
                    preview_path("/outside/guide.html")

    @unittest.skipUnless(os.name == "posix", "requires POSIX directory permissions")
    def test_reject_shared_output_directory(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            page = folder / "guide.html"
            shared = os.stat_result((0o40777, 0, 0, 1, os.getuid(), 0, 0, 0, 0, 0))
            with patch("render.Path.stat", return_value=shared):
                with self.assertRaisesRegex(ArgumentTypeError, "world-writable"):
                    preview_path(page)

    def test_source_urls(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            folder = root / "prj"
            folder.mkdir()
            page = folder / "A #1.java"
            page.touch()
            local = source_links(root, None, None)
            self.assertEqual(local(page), page.as_uri())
            link = source_links(root, self.repo, self.sha)
            self.assertEqual(link(page), f"{self.repo}/blob/{self.sha}/prj/A%20%231.java")
            self.assertEqual(link(folder), f"{self.repo}/tree/{self.sha}/prj")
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
            without_footer = page.removeprefix(footer)
            with self.assertRaisesRegex(ValueError, "Missing source revision"):
                check_hosted_links(without_footer, root, self.repo, self.sha)

    def test_portable_html(self):
        check_output('<svg marker-end="url(#arrow)"></svg>', True, False)
        check_output('fill: url("#pattern")', True, False)
        check_output('<a href="file:///tmp/file">', False, False)
        for text in ('href="file:///x"', "file%3A%2F%2F%2Fx", "/Users/me/source",
                     '<img src="image.svg">', '<script src="https://host/code.js">',
                     r"C:\temp", 'background: url("asset.png")',
                     'background: url(../asset.png)', 'href="/home/runner/work/repo"'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                check_output(text, True, True)

    def test_private_supplement(self):
        text = '<a href="https://host/prj/%64esign/notes">COH-123</a>'
        check_output(text, True, True)
        with self.assertRaisesRegex(ValueError, "Private"):
            check_output(text, True, False)
