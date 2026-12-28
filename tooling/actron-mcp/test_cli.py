"""Exercise the local CLI without site packages or the MCP SDK."""
import json
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import subprocess
import sys
import unittest
import tempfile
from unittest.mock import patch

from cli import main
from test_bug_source import typed, history

CLI = Path(__file__).with_name("cli.py")


def invoke(*args):
    return subprocess.run([sys.executable, "-S", str(CLI), *args], capture_output=True, text=True, timeout=10)


class CliTest(unittest.TestCase):
    def test_help_without_mcp(self):
        result = invoke("--help")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("verify", result.stdout)

    def test_admission_error_is_structured_without_path(self):
        result = invoke("--artifact", "PRIVATE-ABSENT-FILE", "--classpath", "PRIVATE-CP",
                        "--host-main", "owner.Host", "verify")
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertEqual(json.loads(result.stdout), {"error": "artifact_not_regular"})
        self.assertNotIn("PRIVATE", result.stdout + result.stderr)

    def test_invalid_host_rejected_without_launch(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "artifact.json"
            path.write_text("{}")
            result = invoke("--artifact", str(path), "--classpath", "not-used", "--host-main=-Xmx", "list")
            self.assertEqual(result.returncode, 2)
            self.assertEqual(json.loads(result.stdout), {"error": "invalid_host_main"})


    def read_report(self, report, *operation):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "artifact.json"
            path.write_text("{}")
            args = [str(CLI), "--artifact", str(path), "--classpath", "trusted-test-host",
                    "--host-main", "owner.Host", *operation]
            output = StringIO()
            with patch("sys.argv", args), patch("bug_source.subprocess.run") as launch, redirect_stdout(output):
                launch.return_value.stdout = json.dumps(report).encode()
                code = main()
            return code, json.loads(output.getvalue())

    def test_verify_exit_distinguishes_match_divergence_and_view_only(self):
        report = typed()
        self.assertEqual(self.read_report(report, "verify"), (0, {
            "capability": "typed_replay", "checks": report["checks"], "step_count": 1,
        }))
        report["checks"] = [{
            "label": "candidate", "status": "diverged", "position": 0,
            "recorded": {"count": 1}, "actual": {"count": 0},
            "recorded_outcome": "handled", "actual_outcome": "handled",
            "categories": ["context"], "identical_projection": False,
        }]
        code, result = self.read_report(report, "verify")
        self.assertEqual(code, 1)
        self.assertEqual(result["checks"], report["checks"])
        self.assertEqual(self.read_report(history(), "verify"), (2, {"error": "operation_rejected"}))

    def test_regression_requires_typed_explicit_oracle(self):
        for report in (typed(), history()):
            self.assertEqual(self.read_report(report, "regression"), (2, {"error": "operation_rejected"}))
        self.assertEqual(self.read_report(history(), "step", "1"), (2, {"error": "operation_rejected"}))


if __name__ == "__main__":
    unittest.main()
