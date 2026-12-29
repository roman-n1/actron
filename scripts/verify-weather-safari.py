#!/usr/bin/env python3
"""Run the built Weather compatibility distribution in an isolated macOS Safari session.

This is an opt-in developer witness, not a hosted CI or physical-device test.
Safari WebDriver must already be enabled by the computer's owner.
"""
import argparse
import base64
import hashlib
import json
import re
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlparse


QUERY = "witness"
RESULT = "Witness City Test Country"
RETRY_LABELS = ("Retry", "Повторить")
BOOT_SCRIPT = '<script src="weather.js">'
ROLES = r"""
function elements(root,output=[]) {
  for (const el of root.querySelectorAll('*')) {
    if (el.shadowRoot) elements(el.shadowRoot,output);
    const role=el.getAttribute('role');
    if (role || ['INPUT','TEXTAREA','BUTTON'].includes(el.tagName)) {
      const r=el.getBoundingClientRect();
      output.push({role:role||el.tagName.toLowerCase(),label:
        (el.getAttribute('aria-label')||el.innerText||el.textContent||'').trim().replace(/\s+/g,' '),
        x:r.x+r.width/2,y:r.y+r.height/2,width:r.width,height:r.height,tag:el.tagName});
    }
  }
  return output;
}
"""
INJECTION = """<script>
window.__actronWitness = {queries:[], forced:false};
const originalFetch = window.fetch.bind(window);
window.fetch = function(input, init) {
  const url = new URL(input instanceof Request ? input.url : input, location.href);
  const method = (init?.method || (input instanceof Request ? input.method : 'GET')).toUpperCase();
  if (method === 'GET' && url.origin === 'https://geocoding-api.open-meteo.com' &&
      url.pathname === '/v1/search' && url.searchParams.get('name') === 'witness') {
    window.__actronWitness.queries.push('witness');
    const first = window.__actronWitness.queries.length === 1;
    return Promise.resolve(new Response(JSON.stringify(first ? {} : {results:[{name:'Witness City',latitude:52.32,longitude:4.87,country:'Test Country'}]}),
       {status:first?503:200, headers:{'Content-Type':'application/json','Access-Control-Allow-Origin':'*'}}));
  }
  return originalFetch(input, init);
};
if (__FORCE__) {
  const expected = __PROBE__;
  const originalValidate = WebAssembly.validate;
  WebAssembly.validate = function(bytes) {
    if (bytes instanceof Uint8Array && bytes.length === expected.length &&
        expected.every((value,i)=>value===bytes[i])) {
      WebAssembly.validate = originalValidate;
      window.__actronWitness.forced = true;
      return false;
    }
    return originalValidate.call(WebAssembly,bytes);
  };
}
</script>"""


def witness_page(root, variant, *, injection_template=INJECTION):
    index = (root / "index.html").read_text(encoding="utf-8")
    loader = (root / "weather.js").read_text(encoding="utf-8")
    matches = re.findall(r"simpleWasmModule = new Uint8Array\(\[([^]]+)\]", loader)
    if index.count(BOOT_SCRIPT) != 1 or len(matches) != 1:
        raise ValueError("Unexpected compatibility bootstrap; review the generated distribution")
    probe = [int(value) for value in matches[0].split(",") if value.strip()]
    if not probe or any(value < 0 or value > 255 for value in probe):
        raise ValueError("Invalid generated capability probe")
    for asset in ("originJsWeather.js", "originWasmWeather.js"):
        if not (root / asset).is_file() or asset not in loader:
            raise ValueError(f"Missing compatibility asset: {asset}")
    injection = injection_template.replace("__PROBE__", json.dumps(probe)).replace(
        "__FORCE__", "true" if variant == "fallback" else "false"
    )
    return index.replace(BOOT_SCRIPT, injection + BOOT_SCRIPT, 1).encode("utf-8")


class AssetServer:
    def __init__(self, root, page):
        self.assets = set()
        assets = self.assets
        lock = threading.Lock()
        self.lock = lock

        class Handler(SimpleHTTPRequestHandler):
            def __init__(self, *args, **kwargs):
                super().__init__(*args, directory=str(root), **kwargs)

            def log_message(self, fmt, *args):
                pass

            def do_GET(self):
                path = urlparse(self.path).path
                if path in ("/", "/index.html"):
                    self.send_response(200)
                    self.send_header("Content-Type", "text/html; charset=utf-8")
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Content-Length", str(len(page)))
                    self.end_headers()
                    self.wfile.write(page)
                    return
                target = (root / unquote(path).lstrip("/")).resolve()
                if not target.is_relative_to(root) or not target.is_file():
                    self.send_error(404)
                    return
                self.asset_path = path
                super().do_GET()

            def send_response(self, code, message=None):
                if code == 200 and hasattr(self, "asset_path"):
                    with lock:
                        assets.add(self.asset_path)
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

    def served(self):
        with self.lock:
            return sorted(self.assets)


