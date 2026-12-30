"""Single developer-only Actron Inspector read-side MCP adapter.

Observation and causal producers own their approvals and projections. A separately
selected developer replay registry owns typed admission, pure verification and
redaction. The server exposes their bounded reports without runtime commands.
"""

import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path
import stat
from typing import Any, Protocol

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations

MAX_BYTES = 64 * 1024
MAX_ORDINAL = 2**63 - 1
MAX_FRAMES = 512
MAX_PAGE = 64
INSTANCE = "synthetic-city-search"
MACHINE = {"instance": INSTANCE, "definition": "city-search", "version": "19"}
PHASES = frozenset({"Idle", "QueryChanged", "Debouncing", "Loading", "Success", "Error"})


def require(condition):
    if not condition:
        raise ValueError("Invalid synthetic Inspector receipt")


def object_with(value, fields):
    require(isinstance(value, dict) and value.keys() == set(fields))
    return value


def bounded_int(value, lower, upper):
    require(type(value) is int and lower <= value <= upper)
    return value


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result)
        result[key] = value
    return result


@dataclass(frozen=True)
class Frame:
    ordinal: int
    phase: str
    transitions: tuple[int, ...]

    @classmethod
    def parse(cls, raw, through):
        data = object_with(raw, ("ordinal", "phase", "active", "transitions"))
        ordinal = bounded_int(data["ordinal"], 1, through)
        phase = data["phase"]
        require(isinstance(phase, str) and phase in PHASES and data["active"] == [phase])
        edges = data["transitions"]
        require(isinstance(edges, list) and len(edges) <= 11)
        indices = tuple(bounded_int(edge, 0, 10) for edge in edges)
        require(tuple(sorted(set(indices))) == indices)
        return cls(ordinal, phase, indices)

    def output(self):
        return {
            "ordinal": str(self.ordinal),
            "phase": self.phase,
            "active": [self.phase],
            "transitions": list(self.transitions),
        }


class ObservedFrame(Protocol):
    @property
    def ordinal(self) -> int: ...
    def output(self) -> dict[str, Any]: ...


@dataclass(frozen=True)
class Recording:
    through: int
    frames: tuple[ObservedFrame, ...]

    @classmethod
    def from_bytes(cls, raw):
        require(0 < len(raw) <= MAX_BYTES)
        try:
            data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
            object_with(data, ("format", "machine", "delivery", "frames"))
            require(data["format"] == "actron.weather.mcp-fixture/1" and data["machine"] == MACHINE)
            delivery = object_with(data["delivery"], ("kind", "through"))
            require(delivery["kind"] == "closed")
            through = bounded_int(delivery["through"], 0, MAX_ORDINAL)
            return cls.parse_window(through, data["frames"])
        except (ValueError, RecursionError):
            # Never include contents, arbitrary field names or parser diagnostics.
            raise ValueError("Invalid synthetic Inspector receipt") from None

    @classmethod
    def parse_window(cls, through, entries, parse_frame=Frame.parse):
        require(isinstance(entries, list) and len(entries) <= min(through, MAX_FRAMES))
        frames = tuple(parse_frame(entry, through) for entry in entries)
        ordinals = tuple(frame.ordinal for frame in frames)
        require(ordinals == tuple(sorted(set(ordinals))))
        return cls(through, frames)

    @classmethod
    def load(cls, path):
        # A local operator selects the file at launch. Reject special streams
        # before reading; an agent cannot make the reader block on a FIFO.
        descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0))
        with os.fdopen(descriptor, "rb") as source:
            require(stat.S_ISREG(os.fstat(source.fileno()).st_mode))
            return cls.from_bytes(source.read(MAX_BYTES + 1))

    def list_machines(self):
        return {"mode": "offline_recording", "machines": [dict(MACHINE)]}

    def latest(self):
        result = {"mode": "offline_recording", "drained_through": str(self.through)}
        if self.frames:
            return result | {"kind": "last_observed", "frame": self.frames[-1].output()}
        return result | {"kind": "not_observed"}

    def trace(self, after, limit):
        # JSON numbers cannot distinguish adjacent Long values in JavaScript.
        # Cursor strings use canonical ASCII decimal without signs or leading zeroes.
        if (
            type(after) is not str
            or not 1 <= len(after) <= 19
            or not after.isascii()
            or not after.isdecimal()
            or (len(after) > 1 and after.startswith("0"))
        ):
            raise ValueError("after must be a canonical decimal cursor")
        after = int(after)
        if after > self.through:
            raise ValueError("after must not exceed the recorded watermark")
        if type(limit) is not int or not 1 <= limit <= MAX_PAGE:
            raise ValueError("limit must be between 1 and 64")
        available = tuple(frame for frame in self.frames if frame.ordinal > after)
        page = available[:limit]
        complete = len(page) == len(available)
        next_after = self.through if complete else page[-1].ordinal
        gaps = []
        previous = after
        for frame in page:
            if frame.ordinal > previous + 1:
                gaps.append({"first": str(previous + 1), "last": str(frame.ordinal - 1)})
            previous = frame.ordinal
        if next_after > previous:
            gaps.append({"first": str(previous + 1), "last": str(next_after)})
        return {
            "mode": "offline_recording",
            "frames": [frame.output() for frame in page],
            "gaps": gaps,
            "next_after": str(next_after),
            "complete": complete,
            "drained_through": str(self.through),
        }


