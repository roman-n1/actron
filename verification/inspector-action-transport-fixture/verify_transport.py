"""Actual official SDK, one protected P0 connection, independent real JVM owner; synthetic only."""
import argparse
import asyncio
from contextlib import asynccontextmanager
import os
import json
import socket
from pathlib import Path
import struct
import sys
import tempfile
from unittest.mock import patch

from mcp import ClientSession, StdioServerParameters
from mcp.client import stdio as mcp_stdio
from mcp.client.stdio import stdio_client
from mcp.types import ClientNotification, CancelledNotification, CancelledNotificationParams, JSONRPCRequest
from mcp.shared.exceptions import McpError

from action_mcp import P0, identity_bytes, identifier
from metadata_tls_source import selected_loopback_connection, read_exact
from verify_protected_consumer import disposable_identity, reader as original_reader
from verify_consumer import call as sdk_call

FIRST, SECOND = "switch/first", "switch/second"
READ = {"actron_list_machines", "actron_get_state", "actron_get_trace"}
WRITE = {"actron_action_capability", "actron_offer_typed", "actron_action_receipt"}


class Owner:
    def __init__(self, process):
        self.process = process

    async def line(self):
        value = await asyncio.wait_for(self.process.stdout.readline(), 15)
        assert value, f"owner ended {self.process.returncode}"
        return value.decode().strip()

    async def command(self, value, expected=None):
        self.process.stdin.write((value + "\n").encode())
        await self.process.stdin.drain()
        result = await self.line()
        if expected is not None:
            assert result == expected, (value, result, expected)
        return result

    async def port(self):
        value = await self.line()
        prefix, port = value.split()
        assert prefix == "ready" and 1 <= int(port) <= 65535
        return int(port)

    async def renew(self):
        self.process.stdin.write(b"session\n")
        await self.process.stdin.drain()
        return await self.port()

    async def pending(self):
        value = await self.line()
        prefix, token = value.split()
        assert prefix == "pending" and len(token) == 36
        return token


class TrackingWrite:
    # Observe the actual outgoing official SDK request ID, not SDK private counters.
    def __init__(self, stream):
        self.stream = stream
        self.last_action_id = None

    async def send(self, message):
        request = message.message.root
        if isinstance(request, JSONRPCRequest) and request.method == "tools/call":
            if request.params and request.params.get("name") == "actron_offer_typed":
                self.last_action_id = request.id
        await self.stream.send(message)

    async def __aenter__(self):
        await self.stream.__aenter__()
        return self

    async def __aexit__(self, *args):
        return await self.stream.__aexit__(*args)


@asynccontextmanager
async def sdk_reader(port, work):
    params = StdioServerParameters(command=sys.executable, args=[
        str(Path(__file__).with_name("action_mcp.py")), "--port", str(port),
        "--vocabulary", str(work / "vocabulary.json"), "--trust", str(work / "server.crt"),
        "--cert", str(work / "client.crt"), "--key", str(work / "client.key")])
    async with stdio_client(params) as (read, write):
        tracked = TrackingWrite(write)
        async with ClientSession(read, tracked) as session:
            await session.initialize()
            tools = {tool.name: tool for tool in (await session.list_tools()).tools}
            assert set(tools) == READ | WRITE
            assert tools["actron_offer_typed"].annotations.readOnlyHint is False
            assert all(tools[name].annotations.readOnlyHint for name in READ | {"actron_action_capability", "actron_action_receipt"})
            yield session, tracked


async def call(session, tool, args=None):
    value = await sdk_call(session, tool, args or {})
    assert "PRIVATE-" not in str(value)
    assert type(value) is dict and "status" in value, (tool, value)
    return value


async def listing(session):
    return await call(session, "actron_list_machines")


async def attach(owner, session):
    assert (await listing(session))["machines"] == []
    token = await owner.pending()
    await owner.command("write " + FIRST, "write 0")
    await owner.command("grant " + token, "granted")
    async with asyncio.timeout(5):
        while True:
            result = await listing(session)
            if len(result["machines"]) == 2:
                return
            await asyncio.sleep(.025)


async def capability(session):
    return await call(session, "actron_action_capability")


async def offer(session, generation, sequence, action="retry", instance=FIRST):
    return await call(session, "actron_offer_typed", dict(instance=instance, generation=generation, sequence=sequence, action=action))


async def receipt(session, generation, sequence, instance=FIRST):
    return await call(session, "actron_action_receipt", dict(instance=instance, generation=generation, sequence=sequence))


