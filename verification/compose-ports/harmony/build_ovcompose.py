#!/usr/bin/env python3
"""Build a fresh isolated Tencent ovCompose ELF with an installed API 26+ NDK."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from prepare_ovcompose import HAP_LIBS, prepare, run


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
    args = parser.parse_args()
    try:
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
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"HarmonyOS Compose build failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
