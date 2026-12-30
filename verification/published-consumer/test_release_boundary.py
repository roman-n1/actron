"""The binary boundary must fail closed even when metadata declares a clean graph."""
import io
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

from release_boundary import verify_binary_boundary


def class_bytes(name, references=(), descriptors=()):
    constants = []

    def utf8(value):
        data = value.encode("ascii")
        constants.append(b"\x01" + struct.pack(">H", len(data)) + data)
        return len(constants)

    def clazz(value):
        index = utf8(value)
        constants.append(b"\x07" + struct.pack(">H", index))
        return len(constants)

    this = clazz(name)
    superclass = clazz("java/lang/Object")
    for value in references:
        clazz(value)
    for value in descriptors:
        utf8(value)
    header = b"\xca\xfe\xba\xbe" + struct.pack(">HHH", 0, 55, len(constants) + 1)
    return header + b"".join(constants) + struct.pack(">HHHHHHH", 0x21, this, superclass, 0, 0, 0, 0)


def archive(entries):
    memory = io.BytesIO()
    with zipfile.ZipFile(memory, "w") as out:
        for name, value in entries.items():
            out.writestr(name, value)
    return memory.getvalue()


def varint(value):
    out = bytearray()
    while value > 127:
        out.append((value & 127) | 128)
        value >>= 7
    out.append(value)
    return bytes(out)


def field(number, value):
    if isinstance(value, int):
        return varint(number << 3) + varint(value)
    return varint((number << 3) | 2) + varint(len(value)) + value


def fragment(defined, refs=()):
    # Real Kotlin metadata PackageFragment field layout, small valid fixture.
    strings, qnames, ids = [], [], {}
    def qualified(name):
        if name in ids:
            return ids[name]
        pieces = name.split("/")
        parent = None
        for index, piece in enumerate(pieces):
            value = "/".join(pieces[:index + 1])
            if value not in ids:
                short = len(strings)
                strings.append(piece.encode())
                item = (field(1, parent) if parent is not None else b"") + field(2, short) + field(3, 0 if index == len(pieces) - 1 else 1)
                ids[value] = len(qnames)
                qnames.append(item)
            parent = ids[value]
        return parent
    class_id = qualified(defined)
    for name in refs:
        qualified(name)
    return field(1, b"".join(field(1, x) for x in strings)) + field(2, b"".join(field(1, x) for x in qnames)) + field(4, field(3, class_id))


class BinaryBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.root = Path(self.folder.name)
        self.tooling = self.write("tooling.jar", {"actron/timetravel/HistoryTimeline.class": class_bytes("actron/timetravel/HistoryTimeline")})

    def tearDown(self):
        self.folder.cleanup()

    def write(self, name, entries):
        path = self.root / name
        path.write_bytes(archive(entries))
        return path

    def verify(self, path):
        verify_binary_boundary([("actron-persistence", path)], [self.tooling])

    def test_ordinary_checkpoint_namespace_and_local_probe_are_not_debug_listener(self):
        path = self.write("production.jar", {
            "actron/timetravel/CheckpointCodec.class": class_bytes("actron/timetravel/CheckpointCodec", ("actron/core/StoreProbe", "java/net/SocketTimeoutException")),
        })
        self.verify(path)

    def test_leaked_debug_class_even_in_shared_persistence_package(self):
        path = self.write("production.jar", {"actron/timetravel/HistoryTimeline.class": class_bytes("actron/timetravel/HistoryTimeline")})
        with self.assertRaisesRegex(ValueError, "HistoryTimeline"):
            self.verify(path)

    def test_unpublished_developer_registry_and_transport_reference(self):
        for cls, refs in (("actron/developer/session/ReadOnlyMessageSession", ()),
                          ("actron/persistence/Ordinary", ("javax/net/ssl/SSLServerSocket",)),
                          ("actron/persistence/Ordinary", ("actron/timetravel/HistoryTimeline",))):
            path = self.write("production.jar", {cls + ".class": class_bytes(cls, refs)})
            with self.assertRaises(ValueError):
                self.verify(path)

    def test_descriptor_only_debug_reference_is_rejected(self):
        path = self.write("production.jar", {"actron/persistence/Ordinary.class": class_bytes("actron/persistence/Ordinary", descriptors=("(Lactron/timetravel/HistoryTimeline;)V",))})
        with self.assertRaisesRegex(ValueError, "HistoryTimeline"):
            self.verify(path)

    def test_android_nested_jar_cannot_hide_debug_class(self):
        inner = archive({"actron/developer/inspector/Registry.class": class_bytes("actron/developer/inspector/Registry")})
        path = self.write("production.aar", {"classes.jar": archive({"actron/persistence/Ordinary.class": class_bytes("actron/persistence/Ordinary")}), "libs/extra.jar": inner})
        with self.assertRaisesRegex(ValueError, "Registry"):
            self.verify(path)

    def test_klib_linkdata_and_ir_are_checked_without_banning_persistence_package(self):
        good = self.write("production.klib", {"default/linkdata/package_actron.timetravel/0_timetravel.knm": fragment("actron/timetravel/CheckpointCodec")})
        self.verify(good)
        for location, payload in (("default/linkdata/package_actron.timetravel.inspect/0_inspect.knm", fragment("actron/timetravel/inspect/Inspector")),
                                  ("default/ir/irDeclarations.knd", b"\x00actron.developer.session.ReadOnlyMessageSession\x00")):
            bad = self.write("production.klib", {location: payload})
            with self.assertRaises(ValueError):
                self.verify(bad)

    def test_klib_shared_package_uses_actual_tooling_declarations_and_references(self):
        name = "default/linkdata/package_actron.timetravel/0_timetravel.knm"
        tooling = self.write("tooling.klib", {name: fragment("actron/timetravel/HistoryTimeline")})
        for declaration, refs in (("actron/timetravel/HistoryTimeline", ()),
                                  ("actron/timetravel/CheckpointCodec", ("actron/timetravel/HistoryTimeline",))):
            production = self.write("shared.klib", {name: fragment(declaration, refs)})
            with self.assertRaisesRegex(ValueError, "HistoryTimeline"):
                verify_binary_boundary([("actron-persistence", production)], [tooling])

    def test_archive_path_cannot_lie_about_class_identity(self):
        path = self.write("production.jar", {"actron/persistence/Decoy.class": class_bytes("actron/developer/session/Server")})
        with self.assertRaises(ValueError):
            self.verify(path)


if __name__ == "__main__":
    unittest.main()
