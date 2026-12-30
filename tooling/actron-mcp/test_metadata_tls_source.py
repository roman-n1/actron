"""Read-only TLS transport boundaries without credentials or network in unit tests."""
from collections import deque
import json
import struct
import unittest

from metadata_group_source import GroupReader, GroupSnapshot, decode_group
from metadata_tls_source import TlsMetadataSource
from test_metadata_group_source import FIRST, entry, group, vocabulary


class Wire:
    def __init__(self, chunks):
        self.chunks = deque(chunks)
        self.sent = []
        self.closed = False
        self.timeout = 5
        self.read_sizes = []

    def sendall(self, value):
        self.sent.append(value)

    def recv(self, size):
        self.read_sizes.append(size)
        chunk = self.chunks.popleft() if self.chunks else b""
        if isinstance(chunk, Exception):
            raise chunk
        if len(chunk) > size:
            self.chunks.appendleft(chunk[size:])
        return chunk[:size]

    def settimeout(self, value):
        self.timeout = value

    def close(self):
        self.closed = True


def frame(snapshot):
    body = json.dumps(snapshot).encode()
    return struct.pack(">I", len(body)) + body


class MetadataTlsSourceTest(unittest.TestCase):
    def source(self, wire):
        return TlsMetadataSource(lambda: wire, lambda raw: decode_group(raw, vocabulary()))

    def test_pending_never_sends_next_and_denial_is_terminal(self):
        wire = Wire([b"\x01", TimeoutError(), b"\x00", b"\x01"])
        source = self.source(wire)
        reader = GroupReader(source, close_source=source.close)
        self.assertEqual([], reader.list_machines()["machines"])
        self.assertEqual([], reader.list_machines()["machines"])
        self.assertEqual([struct.pack(">I", 3)], wire.sent)
        self.assertEqual("closed", reader.list_machines()["status"])
        self.assertEqual("closed", reader.list_machines()["status"])
        self.assertTrue(wire.closed)
        self.assertEqual([struct.pack(">I", 3)], wire.sent)

    def test_permission_and_fragmented_bounded_response(self):
        body = frame(group(entry(FIRST, 1, "Off", [])))
        wire = Wire([b"\x01", b"\x02", body[:2], body[2:13], body[13:]])
        source = self.source(wire)
        self.assertEqual(GroupSnapshot(False), source())
        self.assertEqual([struct.pack(">I", 3)], wire.sent)
        result = source()
        self.assertFalse(result.closed)
        self.assertEqual(FIRST, result.attached[0].vocabulary.instance)
        self.assertEqual([struct.pack(">I", 3), b"\x01"], wire.sent)
        source.close()
        self.assertTrue(wire.closed)
        self.assertEqual(GroupSnapshot(True), source())

    def test_oversized_and_empty_lengths_fail_before_body_read(self):
        for size in (0, 65537, 0xFFFFFFFF):
            wire = Wire([b"\x01", b"\x02", struct.pack(">I", size), b"private"])
            source = self.source(wire)
            reader = GroupReader(source, close_source=source.close)
            self.assertEqual([], reader.list_machines()["machines"])
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertEqual([1, 1, 4], wire.read_sizes)
            self.assertTrue(wire.closed)
            self.assertEqual(b"private", wire.chunks[0])

    def test_bad_wire_or_schema_closes_without_reconnecting(self):
        for chunks in ([b"\x02"], [b"\x01", b"\x04"], [b"\x01", b"\x02", b"\x00\x00"],
                       [b"\x01", b"\x02", frame({"format": "invalid"})]):
            wire = Wire(chunks)
            source = self.source(wire)
            reader = GroupReader(source, close_source=source.close)
            reader.list_machines()
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertTrue(wire.closed)
            sent = wire.sent.copy()
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertEqual(sent, wire.sent)

    def test_group_watermark_rejection_closes_wire(self):
        wire = Wire([b"\x01", b"\x02", frame(group(entry(FIRST, 2, "On", [0]))),
                     frame(group(entry(FIRST, 1, "Off", [])))])
        source = self.source(wire)
        reader = GroupReader(source, close_source=source.close)
        self.assertEqual([], reader.list_machines()["machines"])
        self.assertEqual(["On"], reader.get_state(FIRST)["frame"]["active"])
        self.assertEqual("closed", reader.list_machines()["status"])
        self.assertTrue(wire.closed)
