#!/usr/bin/env python3
"""Build a controlled OpenHarmony TEXTURE/SURFACE pair from Tencent ArkTS source."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import subprocess
import tarfile

from prepare_ovcompose import only_replace

REVISION = "59440e33ecd94e241d374320718a9244a887fed2"
SUBTREE = "compose/ui/ui-arkui/src/ohosArm64Main/cpp"
REFERENCE_SHA256 = "1d114252195c360bb3ed451245d4bf5504d830f11a9bdd4c664b9240af4ebbf7"
PROFILE = Path("composeApp/build-profile.json5")
COMPOSE = Path("compose/src/main/ets/compose/Compose.ets")
HAR = Path("compose/build/default/outputs/default/compose.har")
INDEX = "package/Index.d.ets"
ABC = "package/ets/modules.abc"
SDK_PROFILE = (
    '"compatibleSdkVersion": 24,\n        "targetSdkVersion": 24,\n'
    '        "compileSdkVersion": 24,\n        "runtimeOS": "OpenHarmony",'
)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def read_archive(data):
    """Read only regular, bounded, uniquely named files; never extract a tar."""
    result = {}
    seen = set()
    total = 0
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:*") as archive:
        for member in archive:
            path = PurePosixPath(member.name)
            if path.is_absolute() or ".." in path.parts or path in seen:
                raise ValueError(f"unsafe or duplicate archive path: {member.name}")
            seen.add(path)
            if member.isdir():
                continue
            if not member.isfile() or not path.parts:
                raise ValueError(f"unexpected archive entry: {member.name}")
            total += member.size
            if total > 8 * 1024 * 1024:
                raise ValueError("archive exceeds the experiment's size limit")
            with archive.extractfile(member) as content:
                result[path.as_posix()] = content.read()
    return result


def source_files(renderer):
    head = subprocess.check_output(
        ["git", "-C", str(renderer), "rev-parse", "HEAD"], text=True
    ).strip()
    if head != REVISION:
        raise ValueError(f"expected Tencent renderer checkout {REVISION}")
    raw = subprocess.check_output(
        ["git", "-C", str(renderer), "archive", "--format=tar", f"{REVISION}:{SUBTREE}"]
    )
    return read_archive(raw)


def prepare_pair(files, output, sdk):
    """Create two new sibling workspaces from committed files, not build caches."""
    profile_key = PROFILE.as_posix()
    compose_key = COMPOSE.as_posix()
    profile = only_replace(
        files[profile_key].decode("utf-8"),
        '"compatibleSdkVersion": "5.0.3(15)",\n        "runtimeOS": "HarmonyOS",',
        SDK_PROFILE,
    ).encode("utf-8")
    surface = only_replace(
        files[compose_key].decode("utf-8"),
        "type: XComponentType.TEXTURE,",
        "type: XComponentType.SURFACE,",
    ).encode("utf-8")
    output.mkdir()
    for mode in ("texture", "surface"):
        project = output / mode
        for name, content in files.items():
            destination = project / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            if name == profile_key:
                content = profile
            elif name == compose_key and mode == "surface":
                content = surface
            destination.write_bytes(content)
        (project / "composeApp/local.properties").write_text(
            f"sdk.dir={sdk}\n", encoding="utf-8"
        )


def declarations(files):
    return {name: content for name, content in files.items() if name.endswith((".d.ts", ".d.ets"))}


def verify_hars(reference, texture, surface):
    """Check public declaration shape and controlled build difference, not device runtime."""
    if sha256(reference) != REFERENCE_SHA256:
        raise ValueError("expected the pinned sample's original Compose HAR")
    original, first, second = map(read_archive, (reference, texture, surface))
    original_api, first_api, second_api = map(declarations, (original, first, second))
    if first_api.keys() != original_api.keys() or first_api != second_api:
        raise ValueError("renderer declaration sets differ")
    if INDEX not in first_api or first_api[INDEX] != original_api[INDEX]:
        raise ValueError("public Compose HAR entry point differs")
    if any(name.endswith(".so") for files in (first, second) for name in files):
        raise ValueError("renderer HAR must not replace a native library")
    if not first.get(ABC) or not second.get(ABC) or first[ABC] == second[ABC]:
        raise ValueError("expected distinct compiled ArkTS bytecode")
    return {
        "rendererRevision": REVISION,
        "referenceSha256": sha256(reference),
        "textureSha256": sha256(texture),
        "surfaceSha256": sha256(surface),
        "declarations": len(first_api),
    }


def build_pair(output, reference, sdk):
    env = {**os.environ, "OHOS_SDK_HOME": str(sdk)}
    for mode in ("texture", "surface"):
        project = output / mode
        cwd = project / "composeApp"
        subprocess.run(["ohpm", "install", "--all"], cwd=cwd, env=env, check=True)
        subprocess.run(
            ["hvigorw", "--mode", "module", "-p", "module=compose@default",
             "-p", "product=default", "-p", "buildMode=debug", "assembleHar", "--no-daemon"],
            cwd=cwd, env=env, check=True,
        )
    report = verify_hars(
        reference.read_bytes(),
        (output / "texture" / HAR).read_bytes(),
        (output / "surface" / HAR).read_bytes(),
    )
    (output / "har-verification.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--renderer", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--arkts-sdk", type=Path, required=True, help="SDK root containing API 24")
    parser.add_argument("--reference-har", type=Path, help="Build and compare against pinned sample HAR")
    args = parser.parse_args()
    sdk = args.arkts_sdk.resolve()
    if not (sdk / "24/ets").is_dir():
        parser.error("--arkts-sdk must contain API 24 ets")
    if args.reference_har and sha256(args.reference_har.read_bytes()) != REFERENCE_SHA256:
        parser.error("reference HAR is not from the pinned sample")
    output = args.output.resolve()
    if output.exists():
        parser.error("--output must be a new directory")
    prepare_pair(source_files(args.renderer), output, sdk)
    if args.reference_har:
        print(json.dumps(build_pair(output, args.reference_har.resolve(), sdk)))
    else:
        print("Prepared TEXTURE and SURFACE source; no HAR or device execution tested.")


if __name__ == "__main__":
    main()
