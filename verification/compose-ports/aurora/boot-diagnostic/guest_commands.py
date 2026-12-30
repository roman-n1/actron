"""Finite witness for registered ADT commands; no remote output exported."""
import argparse
import hashlib
import json
import re
import secrets
import signal
from pathlib import Path

from boot_probe import valid_os_release
from stdin_probe import exact_arch, invoke
from package_probe import deployment_fact, package_baseline, package_ready

ID = "io.github.romann1.ActronComposeSmoke"
MARKER = b"ACTRON_BOOT_DIAGNOSTIC"
BRIDGE = f"/usr/share/{ID}/lib/libactron_aurora_bridge.so"
OS_RELEASE = "/etc/os-release"
OS_MARKERS = ("VERSION_ID", "PRETTY_NAME", "VERSION", "NAME", "ID")


def completed(result, status):
    return result.state == "completed" and result.exit_code == status


def marker(result):
    return result.stdout in (MARKER, MARKER + b"\n")


def exact_text(result, expected, statuses=(0,)):
    return (result.state == "completed" and result.exit_code in statuses
            and result.stderr == b"" and result.stdout in (expected, expected + b"\n"))


def output_oracle(exec_remote, os_release, os_ok):
    # ADT may normalize remote nonzero statuses. Require a second operation
    # to read the same content and two exact, independent count observations.
    # No shell interpolation, guest writes, or exported source text/nonce.
    report = {"output_oracle": False, "oracle_digest": False,
              "oracle_positive": False, "oracle_negative": False}
    if not os_ok or os_release.stderr:
        return report
    raw = os_release.stdout
    lines = raw.split(b"\n")
    candidates = [(part, sum(part.encode("ascii") in line for line in lines))
                  for part in OS_MARKERS]
    candidates = [(part, count) for part, count in candidates if count > 0]
    if not candidates:
        return report
    present, count = secrets.choice(candidates)
    absent = "ACTRON_ABSENT_" + secrets.token_hex(16)
    if absent.encode("ascii") in raw:
        return report
    expected_digest = (hashlib.sha256(raw).hexdigest() + "  " + OS_RELEASE).encode("ascii")
    digest = exec_remote(["sha256sum", OS_RELEASE])
    positive = exec_remote(["grep", "-F", "-c", "-e", present, OS_RELEASE])
    negative = exec_remote(["grep", "-F", "-c", "-e", absent, OS_RELEASE])
    digest_ok = exact_text(digest, expected_digest)
    positive_ok = exact_text(positive, str(count).encode("ascii"))
    # Exit 1 is grep's no-match status; ADT may return zero for it. In either
    # case a nonempty, exact zero-count observation is mandatory.
    negative_ok = exact_text(negative, b"0", (0, 1))
    return {"output_oracle": digest_ok and positive_ok and negative_ok,
            "oracle_digest": digest_ok, "oracle_positive": positive_ok,
            "oracle_negative": negative_ok,
            "oracle_digest_state": digest.state, "oracle_digest_exit": digest.exit_code,
            "oracle_positive_state": positive.state, "oracle_positive_exit": positive.exit_code,
            "oracle_negative_state": negative.state, "oracle_negative_exit": negative.exit_code}


def identity(exec_remote):
    arch = exec_remote(["uname", "-m"])
    os_release = exec_remote(["cat", OS_RELEASE])
    legacy = exec_remote(["sh", "-c", 'printf "ACTRON_BOOT_DIAGNOSTIC\\n"; exit 23'])
    positive = exec_remote(["echo", MARKER.decode("ascii")])
    negative = exec_remote(["false"])
    arch_ok = exact_arch(arch) and arch.stderr == b""
    os_ok = completed(os_release, 0) and os_release.stderr == b"" and valid_os_release(os_release.stdout)
    legacy_ok = completed(legacy, 23) and legacy.stderr == b"" and marker(legacy)
    positive_ok = completed(positive, 0) and positive.stderr == b"" and marker(positive)
    negative_ok = completed(negative, 1) and negative.stderr == b"" and negative.stdout == b""
    oracle = output_oracle(exec_remote, os_release, os_ok)
    # The output oracle is required even if either old status control works.
    # When neither works, retain the failed facts and require direct marker
    # plus the independent read-only oracle. This proves content, not status.
    valid = arch_ok and os_ok and oracle["output_oracle"] and (legacy_ok or positive_ok)
    mode = ("verified-legacy" if legacy_ok else
            "verified-direct-controls" if positive_ok and negative_ok else
            "verified-output-oracle")
    return valid, {
        "identity": mode if valid else "rejected",
        "arch": arch_ok, "os": os_ok, "legacy": legacy_ok,
        "legacy_marker": marker(legacy), "legacy_exit": legacy.exit_code,
        "direct_positive": positive_ok, "direct_positive_marker": marker(positive),
        "direct_positive_exit": positive.exit_code,
        "direct_negative": negative_ok, "direct_negative_empty": negative.stdout == b"",
        "direct_negative_exit": negative.exit_code,
        **oracle,
    }


def finite_result(result, ok, postcondition):
    key = "verified" if postcondition else "adt_completed"
    return {key: ok, "state": result.state, "exit": result.exit_code}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("adt", type=Path)
    parser.add_argument("name")
    parser.add_argument("operation", choices=("identity", "preflight", "deploy", "rpm", "bridge", "start", "stop"))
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
        report = deployment_fact(result)
        ok = report["eligible_for_query"]
    elif args.operation in ("preflight", "rpm"):
        if not args.value or not re.fullmatch(re.escape(ID) + r"-[A-Za-z0-9._+-]+\.x86_64\.rpm", args.value):
            parser.error("invalid expected package")
        if args.operation == "preflight":
            ok, report = package_baseline(remote, ID, args.value)
        else:
            ok, report = package_ready(remote, ID, args.value, BRIDGE)
    elif args.operation == "bridge":
        if not args.value or not re.fullmatch(r"[a-f0-9]{64}", args.value):
            parser.error("invalid expected hash")
        result = remote(["sha256sum", BRIDGE])
        expected = (args.value + "  " + BRIDGE).encode("ascii")
        ok = exact_text(result, expected)
        report = finite_result(result, ok, postcondition=True)
    else:
        # The foreground ADT command may outlive application startup; the
        # parent observes actual UI independently and owns this child.
        result = invoke(base + ["app", "-d", args.name, args.operation, ID], True,
                        seconds=240 if args.operation == "start" else 20, cap=65536)
        ok = completed(result, 0)
        report = finite_result(result, ok, postcondition=False)
    print(json.dumps({"operation": args.operation, **report}, sort_keys=True), flush=True)
    return 0 if ok else 1


def terminated(_signum, _frame):
    raise SystemExit(143)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, terminated)
    raise SystemExit(main())
