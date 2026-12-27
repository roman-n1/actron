"""Adapter validation tests; actual Kotlin receipt and SDK witness are separate."""
import copy
import json
import os
import subprocess
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from bug_source import BugAdmissionError, BugReader


def typed():
    return {
        "format": "actron.developer.replay/1",
        "capability": "typed_replay",
        "definition": "another-machine",
        "version": "7",
        "origin": "RetainedCheckpoint",
        "steps": [{
            "position": 0, "input": "dispatch", "time": "5ms", "time_ms": "5",
            "outcome": "handled", "before": {"count": 0}, "after": {"count": 1},
        }],
        "checks": [{"label": "recorded", "status": "matched", "count": 1}],
    }


def history():
    return {
        "format": "actron.developer.replay/1", "capability": "view_only",
        "schema": "another-display/1",
        "entries": [{"sequence": "2", "display": {"phase": "ready"}}],
        "known_gaps": [{"first": "1", "last": "1"}],
    }


class BugSourceTest(unittest.TestCase):
    def test_generic_report_and_unknown_session(self):
        reader = BugReader(typed())
        entry = reader.sessions()["sessions"][0]
        self.assertEqual(entry["definition"], "another-machine")
        self.assertEqual(entry["origin"], "RetainedCheckpoint")
        self.assertFalse(reader.has_regression)
        self.assertEqual(reader.step(entry["session"], 0)["kind"], "typed_recorded_step")
        self.assertEqual(reader.verify(entry["session"])["checks"][0]["count"], 1)
        for action in (lambda: reader.verify("unknown"), lambda: reader.step(entry["session"], 1), lambda: reader.regression(entry["session"])):
            with self.assertRaises(ValueError):
                action()

    def test_view_only_cannot_replay_or_generate(self):
        reader = BugReader(history())
        entry = reader.sessions()["sessions"][0]
        self.assertEqual(reader.step(entry["session"], 0)["kind"], "view_only_history_entry")
        for action in (lambda: reader.verify(entry["session"]), lambda: reader.regression(entry["session"])):
            with self.assertRaises(ValueError):
                action()

    def test_owner_supplies_one_explicit_trusted_host_not_artifact_code(self):
        with tempfile.TemporaryDirectory() as directory:
            selected = Path(directory) / "recording.json"
            selected.write_text("{}")
            with patch("bug_source.subprocess.run") as launch:
                with self.assertRaises(ValueError):
                    BugReader.load("developer-test-cp", "-Xmx", selected)
                launch.assert_not_called()
                launch.return_value.stdout = json.dumps(typed()).encode()
                reader = BugReader.load("developer-test-cp", "owner.AppReplayHost", selected)
                self.assertEqual(reader.sessions()["sessions"][0]["definition"], "another-machine")
                self.assertEqual(
                    launch.call_args.args[0],
                    ["java", "-cp", "developer-test-cp", "owner.AppReplayHost", str(selected)],
                )

    def test_explicit_java_launcher_and_sdk_environment_are_forwarded_only_at_startup(self):
        with tempfile.TemporaryDirectory() as directory:
            selected = Path(directory) / "recording.json"
            selected.write_text("{}")
            java = Path(directory) / ("java.exe" if os.name == "nt" else "java")
            java.touch()
            java.chmod(0o700)
            with patch("bug_source.subprocess.run") as launch:
                launch.return_value.stdout = json.dumps(typed()).encode()
                env = {"PATH": "trusted-startup-path"}
                BugReader.load("developer-test-cp", "owner.AppReplayHost", selected, java_executable=java, env=env)
                self.assertEqual(launch.call_args.args[0], [str(java), "-cp", "developer-test-cp", "owner.AppReplayHost", str(selected)])
                self.assertEqual(launch.call_args.kwargs["env"], env)

    def test_safe_failure_stage_does_not_echo_private_host_output(self):
        with tempfile.TemporaryDirectory() as directory:
            selected = Path(directory) / "recording.json"
            selected.write_text("{}")
            with patch("bug_source.subprocess.run") as launch:
                command = ["java", "PRIVATE-CLASSPATH"]
                failures = (
                    (subprocess.CalledProcessError(1, command, stderr=b"Error: Could not find or load main class PRIVATE"), "host_classpath_or_linkage"),
                    (subprocess.CalledProcessError(1, command, stderr=b"UnsupportedClassVersionError: PRIVATE"), "host_jvm_version"),
                    (subprocess.CalledProcessError(7, command, stderr=b"PRIVATE"), "host_nonzero_exit"),
                    (subprocess.CalledProcessError(1, command, stderr=b"Selected artifact not admitted: PRIVATE"), "host_registry_rejected"),
                    (subprocess.TimeoutExpired(command, 30), "host_timeout"),
                    (FileNotFoundError("PRIVATE"), "host_launch_failed"),
                )
                for failure, code in failures:
                    launch.side_effect = failure
                    with self.assertRaises(BugAdmissionError) as caught:
                        BugReader.load("developer-test-cp", "owner.AppReplayHost", selected)
                    self.assertEqual(caught.exception.code, code)
                    self.assertNotIn("PRIVATE", str(caught.exception))
                launch.side_effect = None
                for raw, code in (
                    (b"", "host_empty_report"),
                    (b"too much" * 100000, "host_report_too_large"),
                    (b"PRIVATE invalid json", "host_report_json"),
                    (b'{"private":"PRIVATE"}', "host_report_schema"),
                ):
                    launch.return_value.stdout = raw
                    with self.assertRaises(BugAdmissionError) as caught:
                        BugReader.load("developer-test-cp", "owner.AppReplayHost", selected)
                    self.assertEqual(caught.exception.code, code)
                    self.assertNotIn("PRIVATE", str(caught.exception))

    def test_semantic_categories_are_allowlisted_without_guessing_from_projection(self):
        receipt = typed()
        receipt["checks"] = [{
            "label": "candidate", "status": "diverged", "position": 0,
            "recorded": {"count": 1}, "actual": {"count": 1},
            "recorded_outcome": "handled", "actual_outcome": "handled",
            "categories": ["context"], "identical_projection": True,
        }]
        reader = BugReader(receipt)
        category = reader.verify(reader.sessions()["sessions"][0]["session"])["checks"][0]
        self.assertEqual(category["categories"], ["context"])
        self.assertTrue(category["identical_projection"])
        for update in ({"categories": ["private value"]}, {"identical_projection": False}):
            invalid = copy.deepcopy(receipt)
            invalid["checks"][0].update(update)
            with self.assertRaises(ValueError):
                BugReader(invalid)

    def test_inconsistent_reports_are_rejected(self):
        invalid = []
        bad = typed()
        bad["format"] = "raw-recording"
        invalid.append(bad)
        bad = typed()
        bad["steps"][0]["position"] = 1
        invalid.append(bad)
        bad = typed()
        bad["checks"][0]["count"] = 0
        invalid.append(bad)
        bad = typed()
        bad["regression"] = {"language": "kotlin", "oracle": "fixture", "source": "not allowed without divergence"}
        invalid.append(bad)
        bad = history()
        bad["known_gaps"] = []
        invalid.append(bad)
        bad = history()
        bad["regression"] = {}
        invalid.append(bad)
        for report in invalid:
            with self.assertRaises(ValueError):
                BugReader(copy.deepcopy(report))
