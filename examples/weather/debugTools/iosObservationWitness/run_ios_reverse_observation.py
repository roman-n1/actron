"""Opt-in real iOS simulator reverse WSS test.

The desktop listens at the transport layer and is only the logical viewer.
No remote grant/action command; local Kotlin test owns the synthetic Store.
Only a disposable simulator trusts this ephemeral CA.
"""
import argparse
import asyncio
import json
import os
from pathlib import Path
import secrets
import ssl
import struct
import subprocess
import tempfile

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed, NegotiationError

MAX_DISPLAY = 65_536
MAX_PACKET = MAX_DISPLAY + 13
VERSION = b"\x00\x00\x00\x02"
NEXT = b"\x01"


def run(*args, cwd=None, capture=False):
    return subprocess.run(
        args, cwd=cwd, check=True, text=True,
        stdout=subprocess.PIPE if capture else None,
    ).stdout


def sim(*args, capture=False):
    return run("xcrun", "simctl", *args, capture=capture)


def certificates(directory):
    def openssl(*command):
        subprocess.run(["openssl", *command], cwd=directory, check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", "/CN=Actron isolated simulator CA", "-keyout", "ca.key", "-out", "ca.crt",
            "-addext", "basicConstraints=critical,CA:TRUE", "-addext", "keyUsage=critical,keyCertSign,cRLSign")
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=127.0.0.1",
            "-keyout", "server.key", "-out", "server.csr")
    (directory / "server.ext").write_text("subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n")
    openssl("x509", "-req", "-in", "server.csr", "-CA", "ca.crt", "-CAkey", "ca.key",
            "-CAcreateserial", "-out", "server.crt", "-days", "1", "-sha256", "-extfile", "server.ext")
    openssl("x509", "-in", "ca.crt", "-outform", "DER", "-out", "ca.cer")


def create_simulator():
    previous = json.loads(sim("list", "devices", "available", "-j", capture=True))["devices"]
    previous_ids = {d["udid"] for entries in previous.values() for d in entries}
    runtimes = json.loads(sim("list", "runtimes", "-j", capture=True))["runtimes"]
    available = [r for r in runtimes if r["isAvailable"] and r["identifier"].startswith("com.apple.CoreSimulator.SimRuntime.iOS-")]
    assert available, "No available iOS runtime"
    runtime = max(available, key=lambda r: tuple(int(n) for n in r["version"].split(".")))
    types = json.loads(sim("list", "devicetypes", "-j", capture=True))["devicetypes"]
    device_type = next(t["identifier"] for t in types if t["name"] == "iPhone 17 Pro")
    name = "Actron-WSS-" + secrets.token_hex(6)
    ident = sim("create", name, device_type, runtime["identifier"], capture=True).strip()
    assert ident not in previous_ids
    return ident, name, previous_ids


def owned(ident, name):
    devices = json.loads(sim("list", "devices", "available", "-j", capture=True))["devices"]
    matches = [d for entries in devices.values() for d in entries if d["udid"] == ident]
    assert len(matches) == 1 and matches[0]["name"] == name, "Refusing to affect an unowned simulator"
    return matches[0]


def display(data, phase, ordinal=None):
    assert isinstance(data, bytes) and 14 <= len(data) <= MAX_PACKET
    assert data[0] == 6
    number, size = struct.unpack(">qI", data[1:13])
    assert 0 < number and 0 < size <= MAX_DISPLAY and len(data) == 13 + size
    if ordinal is not None:
        assert number == ordinal
    body = data[13:].decode()
    for secret in ("PRIVATE-IOS", "61.123456", "-73.654321"):
        assert secret not in body
    frame = json.loads(body)
    assert frame["schema"] == "actron.weather.display/3" and len(frame["entries"]) == 1
    assert frame["entries"][0]["snapshot"]["active"] == [phase]
    return number


async def expect_closed(socket):
    try:
        extra = await asyncio.wait_for(socket.recv(), 12)
        raise AssertionError(f"Unexpected data before close: {len(extra)} bytes")
    except ConnectionClosed:
        pass


