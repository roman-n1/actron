"""Actual app-owned CurrentWeather machine recording through an explicit trusted JVM host."""
import argparse
import asyncio
import json
from pathlib import Path
import sys
import subprocess

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import get_default_environment, stdio_client

from bug_source import BugAdmissionError, BugReader


HOST_MAIN = "actron.example.weather.app.debug.WeatherDeveloperReplayHost"


async def verify(classpath, artifact, java_executable=None):
    # Fail before SDK initialization at an explicit readable stage. The preflight
    # runs the exact trusted host/launcher with the same environment SDK stdio inherits.
    try:
        reader = BugReader.load(classpath, HOST_MAIN, artifact, java_executable=java_executable, env=get_default_environment())
    except BugAdmissionError as error:
        raise SystemExit(f"Actron Weather host preflight failed ({error.code})") from None
    [selected] = reader.sessions()["sessions"]
    if selected["capability"] != "typed_replay" or selected["definition"] != "current-weather" or selected["version"] != "5":
        raise SystemExit("Actron Weather host preflight failed (host_report_identity)")
    print("Actron Weather host preflight admitted typed recording", flush=True)
    flags = [
        str(Path(__file__).with_name("server.py")),
        "--bug-classpath", classpath, "--bug-host-main", HOST_MAIN,
        "--bug-artifact", str(artifact),
    ]
    if java_executable is not None:
        flags += ["--bug-java", str(java_executable)]
    parameters = StdioServerParameters(command=sys.executable, args=flags)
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
                cli = [sys.executable, "-S", str(Path(__file__).with_name("cli.py")),
                       "--classpath", classpath, "--host-main", HOST_MAIN, "--artifact", str(artifact)]
                if java_executable is not None:
                    cli += ["--java", str(java_executable)]
                matched = subprocess.run([*cli, "verify"], capture_output=True, text=True, timeout=40, env=get_default_environment())
                assert matched.returncode == 0 and json.loads(matched.stdout) == checks
                denied = subprocess.run([*cli, "regression"], capture_output=True, text=True, timeout=40, env=get_default_environment())
                assert denied.returncode == 2 and json.loads(denied.stdout) == {"error": "operation_rejected"}
                print("SDK-free CLI and MCP agree on matched CurrentWeather replay; source denied")
                print(f"MCP {initialization.protocolVersion}: actual CurrentWeather v5, {session['step_count']} steps matched; private fields withheld, no fixture oracle")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--java-executable", type=Path)
    args = parser.parse_args()
    asyncio.run(verify(args.classpath, args.artifact, args.java_executable))


if __name__ == "__main__":
    main()
