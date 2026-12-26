"""Independent SDK client tests for the live read-side contract.

This file uses a scripted local bridge to exercise boundary/revocation cases;
verify_live.py is the distinct actual Kotlin viewer/Store integration witness.
"""

import asyncio
import json
import unittest
from mcp.shared.memory import create_connected_server_and_client_session

from live_source import FORMAT, LiveReader, decode_snapshot

from server import build_reader_server

INSTANCE = "synthetic-city-search/00000000-0000-0000-0000-000000000001"
OTHER = "synthetic-city-search/00000000-0000-0000-0000-000000000002"


def marker(status):
    return {"format": FORMAT, "status": status}


def attached(known, drained, frames, instance=INSTANCE):
    return {"format": FORMAT, "status": "attached", "machine": {
        "instance": instance, "definition": "city-search", "version": "19",
    }, "known_through": known, "drained_through": drained, "frames": frames}


def frame(ordinal, phase, edges):
    return {"ordinal": ordinal, "phase": phase, "active": [phase], "transitions": edges}


class ScriptedSource:
    def __init__(self, snapshots):
        self.snapshots = iter(snapshots)
        self.calls = 0

    def __call__(self):
        self.calls += 1
        try:
            snapshot = next(self.snapshots)
        except StopIteration:
            raise OSError("Fixture source disappeared") from None
        return decode_snapshot(json.dumps(snapshot).encode())


class LiveBoundaryTest(unittest.TestCase):
    def test_strict_admission_pending_closed_and_invalid_shapes(self):
        for status in ("awaiting_owner", "closed"):
            with self.assertRaises(ValueError):
                decode_snapshot(json.dumps(marker(status) | {"frames": [frame(1, "Idle", [])]}).encode())
        data = attached(2, 1, [frame(2, "Loading", [4])])
        for modified in (data | {"drained_through": 3}, data | {"known_through": 1},
                         attached(2, 1, [frame(2, "Loading", [4])], "PRIVATE"),
                         data | {"known_through": 2**63}, data | {"payload": "PRIVATE"}):
            with self.assertRaises(ValueError):
                decode_snapshot(json.dumps(modified).encode())

    def test_identity_change_and_watermark_regression_are_terminal(self):
        original = attached(2, 2, [frame(2, "Loading", [4])])
        for malformed in (attached(1, 1, [frame(1, "Idle", [])]),
                          attached(2, 1, [frame(2, "Loading", [4])]),
                          attached(2, 2, [frame(2, "Loading", [4])], OTHER), marker("awaiting_owner")):
            source = ScriptedSource([original, malformed, original])
            reader = LiveReader(source)
            self.assertEqual("attached", reader.list_machines()["status"])
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertEqual(2, source.calls)  # never reconnect after terminal loss
            with self.assertRaises(ValueError):
                reader.get_state(INSTANCE)

    def test_source_disappearance_discards_previously_seen_display(self):
        reader = LiveReader(ScriptedSource([attached(1, 1, [frame(1, "Idle", [])])]))
        self.assertEqual("Idle", reader.get_state(INSTANCE)["frame"]["phase"])
        self.assertEqual([], reader.list_machines()["machines"])
        with self.assertRaises(ValueError):
            reader.get_state(INSTANCE)


class LiveProtocolTest(unittest.IsolatedAsyncioTestCase):
    async def test_real_sdk_pending_following_gap_and_revocation(self):
        high = 9007199254740992
        idle = frame(high, "Loading", [4])
        success = frame(high + 1, "Success", [6])
        follow = attached(high, high, [idle])
        advance = attached(high + 1, high, [idle, success])
        snapshots = [marker("awaiting_owner"), marker("awaiting_owner"), follow, follow, advance,
                     marker("closed"), advance]
        source = ScriptedSource(snapshots)
        async with asyncio.timeout(15):
            async with create_connected_server_and_client_session(build_reader_server(LiveReader(source))) as session:
                tools = (await session.list_tools()).tools
                self.assertEqual({"actron_list_machines", "actron_get_state", "actron_get_trace"}, {t.name for t in tools})
                for tool in tools:
                    self.assertTrue(tool.annotations.readOnlyHint)
                pending = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual({"mode": "live_synthetic", "status": "awaiting_owner", "machines": []}, pending)
                self.assertTrue((await session.call_tool("actron_get_state", {"instance": INSTANCE})).isError)
                listing = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual(INSTANCE, listing["machines"][0]["instance"])
                latest = (await session.call_tool("actron_get_state", {"instance": INSTANCE})).structuredContent
                self.assertEqual(str(high), latest["frame"]["ordinal"])
                trace = (await session.call_tool("actron_get_trace", {"instance": INSTANCE, "after": str(high - 2)})).structuredContent
                self.assertEqual([str(high), str(high + 1)], [f["ordinal"] for f in trace["frames"]])
                self.assertEqual([{"first": str(high - 1), "last": str(high - 1)}], trace["gaps"])
                self.assertEqual(str(high), trace["drained_through"])
                self.assertEqual(str(high + 1), trace["known_through"])
                closed = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual({"mode": "live_synthetic", "status": "closed", "machines": []}, closed)
                self.assertTrue((await session.call_tool("actron_get_state", {"instance": INSTANCE})).isError)
                self.assertTrue((await session.call_tool("actron_get_trace", {"instance": INSTANCE})).isError)
                self.assertTrue((await session.call_tool("actron_dispatch_intent", {"instance": INSTANCE})).isError)
        self.assertEqual(6, source.calls)


if __name__ == "__main__":
    unittest.main()
