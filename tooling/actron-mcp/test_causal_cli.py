"""Exercise the shared causal reader through a real SDK-free CLI process."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from test_causal_source import receipt, record

CLI = Path(__file__).with_name("cli.py")


def invoke(path, *args):
    return subprocess.run([sys.executable, "-S", str(CLI), "--causal-fixture", str(path), *args],
                          capture_output=True, text=True, timeout=10)


class CausalCliTest(unittest.TestCase):
    def assert_json(self, result, code=0):
        self.assertEqual(code, result.returncode, result.stderr)
        self.assertEqual("", result.stderr)
        return json.loads(result.stdout)

    def test_exact_cursors_gaps_and_missing_are_distinct(self):
        high = 9007199254740992
        top = str(2**63 - 1)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            path.write_text(json.dumps(receipt(record(str(high)), record(str(high+1)), through=top)))
            info = self.assert_json(invoke(path, "list"))
            self.assertEqual("offline_synthetic_decisions", info["mode"])
            self.assertEqual("synthetic-causal-search", info["machines"][0]["instance"])
            page = self.assert_json(invoke(path, "trace", "--after", str(high-1), "--limit", "1"))
            self.assertEqual(str(high), page["next_after"])
            self.assertFalse(page["complete"])
            self.assertEqual(str(high), page["events"][0]["event"]["sequence"])
            tail = self.assert_json(invoke(path, "trace", "--after", page["next_after"]))
            self.assertEqual(top, tail["next_after"])
            self.assertEqual(str(high+1), tail["events"][0]["event"]["sequence"])
            self.assertEqual([{"first": str(high+2), "last": top}], tail["gaps"])
            decision = self.assert_json(invoke(path, "explain", str(high+1)))
            self.assertEqual(str(high+1), decision["event"]["sequence"])
            self.assertEqual("ignored:NoTransition", decision["event"]["outcome"])
            self.assertEqual([{"transition": 3, "result": "false"}], decision["event"]["guards"])
            missing = self.assert_json(invoke(path, "explain", str(high-1)))
            self.assertEqual({"mode": "offline_synthetic_decisions", "kind": "not_retained",
                              "sequence": str(high-1), "through": top}, missing)
            for args in (("explain", "01"), ("explain", str(2**63)), ("trace", "--limit", "65"),
                         ("trace", "--after", str(2**63)), ("regression",), ("verify",)):
                self.assertEqual({"error": "operation_rejected"}, self.assert_json(invoke(path, *args), 2))

    def test_missing_ancestor_does_not_become_complete(self):
        child = record("3") | {
            "actron.root.sequence": "2", "actron.root.input": "2",
            "actron.trace": "synthetic-causal-search/2", "actron.parent.sequence": "2",
            "actron.parent.input": "2", "actron.parent.store": "synthetic-causal-search",
            "actron.input.kind": "command-result", "actron.command": "1",
        }
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            path.write_text(json.dumps(receipt(child, through="3")))
            decision = self.assert_json(invoke(path, "explain", "3"))
            self.assertEqual(["2"], decision["missing_ancestors"])
            self.assertFalse(decision["lineage_complete"])

    def test_invalid_receipt_does_not_expose_payload_or_path(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "PRIVATE-FILE.json"
            path.write_text(json.dumps(receipt(record() | {"actron.context": "PRIVATE-PAYLOAD"})))
            result = invoke(path, "list")
            self.assertEqual({"error": "causal_receipt_rejected"}, self.assert_json(result, 2))
            self.assertNotIn("PRIVATE", result.stdout + result.stderr)
            path.unlink()
            self.assertEqual({"error": "causal_receipt_rejected"}, self.assert_json(invoke(path, "list"), 2))

    def test_host_arguments_cannot_select_a_second_mode(self):
        result = invoke("unused.json", "--host-main", "owner.Host", "list")
        self.assertEqual(2, result.returncode)
        self.assertEqual({"error": "operation_rejected"}, self.assert_json(result, 2))
