#!/usr/bin/env python3
"""Verify the exact staged Actron libraries and report the manifest in one HAP."""

import argparse
import hashlib
import json
from pathlib import Path
import stat
import sys
import zipfile

from stage_deveco import LIBRARIES

ARM64 = "libs/arm64-v8a"
MANIFEST_LIMIT = 1024 * 1024
LIBRARY_LIMIT = 128 * 1024 * 1024


def member(archive, name, maximum):
    matches = [info for info in archive.infolist() if info.filename == name]
    if len(matches) != 1:
        raise ValueError(f"{name}: expected exactly one archive member")
    info = matches[0]
    kind = stat.S_IFMT(info.external_attr >> 16)
    if info.is_dir() or kind not in (0, stat.S_IFREG) or not 0 < info.file_size <= maximum:
        raise ValueError(f"{name}: expected a bounded regular file")
    return info


def digest(stream):
    result = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(chunk)
    return result.hexdigest()


def required_text(value, field):
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"module.json: expected nonempty {field}")
    return value


def manifest(archive):
    info = member(archive, "module.json", MANIFEST_LIMIT)
    document = json.loads(archive.read(info))
    if not isinstance(document, dict):
        raise ValueError("module.json: expected a Stage manifest")
    app, module = document.get("app"), document.get("module")
    if not isinstance(app, dict) or not isinstance(module, dict) or module.get("type") != "entry":
        raise ValueError("module.json: expected a Stage entry module")
    result = {
        "bundleName": required_text(app.get("bundleName"), "bundleName"),
        "moduleName": required_text(module.get("name"), "module name"),
        "mainElement": required_text(module.get("mainElement"), "mainElement"),
        "compileSdkType": required_text(app.get("compileSdkType"), "compileSdkType"),
    }
    if result["compileSdkType"] not in ("OpenHarmony", "HarmonyOS"):
        raise ValueError("module.json: expected HarmonyOS or OpenHarmony compileSdkType")
    for field in ("compileSdkVersion", "targetAPIVersion", "minAPIVersion"):
        value = app.get(field)
        if isinstance(value, str) and value.strip():
            result[field] = value
        elif type(value) is int and value > 0:
            result[field] = value
        else:
            raise ValueError(f"module.json: missing or invalid {field}")
    return result


def verify(hap, overlay):
    expected = overlay / "entry" / ARM64
    with hap.open("rb") as package:
        with zipfile.ZipFile(package) as archive:
            result = manifest(archive)
            digests = {}
            for name in LIBRARIES:
                path = expected / name
                if not path.is_file() or not 0 < path.stat().st_size <= LIBRARY_LIMIT:
                    raise ValueError(f"missing or invalid staged library: {path}")
                archive_name = f"{ARM64}/{name}"
                if any(
                    info.filename != archive_name and info.filename.split("/")[-1] == name
                    for info in archive.infolist()
                ):
                    raise ValueError(f"{name}: another copy exists outside {ARM64}")
                info = member(archive, archive_name, LIBRARY_LIMIT)
                with path.open("rb") as staged, archive.open(info) as embedded:
                    staged_hash, embedded_hash = digest(staged), digest(embedded)
                if staged_hash != embedded_hash:
                    raise ValueError(f"{archive_name}: packaged bytes differ from the staged library")
                digests[name] = embedded_hash
        package.seek(0)
        return {**result, "abi": "arm64-v8a", "hapSha256": digest(package), "nativeSha256": digests}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hap", required=True, type=Path)
    parser.add_argument("--overlay", required=True, type=Path, help="result of stage_deveco.py")
    args = parser.parse_args()
    try:
        result = verify(args.hap, args.overlay)
    except (ValueError, OSError, RuntimeError, zipfile.BadZipFile) as error:
        print(f"Could not verify HarmonyOS smoke HAP: {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    print("Archive content verified; signing, installation and execution were not tested.", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
