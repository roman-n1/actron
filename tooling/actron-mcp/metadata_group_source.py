"""Checkout-only read adapter for an owner's explicitly allowed metadata group.

The owner supplies a vocabulary and a read-only private source. Neither vocabulary
nor a request from MCP grants permission; only source-attached observations appear.
A removed ID cannot return in the same reader lifetime. No raw state is supported.
"""
from dataclasses import dataclass
import json
import os
import stat
import threading

from display_source import Recording
from receipt_validation import MAX_BYTES, MAX_ORDINAL, bounded_int, object_with, require, unique_fields

FORMAT = "actron.metadata-group-fixture/1"
VOCABULARY = "actron.metadata-vocabulary-fixture/1"
MODE = "live_metadata_group_fixture"
MAX_INSTANCES = 8
MAX_NODES = 128
MAX_TRANSITIONS = 1024
MAX_WINDOW = 64


def identifier(value):
    # Explicit, small ASCII structural identifiers; no arbitrary app payload.
    require(type(value) is str and 1 <= len(value) <= 128 and value.isascii())
    require(all(character.isalnum() or character in "_./:-" for character in value))
    return value


@dataclass(frozen=True)
class Vocabulary:
    instance: str
    definition: str
    version: str
    nodes: frozenset[str]
    transition_count: int

    @classmethod
    def parse(cls, raw):
        data = object_with(raw, ("instance", "definition", "version", "nodes", "transition_count"))
        nodes = data["nodes"]
        require(type(nodes) is list and 1 <= len(nodes) <= MAX_NODES)
        parsed = frozenset(identifier(node) for node in nodes)
        require(len(parsed) == len(nodes))
        return cls(identifier(data["instance"]), identifier(data["definition"]),
                   identifier(data["version"]), parsed,
                   bounded_int(data["transition_count"], 0, MAX_TRANSITIONS))

    def machine(self):
        return {"instance": self.instance, "definition": self.definition, "version": self.version}


def load_vocabulary(path):
    descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0))
    with os.fdopen(descriptor, "rb") as source:
        require(stat.S_ISREG(os.fstat(source.fileno()).st_mode))
        raw = source.read(MAX_BYTES + 1)
    return parse_vocabulary(raw)


def parse_vocabulary(raw):
    require(0 < len(raw) <= MAX_BYTES)
    try:
        data = object_with(json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields),
                           ("format", "machines"))
        require(data["format"] == VOCABULARY)
        require(type(data["machines"]) is list and 1 <= len(data["machines"]) <= MAX_INSTANCES)
        entries = tuple(Vocabulary.parse(entry) for entry in data["machines"])
        require(len({entry.instance for entry in entries}) == len(entries))
        return entries
    except (ValueError, RecursionError):
        raise ValueError("Invalid owner metadata vocabulary") from None


@dataclass(frozen=True)
class MetadataFrame:
    ordinal: int
    active: tuple[str, ...]
    transitions: tuple[int, ...]

    @classmethod
    def parse(cls, raw, through, vocabulary):
        data = object_with(raw, ("ordinal", "active", "transitions"))
        ordinal = bounded_int(data["ordinal"], 1, through)
        nodes = data["active"]
        require(type(nodes) is list and 1 <= len(nodes) <= len(vocabulary.nodes))
        active = tuple(identifier(node) for node in nodes)
        require(len(set(active)) == len(active) and set(active) <= vocabulary.nodes)
        edges = data["transitions"]
        require(type(edges) is list and len(edges) <= vocabulary.transition_count)
        transitions = tuple(bounded_int(edge, 0, vocabulary.transition_count - 1) for edge in edges)
        require(tuple(sorted(set(transitions))) == transitions)
        return cls(ordinal, active, transitions)

    def output(self):
        return {"ordinal": str(self.ordinal), "active": list(self.active),
                "transitions": list(self.transitions)}


@dataclass(frozen=True)
class Attached:
    vocabulary: Vocabulary
    window: Recording
    drained: int


@dataclass(frozen=True)
class GroupSnapshot:
    closed: bool
    attached: tuple[Attached, ...] = ()


def decode_group(raw, vocabulary_by_id):
    require(0 < len(raw) <= MAX_BYTES)
    try:
        data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
        require(type(data) is dict and data.get("format") == FORMAT)
        if data.get("status") == "closed":
            object_with(data, ("format", "status"))
            return GroupSnapshot(True)
        object_with(data, ("format", "status", "machines"))
        require(data["status"] == "observing" and type(data["machines"]) is list)
        require(len(data["machines"]) <= MAX_INSTANCES)
        entries = []
        seen = set()
        for raw_entry in data["machines"]:
            entry = object_with(raw_entry, ("machine", "known_through", "drained_through", "frames"))
            machine = object_with(entry["machine"], ("instance", "definition", "version"))
            instance = identifier(machine["instance"])
            require(instance in vocabulary_by_id and instance not in seen)
            vocabulary = vocabulary_by_id[instance]
            require(machine == vocabulary.machine())
            seen.add(instance)
            through = bounded_int(entry["known_through"], 0, MAX_ORDINAL)
            drained = bounded_int(entry["drained_through"], 0, through)
            require(type(entry["frames"]) is list and len(entry["frames"]) <= MAX_WINDOW)
            window = Recording.parse_window(
                through, entry["frames"],
                lambda frame, watermark: MetadataFrame.parse(frame, watermark, vocabulary),
            )
            entries.append(Attached(vocabulary, window, drained))
        return GroupSnapshot(False, tuple(entries))
    except (ValueError, RecursionError):
        raise ValueError("Invalid owner metadata group snapshot") from None


class GroupReader:
    def __init__(self, receive, close_source=lambda: None):
        self.receive = receive
        self.close_source = close_source
        self.lock = threading.Lock()
        self.closed = False
        self.following = {}
        self.revoked = set()

    def close(self):
        with self.lock:
            self._finish()

    def _finish(self):
        if not self.closed:
            self.closed = True
            self.following.clear()
            try:
                self.close_source()
            except OSError:
                pass

    def read(self):
        with self.lock:
            if self.closed:
                return GroupSnapshot(True)
            try:
                snapshot = self.receive()
                if snapshot.closed:
                    self._finish()
                    return snapshot
                next_following = {}
                for entry in snapshot.attached:
                    instance = entry.vocabulary.instance
                    require(instance not in self.revoked)
                    through, drained = entry.window.through, entry.drained
                    if instance in self.following:
                        previous_known, previous_drained = self.following[instance]
                        require(through >= previous_known and drained >= previous_drained)
                    next_following[instance] = (through, drained)
                self.revoked.update(set(self.following) - set(next_following))
                self.following = next_following
                return snapshot
            except (OSError, ValueError):
                self._finish()
                return GroupSnapshot(True)

    def list_machines(self):
        snapshot = self.read()
        return {"mode": MODE, "status": "closed" if snapshot.closed else "observing",
                "machines": [entry.vocabulary.machine() for entry in snapshot.attached]}

    def _attached(self, instance):
        for entry in self.read().attached:
            if entry.vocabulary.instance == instance:
                return entry
        raise ValueError("No current owner-approved metadata attachment for this instance")

    @staticmethod
    def _view(entry, response):
        return response | {"mode": MODE, "status": "attached", "instance": entry.vocabulary.instance,
                           "known_through": str(entry.window.through), "drained_through": str(entry.drained)}

    def get_state(self, instance):
        entry = self._attached(instance)
        return self._view(entry, entry.window.latest())

    def get_trace(self, instance, after, limit):
        entry = self._attached(instance)
        return self._view(entry, entry.window.trace(after, limit))
