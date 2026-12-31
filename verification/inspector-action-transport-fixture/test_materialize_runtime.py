import json
from pathlib import Path
import shutil
import unittest

from materialize_runtime import (CHECKOUT, MANIFEST, MARKER, OVERLAY_NAMES, expected_snapshot, git,
                                 materialize, private_root, relative_path, validate_revision, verify)


class SourceCompositionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.revision = git("rev-parse", "HEAD").decode().strip()
        cls.root = materialize(cls.revision)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.root)

    def test_exact_snapshot_and_source_identity(self):
        count = verify(self.root, self.revision)
        manifest = json.loads((self.root / MANIFEST).read_text())
        self.assertGreater(count, 100)
        self.assertEqual(self.revision, manifest["revision"])
        self.assertEqual(0, sum(entry["origin"] == "git" and not entry["blob"] for entry in manifest["entries"]))
        self.assertEqual(2, sum(entry["origin"] == "fixture" for entry in manifest["entries"]))

    def test_opt_in_overlays_are_exact_and_cannot_pass_as_ordinary_snapshot(self):
        root = materialize(self.revision, actions=True)
        try:
            count = verify(root, self.revision, actions=True)
            manifest = json.loads((root / MANIFEST).read_text())
            edited = [entry for entry in manifest["entries"] if entry["origin"] == "overlay"]
            self.assertEqual(OVERLAY_NAMES, {Path(entry["path"]).name for entry in edited})
            self.assertGreater(count, 100)
            self.assertTrue(all(entry["blob"] for entry in edited))
            with self.assertRaises(ValueError):
                verify(root, self.revision)  # No silent debug substitution.
            path = root / edited[0]["path"]
            data = path.read_bytes()
            path.chmod(0o600)
            path.write_bytes(data + b"\n// changed overlay\n")
            with self.assertRaisesRegex(ValueError, "Source bytes differ"):
                verify(root, self.revision, actions=True)
        finally:
            shutil.rmtree(root)

    def test_p0_source_exactness_and_overlay_drift(self):
        root = materialize(self.revision, actions=True)
        try:
            manifest = json.loads((root / MANIFEST).read_text())
            self.assertEqual(6, sum(entry["origin"] == "p0-overlay" for entry in manifest["entries"]))
            self.assertEqual(5, sum(entry["origin"] == "p0-git" for entry in manifest["entries"]))
            entry = next(entry for entry in manifest["entries"] if entry["origin"] == "p0-overlay")
            path = root / entry["path"]
            data = path.read_bytes()
            path.chmod(0o600)
            path.write_bytes(data + b"\n// changed protected endpoint\n")
            with self.assertRaisesRegex(ValueError, "Source bytes differ"):
                verify(root, self.revision, actions=True)
        finally:
            shutil.rmtree(root)

    def test_overlay_fails_closed_on_different_committed_core(self):
        # The previous receipt prototype predates the real #307 timeout fix. Never silently
        # copy that old MachineStore, even when its other receipt seam files match.
        with self.assertRaisesRegex(ValueError, "Original overlay source drift"):
            expected_snapshot("de2fba73549dee5b3abda3b5c07cdd073de5a6f9", actions=True)

    def test_path_escape_and_checkout_root_are_denied(self):
        for path in ("../escape.kt", "src/../../escape.kt", "/absolute.kt", "src//double.kt", "src/./dot.kt", "src\\windows.kt"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                relative_path(path)
        with self.assertRaises(ValueError):
            private_root(CHECKOUT)
        with self.assertRaisesRegex(ValueError, "exact full commit"):
            validate_revision("main")

    def test_exact_manifest_and_harmless_marker_drift_fail_closed(self):
        marker = self.root / MARKER
        original = marker.read_bytes()
        try:
            marker.chmod(0o600)
            marker.write_bytes(original + b"\n// synthetic marker drift\n")
            with self.assertRaisesRegex(ValueError, "Source bytes differ"):
                verify(self.root, self.revision)
        finally:
            marker.write_bytes(original)
            marker.chmod(0o400)
        manifest = self.root / MANIFEST
        original_manifest = manifest.read_bytes()
        try:
            manifest.chmod(0o600)
            altered = json.loads(original_manifest)
            altered["entries"][0]["path"] = "../escape.kt"
            manifest.write_text(json.dumps(altered))
            with self.assertRaisesRegex(ValueError, "manifest differs"):
                verify(self.root, self.revision)
        finally:
            manifest.write_bytes(original_manifest)
            manifest.chmod(0o400)
        verify(self.root, self.revision)

    def test_linked_source_entry_rejected_without_following_it(self):
        link = self.root / "linked-marker.kt"
        target = self.root / MARKER
        try:
            link.symlink_to(target)
            with self.assertRaisesRegex(ValueError, "Linked source snapshot entry"):
                verify(self.root, self.revision)
        finally:
            link.unlink()
        self.assertTrue(target.is_file())
        verify(self.root, self.revision)


if __name__ == "__main__":
    unittest.main()
