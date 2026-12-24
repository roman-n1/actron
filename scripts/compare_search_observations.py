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
EXPECTATION_SCHEMA = "actron-expected-search-differences/v1"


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


def differences(before, after):
    """Collect all differences over jointly observed scenario prefixes."""
    observed = []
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
        if key[0] in interrupted:
            continue
        changes = {
            field: {"before": before[key][field], "after": after[key][field]}
            for field in FIELDS
            if before[key][field] != after[key][field]
        }
        if changes:
            observed.append({**context, "changes": changes})
    return observed, missing


def compare(before, after):
    observed, missing = differences(before, after)
    return {
        "status": "incomplete" if missing else "different" if observed else "equal",
        "first_difference": observed[0] if observed else None,
        "missing": missing,
    }


def _deduplicate_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate key in expectation")
        result[key] = value
    return result


def read_expectations(path):
    with path.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("expectation exceeds its bound")
    document = json.loads(raw, object_pairs_hook=_deduplicate_object)
    if (not isinstance(document, dict) or set(document) != {"schema", "differences"}
            or document["schema"] != EXPECTATION_SCHEMA):
        raise ValueError("invalid expectation schema")
    entries = document["differences"]
    if not isinstance(entries, list) or not 1 <= len(entries) <= len(EXPECTED_STEPS):
        raise ValueError("invalid expectation count")
    reviewed = {}
    for entry in entries:
        if not isinstance(entry, dict) or set(entry) != {*KEYS, "reason", "changes"}:
            raise ValueError("invalid expected difference")
        if not all(isinstance(entry[name], str) for name in (*KEYS, "reason")) or not entry["reason"].strip():
            raise ValueError("the identity and review reason must be text")
        key = tuple(entry[name] for name in KEYS)
        if key not in EXPECTED_STEPS or key in reviewed:
            raise ValueError("expected differences must identify distinct known steps")
        deltas = entry["changes"]
        if not isinstance(deltas, dict) or not deltas or not set(deltas) <= set(FIELDS):
            raise ValueError("unknown or empty expected fields")
        for delta in deltas.values():
            if (not isinstance(delta, dict) or set(delta) != {"before", "after"}
                    or not all(isinstance(delta[side], str) for side in ("before", "after"))
                    or delta["before"] == delta["after"]):
                raise ValueError("expected field needs differing exact values")
        reviewed[key] = entry
    return reviewed


def review(before, after, expectations):
    observed, missing = differences(before, after)
    remaining = dict(expectations)
    approved, unexpected = [], []
    for drift in observed:
        key = tuple(drift[field] for field in KEYS)
        expected = remaining.get(key)
        if expected is not None and drift["changes"] == expected["changes"]:
            approved.append({**drift, "reason": expected["reason"]})
            del remaining[key]
        else:
            unexpected.append(drift)
    return {
        "status": "incomplete" if missing else "mismatch" if unexpected or remaining else "expected",
        "first_difference": observed[0] if observed else None,
        "missing": missing,
        "approved": approved,
        "unexpected": unexpected,
        "missing_expected": list(remaining.values()),
    }


def read_observations(path):
    with path.open("rb") as stream:
        return parse_observations(stream.read(MAX_BYTES + 1))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--expect", type=Path, help="review exact intended fixture differences")
    args = parser.parse_args()
    try:
        before, after = read_observations(args.before), read_observations(args.after)
        if args.expect is not None:
            report = review(before, after, read_expectations(args.expect))
        else:
            report = compare(before, after)
    except (OSError, ValueError):
        report = {"status": "not-comparable", "first_difference": None, "missing": []}
    print(json.dumps(report, indent=2))
    if report["status"] in {"not-comparable", "incomplete"}:
        return 2
    return 1 if report["status"] == "mismatch" else 0


if __name__ == "__main__":
    raise SystemExit(main())
