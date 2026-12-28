#!/usr/bin/env python3
"""Build a fresh isolated Tencent ovCompose ELF with an installed API 26+ NDK."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

from prepare_ovcompose import HAP_LIBS, check_actron, prepare, run

SINGLE_RUNTIME_LIBRARIES = {"libkn.so", "libentry.so", "libskia.so", "libskikobridge.so", "libc++_shared.so"}


def check_sdk(path):
    if path is None:
        raise ValueError("set OHOS_SDK_HOME to the installed OpenHarmony SDK root (API 26 or newer)")
    root = path.resolve()
    native = root / "native"
    for relative in (
        "sysroot",
        "llvm/include/libcxx-ohos",
        "llvm/lib/aarch64-linux-ohos",
    ):
        if not (native / relative).is_dir():
            raise ValueError(f"OHOS SDK is missing native/{relative}: {root}")
    try:
        table = json.loads((native / "oh-uni-package.json").read_text(encoding="utf-8"))
        api = str(table["apiVersion"])
        if re.fullmatch(r"[0-9]+", api) is None:
            raise ValueError
        level = int(api)
    except (OSError, KeyError, TypeError, ValueError):
        raise ValueError(f"missing or invalid API level in native/oh-uni-package.json: {root}") from None
    if level < 26:
        raise ValueError(f"OHOS SDK API {level} is too old; use API 26 or newer")
    return root, level


def inspect_build(checkout, mode, readelf):
    library = checkout / HAP_LIBS / "libkn.so"
    if not library.is_file():
        raise ValueError("Gradle did not produce and stage a new libkn.so")
    header = run(readelf, "--wide", "--file-header", str(library))
    if not all(re.search(pattern, header) for pattern in (
        r"Class:\s+ELF64", r"Data:.*little endian", r"Type:\s+DYN", r"Machine:\s+AArch64",
    )):
        raise ValueError("staged libkn.so is not an AArch64 little-endian shared library")
    exported = run(readelf, "--wide", "--dyn-syms", str(library))
    if not any(
        len(row) >= 8 and row[3:6] == ["FUNC", "GLOBAL", "DEFAULT"]
        and row[6] != "UND" and row[7] == "MainArkUIViewController"
        for row in (line.split() for line in exported.splitlines())
    ):
        raise ValueError("libkn.so is missing the ArkUI controller export")
    if mode == "counter":
        if any(
            len(row) >= 8 and row[3:6] == ["FUNC", "GLOBAL", "DEFAULT"]
            and row[6] != "UND" and row[7] == "actron_native_smoke_observe"
            for row in (line.split() for line in exported.splitlines())
        ) or (checkout / HAP_LIBS / "libactron_smoke.so").exists():
            raise ValueError("counter mode must not contain Actron")
        dynamic = run(readelf, "--wide", "--dynamic", str(library))
        if "[libactron_smoke.so]" in dynamic:
            raise ValueError("counter mode must not contain Actron")
    if mode == "actron":
        dynamic = run(readelf, "--wide", "--dynamic", str(library))
        if not re.search(r"\(NEEDED\)[^\n]*\[libactron_smoke\.so\]", dynamic):
            raise ValueError("libkn.so does not record the real Actron shared-library dependency")
    if mode == "actron-klib":
        if not any(
            len(row) >= 8 and row[3:6] == ["FUNC", "GLOBAL", "DEFAULT"]
            and row[6] != "UND" and row[7] == "actron_native_smoke_observe"
            for row in (line.split() for line in exported.splitlines())
        ):
            raise ValueError("single-runtime libkn.so lacks the observed Actron export")
        dynamic = run(readelf, "--wide", "--dynamic", str(library))
        if "[libactron_smoke.so]" in dynamic or (checkout / HAP_LIBS / "libactron_smoke.so").exists():
            raise ValueError("single-runtime mode must not include a second Actron shared library")
    return library


def digest(stream):
    sha = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        sha.update(chunk)
    return sha.hexdigest()


def verify_packaged_libraries(package, open_staged, mode):
    """Match the HAP libraries to fresh build outputs without extracting the archive."""
    if mode not in {"counter", "actron", "actron-klib"}:
        raise ValueError("unknown verification mode")
    expected = {"libkn.so"}
    if mode == "actron":
        expected.add("libactron_smoke.so")
    elif mode == "actron-klib":
        expected = SINGLE_RUNTIME_LIBRARIES
    watched = expected | {"libactron_smoke.so"}
    hap_hash = digest(package)
    package.seek(0)
    with zipfile.ZipFile(package) as archive:
        native_hashes = {}
        for entry in archive.infolist():
            name = entry.filename.rsplit("/", 1)[-1]
            if name not in watched:
                if mode == "actron-klib" and entry.filename.startswith("libs/") and not entry.is_dir():
                    raise ValueError(f"unexpected native entry in single-runtime HAP: {entry.filename}")
                continue
            if name not in expected or entry.filename != f"libs/arm64-v8a/{name}":
                raise ValueError(f"unexpected smoke library in HAP: {entry.filename}")
            if name in native_hashes:
                raise ValueError(f"duplicate smoke library in HAP: {entry.filename}")
            with open_staged(name) as original:
                if entry.file_size != original.seek(0, os.SEEK_END):
                    raise ValueError(f"packaged {name} differs from staged library")
                original.seek(0)
                expected_hash = digest(original)
            with archive.open(entry) as actual:
                if digest(actual) != expected_hash:
                    raise ValueError(f"packaged {name} differs from staged library")
            native_hashes[name] = expected_hash
        if native_hashes.keys() != expected:
            raise ValueError(f"missing staged smoke libraries in HAP: {sorted(expected - native_hashes.keys())}")
    return {"mode": mode, "hapSha256": hap_hash, "arm64Libraries": native_hashes}


def check_single_runtime_stage(stage, fresh_library, readelf):
    """Check the exact DevEco native packaging inputs, not an arbitrary HAP extraction."""
    if stage is None or not stage.is_dir():
        raise ValueError("actron-klib verification requires --native-stage from DevEco packaging")
    if {entry.name for entry in stage.iterdir()} != SINGLE_RUNTIME_LIBRARIES:
        raise ValueError("single-runtime native stage must contain the exact five expected libraries")
    for name in sorted(SINGLE_RUNTIME_LIBRARIES):
        path = stage / name
        if not path.is_file() or path.is_symlink():
            raise ValueError(f"invalid staged native library: {name}")
        header = run(readelf, "--wide", "--file-header", str(path))
        if not all(re.search(pattern, header) for pattern in (
            r"Class:\s+ELF64", r"Data:.*little endian", r"Type:\s+DYN", r"Machine:\s+AArch64",
        )):
            raise ValueError(f"staged {name} is not an AArch64 little-endian shared library")
    with fresh_library.open("rb") as fresh, (stage / "libkn.so").open("rb") as staged:
        if digest(fresh) != digest(staged):
            raise ValueError("DevEco stage libkn.so differs from freshly built Compose+Actron library")
    return stage


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("OHOS_SDK_HOME") or None)
    parser.add_argument("--check-sdk", action="store_true", help="check the SDK layout without preparing a build")
    parser.add_argument("--vendor", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--mode", choices=("counter", "actron", "actron-klib"), default="counter")
    parser.add_argument("--actron-library", type=Path)
    parser.add_argument("--actron-klib", type=Path)
    parser.add_argument("--observed-source", type=Path)
    parser.add_argument("--gradle", type=Path, help="override the vendor wrapper with a verified Gradle 8.9 executable")
    parser.add_argument("--readelf", default="readelf")
    parser.add_argument("--verify-hap", type=Path, help="check the HAP against the staged --output checkout")
    parser.add_argument("--native-stage", type=Path, help="DevEco packaging ARM64 native directory (actron-klib only)")
    args = parser.parse_args()
    try:
        if args.verify_hap:
            if args.output is None:
                raise ValueError("--verify-hap requires --output from the completed ovCompose build")
            library = inspect_build(args.output.resolve(), args.mode, args.readelf)
            if args.mode == "actron":
                check_actron(library.with_name("libactron_smoke.so"), args.readelf)
            if args.mode == "actron-klib":
                stage = check_single_runtime_stage(args.native_stage, library, args.readelf)
            elif args.native_stage is not None:
                raise ValueError("--native-stage is only used for actron-klib package verification")
            else:
                stage = library.parent
            with args.verify_hap.open("rb") as package:
                report = verify_packaged_libraries(package, lambda name: (stage / name).open("rb"), args.mode)
            print(json.dumps(report, sort_keys=True))
            return 0
        if args.native_stage is not None:
            raise ValueError("--native-stage requires --verify-hap")
        sdk, level = check_sdk(args.sdk)
        print(f"OHOS SDK API {level}: required local directory layout found", flush=True)
        if args.check_sdk:
            return 0
        if args.vendor is None or args.output is None:
            raise ValueError("--vendor and --output are required for a build")
        vendor = args.vendor.resolve()
        output = args.output.absolute()
        prepare(vendor, output, args.mode, args.actron_library, args.readelf, ohos_only=True,
                klib=args.actron_klib, smoke_source=args.observed_source)
        gradle = args.gradle.resolve() if args.gradle else output / "gradlew"
        subprocess.run(
            [str(gradle), ":composeApp:publishDebugBinariesToHarmonyApp", "--no-daemon", "--console=plain"],
            cwd=output, env={**os.environ, "OHOS_SDK_HOME": str(sdk)}, check=True,
        )
        artifact = inspect_build(output, args.mode, args.readelf)
        print(f"Verified newly staged ARM64 ELF: {artifact}. HAP and target execution were not checked.")
        return 0
    except (OSError, ValueError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        print(f"HarmonyOS Compose build failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
