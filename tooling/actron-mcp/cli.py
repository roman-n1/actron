"""Local, SDK-free reads of explicitly selected closed developer evidence."""
import argparse
import json
from pathlib import Path

from bug_source import BugAdmissionError, BugReader, SESSION
from causal_source import CausalReader, CausalReceipt, INSTANCE
from display_source import INSTANCE as DISPLAY_INSTANCE, OfflineReader, Recording


def emit(value):
    print(json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":"), allow_nan=False))


def main():
    parser = argparse.ArgumentParser(description="Actron offline developer artifact reader (no MCP SDK)")
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--artifact", type=Path)
    modes.add_argument("--causal-fixture", type=Path)
    modes.add_argument("--display-fixture", type=Path)
    parser.add_argument("--classpath")
    parser.add_argument("--host-main")
    parser.add_argument("--java", type=Path)
    commands = parser.add_subparsers(dest="operation", required=True)
    commands.add_parser("list", help="List selected artifact identity and capability")
    commands.add_parser("state", help="Read the last observed committed display, not live state")
    step = commands.add_parser("step", help="Read a recorded step or view-only entry")
    step.add_argument("position", type=int)
    commands.add_parser("verify", help="Read actual pure replay checks; exit 1 on divergence")
    commands.add_parser("regression", help="Return explicitly registered oracle source as JSON; never execute it")
    trace = commands.add_parser("trace", help="Page through the selected causal receipt and explicit gaps")
    trace.add_argument("--after", default="0")
    trace.add_argument("--limit", default=64, type=int)
    explain = commands.add_parser("explain", help="Explain a causal decision or report missing retained history")
    explain.add_argument("sequence")
    args = parser.parse_args()

    if args.display_fixture is not None:
        return read_display(args)
    if args.causal_fixture is not None:
        return read_causal(args)
    if args.classpath is None or args.host_main is None or args.operation not in {"list", "step", "verify", "regression"}:
        emit({"error": "operation_rejected"})
        return 2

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


def read_display(args):
    if any(value is not None for value in (args.classpath, args.host_main, args.java)) or args.operation not in {"list", "state", "trace"}:
        emit({"error": "operation_rejected"})
        return 2
    try:
        reader = OfflineReader(Recording.load(args.display_fixture))
    except (OSError, ValueError, RecursionError):
        emit({"error": "display_receipt_rejected"})
        return 2
    try:
        if args.operation == "list":
            value = reader.list_machines()
        elif args.operation == "state":
            value = reader.get_state(DISPLAY_INSTANCE)
        else:
            value = reader.get_trace(DISPLAY_INSTANCE, args.after, args.limit)
        emit(value)
    except (ValueError, RecursionError):
        emit({"error": "operation_rejected"})
        return 2
    return 0


def read_causal(args):
    if any(value is not None for value in (args.classpath, args.host_main, args.java)) or args.operation not in {"list", "trace", "explain"}:
        emit({"error": "operation_rejected"})
        return 2
    try:
        reader = CausalReader(CausalReceipt.load(args.causal_fixture))
    except (OSError, ValueError, RecursionError):
        emit({"error": "causal_receipt_rejected"})
        return 2
    try:
        if args.operation == "list":
            value = reader.list_machines()
        elif args.operation == "trace":
            value = reader.get_decisions(INSTANCE, args.after, args.limit)
        else:
            value = reader.explain_decision(INSTANCE, args.sequence)
        emit(value)
    except (ValueError, RecursionError):
        emit({"error": "operation_rejected"})
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
