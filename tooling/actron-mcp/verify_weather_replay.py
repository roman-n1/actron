"""Actual app-owned CurrentWeather machine recording through an explicit trusted JVM host."""
import argparse
import asyncio
import json
from pathlib import Path
import sys

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def verify(classpath, artifact):
    parameters = StdioServerParameters(
        command=sys.executable,
        args=[
            str(Path(__file__).with_name("server.py")),
            "--bug-classpath", classpath,
            "--bug-host-main", "actron.example.weather.app.debug.WeatherDeveloperReplayHost",
            "--bug-artifact", str(artifact),
        ],
    )
    async with asyncio.timeout(90):
        async with stdio_client(parameters) as (read, write):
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
                    assert "PRIVATE" not in json.dumps(result.structuredContent)
                    return result.structuredContent

                [session] = (await call("actron_list_bug_sessions"))["sessions"]
                assert session["definition"] == "current-weather" and session["version"] == "5"
                assert session["capability"] == "typed_replay"
                session_id = session["session"]
                steps = [
                    await call("actron_get_bug_step", {"session": session_id, "position": i})
                    for i in range(session["step_count"])
                ]
                assert any(step["after"]["phase"] == "Loading" for step in steps)
                assert any(step["input"] == "entry_result" and step["after"]["phase"] == "Success" for step in steps)
                assert all(set(step["before"]) == {"phase"} and set(step["after"]) == {"phase"} for step in steps)
                checks = await call("actron_verify_bug_replay", {"session": session_id})
                assert checks["checks"] == [
                    {"label": "current-weather-app", "status": "matched", "count": session["step_count"]},
                ]
                assert (await client.call_tool("actron_get_bug_regression", {"session": session_id})).isError
                print(f"MCP {initialization.protocolVersion}: actual CurrentWeather v5, {session['step_count']} steps matched; private fields withheld, no fixture oracle")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    args = parser.parse_args()
    asyncio.run(verify(args.classpath, args.artifact))


if __name__ == "__main__":
    main()
