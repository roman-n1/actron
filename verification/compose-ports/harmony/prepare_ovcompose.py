#!/usr/bin/env python3
"""Create a disposable control or Actron fixture from the pinned Tencent sample."""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

REVISION = "ee4cb678ebb663cc7b2a79a520ec6a9a5c830c93"
FIXTURE = Path(__file__).resolve().parent
MODULE = Path("composeApp")
PLATFORM = MODULE / "src/ohosArm64Main"
CONTROLLER = PLATFORM / "kotlin/com/tencent/compose/MainArkUIViewController.kt"
CINTEROP = PLATFORM / "cinterop"
HAP_LIBS = Path("harmonyApp/entry/libs/arm64-v8a")


def run(*args, cwd=None):
    return subprocess.check_output(args, cwd=cwd, text=True, env={**os.environ, "LC_ALL": "C"})


def only_replace(text, old, new):
    if text.count(old) != 1:
        raise ValueError(f"unexpected template: expected one instance of {old!r}")
    return text.replace(old, new)


def check_actron(path, tool):
    if path.name != "libactron_smoke.so" or not path.is_file():
        raise ValueError("use the real OHOS ARM64 libactron_smoke.so")
    header = run(tool, "--wide", "--file-header", str(path))
    for pattern in (r"Class:\s+ELF64", r"Data:.*little endian", r"Type:\s+DYN", r"Machine:\s+AArch64"):
        if re.search(pattern, header) is None:
            raise ValueError("Actron input is not an AArch64 little-endian shared library")
    symbols = run(tool, "--wide", "--dyn-syms", str(path))
    if not any(
        len(row) >= 8 and row[3:6] == ["FUNC", "GLOBAL", "DEFAULT"]
        and row[6] != "UND" and row[7] == "actron_native_smoke_observe"
        for row in (line.split() for line in symbols.splitlines())
    ):
        raise ValueError("Actron input lacks the observed core C ABI")


def configure_ohos_only(checkout):
    """Retain the vendor's exact KBA dependencies and native target, not Android or iOS."""
    root = checkout / "build.gradle.kts"
    value = root.read_text()
    for alias in ("androidApplication", "androidLibrary", "cocoapods"):
        value = only_replace(value, f"    alias(libs.plugins.{alias}) apply false\n", "")
    root.write_text(value)

    module = checkout / MODULE / "build.gradle.kts"
    value = module.read_text()
    for line in (
        "import android.databinding.tool.ext.capitalizeUS",
        "import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi",
        "import org.jetbrains.kotlin.gradle.dsl.JvmTarget",
        "    alias(libs.plugins.androidApplication)",
        "    alias(libs.plugins.cocoapods)",
    ):
        value = only_replace(value, line + "\n", "")
    first = value.index("    androidTarget {")
    last = value.index("    ohosArm64 {")
    value = value[:first] + value[last:]
    first = value.index("        androidMain.dependencies {")
    last = value.index("        commonMain.dependencies {")
    value = value[:first] + value[last:]
    first = value.index("\nandroid {")
    last = value.index('arrayOf("debug", "release")')
    value = value[:first] + "\n" + value[last:]
    if value.count("type.capitalizeUS()") != 2:
        raise ValueError("unexpected template: could not isolate Gradle task names")
    value = value.replace("type.capitalizeUS()", "type.replaceFirstChar { it.uppercaseChar() }")
    module.write_text(value)


def prepare(archive, output, mode, native, tool, ohos_only):
    if run("git", "rev-parse", "HEAD", cwd=archive).strip() != REVISION:
        raise ValueError(f"expected Tencent sample revision {REVISION}")
    if output.exists() or output.is_symlink() or not output.parent.is_dir():
        raise ValueError("output must be a new directory within an existing parent")
    if mode == "actron":
        if native is None:
            raise ValueError("--actron-library is required for actron mode")
        check_actron(native, tool)
    elif native is not None:
        raise ValueError("--actron-library is not used in counter mode")

    with tempfile.TemporaryDirectory(prefix=".actron-ovcompose-", dir=output.parent) as temp:
        checkout = Path(temp) / "vendor"
        subprocess.run(["git", "clone", "-q", "--no-hardlinks", str(archive), str(checkout)], check=True)
        if run("git", "rev-parse", "HEAD", cwd=checkout).strip() != REVISION:
            raise ValueError("vendor commit changed during local clone")

        if ohos_only:
            configure_ohos_only(checkout)

        controller = checkout / CONTROLLER
        text = controller.read_text()
        text = only_replace(text, "import com.tencent.compose.sample.mainpage.MainPage\n", "")
        text = only_replace(text, "ComposeArkUIViewController(env) { MainPage() }", "ComposeArkUIViewController(env) { ActronComposeProbe() }")
        controller.write_text(text)
        screen = "ActronScreen.kt" if mode == "actron" else "ControlScreen.kt"
        shutil.copyfile(FIXTURE / screen, controller.with_name(screen))

        if mode == "actron":
            shutil.copyfile(FIXTURE / "ActronNativeObserver.kt", controller.with_name("ActronNativeObserver.kt"))
            shutil.copyfile(FIXTURE / "actron_smoke.def", checkout / CINTEROP / "actron_smoke.def")
            shutil.copyfile(FIXTURE / "actron_smoke.h", checkout / CINTEROP / "include" / "actron_smoke.h")
            staged = checkout / HAP_LIBS / "libactron_smoke.so"
            shutil.copyfile(native, staged)
            check_actron(staged, tool)
            build = checkout / MODULE / "build.gradle.kts"
            value = build.read_text()
            value = only_replace(
                value,
                "            export(libs.compose.multiplatform.export)",
                '            export(libs.compose.multiplatform.export)\n'
                '            linkerOpts("-L" + rootProject.file("harmonyApp/entry/libs/arm64-v8a").absolutePath, "-lactron_smoke")',
            )
            value = only_replace(
                value,
                "        val main by compilations.getting\n",
                "        val main by compilations.getting\n\n"
                "        val actron by main.cinterops.creating {\n"
                '            defFile(file("src/ohosArm64Main/cinterop/actron_smoke.def"))\n'
                '            includeDirs(file("src/ohosArm64Main/cinterop/include"))\n'
                "        }\n",
            )
            build.write_text(value)

        # The input sample ships a prebuilt as a convenience; never let it
        # masquerade as the newly built and modified witness.
        (checkout / HAP_LIBS / "libkn.so").unlink()
        if output.exists() or output.is_symlink():
            raise ValueError("output already exists")
        checkout.rename(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--vendor", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--mode", choices=["counter", "actron"], required=True)
    parser.add_argument("--actron-library", type=Path)
    parser.add_argument("--readelf", default="readelf")
    parser.add_argument("--ohos-only", action="store_true", help="omit Android/iOS targets in the isolated checkout")
    args = parser.parse_args()
    try:
        prepare(args.vendor.resolve(), args.output.absolute(), args.mode, args.actron_library, args.readelf, args.ohos_only)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Could not prepare ovCompose fixture: {error}\n")
    print(f"Prepared {args.mode} fixture at {args.output}. No build or target run was performed.")


if __name__ == "__main__":
    main()
