"""Compare two bounded search-fixture exports, not application recordings."""

import argparse
import json
from pathlib import Path


SCHEMA = "actron-search-observations/v1"
KEYS = ("scenario", "step", "time-ms", "input")
FIELDS = ("active", "domain-revision", "outcome", "commands", "pending-timers-ms", "guards")
HEADER = "\t".join(KEYS + FIELDS)
EXPECTED_STEPS = (
    ("stale-reply", "0", "0", "Start"),
    ("stale-reply", "1", "350", "Found(1)"),
    ("current-reply", "0", "0", "Start"),
    ("current-reply", "1", "350", "Found(2)"),
)
MAX_BYTES = 16_384


def parse_observations(data):
    """Reject incompatible inputs; explicitly retain absent and incomplete frames."""
    if len(data) > MAX_BYTES:
        raise ValueError("fixture export exceeds its bound")
    lines = data.decode("utf-8").splitlines()
    if lines[:2] != [SCHEMA, HEADER]:
        raise ValueError("fixture schema or columns differ")
    order = {step: ordinal for ordinal, step in enumerate(EXPECTED_STEPS)}
    frames = {}
    last = -1
    for line in lines[2:]:
        columns = line.split("\t")
        key = tuple(columns[:len(KEYS)])
        ordinal = order.get(key, -1)
        if ordinal <= last:
            raise ValueError("duplicate, unknown or out-of-order fixture step")
        last = ordinal
        if columns[len(KEYS):] == ["incomplete"]:
            frames[key] = None
        elif len(columns) == len(KEYS) + len(FIELDS):
            fields = dict(zip(FIELDS, columns[len(KEYS):]))
            if not fields["active"] or not fields["domain-revision"].isdigit():
                raise ValueError("invalid observed state or revision")
            if fields["outcome"] != "handled" and not fields["outcome"].startswith("ignored:"):
                raise ValueError("invalid observed outcome")
            frames[key] = fields
        else:
            raise ValueError("invalid fixture row width")
    return frames


def compare(before, after):
    """Only compare the jointly observed prefix of each scenario."""
    first = None
    missing = []
    interrupted = set()
    for key in EXPECTED_STEPS:
        context = dict(zip(KEYS, key))
        if before.get(key) is None:
            missing.append({"side": "before", **context})
            interrupted.add(key[0])
        if after.get(key) is None:
            missing.append({"side": "after", **context})
            interrupted.add(key[0])
        if key[0] in interrupted or first is not None:
            continue
        changes = {
            field: {"before": before[key][field], "after": after[key][field]}
            for field in FIELDS
            if before[key][field] != after[key][field]
        }
        if changes:
            first = {**context, "changes": changes}
    return {
        "status": "incomplete" if missing else "different" if first else "equal",
        "first_difference": first,
        "missing": missing,
    }


def read_observations(path):
    with path.open("rb") as stream:
        return parse_observations(stream.read(MAX_BYTES + 1))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    args = parser.parse_args()
    try:
        report = compare(read_observations(args.before), read_observations(args.after))
    except (OSError, ValueError):
        report = {"status": "not-comparable", "first_difference": None, "missing": []}
    print(json.dumps(report, indent=2))
    return 2 if report["status"] in {"not-comparable", "incomplete"} else 0


if __name__ == "__main__":
    raise SystemExit(main())