async def terminal(session, generation, seq, expected, instance=FIRST):
    async with asyncio.timeout(8):
        while True:
            result = await receipt(session, generation, seq, instance)
            if result["status"] == expected:
                return result
            assert result["status"] == "pending", ("unexpected terminal receipt", expected, result)
            await asyncio.sleep(.025)


async def state(owner):
    value = await owner.command("state")
    assert value.startswith("state ")
    return tuple(map(int, value.split()[1:]))


async def audit(owner, needle):
    async with asyncio.timeout(8):
        while True:
            value = await owner.command("audit")
            if needle in value:
                return value
            await asyncio.sleep(.025)


async def revoked_during(owner, session, generation, point):
    await owner.command("arm " + point, "armed")
    earlier = await state(owner)
    task = asyncio.create_task(offer(session, generation, 1))
    await owner.command("entered " + point, "entered")
    await owner.command("revoke-write", "revoked")
    await owner.command("release " + point, "released")
    value = await asyncio.wait_for(task, 8)
    assert value == {"status": "denied"}, ("peer response not neutral after revoke", point, value)
    await owner.command("idle", "idle")
    assert await state(owner) == earlier, "revoked preparation admitted after authority cut"
    assert f"2:{generation}:{FIRST}:1:" not in await owner.command("audit"), "revoked preparation retained accepted ticket"
    assert len((await listing(session))["machines"]) == 2


@asynccontextmanager
async def raw_attached(owner, work):
    port = await owner.renew()
    connect = selected_loopback_connection(port, work / "server.crt", work / "client.crt", work / "client.key")
    stream = await asyncio.to_thread(connect)
    try:
        stream.sendall(struct.pack(">I", 4))
        assert await asyncio.to_thread(read_exact, stream, 1) == bytes([1])
        token = await owner.pending()
        await owner.command("grant " + token, "granted")
        assert await asyncio.to_thread(read_exact, stream, 1) == bytes([2])
        await owner.command("write " + FIRST, "write 1")
        yield stream
    finally:
        stream.close()


def raw_offer(generation, sequence, action="retry", payload=b"", length=None):
    return bytes([3]) + identity_bytes(generation, FIRST, sequence) + identifier(action) + struct.pack(">I", len(payload) if length is None else length) + payload


async def raw_reply(stream):
    length = struct.unpack(">I", await asyncio.to_thread(read_exact, stream, 4))[0]
    assert 1 <= length <= 4096
    return json.loads(await asyncio.to_thread(read_exact, stream, length))


async def no_raw_reply(stream):
    try:
        result = await asyncio.to_thread(stream.recv, 1)
        assert not result, "peer received protected bytes after abort"
    except (ConnectionResetError, BrokenPipeError):
        pass
    except OSError as error:
        # A timeout is not a successful abort.
        assert not isinstance(error, TimeoutError), "protected transport not closed"


async def wait_inactive(owner):
    async with asyncio.timeout(5):
        while (await owner.command("grant-state")) != "inactive":
            await asyncio.sleep(.025)


