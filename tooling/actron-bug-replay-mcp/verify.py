"""Independent official SDK client against an actual synthetic typed file."""
import argparse
import asyncio
import sys
from pathlib import Path

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


async def verify(classpath: str, artifact: Path, source: Path | None):
    parameters = StdioServerParameters(
        command=sys.executable,
        args=[
            str(Path(__file__).with_name("server.py")),
            "--classpath", classpath,
            "--artifact", str(artifact),
        ],
    )
    async with stdio_client(parameters) as (read, write):
        async with ClientSession(read, write) as client:
            initialization = await client.initialize()
            tools = await client.list_tools()
            assert {tool.name for tool in tools.tools} == {
                "actron_list_bug_sessions", "actron_get_bug_step", "actron_verify_bug_replay", "actron_get_bug_regression",
            }
            assert all(tool.annotations.readOnlyHint for tool in tools.tools)

            async def call(name, args=None):
                result = await client.call_tool(name, arguments=args or {})
                assert not result.isError, result
                return result.structuredContent

            listing = await call("actron_list_bug_sessions")
            [session] = listing["sessions"]
            assert session["capability"] == "typed_replay"
            assert session["step_count"] == 10
            session_id = session["session"]
            steps = [
                await call("actron_get_bug_step", {"session": session_id, "position": i})
                for i in range(session["step_count"])
            ]
            assert all(steps[i]["after"] == steps[i + 1]["before"] for i in range(len(steps) - 1))
            assert any(s["outcome"] == "ignored_stale" for s in steps)
            assert any(s["input"] == "timer_fired" for s in steps)
            result = await call("actron_verify_bug_replay", {"session": session_id})
            assert result["reproduction"] == "matched" and result["verified_steps"] == 10
            comparison = result["comparison"]
            assert comparison["status"] == "diverged" and comparison["position"] == 5
            assert comparison["recorded"]["context"]["items"] == []
            assert comparison["actual"]["context"]["items"] == ["dogs"]
            assert steps[5]["time_ms"] == 150
            regression = await call("actron_get_bug_regression", {"session": session_id})
            assert regression["language"] == "kotlin" and "assertGeneratedRegression" in regression["source"]
            for arguments in (
                {"session": "other", "position": 0},
                {"session": session_id, "position": 10},
            ):
                assert (await client.call_tool("actron_get_bug_step", arguments=arguments)).isError
            if source is not None:
                source.write_text(regression["source"], encoding="utf-8")
            print(f"MCP {initialization.protocolVersion}: 10 actual replay steps, first divergence at 5 (+150 ms)")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--source", type=Path)
    args = parser.parse_args()
    asyncio.run(verify(args.classpath, args.artifact, args.source))


if __name__ == "__main__":
    main()
