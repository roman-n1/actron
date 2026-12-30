"""Exercise the MCP protocol, not just Python tool functions."""

import asyncio
import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

SERVER = Path(__file__).with_name("server.py")


def receipt():
    return {
        "format": "actron.weather.mcp-fixture/1",
        "machine": {"instance": "synthetic-city-search", "definition": "city-search", "version": "19"},
        "delivery": {"kind": "closed", "through": 6},
        "frames": [
            {"ordinal": 1, "phase": "Idle", "active": ["Idle"], "transitions": []},
            {"ordinal": 3, "phase": "Loading", "active": ["Loading"], "transitions": [4]},
            {"ordinal": 4, "phase": "Success", "active": ["Success"], "transitions": [6]},
        ],
    }


class ProtocolTest(unittest.IsolatedAsyncioTestCase):
    async def test_real_stdio_client_queries_closed_display_and_paged_gaps(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            source = json.dumps(receipt())
            path.write_text(source, encoding="utf-8")
            params = StdioServerParameters(command=sys.executable, args=[str(SERVER), str(path)])
            async with asyncio.timeout(10):
                async with stdio_client(params) as (read, write):
                    async with ClientSession(read, write) as session:
                        initialized = await session.initialize()
                        self.assertEqual("2025-11-25", initialized.protocolVersion)
                        tools = (await session.list_tools()).tools
                        self.assertEqual({"actron_list_machines", "actron_get_state", "actron_get_trace"}, {t.name for t in tools})
                        for tool in tools:
                            self.assertTrue(tool.annotations.readOnlyHint)
                            self.assertNotIn("path", tool.inputSchema.get("properties", {}))
                        listed = await session.call_tool("actron_list_machines", {})
                        self.assertFalse(listed.isError)
                        self.assertEqual("offline_recording", listed.structuredContent["mode"])
                        self.assertEqual("synthetic-city-search", listed.structuredContent["machines"][0]["instance"])
                        args = {"instance": "synthetic-city-search"}
                        latest = (await session.call_tool("actron_get_state", args)).structuredContent
                        self.assertEqual("last_observed", latest["kind"])
                        self.assertEqual("Success", latest["frame"]["phase"])
                        self.assertEqual("4", latest["frame"]["ordinal"])
                        self.assertEqual("6", latest["drained_through"])
                        first = (await session.call_tool("actron_get_trace", args | {"after": "0", "limit": 2})).structuredContent
                        self.assertEqual(["1", "3"], [f["ordinal"] for f in first["frames"]])
                        self.assertEqual([{"first": "2", "last": "2"}], first["gaps"])
                        self.assertEqual("3", first["next_after"])
                        self.assertFalse(first["complete"])
                        tail = (await session.call_tool("actron_get_trace", args | {"after": "3", "limit": 2})).structuredContent
                        self.assertEqual(["4"], [f["ordinal"] for f in tail["frames"]])
                        self.assertEqual([{"first": "5", "last": "6"}], tail["gaps"])
                        self.assertTrue(tail["complete"])
                        self.assertEqual("6", tail["next_after"])
                        self.assertTrue((await session.call_tool("actron_get_state", {"instance": "other"})).isError)
                        self.assertTrue((await session.call_tool("actron_get_trace", args | {"after": "7"})).isError)
                        self.assertTrue((await session.call_tool("actron_get_trace", args | {"limit": 65})).isError)
                        self.assertTrue((await session.call_tool("actron_dispatch_intent", args)).isError)
            self.assertEqual(source, path.read_text(encoding="utf-8"))

    async def test_high_adjacent_ordinals_remain_distinct_structured_strings(self):
        data = receipt()
        high = 9007199254740992
        top = 2**63 - 1
        data["delivery"]["through"] = top
        data["frames"] = [
            {"ordinal": high, "phase": "Loading", "active": ["Loading"], "transitions": [4]},
            {"ordinal": high + 1, "phase": "Success", "active": ["Success"], "transitions": [6]},
        ]
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            path.write_text(json.dumps(data), encoding="utf-8")
            params = StdioServerParameters(command=sys.executable, args=[str(SERVER), str(path)])
            async with asyncio.timeout(10):
                async with stdio_client(params) as (read, write):
                    async with ClientSession(read, write) as session:
                        await session.initialize()
                        args = {"instance": "synthetic-city-search", "after": str(high - 1), "limit": 1}
                        first = (await session.call_tool("actron_get_trace", args)).structuredContent
                        self.assertEqual("9007199254740992", first["frames"][0]["ordinal"])
                        self.assertEqual("9007199254740992", first["next_after"])
                        self.assertFalse(first["complete"])
                        tail = (await session.call_tool("actron_get_trace", args | {"after": first["next_after"]})).structuredContent
                        self.assertEqual("9007199254740993", tail["frames"][0]["ordinal"])
                        self.assertEqual([{"first": "9007199254740994", "last": str(top)}], tail["gaps"])
                        self.assertEqual(str(top), tail["next_after"])
                        latest = (await session.call_tool("actron_get_state", {"instance": args["instance"]})).structuredContent
                        self.assertEqual("9007199254740993", latest["frame"]["ordinal"])
                        self.assertEqual(str(top), latest["drained_through"])
                        for bad in ("01", "-1", "+1", "١", "9223372036854775808", "", 9007199254740992):
                            self.assertTrue((await session.call_tool("actron_get_trace", args | {"after": bad})).isError)

    async def test_missing_display_not_invented_for_drained_recording(self):
        from display_source import Recording
        data = receipt()
        data["frames"] = []
        snapshot = Recording.from_bytes(json.dumps(data).encode())
        self.assertEqual("not_observed", snapshot.latest()["kind"])
        self.assertEqual([{"first": "1", "last": "6"}], snapshot.trace("0", 64)["gaps"])


class AdmissionTest(unittest.TestCase):
    def test_bad_receipt_fails_before_mcp_initialization_and_does_not_echo_payload(self):
        data = receipt()
        data["frames"][0]["raw"] = "PRIVATE-STARTUP-DATA"
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.json"
            path.write_text(json.dumps(data), encoding="utf-8")
            completed = subprocess.run(
                [sys.executable, str(SERVER), str(path)],
                input='{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}\n',
                capture_output=True, text=True, timeout=5,
            )
            self.assertNotEqual(0, completed.returncode)
            self.assertEqual("", completed.stdout)
            self.assertIn("Cannot admit synthetic Inspector receipt", completed.stderr)
            self.assertNotIn("PRIVATE-STARTUP-DATA", completed.stderr)

    @unittest.skipUnless(hasattr(os, "mkfifo"), "FIFO is a POSIX special file")
    def test_special_file_is_rejected_without_blocking(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fifo"
            os.mkfifo(path)
            completed = subprocess.run([sys.executable, str(SERVER), str(path)], capture_output=True, timeout=5)
            self.assertNotEqual(0, completed.returncode)
            self.assertEqual(b"", completed.stdout)

    def test_cursor_on_lost_ordinal_and_end_do_not_invent_frames(self):
        from display_source import Recording
        snapshot = Recording.from_bytes(json.dumps(receipt()).encode())
        interval = snapshot.trace("2", 1)
        self.assertEqual(["3"], [row["ordinal"] for row in interval["frames"]])
        self.assertEqual([], interval["gaps"])
        self.assertEqual("3", interval["next_after"])
        empty = snapshot.trace("6", 1)
        self.assertTrue(empty["complete"])
        self.assertEqual("6", empty["next_after"])
        self.assertEqual([], empty["frames"])
        self.assertEqual([], empty["gaps"])

    def test_strict_admission_rejects_raw_fields_wrong_ordinals_and_oversize(self):
        from display_source import Recording
        from receipt_validation import MAX_BYTES
        variants = []
        for mutate in (
            lambda x: x["frames"][0].update(query="PRIVATE"),
            lambda x: x["frames"][0].update(phase="PRIVATE"),
            lambda x: x["frames"][0].update(active=["PRIVATE"]),
            lambda x: x["frames"][0].update(transitions=[999]),
            lambda x: x["frames"][1].update(ordinal=1),
            lambda x: x["frames"][1].update(ordinal=True),
            lambda x: x["delivery"].update(through=2),
            lambda x: x["delivery"].update(through=2**63),
            lambda x: x["delivery"].update(kind="live"),
            lambda x: x["machine"].update(instance="PRIVATE"),
            lambda x: x.update(format="actron.weather.display/3"),
            lambda x: x.update(raw="PRIVATE"),
        ):
            data = copy.deepcopy(receipt())
            mutate(data)
            variants.append(json.dumps(data).encode())
        variants.extend([b"{}", b'{"format":1,"format":2}', b"\xff", b" " * (MAX_BYTES + 1)])
        for raw in variants:
            with self.subTest(raw=raw[:64]):
                with self.assertRaises(ValueError) as failure:
                    Recording.from_bytes(raw)
                self.assertNotIn("PRIVATE", str(failure.exception))


if __name__ == "__main__":
    unittest.main()
