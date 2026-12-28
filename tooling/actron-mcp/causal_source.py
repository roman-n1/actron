"""Read-only, closed synthetic decision diagnostics. Not the live Inspector transport."""

import json
import os
from pathlib import Path
import re
import stat
from typing import Any

# Expose the existing CausalTraceEvent.attributes fields, not application payloads.
from receipt_validation import MAX_BYTES, MAX_ORDINAL, MAX_PAGE, object_with, require, unique_fields

MODE = "offline_synthetic_decisions"
INSTANCE = "synthetic-causal-search"
MACHINE = {"instance": INSTANCE, "definition": "causal-search", "version": "1"}
PREFIX = "actron."
REQUIRED = {
    "definition", "version", "store", "trace", "sequence", "input", "input.kind", "outcome",
    "incomplete", "transitions", "commands", "root.store", "root.sequence", "root.input",
}
PARENT = {"parent.store", "parent.sequence", "parent.input"}
OPTIONAL = PARENT | {"command", "timer"}
SELECTION = {"selection.active", "selection.candidates", "selection.guards"}
OUTCOMES = {"handled", "failed", "ignored:NotStarted", "ignored:AlreadyStarted", "ignored:NoTransition", "ignored:StaleCommand", "ignored:UnknownTimer"}
DISPOSITIONS = {"NotCandidate", "Selected", "GuardRejected", "GuardFailed", "ConflictLost", "PrioritySkipped", "NotVisited"}
KINDS = {"start", "dispatch", "timer", "command-result", "command-completed", "command-failed", "command-abandoned"}


def decimal(value, minimum=1, maximum=MAX_ORDINAL):
    require(type(value) is str and re.fullmatch(r"0|[1-9][0-9]{0,18}", value) is not None)
    integer = int(value)
    require(minimum <= integer <= maximum)
    return integer


def components(value, separator):
    require(type(value) is str)
    values = value.split(separator) if value else []
    require(len(values) <= MAX_PAGE)
    return values


def selection(value, choices):
    result = []
    for component in components(value, ","):
        parts = component.split(":")
        require(len(parts) == 2 and parts[1] in choices)
        result.append({"transition": decimal(parts[0], 0, 3), "result": parts[1]})
    return result


def event_from_attrs(raw, through):
    require(isinstance(raw, dict) and SELECTION <= raw.keys())
    attrs = {key[len(PREFIX):]: value for key, value in raw.items() if key.startswith(PREFIX)}
    require(len(attrs) + len(SELECTION) == len(raw) and REQUIRED <= attrs.keys() <= REQUIRED | OPTIONAL)
    require(attrs["definition"] == MACHINE["definition"] and attrs["version"] == MACHINE["version"] and attrs["store"] == INSTANCE)
    seq = decimal(attrs["sequence"], maximum=through)
    # This one-Store fixture uses contiguous input attribution and sequence values.
    require(decimal(attrs["input"]) == seq)
    root = decimal(attrs["root.sequence"], maximum=seq)
    require(attrs["root.store"] == INSTANCE and decimal(attrs["root.input"]) == root)
    require(attrs["trace"] == f"{INSTANCE}/{root}")
    require(attrs["input.kind"] in KINDS and attrs["outcome"] in OUTCOMES and attrs["incomplete"] in {"true", "false"})
    actual_parent = attrs.keys() & PARENT
    require(not actual_parent or actual_parent == PARENT)
    parent = None
    if actual_parent:
        parent = decimal(attrs["parent.sequence"], minimum=root, maximum=seq-1)
        require(attrs["parent.store"] == INSTANCE and decimal(attrs["parent.input"]) == parent)
    else:
        require(root == seq)
    kind = attrs["input.kind"]
    provenance = {"kind": "local"}
    if kind == "timer":
        require("timer" in attrs and "command" not in attrs)
        decimal(attrs["timer"])
        provenance = {"kind": "timer", "id": attrs["timer"]}
    elif kind.startswith("command-"):
        require("command" in attrs and "timer" not in attrs)
        decimal(attrs["command"])
        provenance = {"kind": "command", "id": attrs["command"]}
    else:
        require("command" not in attrs and "timer" not in attrs and parent is None)
    transitions = [decimal(item, 0, 3) for item in components(attrs["transitions"], ", ")]
    commands = components(attrs["commands"], ", ")
    for command in commands:
        decimal(command)
    active = components(raw["selection.active"], ",")
    require(len(active) <= 1 and all(node in {"Idle", "Debouncing", "Loading", "Success"} for node in active))
    candidates = selection(raw["selection.candidates"], DISPOSITIONS)
    guards = selection(raw["selection.guards"], {"always", "true", "false", "failed"})
    if attrs["outcome"] != "handled":
        require(not transitions and not commands)
    return {
        "sequence": attrs["sequence"], "input": attrs["input"], "input_kind": kind,
        "outcome": attrs["outcome"], "trace_id": attrs["trace"], "root": str(root),
        "parent": str(parent) if parent is not None else None,
        "incomplete_when_observed": attrs["incomplete"] == "true", "provenance": provenance,
        "transitions": transitions, "commands_registered": commands,
        "active_before": active, "candidates": candidates, "guards": guards,
    }


