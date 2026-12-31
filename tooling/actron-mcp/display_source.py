"""SDK-free validation and read-only projection of an explicitly selected closed display."""

from dataclasses import dataclass
import json
import os
import stat
from typing import Any, Protocol

from receipt_validation import MAX_BYTES, MAX_ORDINAL, MAX_PAGE, bounded_int, object_with, require, unique_fields

MAX_FRAMES = 512
INSTANCE = "synthetic-city-search"
MACHINE = {"instance": INSTANCE, "definition": "city-search", "version": "19"}
PHASES = frozenset({"Idle", "QueryChanged", "Debouncing", "Loading", "Success", "Error"})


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
