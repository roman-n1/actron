"""Host-only checks for SDK preflight; these do not run the OHOS compiler."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from build_ovcompose import check_sdk, inspect_build
from prepare_ovcompose import check_actron_klib, observed_source, HAP_LIBS


class BuildOvComposeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.metadata = self.root / "native/oh-uni-package.json"
        for part in ("sysroot", "llvm/include/libcxx-ohos", "llvm/lib/aarch64-linux-ohos"):
            (self.root / "native" / part).mkdir(parents=True)
        self.metadata.write_text(json.dumps({"apiVersion": 26}), encoding="utf-8")

    def test_requires_explicit_sdk(self):
        with self.assertRaisesRegex(ValueError, "set OHOS_SDK_HOME"):
            check_sdk(None)

    def test_requires_arm64_llvm_directory(self):
        (self.root / "native/llvm/lib/aarch64-linux-ohos").rmdir()
        with self.assertRaisesRegex(ValueError, "missing native/llvm/lib/aarch64-linux-ohos"):
            check_sdk(self.root)

    def test_rejects_older_api(self):
        self.metadata.write_text(json.dumps({"apiVersion": "23"}), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "API 23 is too old"):
            check_sdk(self.root)

    def test_rejects_malformed_metadata(self):
        self.metadata.write_text(json.dumps({"apiVersion": "26-beta"}), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "missing or invalid API level"):
            check_sdk(self.root)

    def test_accepts_documented_layout_and_api(self):
        self.assertEqual(check_sdk(self.root), (self.root.resolve(), 26))
        self.metadata.write_text(json.dumps({"apiVersion": "26"}), encoding="utf-8")
        self.assertEqual(check_sdk(self.root), (self.root.resolve(), 26))

    def test_rejects_missing_fresh_build_output(self):
        with self.assertRaisesRegex(ValueError, "did not produce"):
            inspect_build(self.root, "counter", "readelf")


class SingleRuntimeInputsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.klib = self.root / "actron-statechart.klib"
        self.manifest = (
            "builtins_platform=NATIVE\ncompiler_version=2.4.21-KBA-010\n"
            "native_targets=ohos_arm64\nunique_name=actron-statechart\n"
        )

    def write_manifest(self, content):
        with zipfile.ZipFile(self.klib, "w") as archive:
            archive.writestr("default/manifest", content)

    def test_accepts_matching_manifest(self):
        self.write_manifest(self.manifest)
        check_actron_klib(self.klib)

    def test_wrong_compiler_target_and_name_fail(self):
        for original, replacement in (("2.4.21-KBA-010", "2.4.20-CPF"),
                                      ("ohos_arm64", "linux_arm64"),
                                      ("actron-statechart", "unrelated")):
            with self.subTest(replacement=replacement):
                self.write_manifest(self.manifest.replace(original, replacement))
                with self.assertRaisesRegex(ValueError, "matching OHOS KBA input"):
                    check_actron_klib(self.klib)

    def test_duplicate_target_fails(self):
        self.write_manifest(self.manifest + "native_targets=linux_arm64\n")
        with self.assertRaisesRegex(ValueError, "native_targets"):
            check_actron_klib(self.klib)

    def test_nonarchive_and_missing_source_fail(self):
        self.klib.write_bytes(b"not a KLIB")
        with self.assertRaisesRegex(ValueError, "invalid Actron KLIB archive"):
            check_actron_klib(self.klib)
        with self.assertRaisesRegex(ValueError, "observed NativeHostSmoke"):
            observed_source(self.root / "NativeHostSmoke.kt")

    def test_modified_observed_source_fails(self):
        source = self.root / "NativeHostSmoke.kt"
        source.write_text("private fun runNativeHostSmokeWithObserver() = 0")
        with self.assertRaisesRegex(ValueError, "differs from the verified"):
            observed_source(source)

    def test_single_runtime_rejects_missing_export_and_extra_dso(self):
        folder = self.root / HAP_LIBS
        folder.mkdir(parents=True)
        artifact = folder / "libkn.so"
        artifact.touch()
        header = "Class: ELF64\nData: little endian\nType: DYN\nMachine: AArch64"
        controller = "1: 000000 12 FUNC GLOBAL DEFAULT 12 MainArkUIViewController"
        smoke = "2: 000000 12 FUNC GLOBAL DEFAULT 12 actron_native_smoke_observe"
        with patch("build_ovcompose.run", side_effect=[header, controller]):
            with self.assertRaisesRegex(ValueError, "lacks the observed Actron export"):
                inspect_build(self.root, "actron-klib", "readelf")
        with patch("build_ovcompose.run", side_effect=[header, controller + "\n" + smoke, "NEEDED [libactron_smoke.so]"]):
            with self.assertRaisesRegex(ValueError, "second Actron shared library"):
                inspect_build(self.root, "actron-klib", "readelf")
        (folder / "libactron_smoke.so").touch()
        with patch("build_ovcompose.run", side_effect=[header, controller + "\n" + smoke, ""]):
            with self.assertRaisesRegex(ValueError, "second Actron shared library"):
                inspect_build(self.root, "actron-klib", "readelf")
        (folder / "libactron_smoke.so").unlink()
        with patch("build_ovcompose.run", side_effect=[header, controller + "\n" + smoke, ""]):
            self.assertEqual(inspect_build(self.root, "actron-klib", "readelf"), artifact)


if __name__ == "__main__":
    unittest.main()
