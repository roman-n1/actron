"""Host-only checks of the exact Skiko compatibility boundary."""
import hashlib
import io
from pathlib import Path
import tarfile
import tempfile
import unittest

from skiko_compat import defined_functions, verify_digest, read_archive_library, verify_linkage


class SkikoCompatibilityTest(unittest.TestCase):
    def test_digest_rejects_other_library(self):
        data = b"pinned supplier"
        expected = hashlib.sha256(data).hexdigest()
        verify_digest(data, expected, "library")
        with self.assertRaisesRegex(ValueError, "fingerprint"):
            verify_digest(data + b"x", expected, "library")

    def archive(self, path, entries):
        with tarfile.open(path, "w:gz") as archive:
            for name, contents in entries:
                member = tarfile.TarInfo(name)
                member.size = len(contents)
                archive.addfile(member, io.BytesIO(contents))

    def test_reads_only_pinned_regular_member(self):
        data = b"arm64 library"
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "bridge.har"
            name = "package/libs/arm64-v8a/libskikobridge.so"
            self.archive(path, [(name, data)])
            self.assertEqual(data, read_archive_library(path, name, hashlib.sha256(data).hexdigest()))

    def test_duplicate_archive_entry_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "bridge.har"
            name = "package/libs/arm64-v8a/libskikobridge.so"
            self.archive(path, [(name, b"one"), (name, b"two")])
            with self.assertRaisesRegex(ValueError, "one regular"):
                read_archive_library(path, name, hashlib.sha256(b"one").hexdigest())

    def test_link_member_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "bridge.har"
            name = "package/libs/arm64-v8a/libskikobridge.so"
            with tarfile.open(path, "w:gz") as archive:
                member = tarfile.TarInfo(name)
                member.type = tarfile.SYMTYPE
                member.linkname = "another.so"
                archive.addfile(member)
            with self.assertRaisesRegex(ValueError, "one regular"):
                read_archive_library(path, name, hashlib.sha256(b"").hexdigest())

    def test_undefined_and_hidden_symbols_do_not_count(self):
        rows = "\n".join((
            "1: 00000010 12 FUNC GLOBAL DEFAULT 4 expected",
            "2: 00000000 0 FUNC GLOBAL DEFAULT UND missing",
            "3: 00000020 12 FUNC GLOBAL HIDDEN 4 hidden",
            "4: 00000030 12 OBJECT GLOBAL DEFAULT 4 object",
        ))
        self.assertEqual({"expected"}, defined_functions(rows))

    def test_all_five_symbols_and_both_libraries_required(self):
        from skiko_compat import EXPECTED_EXPORTS, SKIA_EXPORTS, BRIDGE_EXPORTS
        rows = "\n".join(
            f"{i}: 00000010 12 FUNC GLOBAL DEFAULT 4 {name}"
            for i, name in enumerate(sorted(EXPECTED_EXPORTS))
        )
        imports = "\n".join(
            f"{i}: 00000000 0 FUNC GLOBAL DEFAULT UND {name}"
            for i, name in enumerate(sorted(SKIA_EXPORTS | BRIDGE_EXPORTS), start=100)
        )
        needed = "\n".join(
            f"0x0001 (NEEDED) Shared library: [{name}]"
            for name in ("libskia.so", "libskikobridge.so")
        )
        verify_linkage(rows + "\n" + imports, needed)
        with self.assertRaisesRegex(ValueError, "missing compatibility export"):
            verify_linkage("\n".join(rows.splitlines()[:-1]) + "\n" + imports, needed)
        with self.assertRaisesRegex(ValueError, "missing real supplier import"):
            verify_linkage(rows, needed)
        with self.assertRaisesRegex(ValueError, "missing direct supplier"):
            verify_linkage(rows + "\n" + imports, needed.splitlines()[0])


if __name__ == "__main__":
    unittest.main()