class OfflineReader:
    def __init__(self, recording):
        self.recording = recording

    def list_machines(self):
        return self.recording.list_machines()

    def get_state(self, instance):
        self.check_instance(instance)
        return self.recording.latest()

    def get_trace(self, instance, after, limit):
        self.check_instance(instance)
        return self.recording.trace(after, limit)

    @staticmethod
    def check_instance(instance):
        if instance != INSTANCE:
            raise ValueError("Unknown machine instance; list recorded machines first")


def build_server(recording):
    return build_reader_server(OfflineReader(recording))


def build_reader_server(reader):
    server = FastMCP(
        "Actron synthetic Inspector reader",
        instructions="Synthetic read-only Inspector display. Check each result's mode and status. Gaps are missing observations, not missing machine transitions.",
    )
    read_only = ToolAnnotations(readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False)

    @server.tool(annotations=read_only)
    def actron_list_machines() -> dict[str, Any]:
        """List only the machine instances that the selected reader can expose."""
        return reader.list_machines()

    @server.tool(annotations=read_only)
    def actron_get_state(instance: str) -> dict[str, Any]:
        """Return the last retained committed display and its observation status."""
        return reader.get_state(instance)

    @server.tool(annotations=read_only)
    def actron_get_trace(instance: str, after: str = "0", limit: int = 64) -> dict[str, Any]:
        """Page through observed committed displays and missing ordinal intervals."""
        return reader.get_trace(instance, after, limit)

    return server


