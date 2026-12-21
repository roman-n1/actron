from io import BytesIO
import unittest
import warnings
import zipfile

from build_ovcompose import verify_packaged_libraries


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


if __name__ == "__main__":
    unittest.main()
