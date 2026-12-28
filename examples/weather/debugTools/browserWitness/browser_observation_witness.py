"""Read-only WSS loopback verification of the actual synthetic Weather Store.

No production server: only the local test driver has the owner subprocess pipe.
The remote browser gets one bounded binary response per request, never a path
to owner actions or consent.
"""
import argparse
import asyncio
import base64
import os
from pathlib import Path
import re
import secrets
import ssl
import subprocess
import tempfile

from aiohttp import web
from playwright.async_api import async_playwright, Error, expect
from websockets.asyncio.client import connect
from websockets.exceptions import InvalidStatus


def certificate(directory):
    def openssl(*command):
        subprocess.run(["openssl", *command], cwd=directory, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", "/CN=Actron isolated test CA", "-keyout", "ca.key", "-out", "ca.crt",
            "-addext", "basicConstraints=critical,CA:TRUE", "-addext", "keyUsage=critical,keyCertSign,cRLSign")
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=127.0.0.1",
            "-keyout", "server.key", "-out", "server.csr")
    (directory / "server.ext").write_text("subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n")
    openssl("x509", "-req", "-in", "server.csr", "-CA", "ca.crt", "-CAkey", "ca.key",
            "-CAcreateserial", "-out", "server.crt", "-days", "1", "-sha256", "-extfile", "server.ext")


