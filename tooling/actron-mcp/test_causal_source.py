import copy
import json
import unittest

from causal_source import CausalReceipt


def record(seq="1"):
    return {
        "actron.definition": "causal-search", "actron.version": "1",
        "actron.store": "synthetic-causal-search", "actron.trace": f"synthetic-causal-search/{seq}",
        "actron.sequence": seq, "actron.input": seq, "actron.input.kind": "dispatch",
        "actron.outcome": "ignored:NoTransition", "actron.incomplete": "false", "actron.transitions": "",
        "actron.commands": "", "actron.root.store": "synthetic-causal-search", "actron.root.sequence": seq,
        "actron.root.input": seq, "selection.active": "Loading", "selection.candidates": "3:GuardRejected", "selection.guards": "3:false",
    }


def receipt(*events, through="1"):
    return {"format": "actron.synthetic.causal-diagnostics/1", "through": through, "events": list(events)}


def parse(data):
    return CausalReceipt(json.dumps(data).encode())


class CausalAdmissionTests(unittest.TestCase):
    def test_strict_admission_never_exposes_arbitrary_metadata(self):
        for key, value in [
            ("action", "SECRET"), ("actron.context", "SECRET"), ("actron.failure.type", "SECRET"),
            ("selection.guards", "3:SECRET"), ("actron.outcome", "ignored:SECRET"),
            ("actron.sequence", "01"), ("actron.sequence", 1), ("actron.trace", "SECRET"),
            ("actron.transitions", "3"), ("actron.root.store", "SECRET"),
        ]:
            event = record() | {key: value}
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "Invalid synthetic causal receipt"):
                parse(receipt(event))

    def test_high_decimal_cursors_and_eviction(self):
        high = 9007199254740992
        top = str(2**63 - 1)
        source = parse(receipt(record(str(high)), record(str(high+1)), through=top))
        first = source.trace(str(high-1), 1)
        self.assertEqual(str(high), first["next_after"])
        tail = source.trace(first["next_after"], 2)
        self.assertEqual(str(high+1), tail["events"][0]["event"]["sequence"])
        self.assertEqual([{"first": str(high+2), "last": top}], tail["gaps"])

    def test_reject_invalid_ancestry_and_retained_gap(self):
        ancestor = record("2") | {"actron.outcome": "handled", "actron.commands": "1"}
        child = record("3") | {
            "actron.root.sequence": "2", "actron.root.input": "2",
            "actron.trace": "synthetic-causal-search/2",
            "actron.parent.sequence": "2", "actron.parent.input": "2",
            "actron.parent.store": "synthetic-causal-search",
            "actron.input.kind": "command-result", "actron.command": "1",
        }
        source = parse(receipt(child, through="3"))
        self.assertEqual(["2"], source.explain(3)["missing_ancestors"])
        self.assertFalse(source.explain(3)["lineage_complete"])
        self.assertTrue(parse(receipt(ancestor, child, through="3")).explain(3)["lineage_complete"])
        invalid = copy.deepcopy(child)
        invalid["actron.parent.sequence"] = "3"
        with self.assertRaises(ValueError):
            parse(receipt(invalid, through="3"))


class CausalProtocolTests(unittest.IsolatedAsyncioTestCase):
    async def test_high_sequence_values_survive_actual_structured_mcp_output(self):
        import asyncio
        from pathlib import Path
        import sys
        import tempfile

        from mcp import ClientSession, StdioServerParameters
        from mcp.client.stdio import stdio_client

        high = 9007199254740992
        top = str(2**63 - 1)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "causal.json"
            path.write_text(json.dumps(receipt(record(str(high)), record(str(high+1)), through=top)))
            params = StdioServerParameters(command=sys.executable, args=[str(Path(__file__).with_name("server.py")), "--causal-fixture", str(path)])
            async with asyncio.timeout(10):
                async with stdio_client(params) as (read, write):
                    async with ClientSession(read, write) as session:
                        await session.initialize()
                        args = {"instance": "synthetic-causal-search", "after": str(high-1), "limit": 1}
                        first = await session.call_tool("actron_get_decisions", args)
                        self.assertFalse(first.isError)
                        self.assertEqual(str(high), first.structuredContent["events"][0]["event"]["sequence"])
                        tail = await session.call_tool("actron_get_decisions", args | {"after": first.structuredContent["next_after"]})
                        self.assertFalse(tail.isError)
                        self.assertEqual(str(high+1), tail.structuredContent["events"][0]["event"]["sequence"])
                        self.assertEqual(top, tail.structuredContent["next_after"])
                        self.assertTrue(tail.structuredContent["complete"])
                        self.assertEqual([{"first": str(high+2), "last": top}], tail.structuredContent["gaps"])
