"""Independent actual MCP SDK stdio witness against the Kotlin-produced causal receipt."""

import asyncio
import json
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def verify(path):
    assert "PRIVATE-" not in path.read_text()
    params = StdioServerParameters(command=sys.executable, args=[str(Path(__file__).with_name("server.py")), "--causal-fixture", str(path)])
    async with asyncio.timeout(15):
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as session:
                assert (await session.initialize()).protocolVersion == "2025-11-25"
                tools = (await session.list_tools()).tools
                assert {tool.name for tool in tools} == {"actron_list_machines", "actron_get_decisions", "actron_explain_decision"}
                assert all(tool.annotations.readOnlyHint for tool in tools)
                args = {"instance": "synthetic-causal-search"}

                async def call(name, values):
                    result = await session.call_tool(name, values)
                    assert not result.isError, name
                    assert "PRIVATE-" not in json.dumps(result.structuredContent)
                    return result.structuredContent

                first = await call("actron_get_decisions", args | {"limit": 2})
                assert first["gaps"] == [{"first": "1", "last": "2"}]
                assert first["next_after"] == "4" and not first["complete"]
                tail = await call("actron_get_decisions", args | {"after": first["next_after"]})
                assert tail["complete"] and tail["next_after"] == "8"
                stale = await call("actron_explain_decision", args | {"sequence": "6"})
                assert stale["event"]["outcome"] == "ignored:StaleCommand"
                assert stale["event"]["parent"] == "3" and stale["event"]["root"] == "2"
                assert stale["event"]["provenance"] == {"kind": "command", "id": "1"}
                assert stale["missing_ancestors"] == ["2"] and not stale["lineage_complete"]
                assert stale["event"]["transitions"] == []
                old_revision = await call("actron_explain_decision", args | {"sequence": "7"})
                assert old_revision["event"]["outcome"] == "ignored:NoTransition"
                assert old_revision["event"]["active_before"] == ["Loading"]
                assert old_revision["event"]["guards"] == [{"transition": 3, "result": "false"}]
                assert old_revision["event"]["candidates"] == [{"transition": 3, "result": "GuardRejected"}]
                fresh = await call("actron_explain_decision", args | {"sequence": "8"})
                assert fresh["event"]["outcome"] == "handled" and fresh["event"]["transitions"] == [3]
                assert fresh["event"]["guards"] == [{"transition": 3, "result": "true"}]
                assert fresh["event"]["parent"] == "5" and fresh["event"]["root"] == "4"
                assert fresh["lineage_complete"]
                timer = await call("actron_explain_decision", args | {"sequence": "5"})
                assert timer["event"]["provenance"] == {"kind": "timer", "id": "2"}
                assert timer["event"]["commands_registered"] == ["2"] and timer["event"]["parent"] == "4"
                missing = await call("actron_explain_decision", args | {"sequence": "2"})
                assert missing["kind"] == "not_retained"
                assert (await session.call_tool("actron_dispatch", args)).isError
                assert (await session.call_tool("actron_explain_decision", args | {"sequence": "9"})).isError
    print("MCP causal fixture: stale command, rejected revision, fresh result, timer/command lineage and gaps verified")


if __name__ == "__main__":
    asyncio.run(verify(Path(sys.argv[1])))
