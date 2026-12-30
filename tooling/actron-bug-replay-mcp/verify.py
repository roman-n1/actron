"""Independent official SDK client for the unified Actron MCP adapter."""
import argparse
import asyncio
import json
import subprocess
import sys
from pathlib import Path

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

SERVER = Path(__file__).parent.parent / "actron-mcp" / "server.py"
CLI = SERVER.with_name("cli.py")
BUG_TOOLS = {"actron_list_bug_sessions", "actron_get_bug_step", "actron_verify_bug_replay"}
CAUSAL_TOOLS = {"actron_list_machines", "actron_get_decisions", "actron_explain_decision"}


def parameters(classpath, artifact, causal, host_main):
    args = [str(SERVER), "--bug-classpath", classpath, "--bug-host-main", host_main, "--bug-artifact", str(artifact)]
    if causal is not None:
        args += ["--causal-fixture", str(causal)]
    return StdioServerParameters(command=sys.executable, args=args)


def cli_call(classpath, artifact, host_main, *operation, expected_exit=0):
    result = subprocess.run(
        [sys.executable, "-S", str(CLI), "--classpath", classpath,
         "--host-main", host_main, "--artifact", str(artifact), *operation],
        capture_output=True, text=True, timeout=40,
    )
    assert result.returncode == expected_exit, (operation, result.returncode)
    return json.loads(result.stdout)


async def verified_call(client, name, args=None):
    result = await client.call_tool(name, arguments=args or {})
    assert not result.isError, result
    return result.structuredContent


async def verify(classpath: str, artifact: Path, source: Path | None, causal: Path | None, host_main: str):
    async with asyncio.timeout(90):
        async with stdio_client(parameters(classpath, artifact, causal, host_main)) as (read, write):
            async with ClientSession(read, write) as client:
                initialization = await client.initialize()
                tools = await client.list_tools()
                expected = BUG_TOOLS | {"actron_get_bug_regression"}
                if causal is not None:
                    expected |= CAUSAL_TOOLS
                assert {tool.name for tool in tools.tools} == expected
                assert all(tool.annotations.readOnlyHint for tool in tools.tools)

                if causal is not None:
                    # Same actual SDK session reads independently produced causal evidence and typed bug.
                    observed = await verified_call(client, "actron_list_machines")
                    assert observed["machines"][0]["instance"] == "synthetic-causal-search"
                    stale = await verified_call(
                        client, "actron_explain_decision",
                        {"instance": "synthetic-causal-search", "sequence": "6"},
                    )
                    assert stale["event"]["outcome"] == "ignored:StaleCommand"
                    assert stale["missing_ancestors"] == ["2"]
                    print("Same MCP session: actual causal stale decision and retained missing ancestor")

                listing = await verified_call(client, "actron_list_bug_sessions")
                [session] = listing["sessions"]
                assert session["capability"] == "typed_replay"
                assert session["step_count"] == 10
                assert session["origin"] == "InitialSnapshot"
                session_id = session["session"]
                steps = [
                    await verified_call(client, "actron_get_bug_step", {"session": session_id, "position": i})
                    for i in range(session["step_count"])
                ]
                assert all(step["kind"] == "typed_recorded_step" for step in steps)
                assert all(steps[i]["after"] == steps[i + 1]["before"] for i in range(len(steps) - 1))
                assert any(s["outcome"] == "ignored_stale" for s in steps)
                assert any(s["input"] == "timer_fired" for s in steps)
                result = await verified_call(client, "actron_verify_bug_replay", {"session": session_id})
                assert result["capability"] == "typed_replay" and result["step_count"] == 10
                recorded, comparison = result["checks"]
                assert recorded == {"label": "recorded", "status": "matched", "count": 10}
                assert comparison["label"] == "candidate" and comparison["status"] == "diverged" and comparison["position"] == 5
                assert comparison["recorded"]["context"]["items"] == []
                assert comparison["actual"]["context"]["items"] == ["dogs"]
                assert comparison["categories"] == ["context"] and not comparison["identical_projection"]
                assert steps[5]["time_ms"] == "150"
                regression = await verified_call(client, "actron_get_bug_regression", {"session": session_id})
                assert regression["language"] == "kotlin" and "assertGeneratedRegression" in regression["source"]
                for arguments in (
                    {"session": "other", "position": 0},
                    {"session": session_id, "position": 10},
                ):
                    assert (await client.call_tool("actron_get_bug_step", arguments=arguments)).isError
                assert (await client.call_tool("actron_verify_bug_replay", arguments={"session": "other"})).isError
                assert cli_call(classpath, artifact, host_main, "list") == listing
                assert cli_call(classpath, artifact, host_main, "step", "5") == steps[5]
                assert cli_call(classpath, artifact, host_main, "verify", expected_exit=1) == result
                cli_regression = cli_call(classpath, artifact, host_main, "regression")
                assert cli_regression == regression
                if source is not None:
                    source.write_text(cli_regression["source"], encoding="utf-8")
                print("SDK-free CLI and MCP agree on precise divergence and regression source")
                print(f"MCP {initialization.protocolVersion}: 10 actual replay steps, first divergence at 5 (+150 ms)")


