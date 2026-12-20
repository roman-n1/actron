"""Host-only checks for SDK preflight; these do not run the OHOS compiler."""

import json
from pathlib import Path
import tempfile
import unittest

from build_ovcompose import check_sdk, inspect_build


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


if __name__ == "__main__":
    unittest.main()
