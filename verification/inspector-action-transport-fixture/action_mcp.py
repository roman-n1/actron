"""Checkout-only v4 synthetic typed-action MCP. Reuses the exact P0 reader/vocabulary.

No raw payload, class names, arbitrary action code, owner grant tool or credentials to a peer.
Explicit invocation is separate from unchanged version-3 server.
"""
import argparse
import asyncio
import hashlib
import json
from pathlib import Path
import socket
import struct
import sys
import threading
from typing import Any, Literal

from mcp.types import ToolAnnotations

# Authorized exact checkout P0 read adapter. No network imports or downloaded code.
P0 = Path(__file__).resolve().parents[2] / "tooling/actron-mcp"
pins = json.loads(Path(__file__).with_name("p0-python-pins.json").read_text())
if type(pins) is not dict or set(pins) != {"server.py", "metadata_group_source.py", "metadata_tls_source.py",
        "display_source.py", "receipt_validation.py", "live_source.py", "verify_protected_consumer.py", "verify_consumer.py"}:
    raise RuntimeError("Unexpected read-only P0 adapter pin inventory")
for name, expected in pins.items():
    source = P0 / name
    if not source.is_file() or source.is_symlink() or hashlib.sha256(source.read_bytes()).hexdigest() != expected:
        raise RuntimeError("Pinned read-only P0 adapter drift")
sys.path.insert(0, str(P0))
from metadata_group_source import GroupReader, GroupSnapshot, decode_group, load_vocabulary
from metadata_tls_source import selected_loopback_connection, read_exact
from receipt_validation import MAX_BYTES, require, unique_fields
from server import build_reader_server


class ActionSource:
    def __init__(self, connect, vocabulary):
        self.connect = connect
        self.vocabulary = vocabulary
        self.stream = None
        self.state = "new"
        # Separate short metadata lock from the serial wire lock. Closing never waits for I/O.
        self.state_lock = threading.Lock()
        self.io_lock = threading.Lock()

    @staticmethod
    def _abort(stream):
        if stream is not None:
            try:
                stream.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                stream.close()
            except OSError:
                pass

    def close(self):
        with self.state_lock:
            self.state = "closed"
            stream, self.stream = self.stream, None
        self._abort(stream)

    def _snapshot(self):
        with self.state_lock:
            return self.state, self.stream

    def _start_connect(self):
        with self.state_lock:
            if self.state != "new":
                return False
            self.state = "connecting"
            return True

    def _publish(self, candidate):
        with self.state_lock:
            if self.state == "connecting":
                self.state, self.stream = "negotiating", candidate
                return True
        # A concurrent local close won while the selected connection was being constructed.
        self._abort(candidate)
        return False

    def _advance(self, stream, expected, next_state):
        with self.state_lock:
            if self.state != expected or self.stream is not stream:
                return False
            self.state = next_state
            return True

    def __call__(self):
        with self.io_lock:
            state, stream = self._snapshot()
            if state == "closed":
                return GroupSnapshot(True)
            try:
                if state == "new":
                    if not self._start_connect():
                        return GroupSnapshot(True)
                    candidate = self.connect()
                    if not self._publish(candidate):
                        return GroupSnapshot(True)
                    stream = candidate
                    stream.settimeout(5)
                    stream.sendall(struct.pack(">I", 4))
                    decision = read_exact(stream, 1)
                    if decision == bytes([0]):
                        self.close()
                        return GroupSnapshot(True)
                    require(decision == bytes([1]))
                    return GroupSnapshot(not self._advance(stream, "negotiating", "pending"))
                if state == "pending":
                    require(stream is not None)
                    stream.settimeout(0.1)
                    try:
                        decision = read_exact(stream, 1)
                    except TimeoutError:
                        return GroupSnapshot(self._snapshot()[0] == "closed")
                    finally:
                        if self._snapshot()[1] is stream:
                            stream.settimeout(5)
                    if decision == bytes([0]):
                        self.close()
                        return GroupSnapshot(True)
                    require(decision == bytes([2]))
                    if not self._advance(stream, "pending", "attached"):
                        return GroupSnapshot(True)
                elif state != "attached":
                    self.close()
                    return GroupSnapshot(True)
                require(stream is not None)
                stream.sendall(bytes([1]))
                raw = self._framed(MAX_BYTES, stream)
                view = decode_group(raw, self.vocabulary)
                if view.closed or self._snapshot()[0] == "closed":
                    self.close()
                    return GroupSnapshot(True)
                return view
            except (OSError, ValueError, TypeError, RecursionError):
                self.close()
                return GroupSnapshot(True)

    def _framed(self, maximum, stream):
        length = struct.unpack(">I", read_exact(stream, 4))[0]
        require(1 <= length <= maximum)
        return read_exact(stream, length)

    def action(self, frame, identity=None):
        with self.io_lock:
            state, stream = self._snapshot()
            if state != "attached" or stream is None:
                # Not authorized to attempt this request. A neutral denial is not a machine
                # admission rejection, because a cancelled prior request may already have run.
                return {"status": "denied"}
            try:
                stream.settimeout(20)
                stream.sendall(frame)
                data = json.loads(self._framed(4096, stream).decode("utf-8"), object_pairs_hook=unique_fields)
                result = validate_reply(data, identity)
                if self._snapshot()[0] == "closed":
                    return {"status": "unknown_delivery"}
                return result
            except (OSError, ValueError, TypeError, RecursionError):
                self.close()
                # Lack of a trusted response cannot establish whether the machine committed.
                return {"status": "unknown_delivery"}
            finally:
                if self._snapshot()[1] is stream:
                    try:
                        stream.settimeout(5)
                    except OSError:
                        self.close()

    async def request(self, frame, identity=None):
        try:
            return await asyncio.to_thread(self.action, frame, identity)
        except asyncio.CancelledError:
            # Do not wait for the worker lock: EOF invalidates actual Store authority first.
            self.close()
            raise