async def run_witness(repo, directory, simulator):
    protocol = "actron-ios-" + secrets.token_urlsafe(24)
    cert = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    cert.load_cert_chain(directory / "server.crt", directory / "server.key")
    cert.minimum_version = ssl.TLSVersion.TLSv1_2
    untrusted = directory / "untrusted"
    untrusted.mkdir()
    certificates(untrusted)
    untrusted_cert = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    untrusted_cert.load_cert_chain(untrusted / "server.crt", untrusted / "server.key")
    untrusted_cert.minimum_version = ssl.TLSVersion.TLSv1_2
    complete = asyncio.Event()
    successful = []
    errors = []
    connection_count = 0

    def choose_protocol(connection, offered):
        if offered != [protocol]:
            raise NegotiationError("Wrong disposable witness protocol")
        return protocol

    async def logical_viewer(socket):
        nonlocal connection_count
        connection_count += 1
        attempt = connection_count
        try:
            assert attempt <= 4 and socket.subprotocol == protocol
            await socket.send(VERSION)
            assert await asyncio.wait_for(socket.recv(), 8) == b"\x01"
            if attempt == 1:
                await socket.send(NEXT)  # early demand must not grant access
                await expect_closed(socket)
            elif attempt == 2:
                assert await asyncio.wait_for(socket.recv(), 8) == b"\x00"
                await expect_closed(socket)
            else:
                assert await asyncio.wait_for(socket.recv(), 8) == b"\x02"
                await socket.send(NEXT)
                data = await asyncio.wait_for(socket.recv(), 8)
                if attempt == 3:
                    display(data, "Idle", 1)
                    # Demand is deliberately withheld while the local Store does real work.
                    # The iOS test independently asserts that it saw no queued demand.
                    try:
                        await asyncio.wait_for(socket.recv(), 3)
                        raise AssertionError("Owner sent an unsolicited observation")
                    except TimeoutError:
                        pass
                    await socket.send(NEXT)
                    newest = display(await asyncio.wait_for(socket.recv(), 8), "Success")
                    assert newest > 2
                    await socket.send(NEXT)
                    assert await asyncio.wait_for(socket.recv(), 8) == b"\x04" + struct.pack(">q", newest)
                    await socket.send(b"\x02")
                    await expect_closed(socket)
                else:
                    display(data, "Success", 1)
                    await socket.send(NEXT)
                    assert await asyncio.wait_for(socket.recv(), 8) == b"\x05"
                    await expect_closed(socket)
            successful.append(attempt)
            if attempt == 4:
                complete.set()
        except BaseException as error:
            errors.append(error)
            complete.set()
            raise

    async def untrusted_viewer(socket):
        errors.append(AssertionError("Untrusted viewer reached application protocol"))
        await socket.close(code=1008)

    async with (
        serve(untrusted_viewer, "127.0.0.1", 0, ssl=untrusted_cert, subprotocols=[protocol],
              select_subprotocol=choose_protocol, max_size=MAX_PACKET, max_queue=1, compression=None) as rejected,
        serve(logical_viewer, "127.0.0.1", 0, ssl=cert, subprotocols=[protocol],
              select_subprotocol=choose_protocol, max_size=MAX_PACKET, max_queue=1, compression=None) as server,
    ):
        port = server.sockets[0].getsockname()[1]
        untrusted_port = rejected.sockets[0].getsockname()[1]
        env = dict(os.environ,
                   ACTRON_IOS_OBSERVATION_SIMULATOR=simulator,
                   ACTRON_IOS_OBSERVATION_PORT=str(port),
                   ACTRON_IOS_OBSERVATION_UNTRUSTED_PORT=str(untrusted_port),
                   ACTRON_IOS_OBSERVATION_PROTOCOL=protocol)
        process = await asyncio.create_subprocess_exec(
            "./gradlew", ":weather:debugTools:iosSimulatorArm64Test",
            "-PactronIosLiveObservationWitness=on", "--tests", "*IosReverseObservationWitnessTest",
            "--no-configuration-cache", "--console=plain", "--max-workers=2", cwd=repo, env=env,
        )
        try:
            assert await asyncio.wait_for(process.wait(), 1800) == 0
            await asyncio.wait_for(complete.wait(), 10)
            assert not errors, errors
            assert successful == [1, 2, 3, 4], successful
        finally:
            if process.returncode is None:
                process.terminate()
                await process.wait()
    print("Actual iOS reverse WSS: untrusted certificate and early demand rejected; refusal; delayed redacted Success + gap; fresh consent and revoke.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", type=Path, required=True)
    args = parser.parse_args()
    ident, name, previous = create_simulator()
    try:
        with tempfile.TemporaryDirectory(prefix="actron-ios-wss-") as root:
            directory = Path(root)
            certificates(directory)
            owned(ident, name)
            sim("boot", ident)
            sim("bootstatus", ident, "-b")
            owned(ident, name)
            sim("keychain", ident, "add-root-cert", str(directory / "ca.cer"))
            asyncio.run(run_witness(args.repo.resolve(), directory, ident))
    finally:
        if owned(ident, name)["state"] != "Shutdown":
            sim("shutdown", ident)
        owned(ident, name)
        sim("delete", ident)
        after = json.loads(sim("list", "devices", "available", "-j", capture=True))["devices"]
        remaining = {d["udid"] for entries in after.values() for d in entries}
        assert previous <= remaining and ident not in remaining


if __name__ == "__main__":
    main()
