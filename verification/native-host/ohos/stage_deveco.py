#!/usr/bin/env python3
"""Check OHOS native smoke libraries and C++ runtime and prepare an isolated DevEco overlay."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

CORE = "libactron_smoke.so"
BRIDGE = "libactron_smoke_napi.so"
CXX_RUNTIME = "libc++_shared.so"
LIBRARIES = (CORE, BRIDGE, CXX_RUNTIME)
FIXTURE = Path(__file__).resolve().parent


def readelf(tool, option, path):
    return subprocess.run(
        [tool, "--wide", option, str(path)],
        check=True,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env={**os.environ, "LC_ALL": "C"},
    ).stdout


def check_elf(tool, path):
    if not path.is_file():
        raise ValueError(f"missing library: {path}")
    header = readelf(tool, "--file-header", path)
    required = {
        "Class": r"ELF64",
        "Data": r"2.s complement, little endian",
        "Type": r"DYN(?:\s+.*)?",
        "Machine": r"AArch64(?: \(.*\))?",
    }
    for field, pattern in required.items():
        value = re.search(rf"^\s*{field}:\s*(.*?)\s*$", header, re.MULTILINE)
        if value is None or re.fullmatch(pattern, value[1]) is None:
            raise ValueError(f"{path.name}: expected an AArch64 little-endian shared library ({field})")

    dynamic = readelf(tool, "--dynamic", path)
    needed = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", dynamic))
    sonames = re.findall(r"\(SONAME\).*?\[([^\]]+)\]", dynamic)
    if sonames and sonames != [path.name]:
        raise ValueError(f"{path.name}: unexpected SONAME")
    if re.search(r"\((?:RPATH|RUNPATH)\)", dynamic):
        raise ValueError(f"{path.name}: package must not require a build-host search path")
    symbols = readelf(tool, "--dyn-syms", path)
    return needed, symbols


def matching_symbol(symbols, name, defined):
    for line in symbols.splitlines():
        fields = line.split()
        if (
            len(fields) >= 8
            and fields[0].endswith(":")
            and fields[3] == "FUNC"
            and fields[4] == "GLOBAL"
            and fields[5] == "DEFAULT"
            and (fields[6] != "UND") == defined
            and fields[7] == name
        ):
            return True
    return False


def stage(tool, native_dir, cxx_runtime, output):
    output = output.absolute()
    if output.exists() or output.is_symlink():
        raise ValueError(f"overlay output already exists: {output}")
    if not output.parent.is_dir():
        raise ValueError(f"overlay output parent does not exist: {output.parent}")

    # Inspect the copied bytes that will be staged, not the original paths.
    # Until every check passes, only disposable files exist under the temp path.
    with tempfile.TemporaryDirectory(prefix=".actron-deveco-", dir=output.parent) as temp:
        overlay = Path(temp) / "overlay"
        libs = overlay / "entry" / "libs" / "arm64-v8a"
        libs.mkdir(parents=True)
        for name in LIBRARIES:
            source = cxx_runtime if name == CXX_RUNTIME else native_dir / name
            if not source.is_file():
                raise ValueError(f"missing library: {source}")
            shutil.copyfile(source, libs / name)

        core_needed, core_symbols = check_elf(tool, libs / CORE)
        bridge_needed, bridge_symbols = check_elf(tool, libs / BRIDGE)
        check_elf(tool, libs / CXX_RUNTIME)
        if not {"libffrt.z.so", "libhilog_ndk.z.so", CXX_RUNTIME}.issubset(core_needed):
            raise ValueError(f"{CORE}: missing dependencies from the pinned OHOS build")
        if not {CORE, "libace_napi.z.so"}.issubset(bridge_needed):
            raise ValueError(f"{BRIDGE}: missing Actron or OHOS N-API dependency")
        if not matching_symbol(core_symbols, "actron_native_smoke", defined=True):
            raise ValueError(f"{CORE}: missing exported actron_native_smoke")
        if not matching_symbol(bridge_symbols, "actron_native_smoke", defined=False):
            raise ValueError(f"{BRIDGE}: missing imported actron_native_smoke")

        source = overlay / "entry" / "src" / "main"
        types = source / "cpp" / "types" / "libactron_smoke_napi"
        types.mkdir(parents=True)
        shutil.copyfile(FIXTURE / "index.d.ts", types / "index.d.ts")
        (types / "oh-package.json5").write_text(
            json.dumps({"name": BRIDGE, "version": "0.0.0", "types": "./index.d.ts"}, indent=2) + "\n",
            encoding="utf-8",
        )
        pages = source / "ets" / "pages"
        pages.mkdir(parents=True)
        shutil.copyfile(FIXTURE / "SmokePage.ets", pages / "SmokePage.ets")
        if output.exists() or output.is_symlink():
            raise ValueError(f"overlay output already exists: {output}")
        overlay.rename(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--readelf", default="readelf", help="GNU readelf executable")
    parser.add_argument("--native-dir", required=True, type=Path)
    parser.add_argument("--cxx-runtime", required=True, type=Path, help="ARM64 libc++_shared.so from the matching OHOS compiler")
    parser.add_argument("--output", required=True, type=Path, help="new directory, outside the DevEco checkout")
    args = parser.parse_args()
    try:
        stage(args.readelf, args.native_dir, args.cxx_runtime, args.output)
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f"Could not stage HarmonyOS smoke overlay: {error}", file=sys.stderr)
        return 1
    print(f"HarmonyOS smoke overlay staged at {args.output}; no HAP built or tested.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
