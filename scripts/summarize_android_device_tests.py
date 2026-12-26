"""Show named instrumentation failures when the Gradle console only links XML reports."""

import argparse
import json
from pathlib import Path
import xml.etree.ElementTree as ET


def summarize(roots, emit=print):
    failures = 0
    reports = 0
    for root in roots:
        for report in sorted(root.rglob("TEST-*.xml")):
            if not report.is_file() or report.is_symlink():
                continue
            try:
                suite = ET.parse(report).getroot()
            except (OSError, ET.ParseError) as error:
                emit(f"Unreadable Android test report {report}: {type(error).__name__}")
                continue
            reports += 1
            for case in suite.iter("testcase"):
                for result in case:
                    if result.tag not in ("failure", "error"):
                        continue
                    message = result.get("message") or (result.text or "").strip().split("\n", 1)[0]
                    # JSON keeps multiline messages and workflow-command-like text on a single log line.
                    detail = {
                        "class": case.get("classname", ""),
                        "test": case.get("name", ""),
                        "kind": result.tag,
                        "type": result.get("type", ""),
                        "message": message[:400],
                    }
                    emit("Android device test failed: " + json.dumps(detail, ensure_ascii=False))
                    failures += 1
    emit(f"Android test reports: {reports}; failure/error records: {failures}")
    if not failures:
        emit("No named failures in the available XML; inspect the emulator and Gradle logs.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roots", nargs="+", type=Path)
    args = parser.parse_args()
    summarize(args.roots)


if __name__ == "__main__":
    main()
