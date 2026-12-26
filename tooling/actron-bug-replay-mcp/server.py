"""Checkout-only synthetic typed bug-recording MCP adapter; no live app or remote commands."""
import argparse
import json
import subprocess
from pathlib import Path
from typing import Any

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations

SESSION = "synthetic-bug"
HOST = "actron.timetravel.AgentBugRecordingJvmTest"
READ_ONLY = ToolAnnotations(readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False)
MAX_REPORT = 512 * 1024


def load_report(classpath: str, selected_artifact: Path) -> dict[str, Any]:
    # Both the classpath and artifact are explicit owner-controlled startup arguments,
    # never tool arguments. No shell is used and no command is read from the recording.
    if not selected_artifact.is_file() or selected_artifact.is_symlink():
        raise ValueError("Select a regular local typed recording")
    try:
        process = subprocess.run(
            ["java", "-cp", classpath, HOST, "inspect", str(selected_artifact)],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            timeout=30,
            check=True,
        )
        if len(process.stdout) > MAX_REPORT:
            raise ValueError()
        report = json.loads(process.stdout)
        if (
            report["format"] != "actron.synthetic.bug-replay/1"
            or report["definition"] != "synthetic-search"
            or report["version"] != "1"
            or report["capability"] != "typed_replay"
            or report["reproduction"] != "matched"
            or not 1 <= len(report["steps"]) <= 64
            or any(step["position"] != i for i, step in enumerate(report["steps"]))
        ):
            raise ValueError()
        return report
    except (subprocess.SubprocessError, OSError, ValueError, KeyError, TypeError):
        raise ValueError("Selected artifact cannot be replayed by this synthetic host") from None


def build_server(report: dict) -> FastMCP:
    server = FastMCP("Actron synthetic typed bug replay")

    def require_session(session: str):
        if session != SESSION:
            raise ValueError("Unknown bug replay session")

    @server.tool(annotations=READ_ONLY)
    def actron_list_bug_sessions() -> dict[str, Any]:
        """List the explicitly selected closed typed recording, not live applications."""
        return {"sessions": [{
            "session": SESSION,
            "definition": report["definition"],
            "version": report["version"],
            "capability": report["capability"],
            "step_count": len(report["steps"]),
        }]}

    @server.tool(annotations=READ_ONLY)
    def actron_get_bug_step(session: str, position: int) -> dict[str, Any]:
        """Read one zero-based, already re-executed step with the before and after snapshot."""
        require_session(session)
        if type(position) is not int or not 0 <= position < len(report["steps"]):
            raise ValueError("Step outside recording")
        return report["steps"][position]

    @server.tool(annotations=READ_ONLY)
    def actron_verify_bug_replay(session: str) -> dict[str, Any]:
        """Return the actual startup pure-machine verification and corrected-build divergence."""
        require_session(session)
        return {
            "reproduction": report["reproduction"],
            "verified_steps": len(report["steps"]),
            "comparison": report["comparison"],
        }

    @server.tool(annotations=READ_ONLY)
    def actron_get_bug_regression(session: str) -> dict[str, Any]:
        """Return synthetic Kotlin regression source; never execute or write source via MCP."""
        require_session(session)
        if "regression_source" not in report:
            raise ValueError("No regression source is available")
        return {"language": "kotlin", "source": report["regression_source"], "oracle": "synthetic_expected_dogs"}

    return server


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    args = parser.parse_args()
    build_server(load_report(args.classpath, args.artifact)).run(transport="stdio")


if __name__ == "__main__":
    main()