class SafariSession:
    def __init__(self):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        self.base = f"http://127.0.0.1:{port}"
        self.port = port
        self.session = ""

    def call(self, method, path, body=None, timeout=30):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(
            self.base + path, data=data,
            headers={"Content-Type": "application/json"}, method=method,
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return json.load(response)["value"]
        except urllib.error.HTTPError as error:
            raise RuntimeError(error.read().decode(errors="replace")[:2000]) from None

    def __enter__(self):
        self.process = subprocess.Popen(
            ["/usr/bin/safaridriver", "--port", str(self.port)],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        try:
            for _ in range(40):
                try:
                    self.call("GET", "/status", timeout=1)
                    break
                except (OSError, RuntimeError):
                    time.sleep(0.25)
            else:
                raise RuntimeError("SafariDriver not ready")
            session = self.call("POST", "/session", {
                "capabilities": {"alwaysMatch": {"browserName": "safari"}}
            })
            self.session = session["sessionId"]
            self.version = session["capabilities"]["browserVersion"]
            self.request("POST", "/window/rect", {"x": 0, "y": 0, "width": 1280, "height": 800})
            return self
        except BaseException:
            self.close()
            raise

    def __exit__(self, *args):
        self.close()

    def close(self):
        if self.session:
            try:
                self.request("DELETE", "", timeout=10)
            except (OSError, RuntimeError):
                pass
            self.session = ""
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=5)

    def request(self, method, path, body=None, timeout=30):
        return self.call(method, "/session/" + self.session + path, body, timeout)

    def execute(self, script, args=()):
        return self.request("POST", "/execute/sync", {"script": script, "args": list(args)})

    def wait_role(self, role, labels=(), delay=35):
        deadline = time.monotonic() + delay
        while time.monotonic() < deadline:
            roles = self.execute(ROLES + "return elements(document);")
            for item in roles:
                if (item["role"] == role and item["width"] > 0 and item["height"] > 0
                        and (not labels or item["label"] in labels)):
                    return item
            time.sleep(0.5)
        raise AssertionError(f"Missing visible {role} {labels}; roles: {roles[:40]}")

    def hit(self, point):
        return self.execute("""
let e=document.elementFromPoint(arguments[0],arguments[1]);let tags=[];
for(let i=0;e&&i<12;i++){
 tags.push(e.tagName);let n=e.shadowRoot?.elementFromPoint(arguments[0],arguments[1]);
 if(!n||n===e)break;e=n;
}
return tags;
""", (point["x"],point["y"]))

    def click(self, point):
        self.request("POST", "/actions", {"actions": [{
            "type": "pointer", "id": "mouse", "parameters": {"pointerType": "mouse"},
            "actions": [
                {"type": "pointerMove", "duration": 0,
                 "x": round(point["x"]), "y": round(point["y"]), "origin": "viewport"},
                {"type": "pointerDown", "button": 0}, {"type": "pointerUp", "button": 0},
            ],
        }]})

    def type_text(self, text):
        actions = []
        for char in text:
            actions.extend([{"type":"keyDown","value":char},{"type":"keyUp","value":char}])
        self.request("POST", "/actions", {"actions": [
            {"type": "key", "id": "keyboard", "actions": actions}
        ]})

    def screenshot(self, path):
        data = base64.b64decode(self.request("GET", "/screenshot"), validate=True)
        path.write_bytes(data)
        return hashlib.sha256(data).hexdigest()


def run(root, variant, output):
    output.mkdir(parents=True, exist_ok=True)
    with AssetServer(root, witness_page(root, variant)) as server, SafariSession() as safari:
        receipt = {"variant": variant, "safari": safari.version}
        print(f"Safari {safari.version}, {variant}", flush=True)
        try:
            safari.request("POST", "/url", {"url": server.url}, timeout=60)
            safari.click(safari.wait_role("textbox"))
            safari.type_text(QUERY)
            retry = safari.wait_role("button", RETRY_LABELS)
            receipt["retry_hit"] = safari.hit(retry)
            if "CANVAS" not in receipt["retry_hit"]:
                raise AssertionError(f"Retry did not hit canvas: {receipt['retry_hit']}")
            safari.click(retry)
            safari.wait_role("button", (RESULT,))
            state = safari.execute("return window.__actronWitness")
            receipt.update(state)
            assets = server.served()
            receipt["served_assets"] = assets
            expected = "/originJsWeather.js" if variant == "fallback" else "/originWasmWeather.js"
            other = "/originWasmWeather.js" if variant == "fallback" else "/originJsWeather.js"
            if state["queries"] != [QUERY, QUERY] or state["forced"] != (variant == "fallback"):
                raise AssertionError(f"Unexpected query or capability probe: {state}")
            if expected not in assets or other in assets:
                raise AssertionError(f"Wrong application assets: {assets}")
            receipt["screenshot_sha256"] = safari.screenshot(output / "success.png")
            receipt["status"] = "passed_interaction"
            print("PASS interaction; inspect success.png for raster evidence.", flush=True)
        except Exception as error:
            receipt["status"] = "failed"
            receipt["error"] = str(error)
            receipt["served_assets"] = server.served()
            try:
                receipt["witness"] = safari.execute("return window.__actronWitness")
                receipt["screenshot_sha256"] = safari.screenshot(output / "failure.png")
            except Exception:
                pass
            raise
        finally:
            (output / "receipt.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
            print(json.dumps(receipt, ensure_ascii=False), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dist", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--variant", choices=("fallback", "auto"), default="fallback")
    args = parser.parse_args()
    run(args.dist.resolve(strict=True), args.variant, args.output.resolve())


if __name__ == "__main__":
    main()
