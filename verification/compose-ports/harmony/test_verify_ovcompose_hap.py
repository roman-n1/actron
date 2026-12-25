from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

from build_ovcompose import SINGLE_RUNTIME_LIBRARIES, check_single_runtime_stage, inspect_build, verify_packaged_libraries
from prepare_ovcompose import HAP_LIBS


class VerifyOvComposeHapTest(unittest.TestCase):
    def setUp(self):
        self.bytes = {"libkn.so": b"fresh Compose", "libactron_smoke.so": b"fresh Actron"}

    def verify(self, entries, mode="actron"):
        hap = BytesIO()
        with warnings.catch_warnings(), zipfile.ZipFile(hap, "w") as archive:
            warnings.filterwarnings("ignore", message="Duplicate name:", category=UserWarning)
            for name, value in entries:
                archive.writestr(name, value)
        hap.seek(0)
        return verify_packaged_libraries(hap, lambda name: BytesIO(self.bytes[name]), mode)

    def main_entries(self):
        return [(f"libs/arm64-v8a/{name}", value) for name, value in self.bytes.items()]

    def test_records_both_staged_libraries_and_hap_hash(self):
        report = self.verify(self.main_entries())
        self.assertEqual(set(report["arm64Libraries"]), set(self.bytes))
        self.assertEqual(len(report["hapSha256"]), 64)

    def test_rejects_stale_compose_with_same_size(self):
        row, actron = self.main_entries()
        with self.assertRaisesRegex(ValueError, "packaged libkn.so differs"):
            self.verify([(row[0], row[1].lower()), actron])

    def test_rejects_missing_actron(self):
        with self.assertRaisesRegex(ValueError, "missing staged smoke libraries"):
            self.verify(self.main_entries()[:1])

    def test_rejects_duplicate_and_unexpected_abi(self):
        first, _ = self.main_entries()
        with self.assertRaisesRegex(ValueError, "duplicate smoke library"):
            self.verify(self.main_entries() + [first])
        with self.assertRaisesRegex(ValueError, "unexpected smoke library"):
            self.verify(self.main_entries() + [(first[0].replace("arm64-v8a", "x86_64"), first[1])])

    def test_does_not_confuse_counter_and_actron(self):
        self.assertEqual(self.verify(self.main_entries()[:1], "counter")["mode"], "counter")
        with self.assertRaisesRegex(ValueError, "unexpected smoke library"):
            self.verify(self.main_entries(), "counter")


class SingleRuntimeHapTest(unittest.TestCase):
    verify = VerifyOvComposeHapTest.verify
    main_entries = VerifyOvComposeHapTest.main_entries
    def setUp(self):
        self.bytes = {name: name.encode() for name in SINGLE_RUNTIME_LIBRARIES}

    def test_records_all_five_and_rejects_unexpected_or_wrong_abi(self):
        entries = self.main_entries()
        report = self.verify(entries, "actron-klib")
        self.assertEqual(set(report["arm64Libraries"]), SINGLE_RUNTIME_LIBRARIES)
        for path in ("libs/x86_64/libkn.so", "libs/arm64-v8a/libextra.so",
                     "libs/arm64-v8a/libactron_smoke.so"):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "unexpected"):
                self.verify(entries + [(path, b"unexpected")], "actron-klib")

    def test_all_five_must_match_exactly(self):
        for name in SINGLE_RUNTIME_LIBRARIES:
            with self.subTest(name=name):
                entries = self.main_entries()
                path = f"libs/arm64-v8a/{name}"
                with self.assertRaisesRegex(ValueError, "missing staged smoke libraries"):
                    self.verify([row for row in entries if row[0] != path], "actron-klib")
                with self.assertRaisesRegex(ValueError, "differs from staged"):
                    self.verify([(key, value.lower() if key != path else b"x" * len(value))
                                 for key, value in entries], "actron-klib")

    def test_rejects_duplicate_single_runtime_library(self):
        entries = self.main_entries()
        with self.assertRaisesRegex(ValueError, "duplicate smoke library"):
            self.verify(entries + entries[:1], "actron-klib")


class SingleRuntimeStageTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.stage = self.root / "stage"
        self.stage.mkdir()
        for name in SINGLE_RUNTIME_LIBRARIES:
            (self.stage / name).write_bytes(name.encode())
        self.fresh = self.root / "libkn.so"
        self.fresh.write_bytes(b"libkn.so")
        self.header = "Class: ELF64\nData: little endian\nType: DYN\nMachine: AArch64"

    def test_requires_exact_stage_and_fresh_compose_binary(self):
        with self.assertRaisesRegex(ValueError, "requires --native-stage"):
            check_single_runtime_stage(None, self.fresh, "readelf")
        with patch("build_ovcompose.run", return_value=self.header):
            self.assertEqual(check_single_runtime_stage(self.stage, self.fresh, "readelf"), self.stage)
            self.fresh.write_bytes(b"stale.so")
            with self.assertRaisesRegex(ValueError, "differs from freshly built"):
                check_single_runtime_stage(self.stage, self.fresh, "readelf")
        (self.stage / "libextra.so").touch()
        with self.assertRaisesRegex(ValueError, "exact five"):
            check_single_runtime_stage(self.stage, self.fresh, "readelf")

    def test_each_packaged_library_must_be_arm64(self):
        with patch("build_ovcompose.run", return_value=self.header.replace("AArch64", "X86-64")):
            with self.assertRaisesRegex(ValueError, "not an AArch64"):
                check_single_runtime_stage(self.stage, self.fresh, "readelf")

    def test_counter_cannot_relabel_single_runtime_binary(self):
        folder = self.root / HAP_LIBS
        folder.mkdir(parents=True)
        (folder / "libkn.so").touch()
        controller = "1: 000000 12 FUNC GLOBAL DEFAULT 12 MainArkUIViewController"
        smoke = "2: 000000 12 FUNC GLOBAL DEFAULT 12 actron_native_smoke_observe"
        with patch("build_ovcompose.run", side_effect=[self.header, controller + "\n" + smoke]):
            with self.assertRaisesRegex(ValueError, "counter mode must not contain Actron"):
                inspect_build(self.root, "counter", "readelf")


if __name__ == "__main__":
    unittest.main()
