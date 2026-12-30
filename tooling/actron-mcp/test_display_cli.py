"""Exercise the closed Inspector receipt with a genuinely SDK-free CLI."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from test_server import receipt

CLI = Path(__file__).with_name("cli.py")


def invoke(path, *args):
    return subprocess.run([sys.executable, "-S", str(CLI), "--display-fixture", str(path), *args],
                          capture_output=True, text=True, timeout=10)


class DisplayCliTest(unittest.TestCase):
    def assert_json(self, result, code=0):
        self.assertEqual(code, result.returncode, result.stderr)
        self.assertEqual("", result.stderr)
        return json.loads(result.stdout)

    def test_exact_display_and_missing_intervals(self):
        data = receipt()
        high = 9007199254740992
        top = 2**63 - 1
        data["delivery"]["through"] = top
        data["frames"] = [
            {"ordinal": high, "phase": "Loading", "active": ["Loading"], "transitions": [4]},
            {"ordinal": high+1, "phase": "Success", "active": ["Success"], "transitions": [6]},
        ]
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            source = json.dumps(data)
            path.write_text(source)
            info = self.assert_json(invoke(path, "list"))
            self.assertEqual({"mode": "offline_recording", "machines": [data["machine"]]}, info)
            state = self.assert_json(invoke(path, "state"))
            self.assertEqual("last_observed", state["kind"])
            self.assertEqual(str(top), state["drained_through"])
            self.assertEqual(str(high+1), state["frame"]["ordinal"])
            self.assertEqual([6], state["frame"]["transitions"])
            first = self.assert_json(invoke(path, "trace", "--after", str(high-1), "--limit", "1"))
            self.assertEqual(str(high), first["next_after"])
            self.assertEqual(str(high), first["frames"][0]["ordinal"])
            self.assertFalse(first["complete"])
            tail = self.assert_json(invoke(path, "trace", "--after", first["next_after"]))
            self.assertEqual(str(high+1), tail["frames"][0]["ordinal"])
            self.assertEqual([{"first": str(high+2), "last": str(top)}], tail["gaps"])
            self.assertEqual(str(top), tail["next_after"])
            self.assertTrue(tail["complete"])
            self.assertEqual(source, path.read_text())

    def test_missing_display_cannot_be_invented_or_replayed(self):
        data = receipt()
        data["frames"] = []
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            path.write_text(json.dumps(data))
            self.assertEqual({"mode": "offline_recording", "drained_through": "6", "kind": "not_observed"},
                             self.assert_json(invoke(path, "state")))
            self.assertEqual([{"first": "1", "last": "6"}], self.assert_json(invoke(path, "trace"))["gaps"])
            for args in (("verify",), ("regression",), ("step", "0"), ("explain", "1"),
                         ("trace", "--after", "01"), ("trace", "--after", "7"), ("trace", "--limit", "65"),
                         ("--host-main", "owner.Host", "list")):
                self.assertEqual({"error": "operation_rejected"}, self.assert_json(invoke(path, *args), 2))

    def test_invalid_receipt_does_not_echo_path_or_payload(self):
        data = receipt()
        data["frames"][0]["raw"] = "PRIVATE-RAW"
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "PRIVATE-FILE.json"
            path.write_text(json.dumps(data))
            invalid = invoke(path, "state")
            self.assertEqual({"error": "display_receipt_rejected"}, self.assert_json(invalid, 2))
            self.assertNotIn("PRIVATE", invalid.stdout + invalid.stderr)
            path.unlink()
            self.assertEqual({"error": "display_receipt_rejected"}, self.assert_json(invoke(path, "list"), 2))

    @unittest.skipUnless(hasattr(os, "mkfifo"), "FIFO is a POSIX special file")
    def test_special_file_rejected_without_waiting(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fifo"
            os.mkfifo(path)
            self.assertEqual({"error": "display_receipt_rejected"}, self.assert_json(invoke(path, "list"), 2))
