"""One selected local mutual TLS read connection; no owner or app command access."""
import socket
import ssl
import struct

from metadata_group_source import GroupSnapshot
from receipt_validation import MAX_BYTES, require

VERSION = 3
NEXT = b"\x01"
PENDING = b"\x01"
ATTACHED = b"\x02"
DENIED = b"\x00"
READ_TIMEOUT = 5
PENDING_POLL = 0.1


def selected_loopback_connection(port, trust, cert, key):
    require(type(port) is int and 1 <= port <= 65535)
    # The caller selects an exact peer identity and local address, never system roots.
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.load_verify_locations(cafile=str(trust))
    context.load_cert_chain(certfile=str(cert), keyfile=str(key))

    def connect():
        raw = socket.create_connection(("127.0.0.1", port), timeout=READ_TIMEOUT)
        try:
            return context.wrap_socket(raw, server_hostname="127.0.0.1")
        except BaseException:
            raw.close()
            raise

    return connect


def read_exact(stream, length):
    result = bytearray()
    while len(result) < length:
        part = stream.recv(length - len(result))
        if not part:
            raise OSError("Owner connection ended")
        result.extend(part)
    return bytes(result)


class TlsMetadataSource:
    def __init__(self, connect, decode):
        self.connect = connect
        self.decode = decode
        self.stream = None
        self.state = "new"

    def close(self):
        self.state = "closed"
        stream, self.stream = self.stream, None
        if stream is not None:
            stream.close()

    def __call__(self):
        if self.state == "closed":
            return GroupSnapshot(True)
        try:
            return self._receive()
        except (OSError, ValueError):
            self.close()
            raise

    def _receive(self):
        if self.state == "new":
            self.stream = self.connect()
            self.stream.settimeout(READ_TIMEOUT)
            self.stream.sendall(struct.pack(">I", VERSION))
            result = read_exact(self.stream, 1)
            if result == DENIED:
                self.close()
                return GroupSnapshot(True)
            require(result == PENDING)
            self.state = "pending"
            return GroupSnapshot(False)
        if self.state == "pending":
            self.stream.settimeout(PENDING_POLL)
            try:
                decision = read_exact(self.stream, 1)
            except TimeoutError:
                return GroupSnapshot(False)
            finally:
                self.stream.settimeout(READ_TIMEOUT)
            if decision == DENIED:
                self.close()
                return GroupSnapshot(True)
            require(decision == ATTACHED)
            self.state = "attached"
        self.stream.sendall(NEXT)
        length = struct.unpack(">I", read_exact(self.stream, 4))[0]
        require(1 <= length <= MAX_BYTES)
        snapshot = self.decode(read_exact(self.stream, length))
        if snapshot.closed:
            self.close()
        return snapshot
