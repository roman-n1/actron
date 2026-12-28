"""Read-side adapter for a developer-selected typed artifact or view-only history.

The local Kotlin registry owns codecs, definition/version checks, replay and projections.
No tool receives a file path, classpath, executable definition or command.
"""
import json
import os
import re
from pathlib import Path
import subprocess
from typing import Any

SESSION = "selected-bug-artifact"
MAX_REPORT = 512 * 1024
MAX_ENTRIES = 512
OUTCOMES = {"handled", "ignored", "ignored_stale", "failed"}
DIFFERENCE_KINDS = {
    "outcome", "ignore_reason", "failure_type", "timer_deadline", "revision",
    "configuration", "context", "activations", "registered_commands", "scheduled_timers",
    "counters", "transitions", "exited", "entered", "command_intent", "cancelled_scopes",
    "timer_scheduled_intent", "timer_cancelled_intent", "effect_intent", "unclassified",
}


def require(condition):
    if not condition:
        raise ValueError("Invalid developer replay receipt")


def object_with(value, fields):
    require(isinstance(value, dict) and value.keys() == set(fields))
    return value


def bounded_text(value, max_length=128):
    require(type(value) is str and 0 < len(value) <= max_length)
    return value


def ordinal(value):
    require(type(value) is str and 1 <= len(value) <= 19 and value.isascii() and value.isdecimal())
    require(value == str(int(value)) and int(value) <= 2**63 - 1)
    return int(value)


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result)
        result[key] = value
    return result


class BugAdmissionError(ValueError):
    """Fixed diagnostic stage only: never include file paths, classpaths or host output."""

    def __init__(self, code: str):
        self.code = code
        super().__init__("Selected artifact cannot be admitted by the developer registry")


def host_exit_code(stderr: bytes) -> str:
    # Inspect only fixed JVM/registry markers, never echo a line or an exception.
    prefix = stderr[:8192]
    if b"UnsupportedClassVersionError" in prefix:
        return "host_jvm_version"
    if any(marker in prefix for marker in (
        b"Could not find or load main class", b"ClassNotFoundException", b"NoClassDefFoundError",
        b"LinkageError", b"NoSuchMethodError",
    )):
        return "host_classpath_or_linkage"
    if b"Selected artifact not admitted" in prefix:
        return "host_registry_rejected"
    return "host_nonzero_exit"


