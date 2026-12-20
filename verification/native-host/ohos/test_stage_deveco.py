"""Host-only tests; synthetic ELF fixtures cannot be run as OHOS libraries."""

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile

SCRIPT = Path(__file__).with_name("stage_deveco.py").resolve()
HAP_SCRIPT = SCRIPT.with_name("verify_hap.py")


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


    def pack_hap(self, *, payloads=None, profile=None):
        stage = self.run_stager()
        self.assertEqual(stage.returncode, 0, stage.stderr)
        if profile is None:
            profile = {
                "app": {
                    "bundleName": "io.github.romann1.actronsmoke",
                    "compileSdkVersion": "5.0.3.135",
                    "targetAPIVersion": 15,
                    "minAPIVersion": 12,
                },
                "module": {"type": "entry", "name": "entry", "mainElement": "EntryAbility"},
            }
        libs = self.result / "entry" / "libs" / "arm64-v8a"
        if payloads is None:
            payloads = {f"libs/arm64-v8a/{file.name}": file.read_bytes() for file in libs.iterdir()}
        hap = self.root / "example.hap"
        with zipfile.ZipFile(hap, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("module.json", json.dumps(profile))
            for name, payload in payloads.items():
                archive.writestr(name, payload)
        return hap

    def run_hap_verifier(self, hap):
        return subprocess.run(
            [sys.executable, str(HAP_SCRIPT), "--hap", str(hap), "--overlay", str(self.result)],
            text=True, capture_output=True,
        )

    def test_hap_reports_exact_libraries_and_distinct_sdk_versions(self):
        hap = self.pack_hap()
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 0, checked.stderr)
        self.assertIn("installation and execution were not tested", checked.stderr)
        evidence = json.loads(checked.stdout)
        self.assertEqual(evidence["abi"], "arm64-v8a")
        self.assertEqual(evidence["bundleName"], "io.github.romann1.actronsmoke")
        self.assertEqual(evidence["moduleName"], "entry")
        self.assertEqual(evidence["mainElement"], "EntryAbility")
        self.assertEqual(evidence["compileSdkVersion"], "5.0.3.135")
        self.assertEqual(evidence["targetAPIVersion"], 15)
        self.assertEqual(evidence["minAPIVersion"], 12)
        self.assertEqual(evidence["hapSha256"], hashlib.sha256(hap.read_bytes()).hexdigest())
        for name, reported_digest in evidence["nativeSha256"].items():
            self.assertEqual(reported_digest, hashlib.sha256((self.native / name).read_bytes()).hexdigest())
        self.assertEqual(set(evidence["nativeSha256"]), {"libactron_smoke.so", "libactron_smoke_napi.so"})

    def test_hap_rejects_replaced_actron_binary(self):
        hap = self.pack_hap(payloads={
            "libs/arm64-v8a/libactron_smoke.so": (self.native / "libactron_smoke.so").read_bytes() + b"changed",
            "libs/arm64-v8a/libactron_smoke_napi.so": (self.native / "libactron_smoke_napi.so").read_bytes(),
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("packaged bytes differ", checked.stderr)

    def test_hap_rejects_libraries_in_the_wrong_abi(self):
        hap = self.pack_hap(payloads={
            "libs/x86_64/libactron_smoke.so": (self.native / "libactron_smoke.so").read_bytes(),
            "libs/arm64-v8a/libactron_smoke_napi.so": (self.native / "libactron_smoke_napi.so").read_bytes(),
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("another copy exists outside libs/arm64-v8a", checked.stderr)

    def test_hap_rejects_duplicate_manifest(self):
        hap = self.pack_hap()
        with warnings.catch_warnings(), zipfile.ZipFile(hap, "a") as archive:
            warnings.simplefilter("ignore", UserWarning)
            archive.writestr("module.json", "{}")
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("module.json: expected exactly one archive member", checked.stderr)

    def test_hap_rejects_missing_api_fields(self):
        hap = self.pack_hap(profile={
            "app": {"bundleName": "io.github.romann1.actronsmoke"},
            "module": {"type": "entry", "name": "entry", "mainElement": "EntryAbility"},
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("missing or invalid compileSdkVersion", checked.stderr)


if __name__ == "__main__":
    unittest.main()
