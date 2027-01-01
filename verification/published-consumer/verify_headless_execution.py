"""Require actual independent headless consumer test results on executable CI hosts."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

from platforms import ADDITIONAL

COUNTER_TESTS = {
    "dispatchesThroughPublishedMachineStore",
    "dispatchesAndLogsThroughPublishedMachineStore",
}
DECOMPOSE_TEST = "retainsMachineAcrossComponentsAndClosesItWithKeeper"


def verify(root: Path, target: str) -> int:
    _, _, runnable, decompose = ADDITIONAL[target]
    if not runnable:
        raise ValueError(f"{target} is a compile-only profile")
    task = "wasmWasiNodeTest" if target == "wasmWasi" else f"{target}Test"
    expected = COUNTER_TESTS | ({DECOMPOSE_TEST} if decompose else set())
    found = set()
    for report in sorted((root / task).glob("TEST-*.xml")):
        for case in ET.parse(report).getroot().iter("testcase"):
            name = case.attrib.get("name", "").split("[", 1)[0]
            if not name or name in found or any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                raise ValueError(f"{target}: missing, duplicate or unsuccessful test {name!r}")
            found.add(name)
    if not expected <= found:
        raise ValueError(f"{target}: missing executed tests: {sorted(expected - found)}")
    return len(found)


if __name__ == "__main__":
    try:
        count = verify(Path(sys.argv[1]), sys.argv[2])
    except (ValueError, KeyError, ET.ParseError) as error:
        sys.exit(str(error))
    print(f"Published {sys.argv[2]} consumer execution verified: {count} completed tests")
