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
        self.build("libc++_shared.so", "int cxx_runtime(void) { return 0; }")
        self.runtime = self.root / "libc++_shared.so"
        raw = bytearray((self.native / self.runtime.name).read_bytes())
        raw[18:20] = (183).to_bytes(2, "little")
        self.runtime.write_bytes(raw)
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
            "int ffrt(void); int hilog(void); int cxx_runtime(void); int actron_native_smoke(void) { return ffrt() + hilog() + cxx_runtime(); }",
            "-l:libffrt.z.so", "-l:libhilog_ndk.z.so", "-l:libc++_shared.so", aarch64=aarch64,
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
            [sys.executable, str(SCRIPT), "--native-dir", str(self.native), "--cxx-runtime", str(self.runtime), "--output", str(self.result)],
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
        expected = {"libactron_smoke.so", "libactron_smoke_napi.so", "libc++_shared.so"}
        self.assertEqual({p.name for p in libs.iterdir()}, expected)
        for name in expected:
            self.assertEqual((libs / name).read_bytes(), self.expected_bytes(name))
        main = self.result / "entry" / "src" / "main"
        types = main / "cpp" / "types" / "libactron_smoke_napi"
        package = json.loads((types / "oh-package.json5").read_text())
        self.assertEqual(package["name"], "libactron_smoke_napi.so")
        self.assertTrue((types / package["types"]).is_file())
        self.assertIn("libactron_smoke_napi.so", (main / "ets" / "pages" / "SmokePage.ets").read_text())

    def expected_bytes(self, name):
        path = self.runtime if name == self.runtime.name else self.native / name
        return path.read_bytes()

    def test_missing_cxx_runtime_is_rejected(self):
        self.runtime.unlink()
        self.check_rejected("missing library")

    def test_unmatched_cxx_runtime_architecture_is_rejected(self):
        self.runtime.write_bytes((self.native / self.runtime.name).read_bytes())
        self.check_rejected("libc++_shared.so: expected an AArch64")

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
                    "compileSdkType": "OpenHarmony",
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
        self.assertEqual(evidence["compileSdkType"], "OpenHarmony")
        self.assertEqual(evidence["compileSdkVersion"], "5.0.3.135")
        self.assertEqual(evidence["targetAPIVersion"], 15)
        self.assertEqual(evidence["minAPIVersion"], 12)
        self.assertEqual(evidence["hapSha256"], hashlib.sha256(hap.read_bytes()).hexdigest())
        for name, reported_digest in evidence["nativeSha256"].items():
            self.assertEqual(reported_digest, hashlib.sha256(self.expected_bytes(name)).hexdigest())
        self.assertEqual(set(evidence["nativeSha256"]), {"libactron_smoke.so", "libactron_smoke_napi.so", "libc++_shared.so"})

    def hap_payloads(self):
        return {f"libs/arm64-v8a/{name}": self.expected_bytes(name) for name in ("libactron_smoke.so", "libactron_smoke_napi.so", "libc++_shared.so")}

    def test_hap_rejects_missing_cxx_runtime(self):
        payloads = self.hap_payloads()
        del payloads["libs/arm64-v8a/libc++_shared.so"]
        checked = self.run_hap_verifier(self.pack_hap(payloads=payloads))
        self.assertEqual(checked.returncode, 1)
        self.assertIn("libc++_shared.so: expected exactly one archive member", checked.stderr)

    def test_hap_rejects_replaced_cxx_runtime(self):
        payloads = self.hap_payloads()
        payloads["libs/arm64-v8a/libc++_shared.so"] += b"changed"
        checked = self.run_hap_verifier(self.pack_hap(payloads=payloads))
        self.assertEqual(checked.returncode, 1)
        self.assertIn("packaged bytes differ", checked.stderr)

    def test_hap_rejects_replaced_actron_binary(self):
        payloads = self.hap_payloads()
        payloads["libs/arm64-v8a/libactron_smoke.so"] += b"changed"
        hap = self.pack_hap(payloads=payloads)
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("packaged bytes differ", checked.stderr)

    def test_hap_rejects_libraries_in_the_wrong_abi(self):
        payloads = self.hap_payloads()
        payloads["libs/x86_64/libactron_smoke.so"] = payloads.pop("libs/arm64-v8a/libactron_smoke.so")
        hap = self.pack_hap(payloads=payloads)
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

    def test_hap_rejects_unknown_sdk_type(self):
        hap = self.pack_hap(profile={
            "app": {"bundleName": "io.github.romann1.actronsmoke", "compileSdkType": "Unknown"},
            "module": {"type": "entry", "name": "entry", "mainElement": "EntryAbility"},
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("expected HarmonyOS or OpenHarmony compileSdkType", checked.stderr)

    def test_hap_keeps_harmonyos_type_distinct(self):
        hap = self.pack_hap(profile={
            "app": {
                "bundleName": "io.github.romann1.actronsmoke", "compileSdkType": "HarmonyOS",
                "compileSdkVersion": "6.1.1.125", "targetAPIVersion": 60101024, "minAPIVersion": 60101024,
            },
            "module": {"type": "entry", "name": "entry", "mainElement": "EntryAbility"},
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 0, checked.stderr)
        self.assertEqual(json.loads(checked.stdout)["compileSdkType"], "HarmonyOS")

    def test_hap_rejects_missing_api_fields(self):
        hap = self.pack_hap(profile={
            "app": {"bundleName": "io.github.romann1.actronsmoke", "compileSdkType": "OpenHarmony"},
            "module": {"type": "entry", "name": "entry", "mainElement": "EntryAbility"},
        })
        checked = self.run_hap_verifier(hap)
        self.assertEqual(checked.returncode, 1)
        self.assertIn("missing or invalid compileSdkVersion", checked.stderr)


if __name__ == "__main__":
    unittest.main()