async def verify(owner, work):
    port = await owner.port()
    assert await owner.command("abort-cut") == "abort-cut", "selected revoke allowed regrant before abort"
    print("P2_SELECTED_REVOKE_TERMINAL_CUT:OK", flush=True)
    # Existing actual P0 version-3 CLI/MCP server: only three read tools, no write grant.
    async with original_reader(port, work) as session:
        await attach(owner, session)
        await owner.command("write " + FIRST, "write 0")
        assert {tool.name for tool in (await session.list_tools()).tools} == READ
    print("P2_V3_READ_COMPATIBILITY:OK", flush=True)

    port = await owner.renew()
    async with sdk_reader(port, work) as (session, tracked):
        assert (await listing(session))["machines"] == []
        token = await owner.pending()
        assert await capability(session) == {"status": "denied"}
        await owner.command("write " + FIRST, "write 0")
        await owner.command("grant " + token, "granted")
        async with asyncio.timeout(5):
            while len((await listing(session))["machines"]) != 2:
                await asyncio.sleep(.025)
        assert await capability(session) == {"status": "denied"}
        assert (await offer(session, 1, 1))["status"] == "denied"
        await owner.command("write " + FIRST, "write 1")
        assert await capability(session) == {"status": "granted", "instance": FIRST, "generation": 1}
        assert await offer(session, 1, 1, instance=SECOND) == {"status": "denied"}
        assert (await offer(session, 1, 2))["status"] == "denied"
        print("P2_SEPARATE_OWNER_WRITE:OK", flush=True)

        await owner.command("freeze", "frozen")
        assert (await offer(session, 1, 1))["status"] == "accepted"
        assert (await offer(session, 1, 1))["status"] == "denied"
        assert (await offer(session, 1, 2))["status"] == "accepted"
        assert (await offer(session, 1, 3))["status"] == "full"
        assert (await offer(session, 1, 3))["status"] == "denied"
        assert (await receipt(session, 1, 1))["status"] == "pending"
        assert await state(owner) == (0, 1, 0, 1)
        await owner.command("thaw", "thawed")
        one = await terminal(session, 1, 1, "committed")
        two = await terminal(session, 1, 2, "committed")
        assert (one["revision"], two["revision"]) == ("2", "3") and one["input"] != two["input"]
        assert await state(owner) == (2, 3, 0, 1)
        assert (await offer(session, 1, 4, "ignore"))["status"] == "accepted"
        ignored = await terminal(session, 1, 4, "ignored")
        assert ignored["reason"] == "NoTransition"
        assert (await offer(session, 1, 5, "fail"))["status"] == "accepted"
        assert (await terminal(session, 1, 5, "failed"))["processing"] == "Failed"
        assert await state(owner) == (2, 3, 0, 1)
        print("P2_TYPED_QUEUE_RECEIPTS:OK", flush=True)

        await owner.command("revoke-write", "revoked")
        assert await receipt(session, 1, 1) == {"status": "denied"}
        assert len((await listing(session))["machines"]) == 2
        await owner.command("write " + FIRST, "write 2")
        assert await offer(session, 1, 6) == {"status": "denied"}
        await revoked_during(owner, session, 2, "clock")
        print("P2_TLS_REVOKE_CLOCK:OK", flush=True)
        await owner.command("write " + FIRST, "write 3")
        await revoked_during(owner, session, 3, "decoder")
        print("P2_TLS_REVOKE_DECODER:OK", flush=True)

        await owner.command("write " + FIRST, "write 4")
        await owner.command("arm handoff", "armed")
        task = asyncio.create_task(offer(session, 4, 1))
        await owner.command("entered handoff", "entered")
        await owner.command("revoke-write", "revoked")
        await owner.command("release handoff", "released")
        assert await task == {"status": "denied"}
        # Owner keeps accepted actual receipt despite denied peer response.
        record = await audit(owner, "2:4:switch/first:1:committed:")
        assert "2:4:switch/first:1:committed:" in record
        assert await state(owner) == (3, 4, 0, 1)
        assert await receipt(session, 4, 1) == {"status": "denied"}
        print("P2_OWNER_ONLY_LATE_RECEIPT:OK", flush=True)

        await owner.command("write " + FIRST, "write 5")
        await owner.command("revoke-read " + FIRST, "revoked")
        assert await offer(session, 5, 1) == {"status": "denied"}, "selected read revocation left write active"
        assert [x["instance"] for x in (await listing(session))["machines"]] == [SECOND]
        await owner.command("write " + FIRST, "write 0")
        await owner.command("write " + SECOND, "write 6")
        assert (await offer(session, 6, 1, instance=SECOND))["status"] == "accepted"
        result = await terminal(session, 6, 1, "committed", SECOND)
        assert result["input"] == "2" and result["revision"] == "2"
        print("P2_READ_REVOKE_ISOLATION:OK", flush=True)

    # Real official SDK cancellation while a noncooperative decoder is blocked.
    port = await owner.renew()
    async with sdk_reader(port, work) as (session, tracked):
        await attach(owner, session)
        await owner.command("write " + FIRST, "write 1")
        await owner.command("arm decoder", "armed")
        previous = await state(owner)
        task = asyncio.create_task(offer(session, 1, 1))
        await owner.command("entered decoder", "entered")
        assert tracked.last_action_id is not None
        await session.send_notification(ClientNotification(CancelledNotification(params=CancelledNotificationParams(
            requestId=tracked.last_action_id, reason="synthetic SDK cancellation"))))
        try:
            await asyncio.wait_for(task, 5)
            raise AssertionError("MCP cancellation unexpectedly returned a receipt")
        except McpError:
            pass
        try:
            await wait_inactive(owner)
        except TimeoutError:
            raise AssertionError("MCP cancellation left write active") from None
        await owner.command("release decoder", "released")
        assert await state(owner) == previous
    print("P2_SDK_CANCEL_REVOKES:OK", flush=True)

    # Another real action call; owner closes while the application ignores interruption.
    port = await owner.renew()
    async with sdk_reader(port, work) as (session, tracked):
        await attach(owner, session)
        await owner.command("write " + FIRST, "write 1")
        await owner.command("arm clock", "armed")
        previous = await state(owner)
        task = asyncio.create_task(offer(session, 1, 1))
        await owner.command("entered clock", "entered")
        await owner.command("close", "closed")
        await owner.command("grant-state", "inactive")
        await owner.command("release clock", "released")
        assert await task == {"status": "unknown_delivery"}
        assert await state(owner) == previous
    print("P2_OWNER_CLOSE_DURING_PREPARATION:OK", flush=True)

    # Raw authenticated peer cannot bypass the finite typed codec or input bounds.
    async with raw_attached(owner, work) as stream:
        previous = await state(owner)
        stream.sendall(raw_offer(1, 1, "unsupported"))
        assert (await raw_reply(stream))["status"] == "invalid"
        stream.sendall(raw_offer(1, 1, payload=b"x"))
        assert (await raw_reply(stream))["status"] == "invalid"
        stream.sendall(raw_offer(1, 1, length=4097))
        await no_raw_reply(stream)
        await wait_inactive(owner)
        assert await state(owner) == previous
    print("P2_RAW_BOUNDS_ALLOWLIST:OK", flush=True)

    # Real TCP/TLS EOF while a noncooperative decoder is blocked.
    async with raw_attached(owner, work) as stream:
        await owner.command("arm decoder", "armed")
        previous = await state(owner)
        stream.sendall(raw_offer(1, 1))
        await owner.command("entered decoder", "entered")
        stream.shutdown(socket.SHUT_RDWR)
        stream.close()
        await wait_inactive(owner)
        await owner.command("release decoder", "released")
        assert await state(owner) == previous
    print("P2_PEER_EOF_REVOKES:OK", flush=True)

    # A pipelined second request during blocked preparation is terminal, not buffered.
    async with raw_attached(owner, work) as stream:
        await owner.command("arm clock", "armed")
        previous = await state(owner)
        stream.sendall(raw_offer(1, 1))
        await owner.command("entered clock", "entered")
        stream.sendall(bytes([2]))
        await wait_inactive(owner)
        await owner.command("release clock", "released")
        await no_raw_reply(stream)
        assert await state(owner) == previous
    print("P2_PIPELINED_DEMAND_ABORT:OK", flush=True)

    # Slow/non-reading peer: pause at actual outbound selection, before writing bytes.
    # Revoke aborts this in-flight generation without holding the gate across I/O;
    # previously transmitted bytes cannot be recalled, so test the controlled cut.
    async with raw_attached(owner, work) as stream:
        previous = await state(owner)
        await owner.command("arm send", "armed")
        stream.sendall(raw_offer(1, 1))
        await owner.command("entered send", "entered")
        await owner.command("revoke-write", "revoked")
        await owner.command("write " + FIRST, "write 0")
        await owner.command("release send", "released")
        await no_raw_reply(stream)
        async with asyncio.timeout(5):
            while (await state(owner))[0] != previous[0] + 1:
                await asyncio.sleep(.025)
        assert (await state(owner))[1] == previous[1] + 1
        value = await owner.command("audit")
        assert "switch/first:1:committed:" in value
    print("P2_SELECTED_REPLY_ABORT:OK", flush=True)

    # Read revocation wins after a real read group was acquired but before its selected
    # write-authority publication. The stale captured selection cannot resurrect FIRST.
    port = await owner.renew()
    connect = selected_loopback_connection(port, work / "server.crt", work / "client.crt", work / "client.key")
    stream = await asyncio.to_thread(connect)
    try:
        stream.sendall(struct.pack(">I", 4))
        assert await asyncio.to_thread(read_exact, stream, 1) == bytes([1])
        token = await owner.pending()
        await owner.command("arm read-publish", "armed")
        await owner.command("grant-async " + token, "granting")
        await owner.command("entered read-publish", "entered")
        await owner.command("revoke-read " + FIRST, "revoked")
        await owner.command("release read-publish", "released")
        await owner.command("grant-result", "granted")
        assert await asyncio.to_thread(read_exact, stream, 1) == bytes([2])
        result = await owner.command("write " + FIRST)
        assert result == "write 0", "read revoke resurrected by attachment publication"
        await owner.command("write " + SECOND, "write 1")
        stream.sendall(bytes([2]))
        assert await raw_reply(stream) == {"status": "granted", "generation": 1, "instance": SECOND}
    finally:
        stream.close()
    print("P2_READ_PUBLICATION_REVOKE:OK", flush=True)

    # Explicit mismatched protocol version and action command sent before read consent.
    for version, malformed in ((99, False), (4, True)):
        port = await owner.renew()
        connect = selected_loopback_connection(port, work / "server.crt", work / "client.crt", work / "client.key")
        stream = await asyncio.to_thread(connect)
        try:
            stream.sendall(struct.pack(">I", version))
            result = await asyncio.to_thread(read_exact, stream, 1)
            if malformed:
                assert result == bytes([1])
                await owner.pending()
                stream.sendall(bytes([3]) + identity_bytes(1, FIRST, 1) + identifier("retry") + struct.pack(">I", 0))
                try:
                    value = await asyncio.to_thread(stream.recv, 1)
                    assert not value
                except OSError:
                    pass
                await owner.command("grant-state", "inactive")
            else:
                assert result == bytes([0])
        finally:
            stream.close()
    print("P2_UNSUPPORTED_AND_PRECONSENT:OK", flush=True)

    # Abrupt underlying Store-close fault (not normal owner lifecycle): pending accepted
    # input is discarded before handoff, receipt remains exact only until explicit read revoke.
    port = await owner.renew()
    async with sdk_reader(port, work) as (session, tracked):
        await attach(owner, session)
        await owner.command("write " + SECOND, "write 1")
        await owner.command("freeze-second", "frozen")
        previous = await state(owner)
        assert (await offer(session, 1, 1, instance=SECOND))["status"] == "accepted"
        assert (await receipt(session, 1, 1, SECOND))["status"] == "pending"
        await owner.command("abrupt-close-second", "store-closed")
        discarded = await terminal(session, 1, 1, "discarded", SECOND)
        assert discarded["reason"] == "BeforeHandoff" and discarded["attribution"] == "unattributed"
        assert (await offer(session, 1, 2, instance=SECOND))["status"] == "closed"
        assert await state(owner) == previous
        await owner.command("revoke-read " + SECOND, "revoked")
        assert await receipt(session, 1, 1, SECOND) == {"status": "denied"}
        print("P2_ABRUPT_STORE_CLOSE_RECEIPT:OK", flush=True)

        # Required composition-root teardown of the remaining Store while app preparation lives.
        await owner.command("write " + FIRST, "write 2")
        await owner.command("arm decoder", "armed")
        previous = await state(owner)
        task = asyncio.create_task(offer(session, 2, 1))
        await owner.command("entered decoder", "entered")
        await owner.command("teardown", "torn-down")
        await owner.command("grant-state", "inactive")
        await owner.command("release decoder", "released")
        assert await task == {"status": "unknown_delivery"}
        assert await state(owner) == previous
    print("P2_OWNER_TEARDOWN_ORDER:OK", flush=True)



