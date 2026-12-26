"""Verify the exact typed file saved by the opted-in tester selection against actual CitySearch."""
import argparse
import asyncio
import hashlib
import json
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def verify(classpath, artifact):
    original = artifact.read_bytes()
    assert 0 < len(original) <= 512 * 1024
    params = StdioServerParameters(
        command=sys.executable,
        args=[
            str(Path(__file__).with_name("server.py")),
            "--bug-classpath", classpath,
            "--bug-host-main", "actron.example.weather.app.debug.WeatherDeveloperReplayHost",
            "--bug-artifact", str(artifact),
        ],
    )
    async with asyncio.timeout(90):
        async with stdio_client(params) as (read, write):
            async with ClientSession(read, write) as client:
                initialization = await client.initialize()
                tools = (await client.list_tools()).tools
                assert {tool.name for tool in tools} == {
                    "actron_list_bug_sessions", "actron_get_bug_step", "actron_verify_bug_replay",
                }
                assert all(tool.annotations.readOnlyHint for tool in tools)

                async def call(name, args=None):
                    result = await client.call_tool(name, arguments=args or {})
                    assert not result.isError, result
                    assert "Synthetic city" not in json.dumps(result.structuredContent)
                    return result.structuredContent

                [session] = (await call("actron_list_bug_sessions"))["sessions"]
                assert session["definition"] == "city-search" and session["version"] == "19"
                assert session["capability"] == "typed_replay" and session["origin"] == "InitialSnapshot"
                session_id = session["session"]
                steps = [
                    await call("actron_get_bug_step", {"session": session_id, "position": i})
                    for i in range(session["step_count"])
                ]
                assert steps[-1]["after"] == {"phase": "Loading"}
                assert any(step["after"]["phase"] == "Debouncing" for step in steps)
                assert all(step["after"]["phase"] != "Success" for step in steps)
                checks = await call("actron_verify_bug_replay", {"session": session_id})
                assert checks["checks"] == [
                    {"label": "city-search-app", "status": "matched", "count": session["step_count"]},
                ]
                assert (await client.call_tool("actron_get_bug_regression", {"session": session_id})).isError
                assert artifact.read_bytes() == original
                print(f"MCP {initialization.protocolVersion}: selected CitySearch v19 Loading, {len(steps)} steps match; later Success excluded; file SHA-256 {hashlib.sha256(original).hexdigest()}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    args = parser.parse_args()
    asyncio.run(verify(args.classpath, args.artifact))


if __name__ == "__main__":
    main()
