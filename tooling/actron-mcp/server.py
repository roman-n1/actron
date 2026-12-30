"""Single developer-only Actron Inspector read-side MCP adapter.

Observation and causal producers own their approvals and projections. A separately
selected developer replay registry owns typed admission, pure verification and
redaction. The server exposes their bounded reports without runtime commands.
"""

import argparse
from pathlib import Path
from typing import Any

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations

from display_source import OfflineReader, Recording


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
