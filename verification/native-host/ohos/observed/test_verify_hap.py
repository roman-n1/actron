"""The archive checker must reject a stale library even with a valid-looking profile."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import warnings
import zipfile

spec = importlib.util.spec_from_file_location("verify_hap", Path(__file__).with_name("verify-hap.py"))
verify_hap = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify_hap)


class VerifyObservedHapTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.libs = self.root / "libs"
        self.libs.mkdir()
        for name in verify_hap.LIBRARIES:
            (self.libs / name).write_bytes(name.encode())
        self.hap = self.root / "fixture.hap"

    def candidate(self, replace=None, omit=None, duplicate=None):
        entries = {verify_hap.PREFIX + p.name: p.read_bytes() for p in self.libs.iterdir()}
        entries.update({
            "resources/base/profile/main_pages.json": json.dumps({"src": [verify_hap.PAGE]}),
            "module.json": json.dumps({"app": {
                "bundleName": "org.actron.verification.observed",
                "compileSdkType": "OpenHarmony", "minAPIVersion": 26,
                "compileSdkVersion": "26.0.0.38", "apiReleaseType": "Beta",
            }, "module": {"mainElement": "EntryAbility"}}),
            "ets/modules.abc": b"ObservedSmokePage startObserved Actron verified",
        })
        if replace:
            entries.update(replace)
        if omit:
            del entries[omit]
        with zipfile.ZipFile(self.hap, "w") as archive:
            for name, body in entries.items():
                archive.writestr(name, body)
            if duplicate:
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore", UserWarning)
                    archive.writestr(duplicate, entries[duplicate])

    def verify(self):
        with contextlib.redirect_stdout(io.StringIO()):
            verify_hap.verify(self.hap, self.libs)

    def test_exact_input_archive(self):
        self.candidate()
        self.verify()

    def test_wrong_bytes_same_length(self):
        name = "libactron_smoke.so"
        self.candidate(replace={verify_hap.PREFIX + name: b"0" * len(name)})
        with self.assertRaisesRegex(ValueError, "Wrong packaged bytes"):
            self.verify()

    def test_missing_runtime(self):
        self.candidate(omit=verify_hap.PREFIX + "libc++_shared.so")
        with self.assertRaisesRegex(ValueError, "Unexpected native libraries"):
            self.verify()

    def test_unexpected_abi(self):
        self.candidate(replace={"libs/x86_64/libactron_smoke.so": b"wrong abi"})
        with self.assertRaisesRegex(ValueError, "Unexpected native libraries"):
            self.verify()

    def test_duplicate_library(self):
        self.candidate(duplicate=verify_hap.PREFIX + "libactron_observed_napi.so")
        with self.assertRaisesRegex(ValueError, "Duplicate HAP entry"):
            self.verify()

    def test_wrong_page(self):
        self.candidate(replace={"resources/base/profile/main_pages.json": '{"src":["pages/Other"]}'})
        with self.assertRaisesRegex(ValueError, "Unexpected page list"):
            self.verify()

    def test_wrong_platform(self):
        self.candidate(replace={"module.json": json.dumps({"app": {
            "bundleName": "org.actron.verification.observed",
            "compileSdkType": "HarmonyOS", "minAPIVersion": 26,
        }})})
        with self.assertRaisesRegex(ValueError, "Wrong target"):
            self.verify()

    def test_missing_observation_bytecode(self):
        self.candidate(replace={"ets/modules.abc": b"ObservedSmokePage startObserved"})
        with self.assertRaisesRegex(ValueError, "Compiled observation marker missing"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
