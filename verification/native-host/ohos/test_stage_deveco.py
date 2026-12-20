"""Host-only tests; synthetic ELF fixtures cannot be run as OHOS libraries."""

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("stage_deveco.py").resolve()


class StageDevEcoTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.native = self.root / "native"
        self.native.mkdir()
        self.result = self.root / "overlay"
        self.build("libffrt.z.so", "int ffrt(void) { return 0; }")
        self.build("libhilog_ndk.z.so", "int hilog(void) { return 0; }")
        self.build("libace_napi.z.so", "int napi_register(void) { return 0; }")
        self.make_core()
        self.make_bridge()

    def build(self, name, source, *linker_args, aarch64=False):
        path = self.native / name
        subprocess.run(
            ["cc", "-shared", "-fPIC", "-Wl,--no-undefined", "-Wl,-soname," + name,
             "-x", "c", "-", "-L" + str(self.native), *linker_args, "-o", str(path)],
            input=source, text=True, check=True, capture_output=True,
        )
        if aarch64:
            # Exercise architecture-matching and real dynamic table reads without a platform SDK.
            # Only the ELF e_machine tag is changed; never execute these synthetic binaries.
            raw = bytearray(path.read_bytes())
            assert raw[:6] == b"\x7fELF\x02\x01"
            raw[18:20] = (183).to_bytes(2, "little")
            path.write_bytes(raw)

    def make_core(self, aarch64=True):
        self.build(
            "libactron_smoke.so",
            "int ffrt(void); int hilog(void); int actron_native_smoke(void) { return ffrt() + hilog(); }",
            "-l:libffrt.z.so", "-l:libhilog_ndk.z.so", aarch64=aarch64,
        )

    def make_bridge(self, *extra_flags, aarch64=True, with_napi=True):
        if with_napi:
            source = "int actron_native_smoke(void); int napi_register(void); int runSmoke(void) { return actron_native_smoke() + napi_register(); }"
        else:
            source = "int actron_native_smoke(void); int runSmoke(void) { return actron_native_smoke(); }"
        # Restore the host ELF tag while the host C compiler links the fixture.
        path = self.native / "libactron_smoke.so"
        raw = path.read_bytes()
        path.write_bytes(raw[:18] + (62).to_bytes(2, "little") + raw[20:])
        try:
            self.build("libactron_smoke_napi.so", source, "-lactron_smoke", "-l:libace_napi.z.so", *extra_flags, aarch64=aarch64)
        finally:
            path.write_bytes(raw)

    def run_stager(self):
        return subprocess.run(
            [sys.executable, str(SCRIPT), "--native-dir", str(self.native), "--output", str(self.result)],
            text=True, capture_output=True,
        )

    def check_rejected(self, reason):
        result = self.run_stager()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn(reason, result.stderr)
        self.assertFalse(self.result.exists())
        self.assertEqual(list(self.root.glob(".actron-deveco-*")), [])

    def test_exact_libraries_page_and_types_are_staged(self):
        result = self.run_stager()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("no HAP built or tested", result.stdout)
        libs = self.result / "entry" / "libs" / "arm64-v8a"
        expected = {"libactron_smoke.so", "libactron_smoke_napi.so"}
        self.assertEqual({p.name for p in libs.iterdir()}, expected)
        for name in expected:
            self.assertEqual((libs / name).read_bytes(), (self.native / name).read_bytes())
        main = self.result / "entry" / "src" / "main"
        types = main / "cpp" / "types" / "libactron_smoke_napi"
        package = json.loads((types / "oh-package.json5").read_text())
        self.assertEqual(package["name"], "libactron_smoke_napi.so")
        self.assertTrue((types / package["types"]).is_file())
        self.assertIn("libactron_smoke_napi.so", (main / "ets" / "pages" / "SmokePage.ets").read_text())

    def test_unmatched_core_architecture_is_rejected(self):
        self.make_core(aarch64=False)
        self.check_rejected("libactron_smoke.so: expected an AArch64")

    def test_unmatched_bridge_architecture_is_rejected(self):
        self.make_bridge(aarch64=False)
        self.check_rejected("libactron_smoke_napi.so: expected an AArch64")

    def test_missing_bridge_is_rejected_without_partial_overlay(self):
        (self.native / "libactron_smoke_napi.so").unlink()
        self.check_rejected("missing library")

    def test_bridge_without_ohos_dependency_is_rejected(self):
        self.make_bridge(with_napi=False)
        self.check_rejected("missing Actron or OHOS N-API dependency")

    def test_missing_core_is_rejected_without_partial_overlay(self):
        (self.native / "libactron_smoke.so").unlink()
        self.check_rejected("missing library")

    def test_bridge_with_build_host_search_path_is_rejected(self):
        self.make_bridge("-Wl,-rpath,/temporary/build-host")
        self.check_rejected("package must not require a build-host search path")

    def test_dangling_output_symlink_is_preserved(self):
        target = self.root / "not-created"
        self.result.symlink_to(target, target_is_directory=True)
        result = self.run_stager()
        self.assertEqual(result.returncode, 1)
        self.assertIn("already exists", result.stderr)
        self.assertTrue(self.result.is_symlink())
        self.assertFalse(target.exists())

    def test_existing_output_is_not_modified(self):
        self.result.mkdir()
        marker = self.result / "keep"
        marker.write_text("unchanged")
        result = self.run_stager()
        self.assertEqual(result.returncode, 1)
        self.assertIn("already exists", result.stderr)
        self.assertEqual(list(self.result.iterdir()), [marker])
        self.assertEqual(marker.read_text(), "unchanged")


if __name__ == "__main__":
    unittest.main()
