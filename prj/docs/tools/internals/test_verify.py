# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Regression tests for the offline internals guide checks."""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import verify


class VerifyTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.project = Path(temp.name).resolve() / "prj"
        self.guide = self.project / "docs/internals"
        self.reference = self.guide / "reference"
        self.reference.mkdir(parents=True)
        (self.project / "Example.java").touch()
        self.source = "../../../Example.java"

    def check_pages(self, index):
        (self.guide / "README.md").write_text(index, encoding="utf-8")
        with patch.object(verify, "CATALOGS", set()):
            verify.verify(self.guide)

    def test_markdown(self):
        (self.guide / "other.md").write_text("## A title\n## A title\n[Code](../../Example.java)")
        self.check_pages("[Page][ref] and [shortcut]\n\n[REF]: other.md#a-title-1\n"
                         "[shortcut]: other.md#a-title\n\n~~~md\n[ignored](missing.md)\n~~~\n"
                         "See `[also](ignored)`")
        with self.assertRaisesRegex(ValueError, "missing anchor"):
            self.check_pages("[Page](other.md#missing)")

    def test_fences_and_inline_titles(self):
        ids, used, defined = verify.markdown(
            '## [Class](Example.java "Source (Java)")\n'
            '~~~~java\n~~~\n~~~~info\n[ignored](missing.md)\n~~~~~  \n'
            '[Class][ref]\n[ref]: other.md')
        self.assertEqual(ids, {"class"})
        self.assertEqual(used, {"Example.java", "other.md"})
        self.assertEqual(defined, {"other.md"})

    def test_unreachable_cycle(self):
        (self.guide / "one.md").write_text("[Next](two.md)")
        (self.guide / "two.md").write_text("[Back](one.md)")
        with self.assertRaisesRegex(ValueError, "unreachable"):
            self.check_pages("[unused]: one.md")

    def test_invalid_pages(self):
        (self.project.parent / "outside").touch()
        for text, error in [
            ("[missing][ref]", "undefined link"),
            ("[unused]: missing.md", "unavailable"),
            ("![](images/nonexistent.svg)", "unavailable"),
            ("[x](../../../outside)", "unavailable"),
            ("[x](%2E%2E/../%2E%2E/outside)", "unavailable"),
            ("[private](https://example.oraclecorp.invalid)", "private"),
            ("~~~\nCOH-123\n~~~", "private"),
            ("````java\n```", "unclosed"),
        ]:
            with self.subTest(text=text), self.assertRaisesRegex(ValueError, error):
                self.check_pages(text)

    def check_catalog(self, name, **data):
        text = json.dumps(dict(schemaVersion=1, **data))
        verify.catalog(self.project, self.reference / (name + ".json"), text)

    def test_missing_or_empty_catalog(self):
        with self.assertRaisesRegex(ValueError, "missing catalogs"):
            verify.verify(self.guide)
        with self.assertRaisesRegex(ValueError, "invalid services array"):
            self.check_catalog("grid-messages", sources={"Example": self.source}, services=[])

    def test_grid(self):
        with self.assertRaisesRegex(ValueError, "duplicate JSON key"):
            verify.catalog(self.project, self.reference / "grid-messages.json", '{"a":1,"a":2}')
        msg = {"type": -1, "name": "Request", "class": "Example$Request",
               "onReceived": "Example", "read": "Example", "write": "Example", "poll": None}
        services = [{"class": "Example", "service": "Grid", "messages": [msg]}]
        for source in ("missing.java", "../../../../outside"):
            with self.assertRaisesRegex(ValueError, "unavailable"):
                self.check_catalog("grid-messages", sources={"Example": source}, services=services)
        services[0]["rejected"] = [{"type": -1, "class": "Example$OldRequest"}]
        self.check_catalog("grid-messages", sources={"Example": self.source}, services=services)
        with self.assertRaisesRegex(ValueError, "missing source for Missing"):
            self.check_catalog("grid-messages", sources={"Example": self.source},
                               services=[dict(services[0], messages=[dict(msg, poll="Missing$Poll")])])
        services[0]["messages"].append(dict(msg, name="Response"))
        with self.assertRaisesRegex(ValueError, "duplicate messages.type"):
            self.check_catalog("grid-messages", sources={"Example": self.source}, services=services)

    def test_grid_body_reader(self):
        msg = {"type": 1, "name": "QueryRequest", "class": "Example$QueryRequest",
               "onReceived": "Example", "read": "Example$FilterRequest",
               "readBody": "Example$QueryRequest", "write": "Example", "poll": None}
        services = [{"class": "Example", "service": "Grid", "messages": [msg]}]
        self.check_catalog("grid-messages", sources={"Example": self.source}, services=services)
        for reader in ("Missing$QueryRequest", None):
            msg["readBody"] = reader
            with self.subTest(reader=reader), self.assertRaisesRegex(ValueError, "missing source"):
                self.check_catalog("grid-messages", sources={"Example": self.source}, services=services)

    def test_extend_version_scope(self):
        msg = {"type": 1, "name": "Request", "class": "Example$Request",
               "handler": "Example", "readExternal": "Example", "writeExternal": "Example"}
        reg = dict(protocol="A", peer="initiator", protocolClass="Example", factory="Example$Factory",
                   firstVersion=1, lastVersion=2, messages=[msg])
        data = dict(sources={"Example": self.source}, registries=[
            reg, dict(reg, peer="acceptor"), dict(reg, firstVersion=3, lastVersion=4)])
        self.check_catalog("extend-messages", **data)
        reg["lastVersion"] = 3
        with self.assertRaisesRegex(ValueError, "overlapping versions"):
            self.check_catalog("extend-messages", **data)

    def test_grpc_field_scope(self):
        fields = [dict(name="id", tag=1)]
        file = dict(source=self.source, rpcs=[dict(path="/Example/Get")],
                    messages=[dict(name="A", fields=fields), dict(name="B", fields=fields)],
                    enums=[dict(name="Status", values=[dict(name="OK", number=0)])])
        data = dict(protocols=[dict(name="P", source=self.source)], files=[file])
        self.check_catalog("grpc-messages", **data)
        fields.append(dict(name="other", tag=1))
        with self.assertRaisesRegex(ValueError, "duplicate fields.tag"):
            self.check_catalog("grpc-messages", **data)

    def test_transport_scope(self):
        frames = [dict(name=name, value=1, source=self.source) for name in ("MSG_A", "CONNECT_A")]
        data = dict(packets=[dict(name="Data", id=1, source=self.source)],
                    trintConstants=[dict(name="SPAN", value=1, source=self.source)],
                    socketMessageBus=dict(versions=[dict(version=1)], framingConstants=frames))
        self.check_catalog("transport-formats", **data)
        frames.append(dict(name="MSG_B", value=1, source=self.source))
        with self.assertRaisesRegex(ValueError, "duplicate MSG.value"):
            self.check_catalog("transport-formats", **data)
