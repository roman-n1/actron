"""Read-side-only connection to one local synthetic Inspector viewer.

The Kotlin viewer owns the wire, actual consent, and retention. The bridge
emits one bounded view on connect and receives no commands; Python sends no bytes.
This reader keeps only the attachment identity and monotonic watermarks, never
cached display after the bridge closes, fails validation, or disappears.
"""

from dataclasses import dataclass
import json
from pathlib import Path
import socket
import threading
import time
from uuid import UUID

from display_source import Recording
from receipt_validation import MAX_BYTES, MAX_ORDINAL, bounded_int, object_with, require, unique_fields

MODE = "live_synthetic"
FORMAT = "actron.weather.mcp-live/1"


@dataclass(frozen=True)
class AwaitingOwner:
    pass


@dataclass(frozen=True)
class Closed:
    pass


@dataclass(frozen=True)
class Following:
    instance: str
    known: int
    drained: int


@dataclass(frozen=True)
class Attachment:
    instance: str
    window: Recording
    drained: int


def decode_snapshot(raw):
    require(0 < len(raw) <= MAX_BYTES)
    try:
        data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
        require(isinstance(data, dict) and data.get("format") == FORMAT)
        status = data.get("status")
        if status in ("awaiting_owner", "closed"):
            object_with(data, ("format", "status"))
            return AwaitingOwner() if status == "awaiting_owner" else Closed()
        require(status == "attached")
        object_with(data, ("format", "status", "machine", "known_through", "drained_through", "frames"))
        machine = object_with(data["machine"], ("instance", "definition", "version"))
        require(machine["definition"] == "city-search" and machine["version"] == "19")
        instance = machine["instance"]
        prefix = "synthetic-city-search/"
        require(isinstance(instance, str) and instance.startswith(prefix))
        token = instance[len(prefix):]
        require(len(token) == 36 and str(UUID(token)) == token)
        through = bounded_int(data["known_through"], 0, MAX_ORDINAL)
        drained = bounded_int(data["drained_through"], 0, through)
        return Attachment(instance, Recording.parse_window(through, data["frames"]), drained)
    except (ValueError, RecursionError):
        raise ValueError("Invalid protected synthetic viewing snapshot") from None


class UnixSnapshotSource:
    def __init__(self, path: Path, decode=decode_snapshot):
        self.path = path
        self.decode = decode

    def __call__(self):
        # One connection, one bounded response, no request body. This AF_UNIX
        # endpoint is created in the owner's private temporary directory.
        deadline = time.monotonic() + 8
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as peer:
            peer.settimeout(8)
            peer.connect(str(self.path))
            body = bytearray()
            while len(body) <= MAX_BYTES:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError("Synthetic viewer response deadline")
                peer.settimeout(remaining)
                chunk = peer.recv(min(4096, MAX_BYTES + 1 - len(body)))
                if not chunk:
                    return self.decode(bytes(body))
                body.extend(chunk)
            raise ValueError("Oversize protected synthetic viewing snapshot")


class LiveReader:
    def __init__(self, receive):
        self.receive = receive
        self.lock = threading.Lock()
        self.state = AwaitingOwner()

    def read(self):
        # FastMCP sync tools may run simultaneously. Serialize monotonic checks
        # and socket reads in the viewer only, never on a Store commit callback.
        with self.lock:
            previous = self.state
            if isinstance(previous, Closed):
                return previous
            try:
                snapshot = self.receive()
                if isinstance(previous, Following):
                    if not isinstance(snapshot, Attachment):
                        snapshot = Closed()
                    elif (snapshot.instance != previous.instance
                          or snapshot.window.through < previous.known
                          or snapshot.drained < previous.drained):
                        snapshot = Closed()
            except (OSError, ValueError):
                snapshot = Closed()
            # Retain no old frames: only the current read call can hold them.
            if isinstance(snapshot, Attachment):
                self.state = Following(snapshot.instance, snapshot.window.through, snapshot.drained)
            else:
                self.state = snapshot
            return snapshot

    @staticmethod
    def _attached(snapshot, instance):
        if not isinstance(snapshot, Attachment) or instance != snapshot.instance:
            raise ValueError("No active authorized synthetic viewer for this instance")
        return snapshot

    def list_machines(self):
        snapshot = self.read()
        if isinstance(snapshot, Attachment):
            return {"mode": MODE, "status": "attached", "machines": [{
                "instance": snapshot.instance, "definition": "city-search", "version": "19",
            }]}
        status = "awaiting_owner" if isinstance(snapshot, AwaitingOwner) else "closed"
        return {"mode": MODE, "status": status, "machines": []}

    @staticmethod
    def _view(snapshot, data):
        return data | {"mode": MODE, "status": "attached", "instance": snapshot.instance,
                       "known_through": str(snapshot.window.through), "drained_through": str(snapshot.drained)}

    def get_state(self, instance):
        snapshot = self._attached(self.read(), instance)
        return self._view(snapshot, snapshot.window.latest())

    def get_trace(self, instance, after, limit):
        snapshot = self._attached(self.read(), instance)
        return self._view(snapshot, snapshot.window.trace(after, limit))
