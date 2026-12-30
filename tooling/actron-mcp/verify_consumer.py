"""Independent local owner + real SDK reading a separate JVM consumer process.

The owner's stdin is never available to MCP. A session is local to the private
Unix socket; this does not prove authenticated network or phone connectivity.
"""
import argparse
import asyncio
from contextlib import asynccontextmanager
from pathlib import Path
import stat
import sys
from zipfile import ZipFile

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

FIRST = "switch/first"
SECOND = "switch/second"


class Owner:
    def __init__(self, process):
        self.process = process

    async def line(self):
        line = await asyncio.wait_for(self.process.stdout.readline(), 15)
        assert line, "Consumer ended unexpectedly"
        return line.decode().strip()

    async def command(self, value, expected):
        self.process.stdin.write((value + "\n").encode())
        await self.process.stdin.drain()
        assert await self.line() == expected, value

    async def new_session(self):
        self.process.stdin.write(b"session\n")
        await self.process.stdin.drain()
        path = Path(await self.line())
        assert path.is_socket()
        assert not stat.S_IMODE(path.parent.stat().st_mode) & 0o077
        return path


@asynccontextmanager
async def reader(path):
    server = Path(__file__).with_name("server.py")
    params = StdioServerParameters(command=sys.executable, args=[
        str(server), "--metadata-group-socket", str(path),
        "--metadata-vocabulary", str(path.with_name("vocabulary.json"))])
    async with stdio_client(params) as (read, write):
        async with ClientSession(read, write) as session:
            assert (await session.initialize()).protocolVersion == "2025-11-25"
            tools = (await session.list_tools()).tools
            assert {tool.name for tool in tools} == {
                "actron_list_machines", "actron_get_state", "actron_get_trace"}
            assert all(tool.annotations.readOnlyHint for tool in tools)
            yield session


async def call(session, name, args):
    result = await session.call_tool(name, args)
    assert not result.isError, name
    assert "PRIVATE-CONSUMER" not in str(result.structuredContent)
    return result.structuredContent


async def listing(session):
    return await call(session, "actron_list_machines", {})


async def active(session, instance):
    frame = (await call(session, "actron_get_state", {"instance": instance}))["frame"]
    return frame["active"], frame["ordinal"]


async def assert_unavailable(session, instance):
    assert (await session.call_tool("actron_get_state", {"instance": instance})).isError


async def verify(owner):
    assert await owner.line() == "ready"
    denied_path = await owner.new_session()
    async with reader(denied_path) as session:
        assert (await listing(session))["machines"] == []
        await assert_unavailable(session, FIRST)
        await owner.command("deny", "denied")
        assert (await listing(session))["status"] == "closed"
        await owner.command("end", "ended")
        assert not denied_path.exists()
        await assert_unavailable(session, SECOND)

    approved_path = await owner.new_session()
    assert approved_path != denied_path
    async with reader(approved_path) as session:
        assert (await listing(session))["machines"] == []
        await owner.command("grant", "granted")
        machines = (await listing(session))["machines"]
        assert [m["instance"] for m in machines] == [FIRST, SECOND]
        assert {m["definition"] for m in machines} == {"consumer-switch"}
        assert await active(session, FIRST) == (["Off"], "1")
        assert await active(session, SECOND) == (["Off"], "1")
        # The owner progresses while the reader is idle; skipped frames remain explicit.
        for _ in range(3):
            await owner.command("toggle-first", "done")
        assert await active(session, FIRST) == (["On"], "4")
        assert await active(session, SECOND) == (["Off"], "1")
        trace = await call(session, "actron_get_trace", {"instance": FIRST, "after": "1"})
        assert trace["gaps"] == [{"first": "2", "last": "3"}], trace
        assert trace["frames"][0]["transitions"] == [0], trace
        # No raw context even on the private wire before Python validation.
        raw_reader, writer = await asyncio.open_unix_connection(str(approved_path))
        try:
            raw = await asyncio.wait_for(raw_reader.read(), 5)
            assert 0 < len(raw) <= 65536 and b"PRIVATE-CONSUMER" not in raw and b"privateLabel" not in raw
        finally:
            writer.close()
            await writer.wait_closed()
        assert (await session.call_tool("actron_dispatch_intent", {"instance": SECOND})).isError
        await owner.command("revoke-first", "done")
        await owner.command("toggle-first", "done")
        await owner.command("toggle-second", "done")
        assert [m["instance"] for m in (await listing(session))["machines"]] == [SECOND]
        await assert_unavailable(session, FIRST)
        assert await active(session, SECOND) == (["On"], "2")
        await owner.command("end", "ended")
        assert (await listing(session))["status"] == "closed"
        assert not approved_path.exists()

    fresh_path = await owner.new_session()
    assert fresh_path not in (approved_path, denied_path)
    async with reader(fresh_path) as session:
        assert (await listing(session))["machines"] == []
        await owner.command("grant", "granted")
        assert await active(session, FIRST) == (["Off"], "1")
        assert await active(session, SECOND) == (["On"], "1")
        trace = await call(session, "actron_get_trace", {"instance": SECOND})
        assert len(trace["frames"]) == 1 and trace["gaps"] == []
        await owner.command("end", "ended")
        assert (await listing(session))["status"] == "closed"
    owner.process.stdin.write(b"exit\n")
    await owner.process.stdin.drain()
    assert await asyncio.wait_for(owner.process.wait(), 10) == 0
    print("Separate JVM consumer verified by official MCP SDK; denial, ownership, gaps, revocation and fresh consent")


async def main(args):
    with ZipFile(args.checked_jar) as jar:
        assert not any(name.startswith(("actron/developer/inspector/", "actron/developer/session/")) for name in jar.namelist())
    process = await asyncio.create_subprocess_exec(
        args.java, "-cp", args.classpath, "actron.developer.inspector.LocalInspectorConsumer",
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
    try:
        async with asyncio.timeout(90):
            await verify(Owner(process))
    finally:
        if process.returncode is None:
            process.kill()
            await process.wait()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--checked-jar", required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--classpath", required=True)
    asyncio.run(main(parser.parse_args()))
