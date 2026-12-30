"""Actual owner-controlled non-Weather Kotlin Store + official SDK stdio witness."""
import asyncio
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from verify_live import milestone

FIRST = "switch/first"
SECOND = "switch/second"


async def verify(path, vocabulary):
    server = Path(__file__).with_name("server.py")
    params = StdioServerParameters(command=sys.executable, args=[
        str(server), "--metadata-group-socket", str(path), "--metadata-vocabulary", str(vocabulary)])
    async with asyncio.timeout(90):
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as session:
                assert (await session.initialize()).protocolVersion == "2025-11-25"
                tools = (await session.list_tools()).tools
                assert {tool.name for tool in tools} == {"actron_list_machines", "actron_get_state", "actron_get_trace"}
                assert all(tool.annotations.readOnlyHint for tool in tools)

                async def call(name, args):
                    result = await session.call_tool(name, args)
                    assert not result.isError, name
                    return result.structuredContent

                async def listing():
                    return [machine["instance"] for machine in (await call("actron_list_machines", {}))["machines"]]

                async def active(instance):
                    return (await call("actron_get_state", {"instance": instance}))["frame"]["active"]

                assert await listing() == []
                assert (await session.call_tool("actron_get_state", {"instance": FIRST})).isError
                await milestone("pending", "approved")
                assert await listing() == [FIRST, SECOND]
                assert await active(FIRST) == ["Off"] and await active(SECOND) == ["Off"]
                await milestone("both-idle", "first-on")
                assert await active(FIRST) == ["On"] and await active(SECOND) == ["Off"]
                trace = await call("actron_get_trace", {"instance": FIRST})
                assert [frame["active"] for frame in trace["frames"]] == [["Off"], ["On"]]
                assert (await session.call_tool("actron_dispatch_intent", {"instance": SECOND})).isError
                await milestone("independent", "first-revoked")
                assert await listing() == [SECOND]
                assert (await session.call_tool("actron_get_state", {"instance": FIRST})).isError
                assert await active(SECOND) == ["On"]
                await milestone("second-only", "closed")
                assert await listing() == []
                assert (await session.call_tool("actron_get_state", {"instance": SECOND})).isError
                print("closed-observed", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Supply owner-selected private group socket and vocabulary")
    asyncio.run(verify(Path(sys.argv[1]), Path(sys.argv[2])))