async def verify(args, work):
    owner = await asyncio.create_subprocess_exec(*args.owner, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
    try:
        await run_witness(args, work, owner)
    finally:
        owner.stdin.close()
        try:
            status = await asyncio.wait_for(owner.wait(), 15)
        except TimeoutError:
            owner.kill()
            await owner.wait()
            raise
        assert status == 0


async def run_witness(args, work, owner):
    assert (await asyncio.wait_for(owner.stdout.readline(), 15)).decode().strip() == "ready"
    lock = asyncio.Lock()

    async def command(text):
        async with lock:
            owner.stdin.write((text + "\n").encode())
            await owner.stdin.drain()
            value = (await asyncio.wait_for(owner.stdout.readline(), 10)).decode().strip()
            assert value, f"Owner exited: {owner.returncode}"
            return value

    protocol = "actron-test-" + secrets.token_urlsafe(24)
    pending = asyncio.Queue()
    count = 0

    class Session:
        def __init__(self, socket, ident):
            self.socket, self.ident = socket, ident
            self.done = asyncio.Event()

        async def send_reply(self, value):
            action, encoded = value.split(" ", 1)
            assert action in ("frame", "close")
            data = None if encoded == "-" else base64.b64decode(encoded, validate=True)
            if data is not None:
                await self.socket.send_bytes(data)
            if action == "close":
                await self.socket.close(code=1008)
            return data

        async def decide(self, allow):
            result = await self.send_reply(await command(("allow" if allow else "refuse") + f" {self.ident}"))
            assert result == (b"\x02" if allow else b"\x00")

    async def observe(req):
        nonlocal count
        if req.headers.get("Origin") != origin or req.headers.get("Sec-WebSocket-Protocol") != protocol:
            raise web.HTTPForbidden()
        socket = web.WebSocketResponse(protocols=[protocol], max_msg_size=5, compress=False)
        await socket.prepare(req)
        count += 1
        session = Session(socket, count)
        assert await command(f"open {session.ident}") == "opened"
        try:
            async for message in socket:
                if message.type != web.WSMsgType.BINARY:
                    await socket.close(code=1008)
                    break
                if len(message.data) > 4:
                    await socket.close(code=1008)
                    break
                data = await session.send_reply(await command(f"binary {session.ident} " + base64.b64encode(message.data).decode()))
                if data == b"\x01":
                    await pending.put(session)
        finally:
            assert await command(f"disconnect {session.ident}") == "disconnected"
            session.done.set()
        return socket

    async def home(_):
        return web.Response(text=args.html.read_text().replace("__ACTRON_TEST_PROTOCOL__", protocol), content_type="text/html")

    app = web.Application()
    app.router.add_get("/", home)
    app.router.add_get("/viewer.js", lambda _: web.FileResponse(args.viewer))
    app.router.add_get("/observe", observe)
    certificate(work)
    cert = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    cert.load_cert_chain(work / "server.crt", work / "server.key")
    cert.minimum_version = ssl.TLSVersion.TLSv1_2
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, "127.0.0.1", 0, ssl_context=cert)
    await site.start()
    port = site._server.sockets[0].getsockname()[1]
    origin = f"https://127.0.0.1:{port}"
    url = f"wss://127.0.0.1:{port}/observe"
    try:
        trust = ssl.create_default_context(cafile=str(work / "ca.crt"))
        for bad_origin, bad_protocol in (("https://wrong.invalid", protocol), (origin, "wrong-token")):
            try:
                async with connect(url, ssl=trust, origin=bad_origin, subprotocols=[bad_protocol]):
                    raise AssertionError("Unauthorized upgrade accepted")
            except InvalidStatus as error:
                assert error.response.status_code == 403
        assert count == 0 and pending.empty()
        async with connect(url, ssl=trust, origin=origin, subprotocols=[protocol]) as bad:
            await bad.send(b"\x00\x00\x00\x01")
            assert await bad.recv() == b"\x00"
            await bad.wait_closed()
        assert pending.empty()

        async with async_playwright() as pw:
            async def browser(name, trusted):
                root = work / name
                root.mkdir()
                if trusted:
                    db = root / ".pki/nssdb"
                    db.mkdir(parents=True)
                    subprocess.run(["certutil", "-N", "-d", "sql:" + str(db), "--empty-password"], check=True)
                    subprocess.run(["certutil", "-A", "-d", "sql:" + str(db), "-n", "Actron local test CA", "-t", "C,,", "-i", str(work / "ca.crt")], check=True)
                env = dict(os.environ, HOME=str(root), XDG_CONFIG_HOME=str(root / "config"), XDG_CACHE_HOME=str(root / "cache"))
                return await pw.chromium.launch_persistent_context(str(root / "profile"), executable_path=args.chromium,
                    headless=True, chromium_sandbox=True, env=env, args=["--disable-dev-shm-usage"], timeout=20000)

            bad = await browser("untrusted", False)
            try:
                await bad.pages[0].goto(origin, timeout=10000)
                raise AssertionError("Untrusted CA accepted")
            except Error as error:
                assert "ERR_CERT_AUTHORITY_INVALID" in str(error), str(error)
            finally:
                await bad.close()

            ctx = await browser("trusted", True)
            try:
                page = ctx.pages[0]
                errors = []
                page.on("pageerror", lambda e: errors.append(str(e)))
                await page.goto(origin, timeout=10000)
                assert await page.evaluate("isSecureContext")
                status, records, gap = page.locator("#status"), page.locator("#records li"), page.locator("#gap")
                next_button = page.get_by_role("button", name="Next observation")

                async def begin():
                    await page.get_by_role("button", name="Connect").click()
                    await expect(status).to_have_text("Pending")
                    session = await asyncio.wait_for(pending.get(), 8)
                    await expect(records).to_have_count(0)
                    await expect(next_button).to_be_disabled()
                    return session

                async def disconnected(session):
                    await expect(status).to_have_text("Disconnected 1008")
                    await asyncio.wait_for(session.done.wait(), 8)

                session = await begin()
                await session.decide(False)
                await disconnected(session)
                await expect(records).to_have_count(0)
                session = await begin()
                await page.evaluate("window.testSocket.send(new Uint8Array([1]))")
                await disconnected(session)
                await expect(records).to_have_count(0)
                session = await begin()
                await page.evaluate("window.testSocket.send('yes')")
                await disconnected(session)
                await expect(records).to_have_count(0)
                session = await begin()
                await session.decide(True)
                await expect(status).to_have_text("Attached")
                await next_button.click()
                await expect(records).to_have_text(["display 1 Idle"])

                # No viewer demand while the real Store advances through its 350 ms timer and response.
                assert await command("search") == "loading"
                assert await command("complete") == "success"
                await next_button.click()
                await expect(records).to_have_count(2)
                text = await records.nth(1).inner_text()
                matched = re.fullmatch(r"display (\d+) Success", text)
                assert matched and int(matched[1]) > 2
                ordinal = int(matched[1])
                await expect(gap).to_have_text(f"Skipped: {ordinal - 2}")
                await next_button.click()
                await expect(records).to_have_text(["display 1 Idle", text, f"drained {ordinal}"])
                if args.screenshot:
                    await page.screenshot(path=str(args.screenshot))
                await page.evaluate("window.testSocket.send(new Uint8Array([2]))")
                await disconnected(session)
                session = await begin()
                await session.decide(True)
                await expect(status).to_have_text("Attached")
                await next_button.click()
                await expect(records).to_have_text(["display 1 Success"])
                await expect(gap).to_have_text("Skipped: 0")
                assert await command("revoke") == "revoked"
                await next_button.click()
                await disconnected(session)
                await expect(records).to_have_text(["display 1 Success", "closed"])
                assert not errors, errors
            finally:
                await ctx.close()
        print("Real Weather Store observed in Chromium over WSS: refusal, consent, idle, skipped Success, drained, reconnect and revoke.")
    finally:
        await runner.cleanup()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--chromium", default="/usr/bin/chromium")
    parser.add_argument("--html", type=Path, required=True)
    parser.add_argument("--viewer", type=Path, required=True)
    parser.add_argument("--screenshot", type=Path)
    parser.add_argument("owner", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.owner[:1] == ["--"]:
        args.owner = args.owner[1:]
    assert args.owner
    with tempfile.TemporaryDirectory(prefix="actron-wss-") as work:
        asyncio.run(verify(args, Path(work)))
