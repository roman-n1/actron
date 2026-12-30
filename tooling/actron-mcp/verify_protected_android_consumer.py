"""Real independent Android app and external MCP SDK on one disposable emulator.

The local owner acts through actual UI; no owner commands travel through MCP.
The debug identity is generated only for this process and provisioned with run-as.
"""
import argparse
import asyncio
from contextlib import asynccontextmanager
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import xml.etree.ElementTree as ET

PACKAGE = "actron.developer.inspector.android"
DEBUG_ACTIVITY = PACKAGE + "/.GenericOwnerActivity"
PLAIN_ACTIVITY = PACKAGE + "/.PlainConsumerActivity"
DUMP = "/data/local/tmp/actron-generic-owner-window.xml"


class Device:
    def __init__(self, adb, serial):
        self.base = [adb, "-s", serial]

    async def command(self, *args, data=None, check=True):
        result = await asyncio.to_thread(subprocess.run, self.base + list(args), input=data,
                                         capture_output=True, timeout=30, check=check)
        return result.stdout.decode(errors="replace").strip()

    async def assert_disposable(self, name):
        assert await self.command("shell", "getprop", "ro.kernel.qemu") == "1"
        assert (await self.command("emu", "avd", "name")).splitlines()[0] == name
        assert name.startswith("ActronGenericInspector_")

    async def ui(self):
        await self.command("shell", "uiautomator", "dump", DUMP)
        xml = await self.command("exec-out", "cat", DUMP)
        return ET.fromstring(xml)

    async def find(self, value, prefix=False):
        async with asyncio.timeout(20):
            while True:
                try:
                    root = await self.ui()
                    for node in root.iter("node"):
                        text = node.attrib.get("text", "") or node.attrib.get("content-desc", "")
                        if (text.startswith(value) if prefix else text == value):
                            return node, text
                except (subprocess.CalledProcessError, ET.ParseError):
                    pass
                await asyncio.sleep(0.15)

    async def wait(self, value):
        await self.find(value)

    async def tap(self, value):
        node, _ = await self.find(value)
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib["bounds"])
        assert match, value
        left, top, right, bottom = map(int, match.groups())
        await self.command("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    async def start(self, activity):
        output = await self.command("shell", "am", "start", "-W", "-n", activity)
        assert "Status: ok" in output, output

    @asynccontextmanager
    async def forward(self, device_port):
        host_port = int(await self.command("forward", "tcp:0", f"tcp:{device_port}"))
        try:
            yield host_port
        finally:
            await self.command("forward", "--remove", f"tcp:{host_port}", check=False)
            mappings = await self.command("forward", "--list", check=False)
            assert not any(line.split()[1:2] == [f"tcp:{host_port}"] for line in mappings.splitlines()), "Forward remained"

    async def listen(self):
        await self.tap("Open local listener")
        _, text = await self.find("Port ", prefix=True)
        port = int(text.removeprefix("Port "))
        assert 1 <= port <= 65535
        return port

    async def reset(self):
        await self.wait("Viewer disconnected")
        await self.tap("End session")
        await self.wait("Ready")

    async def provision(self, work):
        await self.command("shell", "run-as", PACKAGE, "mkdir", "-p", "files/selected-identity")
        for name in ("server.p12", "password", "client.crt"):
            await self.command("shell", "-T", f"run-as {PACKAGE} sh -c 'cat > files/selected-identity/{name}'",
                               data=(work / name).read_bytes())


async def inspect_debug(device, work):
    from verify_protected_consumer import (FIRST, SECOND, THIRD, active, assert_unavailable, call,
                                          listing, reader, until_listing)

    await device.start(DEBUG_ACTIVITY)
    await device.wait("Ready")
    vocabulary = await device.command("exec-out", "run-as", PACKAGE, "cat", "files/vocabulary.json")
    (work / "vocabulary.json").write_text(vocabulary)
    for options in ({"identity": "other"}, {"trust": "other"}):
        async with device.forward(await device.listen()) as port:
            async with reader(port, work, **options) as session:
                assert (await listing(session))["status"] == "closed"
                await assert_unavailable(session, FIRST)
                await device.reset()
        print("Android rejected selected-identity mismatch:", next(iter(options)), flush=True)

    async with device.forward(await device.listen()) as port:
        async with reader(port, work) as session:
            assert (await listing(session))["machines"] == []
            await device.wait("Allow this viewer?")
            await assert_unavailable(session, FIRST)
            await device.tap("Deny viewer")
            await until_listing(session, lambda view: view["status"] == "closed")
            await device.reset()
    print("Android local denial verified", flush=True)

    async with device.forward(await device.listen()) as port:
        async with reader(port, work) as session:
            assert (await listing(session))["machines"] == []
            await device.wait("Allow this viewer?")
            await assert_unavailable(session, SECOND)
            await device.tap("Allow viewer")
            await device.wait("Viewer approved")
            view = await until_listing(session, lambda value: len(value["machines"]) == 3)
            assert [m["instance"] for m in view["machines"]] == [FIRST, SECOND, THIRD]
            assert await active(session, FIRST) == (["Off"], "1")
            assert await active(session, SECOND) == (["Off"], "1")
            assert await active(session, THIRD) == (["Idle"], "1")
            await assert_unavailable(session, "not-an-owner-selected-instance")
            await device.tap("Start work")
            await device.wait("Third Loading")
            await device.wait("Viewer approved")
            assert await active(session, THIRD) == (["Loading"], "2")
            third_trace = await call(session, "actron_get_trace", {"instance": THIRD, "after": "1"})
            assert third_trace["frames"][0]["transitions"] == [0], third_trace
            await device.tap("Finish work")
            await device.wait("Third Done")
            await device.wait("Viewer approved")
            third_active, third_ordinal = await active(session, THIRD)
            assert third_active == ["Done"] and int(third_ordinal) >= 3
            for expected in ("First On", "First Off", "First On"):
                await device.tap("Toggle first")
                await device.wait(expected)
                await device.wait("Viewer approved")
            assert await active(session, FIRST) == (["On"], "4")
            assert await active(session, SECOND) == (["Off"], "1")
            trace = await call(session, "actron_get_trace", {"instance": FIRST, "after": "1"})
            assert trace["gaps"] == [{"first": "2", "last": "3"}], trace
            assert trace["frames"][0]["transitions"] == [0], trace
            assert "PRIVATE-ANDROID" not in str(trace) and "privateLabel" not in str(trace)
            assert (await session.call_tool("actron_dispatch_intent", {"instance": SECOND})).isError
            await device.tap("Revoke first")
            await device.wait("First revoked")
            await device.tap("Toggle first")
            await device.wait("First Off")
            await device.tap("Toggle second")
            await device.wait("Second On")
            await device.wait("Viewer approved")
            assert [m["instance"] for m in (await listing(session))["machines"]] == [SECOND, THIRD]
            await assert_unavailable(session, FIRST)
            result = await active(session, SECOND)
            assert result == (["On"], "2")
            assert (await active(session, THIRD))[0] == ["Done"]
            assert "PRIVATE-ANDROID" not in str(result)
            await device.tap("End session")
            await device.wait("Ready")
            assert (await listing(session))["status"] == "closed"
    print("Android three heterogeneous Stores, real command, missing history and one-instance revoke verified", flush=True)

    last_port = await device.listen()
    async with device.forward(last_port) as port:
        async with reader(port, work) as session:
            assert (await listing(session))["machines"] == []
            await device.wait("Allow this viewer?")
            await device.tap("Allow viewer")
            await device.wait("Viewer approved")
            await until_listing(session, lambda value: len(value["machines"]) == 3)
            assert await active(session, FIRST) == (["Off"], "1")
            assert await active(session, SECOND) == (["On"], "1")
            assert await active(session, THIRD) == (["Done"], "1")
            trace = await call(session, "actron_get_trace", {"instance": SECOND})
            assert len(trace["frames"]) == 1 and trace["gaps"] == []
            # Native owner lifecycle cuts access; no network command is sent to revoke.
            await device.command("shell", "input", "keyevent", "KEYCODE_HOME")
            await until_listing(session, lambda value: value["status"] == "closed")
            await assert_unavailable(session, SECOND)
    print("Android fresh consent and lifecycle cut verified", flush=True)
    return last_port


async def inspect_release(device, release, last_port):
    await device.command("install", "-r", str(release))
    await device.start(PLAIN_ACTIVITY)
    await device.wait("Actron ordinary consumer")
    await device.wait("First Off")
    await device.wait("Second Off")
    await device.wait("Third Idle")
    await device.tap("Start work")
    await device.wait("Third Loading")
    await device.tap("Finish work")
    await device.wait("Third Done")
    await device.tap("Toggle first")
    await device.wait("First On")
    await device.wait("Second Off")
    result = await device.command("shell", "am", "start", "-W", "-n", DEBUG_ACTIVITY, check=False)
    assert "Status: ok" not in result, result
    async with device.forward(last_port) as port:
        def no_listener():
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=2) as peer:
                    peer.sendall(b"\x00\x00\x00\x03")
                    assert not peer.recv(1), "Release still responded on former debug port"
            except (ConnectionRefusedError, ConnectionResetError, BrokenPipeError):
                pass
        await asyncio.to_thread(no_listener)