async def verify_view_only(classpath, artifact, host_main):
    async with asyncio.timeout(90):
        async with stdio_client(parameters(classpath, artifact, None, host_main)) as (read, write):
            async with ClientSession(read, write) as client:
                await client.initialize()
                assert {tool.name for tool in (await client.list_tools()).tools} == BUG_TOOLS
                listing = await verified_call(client, "actron_list_bug_sessions")
                [session] = listing["sessions"]
                assert session["capability"] == "view_only" and session["entry_count"] == 2
                assert session["known_gaps"] == [{"first": "1", "last": "1"}]
                session_id = session["session"]
                entry = await verified_call(client, "actron_get_bug_step", {"session": session_id, "position": 0})
                assert entry == {"kind": "view_only_history_entry", "sequence": "2", "display": {"label": "synthetic"}}
                assert (await client.call_tool("actron_verify_bug_replay", arguments={"session": session_id})).isError
                assert (await client.call_tool("actron_get_bug_regression", arguments={"session": session_id})).isError
                assert cli_call(classpath, artifact, host_main, "list") == listing
                assert cli_call(classpath, artifact, host_main, "step", "0") == entry
                for operation in ("verify", "regression"):
                    assert cli_call(classpath, artifact, host_main, operation, expected_exit=2) == {"error": "operation_rejected"}
                print("Actual HistoryRecording: view-only entries and known gap; replay/source denied")


async def verify_masked(classpath, artifact):
    host_main = "actron.developer.replay.MaskedSyntheticReplayHost"
    async with asyncio.timeout(90):
        async with stdio_client(parameters(classpath, artifact, None, host_main)) as (read, write):
            async with ClientSession(read, write) as client:
                await client.initialize()
                assert {tool.name for tool in (await client.list_tools()).tools} == BUG_TOOLS
                [session] = (await verified_call(client, "actron_list_bug_sessions"))["sessions"]
                result = await verified_call(client, "actron_verify_bug_replay", {"session": session["session"]})
                _, mismatch = result["checks"]
                assert mismatch["position"] == 5 and mismatch["categories"] == ["context"]
                assert mismatch["identical_projection"] and mismatch["recorded"] == mismatch["actual"]
                assert "dogs" not in str(mismatch) and "cats" not in str(mismatch)
                assert cli_call(classpath, artifact, host_main, "verify", expected_exit=1) == result
                assert cli_call(classpath, artifact, host_main, "regression", expected_exit=2) == {"error": "operation_rejected"}
                print("Masked same artifact: actual context divergence, identical projected states, no raw values/source")


async def run(args):
    await verify(args.classpath, args.artifact, args.source, args.causal_fixture, args.host_main)
    await verify_masked(args.classpath, args.artifact)
    if args.view_artifact is not None:
        await verify_view_only(args.classpath, args.view_artifact, args.host_main)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--host-main", required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--source", type=Path)
    parser.add_argument("--causal-fixture", type=Path)
    parser.add_argument("--view-artifact", type=Path)
    asyncio.run(run(parser.parse_args()))


if __name__ == "__main__":
    main()
