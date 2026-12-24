"""Verify the existing Linux x86_64 smoke on an actual selected Linux distribution guest.

Provision a disposable guest normally with a non-root account and an SSH key
first; this verifier neither knows nor alters any guest passwords.
"""

import argparse
import hashlib
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", choices=("openeuler-sp4", "alt-p11"), default="openeuler-sp4")
    parser.add_argument("--key", type=Path, required=True)
    parser.add_argument("--known-hosts", type=Path, required=True)
    parser.add_argument("--port", type=int, default=2222)
    parser.add_argument("--user", default="actron")
    parser.add_argument("--native-output", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z_][a-z0-9_-]*", args.user) or args.user == "root":
        parser.error("use an existing non-root guest account")
    if not 1 <= args.port <= 65535:
        parser.error("invalid loopback forwarded port")
    target = f"{args.user}@127.0.0.1"
    common = [
        "-F", "/dev/null", "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
        "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=5",
        "-o", f"UserKnownHostsFile={args.known_hosts.resolve()}", "-i", str(args.key.resolve()),
    ]

    def ssh(*command, timeout=30):
        result = subprocess.run(
            ["ssh", *common, "-p", str(args.port), target, *command],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=timeout, check=True,
        )
        return result.stdout

    release = ssh("cat", "/etc/os-release")
    details = dict(line.split("=", 1) for line in release.splitlines() if "=" in line)
    if args.distribution == "openeuler-sp4":
        assert details["ID"].strip('"') == "openEuler"
        assert details["VERSION_ID"].strip('"') == "24.03"
        assert "LTS-SP4" in details["VERSION"].strip('"')
        label = "openEuler 24.03 LTS SP4"
    else:
        assert details["ID"].strip('"') == "altlinux"
        assert details["VERSION_ID"].strip('"') == "11"
        assert details["ALT_BRANCH_ID"].strip('"') == "p11"
        label = "ALT p11"
        print(ssh("cat", "/etc/altlinux-release").strip())
    assert ssh("uname", "-m").strip() == "x86_64"
    print(release.strip())
    print("Kernel:", ssh("uname", "-r").strip())
    remote = ssh("mktemp", "-d", "/tmp/actron-native-smoke.XXXXXXXX").strip()
    if not re.fullmatch(r"/tmp/actron-native-smoke\.[A-Za-z0-9]{8}", remote):
        raise RuntimeError("unexpected guest scratch directory")
    try:
        for name in ("native-host", "libactron_smoke.so"):
            local = args.native_output.resolve() / name
            assert local.is_file()
            subprocess.run(
                ["scp", *common, "-P", str(args.port), str(local), f"{target}:{remote}/{name}"],
                timeout=60, check=True,
            )
            expected = hashlib.sha256(local.read_bytes()).hexdigest()
            actual = ssh("sha256sum", remote + "/" + name).split()[0]
            assert actual == expected, f"digest mismatch for {name}"
            print(name, actual)
        ssh("chmod", "u+x", remote + "/native-host")
        observed = ssh(remote + "/native-host", timeout=60)
        print(observed, end="")
        assert "Actron native host: observed Idle, Loading and Done in two separate runs" in observed
        assert "Actron native host: state, event, cancellation and close OK" in observed
        print(f"Verified {label} native smoke in the actual guest.")
    finally:
        # Only the directory allocated by our own mktemp, not user data.
        ssh("rm", "-rf", "--", remote)


if __name__ == "__main__":
    main()