class BugReader:
    def __init__(self, report):
        require(isinstance(report, dict) and report.get("format") == "actron.developer.replay/1")
        self.report = report
        capability = report.get("capability")
        if capability == "typed_replay":
            self.validate_typed()
        elif capability == "view_only":
            self.validate_history()
        else:
            require(False)

    @classmethod
    def load(cls, classpath: str, host_main: str, selected_artifact: Path,
             *, java_executable: Path | None = None, env: dict[str, str] | None = None):
        # The owner selects a trusted JVM and host at startup, never from an artifact or MCP tool.
        if not selected_artifact.is_file() or selected_artifact.is_symlink():
            raise BugAdmissionError("artifact_not_regular")
        if not re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*", host_main):
            raise BugAdmissionError("invalid_host_main")
        java = "java"
        if java_executable is not None:
            if (
                not java_executable.is_absolute()
                or java_executable.name not in {"java", "java.exe"}
                or not java_executable.is_file()
                or not os.access(java_executable, os.X_OK)
            ):
                raise BugAdmissionError("invalid_java_launcher")
            java = str(java_executable)
        try:
            process = subprocess.run(
                [java, "-cp", classpath, host_main, str(selected_artifact)],
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30, check=True, env=env,
            )
        except subprocess.TimeoutExpired:
            raise BugAdmissionError("host_timeout") from None
        except subprocess.CalledProcessError as error:
            raise BugAdmissionError(host_exit_code(error.stderr or b"")) from None
        except OSError:
            raise BugAdmissionError("host_launch_failed") from None
        if not process.stdout:
            raise BugAdmissionError("host_empty_report")
        if len(process.stdout) > MAX_REPORT:
            raise BugAdmissionError("host_report_too_large")
        try:
            report = json.loads(process.stdout.decode("utf-8"), object_pairs_hook=unique_fields)
        except (ValueError, RecursionError):
            raise BugAdmissionError("host_report_json") from None
        try:
            return cls(report)
        except (ValueError, KeyError, TypeError, RecursionError):
            raise BugAdmissionError("host_report_schema") from None

    def validate_typed(self):
        data = self.report
        keys = {"format", "capability", "definition", "version", "origin", "steps", "checks"}
        if "regression" in data:
            keys.add("regression")
        object_with(data, keys)
        bounded_text(data["definition"])
        bounded_text(data["version"])
        require(data["origin"] in {"InitialSnapshot", "RetainedCheckpoint"})
        steps = data["steps"]
        require(type(steps) is list and len(steps) <= MAX_ENTRIES)
        for i, step in enumerate(steps):
            object_with(step, ("position", "input", "time", "time_ms", "outcome", "before", "after"))
            require(type(step["position"]) is int and step["position"] == i)
            bounded_text(step["input"])
            bounded_text(step["time"])
            ordinal(step["time_ms"])
            require(step["outcome"] in OUTCOMES and isinstance(step["before"], dict) and isinstance(step["after"], dict))
            if i:
                require(steps[i - 1]["after"] == step["before"])
        checks = data["checks"]
        require(type(checks) is list and 1 <= len(checks) <= 16)
        labels = set()
        for check in checks:
            require(isinstance(check, dict))
            label = bounded_text(check["label"])
            require(label not in labels)
            labels.add(label)
            if check["status"] == "matched":
                object_with(check, ("label", "status", "count"))
                require(type(check["count"]) is int and check["count"] == len(steps))
            else:
                object_with(check, ("label", "status", "position", "recorded", "actual", "recorded_outcome", "actual_outcome", "categories", "identical_projection"))
                require(check["status"] == "diverged" and type(check["position"]) is int and 0 <= check["position"] < len(steps))
                require(check["recorded"] == steps[check["position"]]["after"] and isinstance(check["actual"], dict))
                require(check["recorded_outcome"] in OUTCOMES and check["actual_outcome"] in OUTCOMES)
                categories = check["categories"]
                require(type(categories) is list and 1 <= len(categories) <= len(DIFFERENCE_KINDS))
                require(all(type(kind) is str and kind in DIFFERENCE_KINDS for kind in categories))
                require(len(set(categories)) == len(categories))
                require(type(check["identical_projection"]) is bool and check["identical_projection"] == (check["recorded"] == check["actual"]))
        if "regression" in data:
            regression = object_with(data["regression"], ("oracle", "language", "source"))
            require(regression["language"] == "kotlin")
            bounded_text(regression["oracle"])
            bounded_text(regression["source"], 64 * 1024)
            require(any(check["status"] == "diverged" for check in checks))

    def validate_history(self):
        data = object_with(self.report, ("format", "capability", "schema", "entries", "known_gaps"))
        bounded_text(data["schema"])
        entries = data["entries"]
        require(type(entries) is list and len(entries) <= MAX_ENTRIES)
        previous = 0
        gaps = []
        for entry in entries:
            object_with(entry, ("sequence", "display"))
            sequence = ordinal(entry["sequence"])
            require(sequence > previous and isinstance(entry["display"], dict))
            if sequence > previous + 1:
                gaps.append({"first": str(previous + 1), "last": str(sequence - 1)})
            previous = sequence
        require(data["known_gaps"] == gaps)

    @property
    def typed(self):
        return self.report["capability"] == "typed_replay"

    @property
    def has_regression(self):
        return self.typed and "regression" in self.report

    @staticmethod
    def require_session(session):
        if session != SESSION:
            raise ValueError("Unknown bug artifact; list bug sessions first")

    def sessions(self):
        if self.typed:
            entry = {
                "session": SESSION, "capability": "typed_replay",
                "definition": self.report["definition"], "version": self.report["version"],
                "origin": self.report["origin"], "step_count": len(self.report["steps"]),
            }
        else:
            entry = {
                "session": SESSION, "capability": "view_only", "schema": self.report["schema"],
                "entry_count": len(self.report["entries"]), "known_gaps": self.report["known_gaps"],
            }
        return {"sessions": [entry]}

    def step(self, session, position):
        self.require_session(session)
        values = self.report["steps" if self.typed else "entries"]
        if type(position) is not int or not 0 <= position < len(values):
            raise ValueError("Position outside selected artifact")
        return {"kind": "typed_recorded_step" if self.typed else "view_only_history_entry"} | values[position]

    def verify(self, session):
        self.require_session(session)
        if not self.typed:
            raise ValueError("View-only history has no executable replay data")
        return {"capability": "typed_replay", "checks": self.report["checks"], "step_count": len(self.report["steps"])}

    def regression(self, session):
        self.require_session(session)
        if not self.has_regression:
            raise ValueError("No explicitly authorized fixture regression source")
        return self.report["regression"]


def register_bug_tools(server, reader):
    """Attach the bug read-side to the same MCP stdio server as an observation source."""
    from mcp.types import ToolAnnotations

    read_only = ToolAnnotations(readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False)

    @server.tool(annotations=read_only)
    def actron_list_bug_sessions() -> dict[str, Any]:
        """List the explicitly selected closed typed or view-only artifact."""
        return reader.sessions()

    @server.tool(annotations=read_only)
    def actron_get_bug_step(session: str, position: int) -> dict[str, Any]:
        """Read a recorded typed step or display-only entry; the kind states its capability."""
        return reader.step(session, position)

    @server.tool(annotations=read_only)
    def actron_verify_bug_replay(session: str) -> dict[str, Any]:
        """Return actual startup checks of registered pure machines, not a correctness verdict."""
        return reader.verify(session)

    if reader.has_regression:
        @server.tool(annotations=read_only)
        def actron_get_bug_regression(session: str) -> dict[str, Any]:
            """Return source from the explicit application fixture oracle; never execute or write it."""
            return reader.regression(session)