async def main_async(args):
    with tempfile.TemporaryDirectory(prefix="actron-typed-action-transport-") as directory:
        work = Path(directory)
        identity = disposable_identity(work)
        launch = [args.java, "-cp", os.pathsep.join(args.classpath),
                  "actron.developer.action.fixture.TransportHostKt", args.runtime, *map(str, identity)]
        owner_process = await asyncio.create_subprocess_exec(*launch, stdin=asyncio.subprocess.PIPE,
                                                        stdout=asyncio.subprocess.PIPE,
                                                        stderr=asyncio.subprocess.PIPE)
        owner = Owner(owner_process)
        try:
            await verify(owner, work)
            owner_process.stdin.write(b"quit\n")
            await owner_process.stdin.drain()
            assert await asyncio.wait_for(owner_process.wait(), 15) == 0, (await owner_process.stderr.read()).decode()
        finally:
            if owner_process.returncode is None:
                owner_process.kill()
                await owner_process.wait()
        print("P2_PROTECTED_TYPED_TRANSPORT:OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", required=True)
    parser.add_argument("--runtime", required=True)
    parser.add_argument("--classpath", nargs="+", required=True)
    # The official SDK deliberately filters inherited variables. Preserve only
    # the fixture wrapper's two cache settings for both the P2 and original,
    # pinned P0 reader launches; do not broaden its environment to other inputs.
    cache_environment = ["PYTHONPYCACHEPREFIX", "PYTHONDONTWRITEBYTECODE"]
    with patch.object(mcp_stdio, "DEFAULT_INHERITED_ENV_VARS",
                      [*mcp_stdio.DEFAULT_INHERITED_ENV_VARS, *cache_environment]):
        asyncio.run(main_async(parser.parse_args()))
