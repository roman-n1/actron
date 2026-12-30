"""Check the actual generated Kotlin fixture through an independent MCP client."""

import asyncio
import json
import subprocess
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def verify(path):
    server = Path(__file__).with_name("server.py")
    params = StdioServerParameters(command=sys.executable, args=[str(server), str(path)])

    def cli(*args, expected=0):
        process = subprocess.run([sys.executable, "-S", str(server.with_name("cli.py")),
                                  "--display-fixture", str(path), *args],
                                 capture_output=True, text=True, timeout=5)
        assert process.returncode == expected and not process.stderr
        assert "PRIVATE-MCP" not in process.stdout
        return json.loads(process.stdout)

    async with asyncio.timeout(15):
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as session:
                initialized = await session.initialize()
                assert initialized.protocolVersion == "2025-11-25"
                names = {t.name for t in (await session.list_tools()).tools}
                assert names == {"actron_list_machines", "actron_get_state", "actron_get_trace"}
                machines = await session.call_tool("actron_list_machines", {})
                assert not machines.isError and machines.structuredContent["mode"] == "offline_recording"
                assert cli("list") == machines.structuredContent
                machine = machines.structuredContent["machines"][0]
                assert machine == {"instance": "synthetic-city-search", "definition": "city-search", "version": "19"}
                args = {"instance": machine["instance"]}
                trace = await session.call_tool("actron_get_trace", args | {"after": "0", "limit": 64})
                assert not trace.isError
                display = trace.structuredContent
                assert cli("trace", "--after", "0", "--limit", "64") == display
                assert display["complete"] and display["mode"] == "offline_recording"
                assert [row["phase"] for row in display["frames"]] == ["Loading", "Success"]
                loading, success = display["frames"]
                assert int(loading["ordinal"]) > 1 and success["ordinal"] == display["drained_through"]
                assert display["gaps"][0] == {"first": "1", "last": str(int(loading["ordinal"]) - 1)}
                assert success["transitions"] == [6]
                current = await session.call_tool("actron_get_state", args)
                assert not current.isError and current.structuredContent["frame"] == success
                assert current.structuredContent["kind"] == "last_observed"
                assert cli("state") == current.structuredContent
                first = await session.call_tool("actron_get_trace", args | {"after": "0", "limit": 1})
                assert not first.isError
                assert cli("trace", "--limit", "1") == first.structuredContent
                assert first.structuredContent["next_after"] == loading["ordinal"] and not first.structuredContent["complete"]
                tail = await session.call_tool("actron_get_trace", args | {"after": loading["ordinal"], "limit": 1})
                assert not tail.isError
                assert cli("trace", "--after", loading["ordinal"], "--limit", "1") == tail.structuredContent
                assert [row["phase"] for row in tail.structuredContent["frames"]] == ["Success"]
                assert tail.structuredContent["complete"]
                for forbidden in ("verify", "regression"):
                    assert cli(forbidden, expected=2) == {"error": "operation_rejected"}
                raw = str(trace.model_dump()) + str(current.model_dump())
                for token in ("PRIVATE-MCP", "61.123456", "-73.654321", "query", "revision", "results"):
                    assert token not in raw
                assert (await session.call_tool("actron_dispatch_intent", args)).isError
    print("Actual synthetic committed Loading/Success, real transition 6, and explicit observation gap inspected through MCP (stdio, 2025-11-25).")
    print("SDK-free CLI and MCP agree on the closed actual display, pagination and explicit gaps; replay and source are rejected.")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Supply the generated Kotlin fixture path")
    asyncio.run(verify(Path(sys.argv[1])))