def identifier(value):
    require(type(value) is str and 1 <= len(value) <= 64 and value.isascii())
    require(all(c.isalnum() or c in "_./:-" for c in value))
    raw = value.encode("ascii")
    return bytes([len(raw)]) + raw


def identity_bytes(generation, instance, sequence):
    require(type(generation) is int and 1 <= generation <= 256)
    require(type(sequence) is int and 1 <= sequence <= 256)
    return struct.pack(">I", generation) + identifier(instance) + struct.pack(">I", sequence)


def decimal(value):
    return type(value) is str and 1 <= len(value) <= 19 and value.isascii() and value.isdecimal() and (
        value == "0" or not value.startswith("0")) and int(value) <= 2**63 - 1


def validate_reply(data, identity):
    require(type(data) is dict and type(data.get("status")) is str)
    status = data["status"]
    if data == {"status": "denied"}:
        return data
    if identity is None:
        require(status == "granted" and set(data) == {"status", "generation", "instance"})
        identifier(data["instance"])
        require(type(data["generation"]) is int and 1 <= data["generation"] <= 256)
        return data
    generation, instance, sequence = identity
    require(type(data.get("generation")) is int and type(data.get("sequence")) is int)
    require((data.get("generation"), data.get("instance"), data.get("sequence")) == identity)
    expected = {"status", "generation", "instance", "sequence"}
    if status in {"accepted", "full", "closed", "denied", "invalid", "preparation_failed", "outstanding_limit", "pending", "unavailable"}:
        require(set(data) == expected)
    elif status in {"committed", "ignored", "failed", "discarded", "unknown"}:
        if status in {"discarded", "unknown"} and "attribution" in data:
            require(data["attribution"] == "unattributed")
            expected.add("attribution")
        else:
            require(decimal(data.get("input")) and int(data["input"]) > 0)
            expected.add("input")
        if status == "committed":
            require(decimal(data.get("revision")) and int(data["revision"]) > 0)
            expected.add("revision")
        if status in {"ignored", "discarded"}:
            allowed = {"BeforeHandoff", "StoreClosed", "Other"} if status == "discarded" else {
                "NoTransition", "AlreadyStarted", "StaleCommand", "UnknownTimer", "NotStarted",
            }
            # Actual fixture only exercises NoTransition; unknown codes fail closed.
            require(type(data.get("reason")) is str and data["reason"] in allowed)
            expected.add("reason")
        if status != "discarded":
            require(type(data.get("processing")) is str and data["processing"] in {"Completed", "Recovered", "Failed", "Cancelled", "Unknown"})
            expected.add("processing")
        require(set(data) == expected)
    else:
        raise ValueError("Invalid typed action receipt")
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    for name in ("vocabulary", "trust", "cert", "key"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    vocab = {item.instance: item for item in load_vocabulary(args.vocabulary)}
    source = ActionSource(selected_loopback_connection(args.port, args.trust, args.cert, args.key), vocab)
    reader = GroupReader(source, close_source=source.close)
    server = build_reader_server(reader)
    read_only = ToolAnnotations(readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False)
    write = ToolAnnotations(readOnlyHint=False, destructiveHint=True, idempotentHint=False, openWorldHint=False)

    @server.tool(annotations=read_only)
    async def actron_action_capability() -> dict[str, Any]:
        """Return the owner's current explicitly granted typed action generation; cannot grant access."""
        return await source.request(bytes([2]))

    @server.tool(annotations=write)
    async def actron_offer_typed(instance: str, generation: int, sequence: int,
                                 action: Literal["retry", "ignore", "fail"]) -> dict[str, Any]:
        """Offer one finite synthetic action. Accepted means queued, not committed. Neutral denied/unknown_delivery means no authorized reliable receipt, not rejection or safe retry. Never auto-retry."""
        frame = bytes([3]) + identity_bytes(generation, instance, sequence) + identifier(action) + struct.pack(">I", 0)
        return await source.request(frame, (generation, instance, sequence))

    @server.tool(annotations=read_only)
    async def actron_action_receipt(instance: str, generation: int, sequence: int) -> dict[str, Any]:
        """Read a retained receipt only with the same owner generation. Neutral denied/unknown_delivery conveys no admission outcome or retry authority."""
        frame = bytes([4]) + identity_bytes(generation, instance, sequence)
        return await source.request(frame, (generation, instance, sequence))

    try:
        server.run(transport="stdio")
    finally:
        source.close()


if __name__ == "__main__":
    main()
