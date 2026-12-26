import json
from pathlib import Path
import tempfile
import unittest

from summarize_android_device_tests import summarize


class SummarizeAndroidDeviceTestsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def test_only_failed_and_errored_cases_are_reported(self):
        (self.root / "TEST-device.xml").write_text(
            '<testsuite><testcase classname="Weather" name="pass"/>'
            '<testcase classname="Weather" name="skip"><skipped/></testcase>'
            '<testcase classname="Weather" name="retry"><failure type="AssertionError" message="expected result"/></testcase>'
            '<testcase classname="Weather" name="setup"><error type="RuntimeException">setup failed\ntrace</error></testcase>'
            '</testsuite>'
        )
        lines = []
        summarize([self.root], lines.append)
        records = [json.loads(line.partition(": ")[2]) for line in lines if line.startswith("Android device test failed:")]
        self.assertEqual(["retry", "setup"], [record["test"] for record in records])
        self.assertEqual(["failure", "error"], [record["kind"] for record in records])
        self.assertEqual(["expected result", "setup failed"], [record["message"] for record in records])
        self.assertIn("Android test reports: 1; failure/error records: 2", lines)

    def test_missing_or_malformed_report_does_not_invent_test_failure(self):
        (self.root / "TEST-broken.xml").write_text("<testsuite")
        lines = []
        summarize([self.root / "absent", self.root], lines.append)
        self.assertTrue(any("Unreadable Android test report" in line for line in lines))
        self.assertIn("Android test reports: 0; failure/error records: 0", lines)
        self.assertIn("No named failures in the available XML; inspect the emulator and Gradle logs.", lines)

    def test_message_is_bounded_and_workflow_command_text_is_escaped(self):
        (self.root / "TEST-device.xml").write_text(
            '<testsuite><testcase classname="Weather" name="retry">'
            '<failure message="first&#10;::warning::' + "x" * 500 + '"/></testcase></testsuite>'
        )
        lines = []
        summarize([self.root], lines.append)
        failure = lines[0]
        self.assertNotIn("\n", failure)
        self.assertEqual(400, len(json.loads(failure.partition(": ")[2])["message"]))


if __name__ == "__main__":
    unittest.main()
