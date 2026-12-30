"""Run only against an explicitly selected disposable emulator with the test APK installed."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
from xml.etree import ElementTree as ET

PACKAGE = "actron.compose.test"
ACTIVITY = PACKAGE + "/actron.compose.Navigation3TestActivity"
RUNNER = PACKAGE + "/androidx.test.runner.AndroidJUnitRunner"
UI_PATH = "/data/local/tmp/actron-navigation3-restore.xml"


class Witness:
    def __init__(self, adb, serial, output):
        self.command = [adb, "-s", serial]
        self.serial = serial
        self.output = output

    def adb(self, *args, check=True, timeout=30):
        process = subprocess.run(self.command + list(args), capture_output=True, text=True, timeout=timeout)
        if check and process.returncode:
            raise RuntimeError(f"adb {args[0]} failed: {process.returncode}")
        return process.stdout.strip()

    def require_test_emulator(self):
        # Never clear or stop a device selected by adb's implicit default.
        if re.fullmatch(r"emulator-[0-9]+", self.serial) is None or self.adb("shell", "getprop", "ro.kernel.qemu") != "1":
            raise RuntimeError("Select an explicitly disposable Android emulator")
        if f"instrumentation:{RUNNER} (target={PACKAGE})" not in self.adb("shell", "pm", "list", "instrumentation"):
            raise RuntimeError("Install the Actron Compose instrumentation APK first")

    def screen(self):
        self.adb("shell", "rm", "-f", UI_PATH)
        self.adb("shell", "uiautomator", "dump", UI_PATH, timeout=15)
        root = ET.fromstring(self.adb("exec-out", "cat", UI_PATH))
        return [(node.get("text", ""), node.get("bounds", "")) for node in root.iter("node")
                if node.get("package") == PACKAGE and node.get("text")]

    def wait_for(self, *labels, absent=(), timeout=40):
        deadline = time.monotonic() + timeout
        last = []
        while time.monotonic() < deadline:
            try:
                last = self.screen()
                texts = {text for text, _ in last}
                if set(labels) <= texts and not set(absent) & texts:
                    return last
            except (RuntimeError, ET.ParseError, subprocess.TimeoutExpired):
                pass
            time.sleep(.5)
        raise RuntimeError(f"Test UI did not reach {labels}; test-package rows: {last}")

    def tap(self, label):
        bounds = [bounds for text, bounds in self.wait_for(label) if text == label]
        if len(bounds) != 1:
            raise RuntimeError(f"Test control is not unique: {label}")
        left, top, right, bottom = map(int, re.findall(r"\d+", bounds[0]))
        self.adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def shot(self, name):
        image = subprocess.run(self.command + ["exec-out", "screencap", "-p"], capture_output=True, check=True, timeout=20)
        if not image.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("Missing emulator screenshot")
        (self.output / (name + ".png")).write_bytes(image.stdout)

    def pid(self):
        return self.adb("shell", "pidof", PACKAGE, check=False)

    def open(self):
        self.adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", ACTIVITY)

    def task(self):
        dump = self.adb("shell", "dumpsys", "activity", "activities")
        rows = [line for line in dump.splitlines() if ACTIVITY in line and ('ResumedActivity' in line or 'Resumed:' in line)]
        ids = {int(match.group(1)) for row in rows if (match := re.search(r"\bt(\d+)\}", row))}
        if len(ids) != 1:
            raise RuntimeError("Cannot identify one resumed test task")
        return ids.pop()

    def run(self):
        self.require_test_emulator()
        self.output.mkdir(parents=True, exist_ok=True)
        # Reset only the test APK before the initial launch. Never force-stop during restoration.
        if self.adb("shell", "pm", "clear", PACKAGE) != "Success":
            raise RuntimeError("Could not reset test-only package")
        self.open()
        self.wait_for("Tokyo", "Edit", "Open")
        self.tap("Edit")
        self.wait_for("Tokyo", "left-edited")
        self.tap("Open")
        self.wait_for("Kyoto", "Edit", "Pop")
        self.tap("Edit")
        self.wait_for("Kyoto", "right-edited", "Pop")
        self.shot("before-kill")
        old, task = self.pid(), self.task()
        if not old.isdigit():
            raise RuntimeError("No original test process")
        self.adb("shell", "input", "keyevent", "KEYCODE_HOME")
        for _ in range(15):
            # am kill only kills safe-to-kill background processes and preserves the task.
            self.adb("shell", "am", "kill", PACKAGE)
            if not self.pid():
                break
            time.sleep(1)
        else:
            raise RuntimeError("Original test process still running")
        self.open()
        right = self.wait_for("Kyoto", "right-edited", "Pop")
        new = self.pid()
        if not new.isdigit() or new == old or self.task() != task:
            raise RuntimeError("Not a new process in the same system task")
        self.shot("restored-right")
        self.tap("Pop")
        left = self.wait_for("Tokyo", "left-edited", "Open")
        self.shot("restored-left")
        self.tap("Clear")
        self.wait_for("Tokyo", "Edit", "Open", absent=("left-edited",))
        result = {"old_pid": old, "new_pid": new, "same_task": task,
                  "android": self.adb("shell", "getprop", "ro.build.version.release"),
                  "abi": self.adb("shell", "getprop", "ro.product.cpu.abi"),
                  "right_restored": [text for text, _ in right], "left_restored": [text for text, _ in left],
                  "clear_after_restore": "handled"}
        (self.output / "receipt.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(f"Navigation 3: two restored Actron screens in the same task {task}, new process {old} -> {new}; Clear handled")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    Witness(args.adb, args.serial, args.output).run()


if __name__ == "__main__":
    main()
