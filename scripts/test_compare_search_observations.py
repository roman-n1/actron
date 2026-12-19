import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import compare_search_observations as observations


def fixture(stale_outcome="ignored:NoTransition"):
    start = ("pending", "2", "handled", "lookup:2", "500", "")
    accepted = ("complete", "2", "handled", "", "", "reply-is-accepted:true")
    rejected = ("pending", "2", stale_outcome, "", "500", "reply-is-accepted:false")
    rows = (start, accepted if stale_outcome == "handled" else rejected, start, accepted)
    return to_bytes(rows)


def to_bytes(rows):
    lines = ["actron-search-observations/v1", "\t".join(observations.KEYS + observations.FIELDS)]
    for key, fields in zip(observations.EXPECTED_STEPS, rows):
        lines.append("\t".join(key + fields))
    return ("\n".join(lines) + "\n").encode()


class CompareSearchObservationsTest(unittest.TestCase):
    def setUp(self):
        self.current = observations.parse_observations(fixture())
        self.legacy = observations.parse_observations(fixture("handled"))

    def test_equal_observations(self):
        self.assertEqual(
            observations.compare(self.current, self.current),
            {"status": "equal", "first_difference": None, "missing": []},
        )

    def test_guard_drift_reports_first_actual_stale_reply_and_all_changed_fields(self):
        report = observations.compare(self.legacy, self.current)
        self.assertEqual(report["status"], "different")
        drift = report["first_difference"]
        self.assertEqual((drift["scenario"], drift["input"], drift["time-ms"]), ("stale-reply", "Found(1)", "350"))
        self.assertEqual(
            drift["changes"],
            {
                "active": {"before": "complete", "after": "pending"},
                "outcome": {"before": "handled", "after": "ignored:NoTransition"},
                "pending-timers-ms": {"before": "", "after": "500"},
                "guards": {"before": "reply-is-accepted:true", "after": "reply-is-accepted:false"},
            },
        )

    def test_missing_either_side_never_compares_that_scenarios_suffix(self):
        for side in ("before", "after"):
            with self.subTest(side=side):
                before, after = dict(self.legacy), dict(self.current)
                target = before if side == "before" else after
                target.pop(observations.EXPECTED_STEPS[0])
                report = observations.compare(before, after)
                self.assertEqual(report["status"], "incomplete")
                self.assertIsNone(report["first_difference"])
                self.assertEqual([frame["side"] for frame in report["missing"]], [side])

    def test_earlier_drift_survives_later_explicit_incomplete_frame(self):
        rows = fixture().splitlines()
        final = b"\t".join(rows[-1].split(b"\t")[:4] + [b"incomplete"])
        incomplete = observations.parse_observations(b"\n".join(rows[:-1] + [final]))
        report = observations.compare(self.legacy, incomplete)
        self.assertEqual(report["status"], "incomplete")
        self.assertEqual(report["first_difference"]["input"], "Found(1)")
        self.assertEqual(report["missing"][0]["input"], "Found(2)")

    def test_incompatible_malformed_and_oversized_exports_are_refused(self):
        data = fixture()
        cases = {
            "schema": data.replace(b"/v1", b"/v8"),
            "time": data.replace(b"\t350\t", b"\t351\t", 1),
            "duplicate": data + data.splitlines()[3] + b"\n",
            "size": b"x" * (observations.MAX_BYTES + 1),
        }
        for name, invalid in cases.items():
            with self.subTest(name=name), self.assertRaises(ValueError):
                observations.parse_observations(invalid)

    def test_missing_file_is_not_comparable_without_reusing_the_candidate(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            candidate = root / "candidate.tsv"
            candidate.write_bytes(fixture())
            result = subprocess.run(
                [sys.executable, observations.__file__, str(root / "absent.tsv"), str(candidate)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(result.returncode, 2)
            self.assertEqual(json.loads(result.stdout)["status"], "not-comparable")


if __name__ == "__main__":
    unittest.main()