def check_apks(apkanalyzer, debug, release, classpaths, published_release=None):
    def output(*command):
        return subprocess.check_output([apkanalyzer, *command], text=True)
    debug_dex = output("dex", "packages", "--defined-only", str(debug))
    release_dex = output("dex", "packages", "--defined-only", str(release))
    debug_manifest = output("manifest", "print", str(debug))
    release_manifest = output("manifest", "print", str(release))
    markers = ("actron.developer.inspector.android.GenericOwnerActivity", "actron.developer.inspector.ProtectedConsumerSession",
               "actron.developer.inspector.OwnerApprovedMetadataGroup", "actron.developer.inspector.StructuralInspectorRegistry",
               "actron.developer.inspector.StructuralCapture", "actron.developer.inspector.FrozenStructuralSelection",
               "actron.developer.inspector.RegisteredConsumerApplication", "actron.developer.inspector.CommitReceipt",
               "actron.developer.inspector.ProtectedMetadataGroupReadStream", "actron.developer.session.ReadOnlyMessageSession",
               "actron.developer.session.ProtectedReadStream", "actron.developer.inspector.ExactLocalConsent")
    for marker in markers:
        assert marker in debug_dex, ("Missing debug class", marker)
        assert marker not in release_dex, ("Leaked release class", marker)
    assert "actron.developer.inspector.android.PlainConsumerActivity" in release_dex
    assert "actron.developer.inspector.ConsumerCapture" not in debug_dex + release_dex
    assert "actron.developer.inspector.ConsumerState" in release_dex
    assert "actron.developer.inspector.ConsumerWorkControl" in release_dex
    assert "GenericOwnerActivity" in debug_manifest and "GenericOwnerActivity" not in release_manifest
    assert "android.permission.INTERNET" in debug_manifest and "android.permission.INTERNET" not in release_manifest
    assert "PlainConsumerActivity" in release_manifest
    debug_classpath, release_classpath = (path.read_text() for path in classpaths)
    def project_dependencies(report):
        assert "BUILD SUCCESSFUL" in report
        return set(re.findall(r"(?m)^\s*[|+\\-]+[- ]*project ['\"]?(:[a-zA-Z0-9_:-]+)", report))
    debug_projects = project_dependencies(debug_classpath)
    release_projects = project_dependencies(release_classpath)
    if published_release is None:
        assert ":actron-statechart" in debug_projects and ":actron-statechart" in release_projects
    else:
        group, version = published_release
        assert ":actron-statechart" not in release_projects | debug_projects
        # A BOM can list debugger version constraints without resolving their artifacts.
        resolved_release = "\n".join(line for line in release_classpath.splitlines() if "(c)" not in line)
        resolved_debug = "\n".join(line for line in debug_classpath.splitlines() if "(c)" not in line)
        assert f"{group}:actron-bom:{version}" in resolved_release
        assert (f"{group}:actron-statechart:{version}" in resolved_release or
                f"{group}:actron-statechart -> {version}" in resolved_release)
        assert f"{group}:actron-timetravel-compose" in resolved_debug
        for artifact in ("actron-timetravel", "actron-test", "actron-diagnostics"):
            assert f"{group}:{artifact}" not in resolved_release
        assert "actron.timetravel.HistoryTimeline" in debug_dex
        for marker in ("actron.timetravel.HistoryTimeline", "actron.timetravel.inspect.", "actron.timetravel.compose."):
            assert marker not in release_dex, ("Leaked published release tooling", marker)
    for dependency in release_projects:
        assert not dependency.startswith((":developer-replay", ":weather", ":actron-timetravel")), ("Release dependency leaked", dependency)
    assert "mcp-python" not in release_classpath
    print("Android generic debug classes/manifest present; normal release DEX, manifest and runtime classpath exclude developer listener and registry")


