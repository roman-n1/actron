"""Compare EOF and held-open local stdin for the ordinary registered ADT command."""
import argparse
import json
import os
import selectors
import signal
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path

from boot_probe import classify

CAP = 16384
SECONDS = 12.0


@dataclass(frozen=True)
class Result:
    state: str
    exit_code: int | None
    stdout: bytes
    stderr: bytes

    def fact(self):
        if self.state != "completed":
            output = "unavailable"
        elif self.exit_code != 0:
            output = "nonzero"
        elif not self.stdout:
            output = "empty"
        elif self.stdout in (b"x86_64", b"x86_64\n"):
            output = "exact-x86-64"
        else:
            output = "other"
        return {"state": self.state, "exit": self.exit_code, "stdout": output,
                "stderr": "empty" if not self.stderr else "present"}


def invoke(command, hold_stdin, seconds=SECONDS, cap=CAP):
    # No input is sent. Both cases use the same kind of pipe: either the
    # write end is closed from launch or it remains open for our child.
    deadline = time.monotonic() + seconds
    try:
        process = subprocess.Popen(
            command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, start_new_session=True)
    except OSError:
        return Result("launch-failed", None, b"", b"")
    buffers = {"stdout": bytearray(), "stderr": bytearray()}
    state = "completed"
    clean_completion = False
    try:
        if not hold_stdin:
            process.stdin.close()
        with selectors.DefaultSelector() as selector:
            for name in buffers:
                stream = getattr(process, name)
                os.set_blocking(stream.fileno(), False)
                selector.register(stream, selectors.EVENT_READ, name)
            while selector.get_map() or process.poll() is None:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    state = "timeout"
                    break
                if not selector.get_map():
                    try:
                        process.wait(timeout=remaining)
                    except subprocess.TimeoutExpired:
                        state = "timeout"
                    break
                for key, _ in selector.select(remaining):
                    item = buffers[key.data]
                    fragment = os.read(key.fileobj.fileno(), min(4096, cap + 1 - len(item)))
                    if not fragment:
                        selector.unregister(key.fileobj)
                    else:
                        item.extend(fragment)
                        if len(item) > cap:
                            state = "output-limit"
                            break
                if state != "completed":
                    break
            clean_completion = state == "completed" and process.poll() is not None
    finally:
        try:
            if not clean_completion:
                # The child has a fresh, private process group. Never signal
                # any pre-existing process or the caller's process group.
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
        finally:
            try:
                process.wait(timeout=2)
            finally:
                # Even selector construction/registration or waiting can fail.
                # Close every owned pipe independently.
                try:
                    process.stdin.close()
                finally:
                    try:
                        process.stdout.close()
                    finally:
                        process.stderr.close()
    return Result(state, process.returncode if state == "completed" else None,
                  bytes(buffers["stdout"]), bytes(buffers["stderr"]))

def exact_arch(result):
    return result.state == "completed" and result.exit_code == 0 and result.stdout in (b"x86_64", b"x86_64\n")


def identity_result(arch, os_release, sentinel):
    if any(item.state != "completed" for item in (arch, os_release, sentinel)):
        return "guest-command-incomplete"
    return classify(True, ["ssh-banner"], arch.stdout, os_release.stdout, sentinel.stdout,
                    sentinel.exit_code, arch_rc=arch.exit_code, os_rc=os_release.exit_code)


def diagnose(adt, name, runner=invoke):
    base = [str(adt), "device", "exec", "-d", name, "--"]
    before = runner(base + ["uname", "-m"], False)
    held = runner(base + ["uname", "-m"], True)
    after = runner(base + ["uname", "-m"], False)
    mode = "held" if exact_arch(held) else "closed" if exact_arch(after) else "none"
    classification = "guest-identity-unverified"
    if mode != "none":
        hold = mode == "held"
        arch = held if hold else after
        os_release = runner(base + ["cat", "/etc/os-release"], hold)
        sentinel = runner(base + ["sh", "-c", 'printf "ACTRON_BOOT_DIAGNOSTIC\\n"; exit 23'], hold)
        classification = identity_result(arch, os_release, sentinel)
    return {
        "closed_before": before.fact(), "held": held.fact(), "closed_after": after.fact(),
        "identity_mode": mode, "identity_classification": classification,
        "app_execution": "not-tested",
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("adt", type=Path)
    parser.add_argument("name")
    args = parser.parse_args()
    # Caller already verifies vendor installation and the disposable network
    # namespace, owned listener, and SSH banner; no guest trust changes here.
    print(json.dumps(diagnose(args.adt, args.name), sort_keys=True))


if __name__ == "__main__":
    main()
