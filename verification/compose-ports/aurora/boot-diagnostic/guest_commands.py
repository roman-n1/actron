"""Finite witness for registered ADT commands; no remote output exported."""
import argparse
import json
import re
import signal
from pathlib import Path

from boot_probe import valid_os_release
from stdin_probe import exact_arch, invoke

ID = "io.github.romann1.ActronComposeSmoke"
MARKER = b"ACTRON_BOOT_DIAGNOSTIC"
BRIDGE = f"/usr/share/{ID}/lib/libactron_aurora_bridge.so"


def completed(result, status):
    return result.state == "completed" and result.exit_code == status


def marker(result):
    return result.stdout in (MARKER, MARKER + b"\n")


def identity(exec_remote):
    arch = exec_remote(["uname", "-m"])
    os_release = exec_remote(["cat", "/etc/os-release"])
    legacy = exec_remote(["sh", "-c", 'printf "ACTRON_BOOT_DIAGNOSTIC\\n"; exit 23'])
    positive = exec_remote(["echo", MARKER.decode("ascii")])
    negative = exec_remote(["false"])
    arch_ok = exact_arch(arch)
    os_ok = completed(os_release, 0) and valid_os_release(os_release.stdout)
    legacy_ok = completed(legacy, 23) and marker(legacy)
    positive_ok = completed(positive, 0) and marker(positive)
    negative_ok = completed(negative, 1) and negative.stdout == b""
    valid = arch_ok and os_ok and (legacy_ok or (positive_ok and negative_ok))
    mode = "verified-legacy" if legacy_ok else "verified-direct-controls"
    return valid, {
        "identity": mode if valid else "rejected",
        "arch": arch_ok, "os": os_ok, "legacy": legacy_ok,
        "legacy_marker": marker(legacy), "legacy_exit": legacy.exit_code,
        "direct_positive": positive_ok, "direct_positive_marker": marker(positive),
        "direct_positive_exit": positive.exit_code,
        "direct_negative": negative_ok, "direct_negative_empty": negative.stdout == b"",
        "direct_negative_exit": negative.exit_code,
    }


def finite_result(result, ok):
    return {"verified": ok, "state": result.state, "exit": result.exit_code}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("adt", type=Path)
    parser.add_argument("name")
    parser.add_argument("operation", choices=("identity", "deploy", "rpm", "bridge", "start", "stop"))
    parser.add_argument("value", nargs="?")
    args = parser.parse_args()
    base = [str(args.adt), "device"]
    def remote(command, seconds=30):
        return invoke(base + ["exec", "-d", args.name, "--"] + command, True, seconds=seconds)
    if args.operation == "identity":
        ok, report = identity(remote)
    elif args.operation == "deploy":
        rpm = Path(args.value)
        if not rpm.is_absolute() or not rpm.is_file() or not rpm.name.startswith(ID + "-") or not rpm.name.endswith(".x86_64.rpm"):
            parser.error("invalid witness RPM")
        result = invoke(base + ["deploy", "-d", args.name, "--silent", "--", str(rpm)], True, seconds=120, cap=65536)
        ok = completed(result, 0)
        report = finite_result(result, ok)
    elif args.operation == "rpm":
        if not args.value or not re.fullmatch(re.escape(ID) + r"-[A-Za-z0-9._+-]+\.x86_64\.rpm", args.value):
            parser.error("invalid expected package")
        result = remote(["rpm", "-q", "--qf", "%{NAME}-%{VERSION}-%{RELEASE}.%{ARCH}.rpm", ID])
        expected = args.value.encode("ascii")
        ok = completed(result, 0) and result.stdout in (expected, expected + b"\n")
        report = finite_result(result, ok)
    elif args.operation == "bridge":
        if not args.value or not re.fullmatch(r"[a-f0-9]{64}", args.value):
            parser.error("invalid expected hash")
        result = remote(["sha256sum", BRIDGE])
        expected = (args.value + "  " + BRIDGE).encode("ascii")
        ok = completed(result, 0) and result.stdout in (expected, expected + b"\n")
        report = finite_result(result, ok)
    else:
        # The foreground ADT command may outlive application startup; the
        # parent observes actual UI independently and owns this child.
        result = invoke(base + ["app", "-d", args.name, args.operation, ID], True,
                        seconds=240 if args.operation == "start" else 20, cap=65536)
        ok = completed(result, 0)
        report = finite_result(result, ok)
    print(json.dumps({"operation": args.operation, **report}, sort_keys=True), flush=True)
    return 0 if ok else 1


def terminated(_signum, _frame):
    raise SystemExit(143)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, terminated)
    raise SystemExit(main())