def main():
    parser = argparse.ArgumentParser(description="Actron developer-only read-side MCP adapter")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--display-fixture", type=Path)
    modes.add_argument("--causal-fixture", type=Path)
    modes.add_argument("--live-socket", type=Path)
    modes.add_argument("--metadata-group-socket", type=Path)
    modes.add_argument("--metadata-group-tls-port", type=int)
    parser.add_argument("--metadata-vocabulary", type=Path)
    parser.add_argument("--metadata-tls-trust", type=Path)
    parser.add_argument("--metadata-tls-cert", type=Path)
    parser.add_argument("--metadata-tls-key", type=Path)
    parser.add_argument("receipt", nargs="?", type=Path)  # Existing closed-display invocation
    parser.add_argument("--bug-artifact", type=Path)
    parser.add_argument("--bug-classpath")
    parser.add_argument("--bug-host-main")
    parser.add_argument("--bug-java", type=Path)
    args = parser.parse_args()
    tls_selected = args.metadata_group_tls_port is not None
    tls_identity = (args.metadata_tls_trust, args.metadata_tls_cert, args.metadata_tls_key)
    metadata_selected = bool(args.metadata_group_socket) or tls_selected
    if args.receipt and (args.display_fixture or args.causal_fixture or args.live_socket or metadata_selected):
        parser.error("Choose one observation source")
    if metadata_selected != bool(args.metadata_vocabulary):
        parser.error("Select the owner metadata vocabulary and one group connection together")
    if (tls_selected and not all(tls_identity)) or (not tls_selected and any(tls_identity)):
        parser.error("Select explicit peer trust and client identity only with the local TLS group")
    if any((args.bug_artifact, args.bug_classpath, args.bug_host_main)) and not all((args.bug_artifact, args.bug_classpath, args.bug_host_main)):
        parser.error("Select the local bug artifact, trusted JVM host main, and developer classpath together")
    if args.bug_java and not args.bug_artifact:
        parser.error("A Java launcher is only applicable to a selected bug artifact")
    if not any((args.receipt, args.display_fixture, args.causal_fixture, args.live_socket, metadata_selected, args.bug_artifact)):
        parser.error("Select at least one source at launch")

    # Validate the selected closed artifact before exposing any live/read-only tools.
    if args.bug_artifact:
        from bug_source import BugAdmissionError, BugReader, register_bug_tools
        try:
            bugs = BugReader.load(args.bug_classpath, args.bug_host_main, args.bug_artifact, java_executable=args.bug_java)
        except BugAdmissionError as error:
            raise SystemExit(f"Cannot admit selected Actron bug artifact ({error.code})") from None
        except (OSError, ValueError):
            raise SystemExit("Cannot admit selected Actron bug artifact") from None
    cleanup = lambda: None
    try:
        if args.causal_fixture:
            from causal_source import CausalReceipt, build_causal_server
            server = build_causal_server(CausalReceipt.load(args.causal_fixture))
        elif args.live_socket:
            from live_source import LiveReader, UnixSnapshotSource
            server = build_reader_server(LiveReader(UnixSnapshotSource(args.live_socket)))
        elif tls_selected:
            from metadata_group_source import GroupReader, decode_group, load_vocabulary
            from metadata_tls_source import TlsMetadataSource, selected_loopback_connection
            vocabulary = {entry.instance: entry for entry in load_vocabulary(args.metadata_vocabulary)}
            connect = selected_loopback_connection(args.metadata_group_tls_port, *tls_identity)
            source = TlsMetadataSource(connect, lambda raw: decode_group(raw, vocabulary))
            reader = GroupReader(source, close_source=source.close)
            cleanup = reader.close
            server = build_reader_server(reader)
        elif args.metadata_group_socket:
            from live_source import UnixSnapshotSource
            from metadata_group_source import GroupReader, decode_group, load_vocabulary
            vocabulary = {entry.instance: entry for entry in load_vocabulary(args.metadata_vocabulary)}
            source = UnixSnapshotSource(args.metadata_group_socket, lambda raw: decode_group(raw, vocabulary))
            server = build_reader_server(GroupReader(source))
        elif args.receipt or args.display_fixture:
            server = build_server(Recording.load(args.receipt or args.display_fixture))
        else:
            server = FastMCP("Actron developer artifact reader", instructions="Closed developer-owned evidence; no live app or remote commands.")
    except (OSError, ValueError):
        # Preserve existing admission diagnostics without echoing selected content.
        message = "Cannot admit synthetic causal receipt" if args.causal_fixture else "Cannot admit synthetic Inspector receipt"
        raise SystemExit(message) from None
    if args.bug_artifact:
        register_bug_tools(server, bugs)
    try:
        server.run(transport="stdio")
    finally:
        cleanup()


if __name__ == "__main__":
    main()