class CausalReceipt:
    def __init__(self, raw):
        require(0 < len(raw) <= MAX_BYTES)
        try:
            data = object_with(json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields), ("format", "through", "events"))
            require(data["format"] == "actron.synthetic.causal-diagnostics/1")
            self.through = decimal(data["through"], minimum=0)
            rows = data["events"]
            require(isinstance(rows, list) and len(rows) <= min(MAX_PAGE, self.through))
            self.events = {}
            previous = 0
            for row in rows:
                event = event_from_attrs(row, self.through)
                sequence = int(event["sequence"])
                require(sequence > previous)
                self.events[sequence] = event
                previous = sequence
            for event in self.events.values():
                # History may have evicted a previously linked root. Do not invent it.
                parent = self.events.get(int(event["parent"])) if event["parent"] else None
                if parent is not None:
                    require(parent["trace_id"] == event["trace_id"])
                    if event["provenance"]["kind"] == "command":
                        require(event["provenance"]["id"] in parent["commands_registered"])
                root = self.events.get(int(event["root"]))
                if root is not None:
                    require(root["trace_id"] == event["trace_id"] and root["parent"] is None)
        except (ValueError, TypeError, RecursionError):
            raise ValueError("Invalid synthetic causal receipt") from None

    @classmethod
    def load(cls, path):
        fd = os.open(path, os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0))
        with os.fdopen(fd, "rb") as source:
            require(stat.S_ISREG(os.fstat(source.fileno()).st_mode))
            return cls(source.read(MAX_BYTES + 1))

    def explain(self, sequence):
        event = self.events.get(sequence)
        if event is None:
            return {"kind": "not_retained", "sequence": str(sequence), "through": str(self.through)}
        # Follow retained ancestry, including intermediate links. The strict sequence
        # ordering prevents a cycle and the receipt size bounds this traversal.
        missing = set()
        incomplete = event["incomplete_when_observed"]
        cause = event
        while cause is not None:
            root = int(cause["root"])
            if root not in self.events:
                missing.add(root)
            incomplete = incomplete or cause["incomplete_when_observed"]
            parent = int(cause["parent"]) if cause["parent"] else None
            if parent is not None and parent not in self.events:
                missing.add(parent)
            cause = self.events.get(parent)
        return {
            "kind": "observed_decision", "event": event,
            "missing_ancestors": [str(item) for item in sorted(missing)],
            "lineage_complete": not missing and not incomplete,
            "through": str(self.through),
        }

    def trace(self, after, limit):
        after = decimal(after, minimum=0, maximum=self.through)
        require(type(limit) is int and 1 <= limit <= MAX_PAGE)
        available = [seq for seq in self.events if seq > after]
        page = available[:limit]
        complete = len(page) == len(available)
        next_after = self.through if complete else page[-1]
        previous = after
        gaps = []
        for sequence in page + ([next_after + 1] if next_after > (page[-1] if page else after) else []):
            if sequence > previous + 1:
                gaps.append({"first": str(previous+1), "last": str(sequence-1)})
            previous = sequence
        return {
            "mode": MODE, "events": [self.explain(seq) for seq in page],
            "gaps": gaps, "through": str(self.through), "next_after": str(next_after), "complete": complete,
        }


class CausalReader:
    """One read-side contract shared by the local CLI and the MCP adapter."""

    def __init__(self, receipt):
        self.receipt = receipt

    def list_machines(self):
        return {"mode": MODE, "machines": [MACHINE]}

    @staticmethod
    def check_instance(instance):
        if instance != INSTANCE:
            raise ValueError("Unknown synthetic machine")

    def get_decisions(self, instance, after="0", limit=64):
        self.check_instance(instance)
        return self.receipt.trace(after, limit)

    def explain_decision(self, instance, sequence):
        self.check_instance(instance)
        return {"mode": MODE} | self.receipt.explain(decimal(sequence, maximum=self.receipt.through))


def build_causal_server(receipt):
    from mcp.server.fastmcp import FastMCP
    from mcp.types import ToolAnnotations

    reader = CausalReader(receipt)
    server = FastMCP("Actron synthetic causal decision reader", instructions="Closed synthetic decision evidence, not live Store state. Missing history is not proof of no input.")
    annotations = ToolAnnotations(readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False)

    @server.tool(annotations=annotations)
    def actron_list_machines() -> dict[str, Any]:
        """List the explicitly selected closed synthetic decision fixture."""
        return reader.list_machines()

    @server.tool(annotations=annotations)
    def actron_get_decisions(instance: str, after: str = "0", limit: int = 64) -> dict[str, Any]:
        """Return observed decisions including ignored inputs, with bounded gaps and exact cursor strings."""
        return reader.get_decisions(instance, after, limit)

    @server.tool(annotations=annotations)
    def actron_explain_decision(instance: str, sequence: str) -> dict[str, Any]:
        """Return actual outcome, selected transition, observed guard results and retained causal metadata."""
        return reader.explain_decision(instance, sequence)

    return server
