"""Bounded, unauthenticated loopback probes; never write a banner or identity secret."""
import argparse
import ipaddress
import os
import re
import socket
import time
from pathlib import Path


SSH_BANNER = re.compile(rb"SSH-2\.0-[!-~]+(?: [ -~]*)?\r?\n\Z")


def probe_ssh(address, port, seconds=2.0):
    if not ipaddress.ip_address(address).is_loopback:
        raise ValueError("only numeric loopback addresses permitted")
    deadline = time.monotonic() + seconds
    try:
        with socket.create_connection((address, port), timeout=seconds) as client:
            data = bytearray()
            received = 0
            while received < 1024:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return "tcp-no-ssh"
                client.settimeout(remaining)
                part = client.recv(min(256, 1024 - received))
                if not part:
                    return "tcp-no-ssh"
                received += len(part)
                data.extend(part)
                while b"\n" in data:
                    line, _, rest = data.partition(b"\n")
                    data[:] = rest
                    if len(line) <= 254 and SSH_BANNER.fullmatch(line + b"\n"):
                        return "ssh-banner"
                if len(data) > 254:
                    return "tcp-no-ssh"
            return "tcp-no-ssh"
    except ConnectionRefusedError:
        return "refused"
    except TimeoutError:
        return "tcp-no-ssh" if 'client' in locals() else "unreachable"
    except OSError:
        return "tcp-no-ssh" if 'client' in locals() else "unreachable"


# Deliberately finite os-release grammar. Never execute the guest's output.
RELEVANT_KEYS = {b"NAME", b"PRETTY_NAME", b"ID", b"VERSION", b"VERSION_ID"}
VERSION_FAMILY = rb"(5\.2\.1(?:\.[0-9]+)*)"
VERSION_VALUE = re.compile(VERSION_FAMILY + rb"(?: \([A-Za-z0-9._ -]{1,80}\))?\Z")
NAME_VALUE = re.compile(rb"Aurora(?:[ -]?OS)?(?: " + VERSION_FAMILY +
                        rb"(?: \([A-Za-z0-9._ -]{1,80}\))?)?\Z", re.I)


def valid_os_release(raw):
    if len(raw) > 16384 or b"\x00" in raw or b"\r" in raw:
        return False
    fields = {}
    for line in raw.split(b"\n"):
        if not line or line.startswith(b"#"):
            continue
        assignment = re.fullmatch(rb"([A-Z][A-Z0-9_]*)=(.*)", line)
        if assignment is None:
            return False
        key, value = assignment.groups()
        if key not in RELEVANT_KEYS:
            continue
        # Any duplicate relevant key is ambiguous, including same-value copies.
        if key in fields or not value or len(value) > 256:
            return False
        if value[:1] in (b'"', b"'"):
            quote = value[:1]
            if len(value) < 2 or value[-1:] != quote or quote in value[1:-1]:
                return False
            value = value[1:-1]
        elif b" " in value or b"\t" in value:
            return False
        if not value or any(byte < 32 or byte > 126 for byte in value):
            return False
        fields[key] = value
    identities = 0
    versions = []
    for key, value in fields.items():
        if key == b"ID":
            if value.lower() not in (b"aurora", b"auroraos", b"aurora-os"):
                return False
            identities += 1
        elif key in (b"NAME", b"PRETTY_NAME"):
            match = NAME_VALUE.fullmatch(value)
            if not match:
                return False
            identities += 1
            if match.group(1):
                versions.append(match.group(1).split(b"."))
        else:
            match = VERSION_VALUE.fullmatch(value)
            if not match:
                return False
            versions.append(match.group(1).split(b"."))
    if not identities or not versions:
        return False
    # VERSION_ID may omit build components supplied by VERSION/PRETTY_NAME,
    # but two incompatible explicit components cannot establish guest identity.
    longest = max(versions, key=len)
    return all(longest[:len(version)] == version for version in versions)


