#!/usr/bin/env python3
"""Build a pinned, opt-in ovCompose text-shaping compatibility witness."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile

from build_ovcompose import check_sdk, inspect_build
from prepare_ovcompose import FIXTURE, MODULE, CONTROLLER, HAP_LIBS, only_replace, prepare, run

SKIA_SHA256 = "ef4572b1c133a396ff03b8e1028ac416c06e7776bdf840eaf61c8c89a683f9f0"
HAR_SHA256 = "0f79a91ddbe1873f72a72de33d7ed72cb78da84a82d02dab1492f0755975e816"
BRIDGE_SHA256 = "7c2916d09fe4e64b5b91847c43d77b0f4f83a0cf6a5e58ba3bdb4bb04b24338e"
SKIKO_KLIB_SHA256 = "8d0a9eac643536f5d71491d16839429e36222af56a3c61e6d5a14b0510496ba4"
ARCHIVE_PREFIX = "package/libs/arm64-v8a/"
MAX_LIBRARY_BYTES = 16 * 1024 * 1024
HANDLER_SUFFIXES = ("GetFinalizer", "Make", "MakeBlob")
EXPECTED_EXPORTS = {"uloc_getDefault_skiko", "uloc_toLanguageTag_skiko", "actron_skiko_locale_probe"} | {
    "org_jetbrains_skia_TextBlobBuilderRunHandler__1n" + suffix for suffix in HANDLER_SUFFIXES
}
SKIA_EXPORTS = {"uloc_getDefault", "uloc_toLanguageTag", "u_getVersion"}
BRIDGE_EXPORTS = {
    "org_jetbrains_skia_shaper_TextBlobBuilderRunHandler__1n" + suffix for suffix in HANDLER_SUFFIXES
}


def verify_digest(data, expected, label):
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"unverified {label} fingerprint")


def read_archive_library(path, name, expected):
    with tarfile.open(path, "r:gz") as archive:
        members = [member for member in archive.getmembers() if member.name == name]
        if len(members) != 1 or not members[0].isfile() or not 0 < members[0].size <= MAX_LIBRARY_BYTES:
            raise ValueError(f"expected one regular bounded archive member: {name}")
        with archive.extractfile(members[0]) as source:
            data = source.read(MAX_LIBRARY_BYTES + 1)
    verify_digest(data, expected, name)
    return data


def defined_functions(symbols):
    return {
        row[7] for row in (line.split() for line in symbols.splitlines())
        if len(row) >= 8 and row[3:6] == ["FUNC", "GLOBAL", "DEFAULT"] and row[6] != "UND"
    }


def undefined_global_functions(symbols):
    return {
        row[7] for row in (line.split() for line in symbols.splitlines())
        if len(row) >= 8 and row[3:7] == ["FUNC", "GLOBAL", "DEFAULT", "UND"]
    }


def verify_linkage(symbols, dynamic):
    missing = EXPECTED_EXPORTS - defined_functions(symbols)
    if missing:
        raise ValueError(f"missing compatibility export: {sorted(missing)}")
    missing = (SKIA_EXPORTS | BRIDGE_EXPORTS) - undefined_global_functions(symbols)
    if missing:
        raise ValueError(f"missing real supplier import: {sorted(missing)}")
    dependencies = set(re.findall(r"\(NEEDED\)[^\n]*\[([^]]+)\]", dynamic))
    missing = {"libskia.so", "libskikobridge.so"} - dependencies
    if missing:
        raise ValueError(f"missing direct supplier: {sorted(missing)}")


def inspect_supplier(readelf, path, required):
    header = run(readelf, "--wide", "--file-header", str(path))
    if not all(re.search(pattern, header) for pattern in (
        r"Class:\s+ELF64", r"Data:.*little endian", r"Type:\s+DYN", r"Machine:\s+AArch64",
    )):
        raise ValueError(f"invalid ARM64 supplier: {path.name}")
    missing = required - defined_functions(run(readelf, "--wide", "--dyn-syms", str(path)))
    if missing:
        raise ValueError(f"missing vendor export in {path.name}: {sorted(missing)}")


def configure_project(checkout, sdk, readelf):
    module = checkout / MODULE
    skia = module / "libs/libskia.so"
    archive = checkout / "harmonyApp/entry/libs/skikobridge.har"
    verify_digest(skia.read_bytes(), SKIA_SHA256, "Skia")
    verify_digest(archive.read_bytes(), HAR_SHA256, "Skiko HAR")
    read_archive_library(archive, ARCHIVE_PREFIX + "libskia.so", SKIA_SHA256)
    bridge = module / "libs/libskikobridge.so"
    if bridge.exists() or bridge.is_symlink():
        raise ValueError("unexpected pre-existing Skiko bridge")
    bridge.write_bytes(read_archive_library(archive, ARCHIVE_PREFIX + bridge.name, BRIDGE_SHA256))
    inspect_supplier(readelf, skia, SKIA_EXPORTS)
    inspect_supplier(readelf, bridge, BRIDGE_EXPORTS)

    source = module / "skiko-compat.c"
    shutil.copyfile(FIXTURE / "skiko-compat.c", source)
    cinterop = module / "src/ohosArm64Main/cinterop"
    shutil.copyfile(FIXTURE / "skiko-probe.h", module / "skiko-probe.h")
    shutil.copyfile(FIXTURE / "skiko-probe.h", cinterop / "include/skiko-probe.h")
    shutil.copyfile(FIXTURE / "skiko-probe.def", cinterop / "skiko-probe.def")
    compiler = sdk / "native/llvm/bin/aarch64-unknown-linux-ohos-clang"
    obj = module / "skiko-compat.o"
    subprocess.run([str(compiler), "-std=c17", "-Wall", "-Wextra", "-Werror", "-fPIC",
                    "-c", str(source), "-o", str(obj)], check=True)
    file = module / "build.gradle.kts"
    value = only_replace(
        file.read_text(), '            baseName = "kn"',
        '            baseName = "kn"\n'
        '            linkerOpts(project.file("skiko-compat.o").absolutePath, '
        '"-L" + project.file("libs").absolutePath, "-lskia", "-lskikobridge")',
    )
    value = only_replace(value, "plugins {", "import java.security.MessageDigest\n\nplugins {")
    value = only_replace(
        value, "        val main by compilations.getting\n",
        "        val main by compilations.getting\n\n"
        "        val skikoProbe by main.cinterops.creating {\n"
        '            defFile(file("src/ohosArm64Main/cinterop/skiko-probe.def"))\n'
        '            includeDirs(file("src/ohosArm64Main/cinterop/include"))\n'
        "        }\n",
    )
    # Verify the actual resolved KLIB before compiling, not an arbitrary supplied file.
    value += r'''

val verifySkikoCompatibility by tasks.registering {
    doLast {
        val candidates = configurations.getByName("ohosArm64CompileKlibraries").files
            .filter { it.name == "skiko.klib" }
        check(candidates.size == 1) { "Expected exactly one resolved OHOS Skiko KLIB" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(candidates.single().readBytes()).joinToString("") { "%02x".format(it) }
        check(digest == "''' + SKIKO_KLIB_SHA256 + r'''") { "Unverified resolved Skiko KLIB" }
        println("Verified exact Skiko KLIB " + digest)
    }
}
tasks.matching {
    it.name == "compileKotlinOhosArm64" || it.name == "linkDebugSharedOhosArm64"
}.configureEach {
    dependsOn(verifySkikoCompatibility)
}
'''
    file.write_text(value)
    screen = checkout / CONTROLLER.with_name("ActronScreen.kt")
    shutil.copyfile(FIXTURE / "SkikoCompatibilityProbe.kt", screen.with_name("SkikoCompatibilityProbe.kt"))
    screen.write_text(only_replace(
        screen.read_text(), "                    Row(verticalAlignment = Alignment.CenterVertically) {",
        '                    Button(onClick = { outcome.value = verifySkikoTextShaping() }) {\n'
        '                        Text("Shape locale")\n'
        '                    }\n'
        '                    Row(verticalAlignment = Alignment.CenterVertically) {',
    ))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("OHOS_SDK_HOME") or None)
    parser.add_argument("--vendor", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--actron-klib", type=Path, required=True)
    parser.add_argument("--observed-source", type=Path, required=True)
    parser.add_argument("--gradle", type=Path)
    parser.add_argument("--readelf", default="readelf")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    try:
        sdk, level = check_sdk(args.sdk)
        output = args.output.absolute()
        prepare(args.vendor.resolve(), output, "actron-klib", None, args.readelf, ohos_only=True,
                klib=args.actron_klib, smoke_source=args.observed_source)
        configure_project(output, sdk, args.readelf)
        gradle = args.gradle.resolve() if args.gradle else output / "gradlew"
        command = [str(gradle), ":composeApp:publishDebugBinariesToHarmonyApp", "--no-daemon", "--console=plain"]
        if args.offline:
            command.append("--offline")
        subprocess.run(command, cwd=output, env={**os.environ, "OHOS_SDK_HOME": str(sdk)}, check=True)
        library = inspect_build(output, "actron-klib", args.readelf)
        verify_linkage(run(args.readelf, "--wide", "--dyn-syms", str(library)),
                       run(args.readelf, "--wide", "--dynamic", str(library)))
        print(f"Verified five compatibility aliases, locale probe and direct pinned supplier links: {library}")
        print("HAP packaging and target execution were not checked.")
        return 0
    except (OSError, ValueError, tarfile.TarError, subprocess.CalledProcessError) as error:
        print(f"Skiko compatibility build failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
