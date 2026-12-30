"""Local, SDK-free reads of one explicitly selected developer replay artifact."""
import argparse
import json
from pathlib import Path

from bug_source import BugAdmissionError, BugReader, SESSION


def emit(value):
    print(json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":"), allow_nan=False))


def main():
    parser = argparse.ArgumentParser(description="Actron offline developer artifact reader (no MCP SDK)")
    parser.add_argument("--artifact", required=True, type=Path)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--host-main", required=True)
    parser.add_argument("--java", type=Path)
    commands = parser.add_subparsers(dest="operation", required=True)
    commands.add_parser("list", help="List selected artifact identity and capability")
    step = commands.add_parser("step", help="Read a recorded step or view-only entry")
    step.add_argument("position", type=int)
    commands.add_parser("verify", help="Read actual pure replay checks; exit 1 on divergence")
    commands.add_parser("regression", help="Return explicitly registered oracle source as JSON; never execute it")
    args = parser.parse_args()

    try:
        reader = BugReader.load(args.classpath, args.host_main, args.artifact, java_executable=args.java)
    except BugAdmissionError as error:
        emit({"error": error.code})
        return 2
    except (OSError, ValueError):
        emit({"error": "admission_rejected"})
        return 2

    try:
        if args.operation == "list":
            value = reader.sessions()
        elif args.operation == "step":
            value = reader.step(SESSION, args.position)
        elif args.operation == "verify":
            value = reader.verify(SESSION)
        else:
            value = reader.regression(SESSION)
        emit(value)
    except (ValueError, RecursionError):
        emit({"error": "operation_rejected"})
        return 2
    return 1 if args.operation == "verify" and any(check["status"] == "diverged" for check in value["checks"]) else 0


if __name__ == "__main__":
    raise SystemExit(main())
