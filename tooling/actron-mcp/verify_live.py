"""Independent actual MCP SDK stdio witness, driven by the Kotlin fixture owner.

The stdin/stdout coordination here belongs to the test owner process, NOT the
agent MCP server. Only this test script emits milestones; no MCP tool can drive
owner actions, permission, or revocation.
"""

import asyncio
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def milestone(report, expected):
    print(report, flush=True)
    observed = await asyncio.to_thread(sys.stdin.readline)
    assert observed.strip() == expected


async def verify(path):
    server = Path(__file__).with_name("server.py")
    params = StdioServerParameters(command=sys.executable, args=[str(server), "--live-socket", str(path)])
    async with asyncio.timeout(90):
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as session:
                initialized = await session.initialize()
                assert initialized.protocolVersion == "2025-11-25"
                tools = (await session.list_tools()).tools
                assert {tool.name for tool in tools} == {"actron_list_machines", "actron_get_state", "actron_get_trace"}
                assert all(tool.annotations.readOnlyHint for tool in tools)

                async def call(name, args):
                    result = await session.call_tool(name, args)
                    assert not result.isError
                    display = result.structuredContent
                    for marker in ("PRIVATE-MCP-LIVE", "61.123456", "-73.654321", "query", "revision", "results"):
                        assert marker not in str(display)
                    return display

                listing = await call("actron_list_machines", {})
                assert listing == {"mode": "live_synthetic", "status": "awaiting_owner", "machines": []}
                assert (await session.call_tool("actron_get_state", {"instance": "synthetic-city-search"})).isError
                await milestone("awaiting-owner", "approved")

                listing = await call("actron_list_machines", {})
                assert listing["status"] == "attached" and len(listing["machines"]) == 1
                machine = listing["machines"][0]
                instance = machine["instance"]
                assert machine["definition"] == "city-search" and machine["version"] == "19"
                args = {"instance": instance}
                idle = await call("actron_get_state", args)
                assert idle["frame"]["phase"] == "Idle" and idle["frame"]["ordinal"] == "1"
                assert idle["instance"] == instance and idle["mode"] == "live_synthetic"
                await milestone("idle-observed", "search-started")

                loading = await call("actron_get_state", args)
                assert loading["instance"] == instance and loading["frame"]["phase"] == "Loading"
                ordinal = loading["frame"]["ordinal"]
                assert int(ordinal) > 2  # one or more skipped observations, not missing commits
                trace = await call("actron_get_trace", args | {"after": "1", "limit": 64})
                assert [row["phase"] for row in trace["frames"]] == ["Loading"]
                assert trace["gaps"] == [{"first": "2", "last": str(int(ordinal) - 1)}]
                assert trace["drained_through"] == ordinal == trace["known_through"]
                await milestone("loading-observed", "search-completed")

                success = await call("actron_get_state", args)
                assert success["instance"] == instance and success["frame"]["phase"] == "Success"
                assert success["frame"]["transitions"] == [6]
                assert int(success["frame"]["ordinal"]) > int(ordinal)
                trace = await call("actron_get_trace", args | {"after": ordinal})
                assert [row["phase"] for row in trace["frames"]] == ["Success"]
                assert trace["frames"][0] == success["frame"]
                assert trace["gaps"] == []
                await milestone("success-observed", "revoked")

                assert await call("actron_list_machines", {}) == {"mode": "live_synthetic", "status": "closed", "machines": []}
                assert (await session.call_tool("actron_get_state", args)).isError
                assert (await session.call_tool("actron_get_trace", args)).isError
                assert (await session.call_tool("actron_dispatch_intent", args)).isError
                print("closed-observed", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Supply the private synthetic read-bridge socket path")
    asyncio.run(verify(Path(sys.argv[1])))
