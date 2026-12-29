#!/usr/bin/env python3
"""Opt-in real Safari witness on a newly created disposable iOS Simulator.

Requires the Weather compatibility distribution, Xcode, installed iPhone/iOS
runtime, and the Russian on-screen keyboard on the new Simulator. No physical
phone, remote service, SafariDriver, or user simulator is accessed.
"""
import argparse
import hashlib
import importlib.util
import json
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import threading
from urllib.parse import parse_qs, unquote, urlparse
import os
import uuid

SPEC = importlib.util.spec_from_file_location("desktop_safari", Path(__file__).with_name("verify-weather-safari.py"))
DESKTOP = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DESKTOP)
QUERY = "тест"
PREFIXES = {QUERY[:i] for i in range(1, len(QUERY)+1)}


def mobile_page(root, variant):
    # Keep the existing generated-module probe and expected response. Instrument
    # only the synthetic local geocoding path; no partial query leaves loopback.
    old = """if (method === 'GET' && url.origin === 'https://geocoding-api.open-meteo.com' &&
      url.pathname === '/v1/search' && url.searchParams.get('name') === 'witness') {
    window.__actronWitness.queries.push('witness');"""
    new = """if (method === 'GET' && url.origin === 'https://geocoding-api.open-meteo.com' &&
      url.pathname === '/v1/search') {
    const query = url.searchParams.get('name') || '';
    if (query !== 'тест') return originalFetch('/__query?value='+encodeURIComponent(query)).then(()=>new Response('{}',{status:503,headers:{'Content-Type':'application/json'}}));
    window.__actronWitness.queries.push(query);"""
    response = "return Promise.resolve(new Response(JSON.stringify(first ? {} : {results:"
    report = "return originalFetch('/__query?value='+encodeURIComponent(query)).then(()=>new Response(JSON.stringify(first ? {} : {results:"
    if DESKTOP.INJECTION.count(old) != 1 or DESKTOP.INJECTION.count(response) != 1:
        raise ValueError("Desktop witness contract changed; review mobile injection")
    template = DESKTOP.INJECTION.replace(old, new).replace(response, report).replace(
        "</script>", "addEventListener('pointerdown', e => originalFetch('/__pointer?type='+encodeURIComponent(e.pointerType)), true);\n</script>", 1)
    return DESKTOP.witness_page(root, variant, injection_template=template)


class MobileServer:
    def __init__(self, root, page):
        self.queries, self.pointers, self.assets = [], [], set()
        self.lock = threading.Lock()
        self.ready = threading.Event()
        owner = self

        class Handler(SimpleHTTPRequestHandler):
            def __init__(self, *args, **kwargs):
                super().__init__(*args, directory=str(root), **kwargs)

            def log_message(self, fmt, *args):
                pass

            def do_GET(self):
                url = urlparse(self.path)
                path = url.path
                if path in ("/", "/index.html"):
                    self.send_response(200)
                    self.send_header("Content-type", "text/html; charset=utf-8")
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Content-Length", str(len(page)))
                    self.end_headers()
                    self.wfile.write(page)
                    return
                if path == "/__ready" and not url.query:
                    self.send_response(204)
                    self.end_headers()
                    owner.ready.set()
                    return
                if path in ("/__query", "/__pointer"):
                    key = "value" if path == "/__query" else "type"
                    fields = parse_qs(url.query)
                    values = fields.get(key, [])
                    if len(values) != 1 or set(fields) != {key}:
                        self.send_error(400)
                        return
                    with owner.lock:
                        # Never store arbitrary input or pointer labels in evidence.
                        if path == "/__query":
                            owner.queries.append(values[0] if values[0] in PREFIXES else "unexpected")
                        else:
                            owner.pointers.append(values[0] if values[0] == "touch" else "unexpected")
                    self.send_response(204)
                    self.end_headers()
                    return
                target = (root / unquote(path).lstrip("/")).resolve()
                if not target.is_relative_to(root) or not target.is_file():
                    self.send_error(404)
                    return
                self.asset_path = path
                super().do_GET()

            def send_response(self, code, message=None):
                if code == 200 and hasattr(self, "asset_path"):
                    with owner.lock:
                        owner.assets.add(self.asset_path)
                super().send_response(code, message)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def url(self):
        return f"http://127.0.0.1:{self.server.server_port}/"

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *args):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)

    def receipt(self):
        with self.lock:
            return {"queries": list(self.queries), "pointers": list(self.pointers), "assets": sorted(self.assets)}


