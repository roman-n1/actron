"""Exercise the synthetic, opt-in sender in a real Weather simulator package."""

import json
import os
import socket
import struct
import subprocess
import sys
import time
from pathlib import Path
from xml.etree import ElementTree

APP_ID = "actron.example.weather"
FLAG = "--actron-weather-loopback-probe"
PAYLOAD = b"actron-weather-simulator-synthetic"
FRAME = bytes([0xA7]) * 32 + struct.pack(">I", len(PAYLOAD)) + PAYLOAD


def sim(*args, timeout=120):
    return subprocess.check_output(["xcrun", "simctl", *args], text=True, timeout=timeout)


def device():
    devices = json.loads(sim("list", "devices", "available", "-j"))["devices"]
    for runtime in sorted(devices, reverse=True):
        if ".iOS-" not in runtime:
            continue
        for candidate in devices[runtime]:
            if candidate["name"].startswith("iPhone") and candidate["isAvailable"]:
                return candidate["udid"], candidate["state"]
    raise RuntimeError("No available iPhone simulator")


def expect_idle(listener, seconds=2):
    listener.settimeout(seconds)
    try:
        connection, _ = listener.accept()
    except TimeoutError:
        return
    connection.close()
    raise AssertionError("Unexpected additional loopback connection")


def read_frame(connection):
    deadline = time.monotonic() + 10
    received = bytearray()
    while len(received) <= len(FRAME):
        connection.settimeout(max(0.01, deadline - time.monotonic()))
        chunk = connection.recv(len(FRAME) + 1 - len(received))
        if not chunk:
            break
        received.extend(chunk)
    assert received == FRAME, f"Unexpected frame or missing EOF: {len(received)} bytes"


def desktop_test(udid):
    env = dict(os.environ, ACTRON_WEATHER_E2E_SIMULATOR=udid)
    test = "actron.example.weather.app.debug.DeveloperWeatherIosHandoffTest"
    subprocess.run(
        ["./gradlew", ":weather:debugTools:jvmTest", "--tests", test,
         "--rerun", "--max-workers=2", "--no-parallel"],
        env=env, check=True, timeout=600,
    )
    report = Path("examples/weather/debugTools/build/test-results/jvmTest") / f"TEST-{test}.xml"
    result = ElementTree.parse(report).getroot()
    assert result.attrib["tests"] == "1"
    assert all(result.attrib[k] == "0" for k in ("skipped", "failures", "errors"))
    assert "Weather iOS Simulator handoff opened the exact redacted Retry graph read-only" in (
        result.findtext("system-out") or ""
    )
    print("Desktop Inspector opened the exact redacted Retry graph read-only from iOS Simulator", flush=True)


def main(app, with_desktop):
    udid, state = device()
    started = state != "Booted"
    try:
        if started:
            sim("boot", udid)
        sim("bootstatus", udid, "-b", timeout=240)
        sim("install", udid, app)
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen(2)
            port = str(listener.getsockname()[1])

            sim("launch", udid, APP_ID, "--unrelated-option", port)
            expect_idle(listener)
            sim("terminate", udid, APP_ID)

            # A matching flag without an adjacent valid port must also do nothing.
            sim("launch", udid, APP_ID, "--unrelated-option", port, FLAG, "invalid")
            expect_idle(listener)
            sim("terminate", udid, APP_ID)

            sim("launch", udid, APP_ID, FLAG, port)
            listener.settimeout(15)
            connection, peer = listener.accept()
            with connection:
                assert peer[0] == "127.0.0.1", peer[0]
                read_frame(connection)
            expect_idle(listener, seconds=6)
        print("Weather iOS Simulator sent the exact synthetic frame over loopback once; missing or invalid opt-in was silent", flush=True)
        if with_desktop:
            sim("terminate", udid, APP_ID)
            desktop_test(udid)
    finally:
        if started:
            sim("shutdown", udid)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:] == ["--desktop"])