async def main(args):
    published = (args.published_group, args.published_version) if args.published_group else None
    check_apks(args.apkanalyzer, args.debug, args.release, (args.debug_classpath, args.release_classpath), published)
    if args.packaging_only:
        return
    from verify_protected_consumer import disposable_identity

    device = Device(args.adb, args.serial)
    await device.assert_disposable(args.avd)
    with tempfile.TemporaryDirectory(prefix="actron-generic-android-") as temporary:
        work = Path(temporary)
        disposable_identity(work)
        try:
            await device.command("install", "-r", str(args.debug))
            await device.provision(work)
            async with asyncio.timeout(260):
                last_port = await inspect_debug(device, work)
                await inspect_release(device, args.release, last_port)
            print("Separate Android consumer verified by official MCP SDK; actual owner UI, three real Stores including a command machine, identity rejection, gaps, one-instance revocation, fresh consent, background cut and live ordinary release control")
        finally:
            await device.command("shell", "am", "force-stop", PACKAGE, check=False)
            await device.command("uninstall", PACKAGE, check=False)
            await device.command("shell", "rm", "-f", DUMP, check=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--apkanalyzer", required=True)
    parser.add_argument("--serial")
    parser.add_argument("--avd")
    parser.add_argument("--debug", type=Path, required=True)
    parser.add_argument("--release", type=Path, required=True)
    parser.add_argument("--debug-classpath", type=Path, required=True)
    parser.add_argument("--release-classpath", type=Path, required=True)
    parser.add_argument("--packaging-only", action="store_true")
    parser.add_argument("--published-group")
    parser.add_argument("--published-version")
    args = parser.parse_args()
    if bool(args.published_group) != bool(args.published_version):
        parser.error("Supply both published group and version")
    if not args.packaging_only and not (args.serial and args.avd):
        parser.error("Supply the dedicated disposable emulator serial and AVD name")
    asyncio.run(main(args))