def verify_receipt(receipt, variant):
    queries, pointers, assets = receipt["queries"], receipt["pointers"], receipt["assets"]
    if (queries[-2:] != [QUERY, QUERY] or queries.count(QUERY) != 2 or
            any(query not in PREFIXES for query in queries) or pointers.count("touch") < 2):
        raise ValueError("Expected two identical final queries and real touch input")
    if ("/originWasmWeather.js" in assets) != (variant == "auto") or ("/originJsWeather.js" in assets) != (variant == "fallback"):
        raise ValueError("Unexpected actual bundle selection")
    if variant == "auto" and not any(asset.endswith(".wasm") for asset in assets):
        raise ValueError("Wasm resources not served")


def sim(*args, timeout=120):
    return subprocess.check_output(["xcrun", "simctl", *args], text=True, timeout=timeout).strip()


def run(root, variant, udid, out, derived):
    out.mkdir()
    with MobileServer(root, mobile_page(root, variant)) as server:
        # Do not navigate before the first-run Safari notice is dismissed.
        # The separately running XCTest signals readiness through loopback.
        navigation_errors = []

        def navigate():
            if server.ready.wait(580):
                try:
                    sim("openurl", udid, server.url, timeout=30)
                except (OSError, subprocess.SubprocessError) as error:
                    navigation_errors.append(str(type(error).__name__))

        navigation = threading.Thread(target=navigate, daemon=True)
        navigation.start()
        result_bundle = out / "mobile-retry.xcresult"
        env = dict(os.environ, TEST_RUNNER_ACTRON_MOBILE_SAFARI_WITNESS="1",
                   TEST_RUNNER_ACTRON_MOBILE_SAFARI_URL=server.url)
        with (out / "xcodebuild.log").open("w") as log:
            result = subprocess.run([
                "xcodebuild", "-project", "examples/weather/iosApp/iosApp.xcodeproj", "-scheme", "WeatherRecordingPreview",
                "-configuration", "Debug", "-only-testing:WeatherRecordingPreviewUITests/RecordingPreviewTests/testMobileSafariWeatherRetry",
                "-destination", f"platform=iOS Simulator,id={udid}", "-parallel-testing-enabled", "NO",
                "-derivedDataPath", str(derived), "-resultBundlePath", str(result_bundle), "CODE_SIGNING_ALLOWED=NO", "test",
            ], stdout=log, stderr=subprocess.STDOUT, env=env, timeout=600)
        sim("io", udid, "screenshot", str(out / "screen.png"), timeout=20)
        receipt = {"variant": variant, "xcode_result": result.returncode, **server.receipt(),
                   "bundle_sha256": {name: hashlib.sha256((root / name).read_bytes()).hexdigest()
                                     for name in ("originJsWeather.js", "originWasmWeather.js")}}
        (out / "receipt.json").write_text(json.dumps(receipt, indent=2)+"\n")
        if result.returncode != 0:
            raise RuntimeError("Native UI test failed; inspect xcodebuild.log and screenshot")
        navigation.join(timeout=5)
        if navigation.is_alive() or navigation_errors or not server.ready.is_set():
            raise RuntimeError("Native test did not complete local navigation")
        summary = json.loads(subprocess.check_output(["xcrun", "xcresulttool", "get", "test-results", "summary", "--path", str(result_bundle)], text=True, timeout=30))
        if (summary.get("passedTests"), summary.get("failedTests"), summary.get("skippedTests")) != (1, 0, 0):
            raise RuntimeError("Expected exactly one successful native test, not a skipped test")
        verify_receipt(receipt, variant)
        print(json.dumps(receipt, ensure_ascii=False), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dist", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="New directory for evidence; existing paths are rejected")
    parser.add_argument("--runtime", required=True, help="Installed CoreSimulator runtime identifier")
    parser.add_argument("--device-type", required=True, help="Installed CoreSimulator iPhone device type identifier")
    parser.add_argument("--variant", choices=("auto", "fallback", "both"), default="both")
    args = parser.parse_args()
    root, out = args.dist.resolve(strict=True), args.output.resolve()
    # Fail before creating a device if the compatibility distribution is not valid.
    mobile_page(root, "auto")
    out.mkdir(parents=True, exist_ok=False)
    name = "ActronSafariRetryWitness-" + uuid.uuid4().hex[:8]
    udid = sim("create", name, args.device_type, args.runtime)
    try:
        sim("boot", udid)
        sim("bootstatus", udid, "-b", timeout=240)
        for variant in ("auto", "fallback") if args.variant == "both" else (args.variant,):
            run(root, variant, udid, out / variant, out / "derived-data")
    finally:
        # Only the exact newly created device can be removed; no pre-existing UDID input.
        devices = json.loads(sim("list", "devices", "-j"))["devices"]
        matches = [d for group in devices.values() for d in group if d["udid"] == udid and d["name"] == name]
        if len(matches) == 1:
            if matches[0]["state"] != "Shutdown":
                sim("shutdown", udid)
            sim("delete", udid)


if __name__ == "__main__":
    main()
