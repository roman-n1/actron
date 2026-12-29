"""Official SDK boundary tests for the owner-selected generic metadata reader."""
import asyncio
import json
import unittest

from mcp.shared.memory import create_connected_server_and_client_session

from metadata_group_source import FORMAT, VOCABULARY, GroupReader, decode_group, parse_vocabulary
from server import build_reader_server

FIRST = "switch/one"
SECOND = "switch/two"


def definition(instance):
    return {"instance": instance, "definition": "switch", "version": "1",
            "nodes": ["Off", "On"], "transition_count": 2}


def vocabulary():
    entries = parse_vocabulary(json.dumps({
        "format": VOCABULARY, "machines": [definition(FIRST), definition(SECOND)]
    }).encode())
    return {entry.instance: entry for entry in entries}


def entry(instance, ordinal, active, edges, drained=None):
    return {"machine": {"instance": instance, "definition": "switch", "version": "1"},
            "known_through": ordinal, "drained_through": ordinal if drained is None else drained,
            "frames": [{"ordinal": ordinal, "active": [active], "transitions": edges}]}


def group(*entries):
    return {"format": FORMAT, "status": "observing", "machines": list(entries)}


class Scripted:
    def __init__(self, snapshots):
        self.snapshots = iter(snapshots)
        self.calls = 0

    def __call__(self):
        self.calls += 1
        try:
            return decode_group(json.dumps(next(self.snapshots)).encode(), vocabulary())
        except StopIteration:
            raise OSError("Owner disconnected") from None


class MetadataBoundaryTest(unittest.TestCase):
    def test_strict_vocabulary_and_snapshot(self):
        for machines in ([definition(FIRST), definition(FIRST)],
                         [definition(FIRST) | {"nodes": ["Off", "Off"]}],
                         [definition(FIRST) | {"transition_count": -1}]):
            with self.assertRaises(ValueError):
                parse_vocabulary(json.dumps({"format": VOCABULARY, "machines": machines}).encode())
        original = entry(FIRST, 1, "Off", [0])
        for bad in (
            group(original, original),
            group(entry("unapproved", 1, "Off", [])),
            group(entry(FIRST, 1, "PRIVATE DATA", [])),
            group(entry(FIRST, 1, "PrivateField", [])),
            group(entry(FIRST, 1, "Off", [2])),
            group(original | {"raw_context": "PRIVATE"}),
            group(original | {"drained_through": 2}),
            group(original | {"machine": original["machine"] | {"version": "2"}}),
        ):
            with self.assertRaises(ValueError):
                decode_group(json.dumps(bad).encode(), vocabulary())

    def test_reappearance_regression_and_lost_source_close_terminally(self):
        a = entry(FIRST, 2, "On", [0])
        b = entry(SECOND, 3, "Off", [], 2)
        for bad in (group(entry(SECOND, 2, "Off", [])),
                    group(entry(SECOND, 4, "On", [0], 1)), group(a, b)):
            source = Scripted([group(a, b), group(b), bad, group(a, b)])
            reader = GroupReader(source)
            self.assertEqual([FIRST, SECOND], [m["instance"] for m in reader.list_machines()["machines"]])
            self.assertEqual([SECOND], [m["instance"] for m in reader.list_machines()["machines"]])
            self.assertEqual("closed", reader.list_machines()["status"])
            self.assertEqual([], reader.list_machines()["machines"])
            self.assertEqual(3, source.calls)
        reader = GroupReader(Scripted([group(a)]))
        self.assertEqual(["On"], reader.get_state(FIRST)["frame"]["active"])
        self.assertEqual("closed", reader.list_machines()["status"])
        with self.assertRaises(ValueError):
            reader.get_state(FIRST)


class MetadataSDKTest(unittest.IsolatedAsyncioTestCase):
    async def test_sdk_exact_instances_gap_and_owner_revocation(self):
        high = 9007199254740992
        a = entry(FIRST, high, "On", [0], high - 1)
        b = entry(SECOND, 1, "Off", [])
        after = entry(SECOND, 2, "On", [0])
        source = Scripted([
            group(), group(a, b), group(a, b), group(a, b), group(a, b),
            group(after), group(after), group(after),
        ])
        async with asyncio.timeout(15):
            async with create_connected_server_and_client_session(build_reader_server(GroupReader(source))) as session:
                tools = (await session.list_tools()).tools
                self.assertEqual({"actron_list_machines", "actron_get_state", "actron_get_trace"}, {t.name for t in tools})
                self.assertTrue(all(tool.annotations.readOnlyHint for tool in tools))
                pending = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual([], pending["machines"])
                listing = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual([FIRST, SECOND], [m["instance"] for m in listing["machines"]])
                first = (await session.call_tool("actron_get_state", {"instance": FIRST})).structuredContent
                second = (await session.call_tool("actron_get_state", {"instance": SECOND})).structuredContent
                self.assertEqual(["On"], first["frame"]["active"])
                self.assertEqual(["Off"], second["frame"]["active"])
                self.assertEqual(str(high), first["frame"]["ordinal"])
                trace = (await session.call_tool("actron_get_trace", {"instance": FIRST, "after": str(high - 2)})).structuredContent
                self.assertEqual([{"first": str(high - 1), "last": str(high - 1)}], trace["gaps"])
                self.assertEqual(str(high - 1), trace["drained_through"])
                listing = (await session.call_tool("actron_list_machines", {})).structuredContent
                self.assertEqual([SECOND], [m["instance"] for m in listing["machines"]])
                self.assertTrue((await session.call_tool("actron_get_state", {"instance": FIRST})).isError)
                latest = (await session.call_tool("actron_get_state", {"instance": SECOND})).structuredContent
                self.assertEqual(["On"], latest["frame"]["active"])
                self.assertTrue((await session.call_tool("actron_dispatch_intent", {"instance": SECOND})).isError)
