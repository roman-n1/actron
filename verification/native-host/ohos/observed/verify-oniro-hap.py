#!/usr/bin/env python3
"""Exercise the observed HAP on a caller-owned, disposable local Oniro ARM64 guest."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time

BUNDLE = "org.actron.verification.observed"
TARGET_VERSION = "OpenHarmony 7.0.0.39"
PHASES = "Idle → Loading → Done"


class Probe:
    def __init__(self, hdc, target, evidence):
        self.hdc = hdc
        self.target = target
        self.evidence = evidence

    def device(self, *args, timeout=30, check=True):
        result = subprocess.run(
            [str(self.hdc), "-t", self.target, *args],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
        output = result.stdout.strip()
        print("HDC", *args, ":", output[:600], flush=True)
        if check and (result.returncode or "failed" in output.lower() or "[fail]" in output.lower()):
            raise RuntimeError(f"HDC command failed: {args}: {output}")
        return output

    def dump(self, label):
        remote = f"/data/local/tmp/actron_{label}.json"
        self.device("shell", "uitest", "dumpLayout", "-p", remote, timeout=45)
        local = self.evidence / f"{label}.json"
        self.device("file", "recv", remote, str(local), timeout=45)
        nodes = []

        def visit(value):
            if isinstance(value, dict):
                attrs = value.get("attributes")
                if isinstance(attrs, dict):
                    nodes.append(attrs)
                for child in value.values():
                    visit(child)
            elif isinstance(value, list):
                for child in value:
                    visit(child)

        visit(json.loads(local.read_text()))
        texts = [str(n["text"]) for n in nodes if n.get("text")]
        print("Observed UI", label, texts, flush=True)
        return nodes, texts

    def wait_ui(self, label, expected, seconds=100):
        deadline = time.monotonic() + seconds
        attempt = 0
        while time.monotonic() < deadline:
            attempt += 1
            try:
                nodes, texts = self.dump(f"{label}{attempt}")
            except (RuntimeError, ValueError, OSError, subprocess.TimeoutExpired) as error:
                print("UI not ready:", error, flush=True)
                time.sleep(6)
                continue
            if all(word in texts for word in expected):
                return nodes
            if label.startswith("run") and "Actron failed" in texts:
                raise RuntimeError("The actual application reported a failure")
            time.sleep(6)
        raise RuntimeError(f"UI did not reach {expected}")

    def screenshot(self, label):
        remote = f"/data/local/tmp/actron_{label}.png"
        self.device("shell", "uitest", "screenCap", "-p", remote, timeout=60)
        self.device("file", "recv", remote, str(self.evidence / f"{label}.png"), timeout=60)

    def tap(self, nodes):
        buttons = [n for n in nodes if n.get("text") == "Run Actron" and n.get("bounds")]
        if len(buttons) != 1:
            raise RuntimeError(f"Expected one real Run Actron button; found {len(buttons)}")
        coordinates = [int(x) for x in re.findall(r"-?\d+", str(buttons[0]["bounds"]))]
        if len(coordinates) != 4:
            raise RuntimeError("Unexpected UI bounds")
        x = (coordinates[0] + coordinates[2]) // 2
        y = (coordinates[1] + coordinates[3]) // 2
        self.device("shell", "uitest", "uiInput", "click", str(x), str(y))

    def verify(self, hap):
        checks = (
            (("uname", "-m"), "aarch64"),
            (("param", "get", "const.ohos.apiversion"), "26"),
            (("param", "get", "const.product.software.version"), TARGET_VERSION),
            (("param", "get", "bootevent.boot.completed"), "true"),
        )
        for command, expected in checks:
            actual = self.device("shell", *command)
            if actual != expected:
                raise RuntimeError(f"Wrong guest for {command}: {actual!r}")
            with (self.evidence / "device.txt").open("a") as out:
                out.write(f"{' '.join(command)} = {actual}\n")
        # No device signing/security changes. Installation is scoped to the caller's
        # disposable emulator (the vendor's debug image already accepts unsigned HAPs).
        installed = self.device("install", "-r", str(hap), timeout=120)
        if "success" not in installed.lower():
            raise RuntimeError("Installation did not report success")
        self.device("shell", "aa", "start", "-a", "EntryAbility", "-b", BUNDLE, timeout=60)
        nodes = self.wait_ui("before", ["Ready", "Runs: 0", "Run Actron"], seconds=120)
        self.screenshot("before")
        for count in (1, 2):
            self.tap(nodes)
            nodes = self.wait_ui(f"run{count}", ["Actron verified", f"Runs: {count}", PHASES])
            self.screenshot(f"run{count}")
        (self.evidence / "RESULT.txt").write_text(
            "PASS: actual Oniro ARM64 ArkUI, two real ordered state-machine runs in one session.\n"
        )
        print("PASS actual Oniro ARM64 ArkUI two runs", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hdc", type=Path, required=True)
    parser.add_argument("--hap", type=Path, required=True)
    parser.add_argument("--hap-sha256", required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--disposable-oniro", action="store_true", required=True,
                        help="Confirm this is a freshly provisioned local emulator you own")
    args = parser.parse_args()
    if not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", args.target):
        parser.error("Use an explicit loopback emulator target")
    if hashlib.sha256(args.hap.read_bytes()).hexdigest() != args.hap_sha256:
        parser.error("HAP digest mismatch")
    args.evidence.mkdir(parents=True, exist_ok=False)
    probe = Probe(args.hdc.resolve(), args.target, args.evidence)
    try:
        probe.verify(args.hap.resolve())
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        (args.evidence / "RESULT.txt").write_text(f"NOT VERIFIED: {error}\n")
        raise


if __name__ == "__main__":
    main()
