"""Independent owner process and official SDK over selected mutual TLS loopback."""
import argparse
import asyncio
from contextlib import asynccontextmanager
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
from zipfile import ZipFile

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

from verify_consumer import FIRST, SECOND, assert_unavailable, call as sdk_call

THIRD = "work/third"


def disposable_identity(work):
    def openssl(*command):
        subprocess.run(["openssl", *command], cwd=work, check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def generate(name, usage, subject, *extensions):
        openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                "-subj", subject, "-keyout", f"{name}.key", "-out", f"{name}.crt",
                "-addext", "basicConstraints=critical,CA:FALSE",
                "-addext", "keyUsage=critical,digitalSignature,keyEncipherment",
                "-addext", f"extendedKeyUsage={usage}", *extensions)
        (work / f"{name}.key").chmod(0o600)

    generate("server", "serverAuth", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1")
    generate("client", "clientAuth", "/CN=selected-fixture-client")
    generate("other", "clientAuth", "/CN=untrusted-fixture-client")
    password = work / "password"
    password.write_text(secrets.token_urlsafe(32))
    password.chmod(0o600)
    openssl("pkcs12", "-export", "-in", "server.crt", "-inkey", "server.key", "-name", "peer",
            "-passout", "file:password", "-out", "server.p12")
    (work / "server.p12").chmod(0o600)
    # The JVM provider never receives either client's private key.
    return (work / "server.p12", password, work / "client.crt", work / "vocabulary.json")


class Owner:
    def __init__(self, process):
        self.process = process

    async def line(self):
        value = await asyncio.wait_for(self.process.stdout.readline(), 15)
        assert value, "Owner process ended unexpectedly"
        return value.decode().strip()

    async def command(self, value, expected):
        self.process.stdin.write((value + "\n").encode())
        await self.process.stdin.drain()
        assert await self.line() == expected, expected

    async def pending(self):
        prefix, token = (await self.line()).split(" ", 1)
        assert prefix == "pending" and len(token) == 36
        return token

    async def new_session(self):
        self.process.stdin.write(b"session\n")
        await self.process.stdin.drain()
        port = int(await self.line())
        assert 1 <= port <= 65535
        return port


@asynccontextmanager
async def reader(port, work, trust="server", identity="client"):
    server = Path(__file__).with_name("server.py")
    params = StdioServerParameters(command=sys.executable, args=[
        str(server), "--metadata-group-tls-port", str(port),
        "--metadata-vocabulary", str(work / "vocabulary.json"),
        "--metadata-tls-trust", str(work / f"{trust}.crt"),
        "--metadata-tls-cert", str(work / f"{identity}.crt"),
        "--metadata-tls-key", str(work / f"{identity}.key")])
    async with stdio_client(params) as (read, write):
        async with ClientSession(read, write) as session:
            assert (await session.initialize()).protocolVersion == "2025-11-25"
            tools = (await session.list_tools()).tools
            assert {tool.name for tool in tools} == {
                "actron_list_machines", "actron_get_state", "actron_get_trace"}
            assert all(tool.annotations.readOnlyHint for tool in tools)
            yield session


async def call(session, name, args):
    value = await sdk_call(session, name, args)
    assert "PRIVATE-" not in str(value) and "privateLabel" not in str(value)
    return value


async def listing(session):
    return await call(session, "actron_list_machines", {})


async def active(session, instance):
    frame = (await call(session, "actron_get_state", {"instance": instance}))["frame"]
    return frame["active"], frame["ordinal"]


async def until_listing(session, predicate):
    async with asyncio.timeout(5):
        while True:
            value = await listing(session)
            if predicate(value):
                return value
            await asyncio.sleep(0.05)


async def verify(owner, work):
    assert await owner.line() == "ready"
    # Neither a client rejected by the provider nor a wrong server trust can reach local consent.
    for options in ({"identity": "other"}, {"trust": "other"}):
        port = await owner.new_session()
        async with reader(port, work, **options) as session:
            assert (await listing(session))["status"] == "closed"
            await assert_unavailable(session, FIRST)
            await owner.command("end", "ended")

    port = await owner.new_session()
    await owner.command("grant", "unavailable")
    async with reader(port, work) as session:
        assert (await listing(session))["machines"] == []
        denied_token = await owner.pending()
        await assert_unavailable(session, FIRST)
        await owner.command("grant stale", "unavailable")
        await owner.command("deny " + denied_token, "denied")
        await until_listing(session, lambda view: view["status"] == "closed")
        await owner.command("end", "ended")
        await assert_unavailable(session, SECOND)

    port = await owner.new_session()
    async with reader(port, work) as session:
        assert (await listing(session))["machines"] == []
        approved_token = await owner.pending()
        await assert_unavailable(session, SECOND)
        await owner.command("grant " + denied_token, "unavailable")
        await owner.command("grant " + approved_token, "granted")
        view = await until_listing(session, lambda value: len(value["machines"]) == 3)
        assert [m["instance"] for m in view["machines"]] == [FIRST, SECOND, THIRD]
        assert await active(session, FIRST) == (["Off"], "1")
        assert await active(session, SECOND) == (["Off"], "1")
        assert await active(session, THIRD) == (["Idle"], "1")
        await assert_unavailable(session, "not-an-owner-selected-instance")
        await owner.command("start-work", "done")
        assert await active(session, THIRD) == (["Loading"], "2")
        third_trace = await call(session, "actron_get_trace", {"instance": THIRD, "after": "1"})
        assert third_trace["frames"][0]["transitions"] == [0], third_trace
        await owner.command("finish-work", "done")
        third_active, third_ordinal = await active(session, THIRD)
        assert third_active == ["Done"] and int(third_ordinal) >= 3
        # The independent application progresses while the remote reader is idle.
        for _ in range(3):
            await owner.command("toggle-first", "done")
        assert await active(session, FIRST) == (["On"], "4")
        assert await active(session, SECOND) == (["Off"], "1")
        trace = await call(session, "actron_get_trace", {"instance": FIRST, "after": "1"})
        assert trace["gaps"] == [{"first": "2", "last": "3"}], trace
        assert trace["frames"][0]["transitions"] == [0], trace
        assert "PRIVATE-PROTECTED" not in str(trace)
        assert (await session.call_tool("actron_dispatch_intent", {"instance": SECOND})).isError
        await owner.command("revoke-first", "done")
        await owner.command("toggle-first", "done")
        await owner.command("toggle-second", "done")
        assert [m["instance"] for m in (await listing(session))["machines"]] == [SECOND, THIRD]
        await assert_unavailable(session, FIRST)
        assert await active(session, SECOND) == (["On"], "2")
        assert (await active(session, THIRD))[0] == ["Done"]
        await owner.command("end", "ended")
        assert (await listing(session))["status"] == "closed"
        await assert_unavailable(session, SECOND)

    port = await owner.new_session()
    async with reader(port, work) as session:
        assert (await listing(session))["machines"] == []
        fresh_token = await owner.pending()
        await owner.command("grant " + approved_token, "unavailable")
        await owner.command("grant " + fresh_token, "granted")
        await until_listing(session, lambda value: len(value["machines"]) == 3)
        assert await active(session, FIRST) == (["Off"], "1")
        assert await active(session, SECOND) == (["On"], "1")
        assert await active(session, THIRD) == (["Done"], "1")
        trace = await call(session, "actron_get_trace", {"instance": SECOND})
        assert len(trace["frames"]) == 1 and trace["gaps"] == []
        await owner.command("end", "ended")
        assert (await listing(session))["status"] == "closed"
    owner.process.stdin.write(b"exit\n")
    await owner.process.stdin.drain()
    assert await asyncio.wait_for(owner.process.wait(), 10) == 0
    print("Separate JVM consumer: two switches and a distinct command Store verified by official MCP SDK over selected mutual TLS; identity rejection, local consent, gaps, revocation, redaction and fresh consent")


async def main(args):
    with ZipFile(args.checked_jar) as jar:
        assert not any(name.startswith(("actron/developer/inspector/", "actron/developer/session/")) for name in jar.namelist())
    with tempfile.TemporaryDirectory(prefix="actron-protected-consumer-") as temporary:
        work = Path(temporary)
        provider_args = disposable_identity(work)
        process = await asyncio.create_subprocess_exec(
            args.java, "-cp", args.classpath, "actron.developer.inspector.ProtectedLocalInspectorConsumer",
            *(str(path) for path in provider_args), stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
        try:
            async with asyncio.timeout(90):
                await verify(Owner(process), work)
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
