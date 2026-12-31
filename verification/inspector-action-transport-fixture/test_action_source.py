"""Deterministic adapter lifecycle and malformed wire unit negatives; no sockets."""
import json
import struct
import threading
import unittest

from action_mcp import ActionSource

FIRST = "switch/first"
IDENTITY = (1, FIRST, 1)


class ScriptSocket:
    def __init__(self, value=None, *, eof=False):
        self.sent = []
        self.closed = False
        self.shutdown_called = False
        data = b"" if eof else json.dumps(value).encode("utf-8")
        self.raw = b"" if eof else struct.pack(">I", len(data)) + data

    def sendall(self, value):
        self.sent.append(value)

    def recv(self, size):
        if self.closed:
            raise OSError("closed")
        result, self.raw = self.raw[:size], self.raw[size:]
        return result

    def settimeout(self, value):
        pass

    def shutdown(self, how):
        self.shutdown_called = True

    def close(self):
        self.closed = True


class AdapterTest(unittest.TestCase):
    def attached(self, socket):
        source = ActionSource(lambda: socket, {})
        self.assertTrue(source._start_connect())
        self.assertTrue(source._publish(socket))
        self.assertTrue(source._advance(socket, "negotiating", "attached"))
        return source

    def test_close_while_selected_connect_blocks(self):
        entered = threading.Event()
        release = threading.Event()
        candidate = ScriptSocket(eof=True)

        def connect():
            entered.set()
            self.assertTrue(release.wait(5))
            return candidate

        source = ActionSource(connect, {})
        views = []
        thread = threading.Thread(target=lambda: views.append(source()))
        thread.start()
        self.assertTrue(entered.wait(5))
        source.close()
        release.set()
        thread.join(5)
        self.assertFalse(thread.is_alive())
        self.assertEqual(source._snapshot(), ("closed", None))
        self.assertEqual(len(views), 1)
        self.assertTrue(views[0].closed)
        self.assertTrue(candidate.closed and candidate.shutdown_called)
        self.assertEqual(candidate.sent, [], "closed adapter sent negotiation after delayed connect")

    def test_malformed_receipt_types_fail_closed(self):
        base = {"generation": 1, "instance": FIRST, "sequence": 1, "input": "2"}
        malformed = [
            base | {"status": "ignored", "reason": ["NoTransition"], "processing": "Completed"},
            base | {"status": "ignored", "reason": {"code": "NoTransition"}, "processing": "Completed"},
            base | {"status": "failed", "processing": ["Failed"]},
            base | {"status": "committed", "revision": "2", "processing": {"code": "Completed"}},
        ]
        for value in malformed:
            with self.subTest(value=value):
                socket = ScriptSocket(value)
                source = self.attached(socket)
                self.assertEqual(source.action(b"synthetic", IDENTITY), {"status": "unknown_delivery"})
                self.assertEqual(source._snapshot(), ("closed", None))
                self.assertTrue(socket.closed)

    def test_actual_eof_is_not_machine_admission_rejection(self):
        socket = ScriptSocket(eof=True)
        source = self.attached(socket)
        self.assertEqual(source.action(b"synthetic", IDENTITY), {"status": "unknown_delivery"})
        self.assertTrue(socket.closed)

    def test_neutral_server_denial_is_not_action_result(self):
        socket = ScriptSocket({"status": "denied"})
        source = self.attached(socket)
        self.assertEqual(source.action(b"synthetic", IDENTITY), {"status": "denied"})
        self.assertEqual(source._snapshot()[0], "attached")
        source.close()


if __name__ == "__main__":
    unittest.main()
