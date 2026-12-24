#!/usr/bin/env python3
"""Verify the exact experimental observed page and ARM64 inputs in an unsigned HAP."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile

LIBRARIES = {"libactron_smoke.so", "libactron_observed_napi.so", "libc++_shared.so"}
PREFIX = "libs/arm64-v8a/"
PAGE = "pages/ObservedSmokePage"


def check(condition, message):
    if not condition:
        raise ValueError(message)


def digest(stream):
    h = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(chunk)
    return h.hexdigest()


def read_metadata(archive, name):
    info = archive.getinfo(name)
    check(info.file_size <= 1024 * 1024, f"Unexpected metadata size: {name}")
    return json.loads(archive.read(info))


def verify(hap, libraries):
    with zipfile.ZipFile(hap) as archive:
        names = archive.namelist()
        check(len(names) == len(set(names)), "Duplicate HAP entry")
        actual = {name for name in names if name.startswith("libs/") and not name.endswith("/")}
        expected = {PREFIX + name for name in LIBRARIES}
        check(actual == expected, f"Unexpected native libraries: {sorted(actual ^ expected)}")
        for name in sorted(LIBRARIES):
            local = libraries / name
            info = archive.getinfo(PREFIX + name)
            check(info.file_size == local.stat().st_size, f"Wrong packaged size: {name}")
            with archive.open(info) as embedded, local.open("rb") as source:
                checksum = digest(source)
                check(digest(embedded) == checksum, f"Wrong packaged bytes: {name}")
            print(f"{name}: {checksum}")
        profile = read_metadata(archive, "resources/base/profile/main_pages.json")
        check(profile.get("src") == [PAGE], "Unexpected page list")
        module = read_metadata(archive, "module.json")
        app = module["app"]
        check(app["bundleName"] == "org.actron.verification.observed", "Wrong bundle")
        check(app["compileSdkType"] == "OpenHarmony" and app["minAPIVersion"] == 26, "Wrong target")
        check(module["module"]["mainElement"] == "EntryAbility", "Wrong entry ability")
        abc = archive.getinfo("ets/modules.abc")
        check(0 < abc.file_size <= 64 * 1024 * 1024, "Missing or unexpected bytecode")
        bytecode = archive.read(abc)
        for marker in (b"ObservedSmokePage", b"startObserved", b"Actron verified"):
            check(marker in bytecode, f"Compiled observation marker missing: {marker!r}")
        print(f"Compiled SDK: {app['compileSdkVersion']} ({app['apiReleaseType']})")
    with hap.open("rb") as f:
        print("HAP SHA-256:", digest(f))
    print("Exact packaged observed fixture verified; signing and target execution not verified.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("hap", type=Path)
    parser.add_argument("libraries", type=Path)
    args = parser.parse_args()
    try:
        verify(args.hap, args.libraries)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as exc:
        parser.exit(1, f"Invalid observed HAP: {exc}\n")


if __name__ == "__main__":
    main()