def display_classification(raw):
    """Fixed vocabulary, even if OCR includes credential values on other lines."""
    if len(raw) > 8192:
        return "ocr-unavailable"
    if re.search(rb"\b(?:password|passphrase|login|sign[ -]?in)\b", raw, re.I):
        return "login-or-password-prompt"
    if re.search(rb"\b(?:kernel panic|boot failed|fatal error|no bootable device)\b", raw, re.I):
        return "boot-error"
    if re.search(rb"\baurora(?:[ -]?os)?\b", raw, re.I):
        return "aurora-brand"
    return "no-recognized-text"


def display_dimensions(raw):
    match = re.fullmatch(rb"([1-9][0-9]{0,3})x([1-9][0-9]{0,3})\n?", raw)
    if not match or any(int(part) > 8192 for part in match.groups()):
        return "unavailable"
    return "x".join(str(int(part)) for part in match.groups())


def bounded_read(path, limit):
    with open(path, "rb") as stream:
        return stream.read(limit + 1)


def classify(owned_listener, probes, arch, os_release, sentinel, sentinel_rc, tty=False, arch_rc=0, os_rc=0):
    if not owned_listener:
        return "no-owned-forwarder"
    if "ssh-banner" not in probes:
        return "forwarder-without-ssh" if "tcp-no-ssh" in probes else "forwarder-unreachable"
    if not arch and not os_release and not sentinel:
        return "ssh-ready-adt-empty"
    if tty:
        arch, os_release, sentinel = (value.replace(b"\r\n", b"\n") for value in (arch, os_release, sentinel))
    valid_os = valid_os_release(os_release)
    if arch_rc != 0 or os_rc != 0 or arch not in (b"x86_64", b"x86_64\n") or not valid_os:
        return "guest-identity-rejected"
    if sentinel not in (b"ACTRON_BOOT_DIAGNOSTIC", b"ACTRON_BOOT_DIAGNOSTIC\n") or sentinel_rc != 23:
        return "guest-command-semantics-rejected"
    return "guest-boot-verified"


def owned_listener(ss, work, qemu):
    """Only a listener belonging to this exact disposable QEMU binary counts."""
    work, qemu = Path(work).resolve(), Path(qemu).resolve()
    if not qemu.is_relative_to(work):
        return False
    for line in ss.splitlines():
        if not re.search(r"(?:127\.0\.0\.1|0\.0\.0\.0|\[::1\]|\[::\]|\*):2223(?:\s|$)", line):
            continue
        for pid in re.findall(r"\bpid=(\d+)\b", line):
            proc = Path("/proc") / pid
            try:
                if (proc / "exe").resolve(strict=True) == qemu and proc.stat().st_uid == os.getuid():
                    return True
            except OSError:
                continue
    return False


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    probe = sub.add_parser("probe")
    probe.add_argument("address", choices=("127.0.0.1", "::1"))
    owned = sub.add_parser("owned")
    owned.add_argument("ss"); owned.add_argument("work"); owned.add_argument("qemu")
    display = sub.add_parser("display")
    display.add_argument("dimensions"); display.add_argument("ocr")
    result = sub.add_parser("classify")
    result.add_argument("owned", choices=("yes", "no"))
    result.add_argument("ipv4"); result.add_argument("ipv6")
    result.add_argument("arch"); result.add_argument("os_release"); result.add_argument("sentinel")
    result.add_argument("sentinel_rc", type=int); result.add_argument("arch_rc", type=int); result.add_argument("os_rc", type=int)
    result.add_argument("--tty", action="store_true")
    args = parser.parse_args()
    if args.command == "probe":
        print(probe_ssh(args.address, 2223))
    elif args.command == "owned":
        print("yes" if owned_listener(Path(args.ss).read_text(), args.work, args.qemu) else "no")
    elif args.command == "display":
        dimensions = display_dimensions(bounded_read(args.dimensions, 1024))
        classification = display_classification(bounded_read(args.ocr, 8192))
        print(f"dimensions={dimensions}\nclassification={classification}")
    else:
        def read(path):
            with open(path, "rb") as stream:
                data = stream.read(16385)
                if len(data) > 16384:
                    raise ValueError("oversized raw identity")
                return data
        print(classify(args.owned == "yes", [args.ipv4, args.ipv6], read(args.arch),
                       read(args.os_release), read(args.sentinel), args.sentinel_rc, args.tty, args.arch_rc, args.os_rc))


if __name__ == "__main__":
    main()
